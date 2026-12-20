"""Spotify Web API: OAuth Authorization Code + PKCE, server-side storage."""
import asyncio
import base64
import hashlib
import json
import os
import re
import secrets
import time
from pathlib import Path
from urllib.parse import urlencode

from aiohttp import web, ClientTimeout

SCOPES = 'playlist-read-private playlist-read-collaborative user-library-read user-library-modify'
ACCOUNTS_AUTH = 'https://accounts.spotify.com/authorize'
ACCOUNTS_TOKEN = 'https://accounts.spotify.com/api/token'
API_ROOT = 'https://api.spotify.com/v1'


def is_loopback(request):
    return request.remote in ('127.0.0.1', '::1')


class SpotifyWeb:
    def __init__(self, http, port):
        self.http = http
        self.client_id = os.environ.get('SPOTIFY_CLIENT_ID', '').strip()
        self.redirect_uri = f'http://127.0.0.1:{port}/auth/spotify/callback'
        self.store_path = Path(os.environ.get('TESLAUDIO_SPOTIFY_TOKEN_FILE',
                         str(Path.home() / '.config/teslaudio/spotify_tokens.json')))
        self.token = None
        self.pending = {}
        self.refresh_lock = asyncio.Lock()
        self._load()

    def _load(self):
        try:
            self.token = json.loads(self.store_path.read_text('utf-8'))
        except (OSError, ValueError):
            self.token = None

    def _save(self):
        self.store_path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
        try:
            self.store_path.parent.chmod(0o700)
        except OSError:
            pass
        if self.token is None:
            self.store_path.unlink(missing_ok=True)
            return
        tmp = self.store_path.with_name(self.store_path.name + '.tmp')
        fd = os.open(str(tmp), os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, 'w', encoding='utf-8') as fp:
            json.dump(self.token, fp)
        os.replace(tmp, self.store_path)
        self.store_path.chmod(0o600)

    def status(self):
        return {'configured': bool(self.client_id), 'connected': bool(self.token and self.token.get('refresh_token')),
                'redirect_uri': self.redirect_uri,
                'library_authorized': 'user-library-read' in (self.token or {}).get('scope','').split(),
                'library_modify_authorized': 'user-library-modify' in (self.token or {}).get('scope','').split(),
                'scopes': (self.token or {}).get('scope','')}

    def auth_url(self):
        if not self.client_id:
            raise web.HTTPServiceUnavailable(text='SPOTIFY_CLIENT_ID non configurato')
        verifier = secrets.token_urlsafe(72)
        challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode('ascii')).digest()).rstrip(b'=').decode('ascii')
        state = secrets.token_urlsafe(24)
        now = time.monotonic()
        self.pending = {k:v for k,v in self.pending.items() if now-v[1] < 600}
        self.pending[state] = (verifier, now)
        params = {'client_id': self.client_id, 'response_type': 'code',
                  'redirect_uri': self.redirect_uri, 'scope': SCOPES,
                  'code_challenge_method': 'S256', 'code_challenge': challenge, 'state': state,
                  'show_dialog': 'false'}
        return ACCOUNTS_AUTH + '?' + urlencode(params)

    async def _token_request(self, data):
        async with self.http.post(ACCOUNTS_TOKEN, data=data,
                headers={'Content-Type':'application/x-www-form-urlencoded'}, timeout=ClientTimeout(total=15)) as resp:
            obj = await resp.json(content_type=None)
            if resp.status != 200:
                raise web.HTTPBadGateway(text='Spotify token HTTP %s: %s' % (resp.status, obj.get('error','errore sconosciuto')))
            return obj

    async def complete(self, code, state):
        record = self.pending.pop(state, None)
        if record is None or time.monotonic()-record[1] > 600:
            raise web.HTTPBadRequest(text='OAuth state scaduto/non valido. Ripeti il login.')
        if not code:
            raise web.HTTPBadRequest(text='Spotify non ha restituito un codice OAuth')
        obj = await self._token_request({'grant_type':'authorization_code', 'code':code,
                                        'redirect_uri':self.redirect_uri,
                                        'client_id':self.client_id,
                                        'code_verifier': record[0]})
        if not obj.get('refresh_token'):
            raise web.HTTPBadGateway(text='Spotify non ha restituito refresh_token')
        obj['expires_at'] = time.time() + int(obj.get('expires_in',3600))
        self.token = obj
        self._save()

    async def access_token(self):
        if not self.token:
            raise web.HTTPUnauthorized(text='Collega Spotify Web API dalla pagina')
        if time.time() < self.token.get('expires_at', 0)-90:
            return self.token['access_token']
        async with self.refresh_lock:
            if time.time() < self.token.get('expires_at', 0)-90:
                return self.token['access_token']
            if not self.client_id or not self.token.get('refresh_token'):
                raise web.HTTPUnauthorized(text='Token mancante, riconnetti Spotify')
            obj = await self._token_request({'grant_type':'refresh_token',
                  'refresh_token':self.token['refresh_token'], 'client_id':self.client_id})
            obj['refresh_token'] = obj.get('refresh_token') or self.token['refresh_token']
            obj['scope'] = obj.get('scope') or self.token.get('scope', '')
            obj['expires_at'] = time.time() + int(obj.get('expires_in',3600))
            self.token = obj
            self._save()
            return self.token['access_token']

    async def playlists(self, offset):
        token = await self.access_token()
        # Use our own offset, not response.next: older Spotify results may
        # reference removed /users/{id}/playlists after February 2026.
        async with self.http.get(API_ROOT + '/me/playlists',
              params={'limit':50, 'offset':offset},
              headers={'Authorization':'Bearer ' + token}, timeout=ClientTimeout(total=20)) as resp:
            if resp.status == 401:
                raise web.HTTPUnauthorized(text='Autorizzazione Spotify scaduta: riconnetti')
            if resp.status == 403:
                raise web.HTTPForbidden(text='Permesso Spotify negato: verifica account Premium e scope')
            if resp.status == 429:
                raise web.HTTPTooManyRequests(text='Rate limit Spotify: riprova più tardi',
                          headers={'Retry-After':resp.headers.get('Retry-After','5')})
            if resp.status != 200:
                raise web.HTTPBadGateway(text='Spotify playlist HTTP %s: %s' % (resp.status, (await resp.text())[:250]))
            data = await resp.json()
        output=[]
        for p in data.get('items', []):
            if not isinstance(p, dict):
                continue
            images=p.get('images') or []
            output.append({'id':p.get('id'), 'name':p.get('name'), 'description':p.get('description') or '',
                           'uri':p.get('uri'), 'cover': images[0].get('url') if images else None,
                           'owner':(p.get('owner') or {}).get('display_name') or (p.get('owner') or {}).get('id'),
                           'total':(p.get('items') or p.get('tracks') or {}).get('total'),
                           'collaborative':bool(p.get('collaborative'))})
        return {'items':output, 'offset':offset, 'limit':50,
                'total':data.get('total',len(output)),
                'has_more':offset+len(data.get('items',[])) < data.get('total',0)}


    async def api_get(self, path, params=None, library=False):
        if library and 'user-library-read' not in (self.token or {}).get('scope','').split():
            raise web.HTTPForbidden(text='Nuovo permesso richiesto: apri il tab Libreria e autorizza nuovamente Spotify sul telefono.')
        token = await self.access_token()
        async with self.http.get(API_ROOT + path, params=params,
                headers={'Authorization': 'Bearer ' + token},
                timeout=ClientTimeout(total=20)) as resp:
            if resp.status == 401:
                raise web.HTTPUnauthorized(text='Spotify: sessione scaduta. Ricollega il tuo account.')
            if resp.status == 403:
                raise web.HTTPForbidden(text='Spotify non consente l’accesso a questo contenuto (permessi o limitazioni playlist 2026).')
            if resp.status == 429:
                raise web.HTTPTooManyRequests(text='Spotify rate limit, riprova più tardi',
                       headers={'Retry-After':resp.headers.get('Retry-After','5')})
            if resp.status != 200:
                raise web.HTTPBadGateway(text=f'Spotify API HTTP {resp.status}: {(await resp.text())[:250]}')
            return await resp.json()

    @staticmethod
    def image(obj):
        images = (obj or {}).get('images') or []
        return images[0].get('url') if images else None

    @staticmethod
    def track_obj(obj):
        if not isinstance(obj,dict): return None
        if obj.get('type') != 'track': return None
        album = obj.get('album') or {}
        return {'type':'track','name':obj.get('name') or 'Brano',
                'uri':obj.get('uri'), 'artists':', '.join(a.get('name','') for a in (obj.get('artists') or []) if isinstance(a,dict)),
                'cover':SpotifyWeb.image(album), 'album':album.get('name'),
                'duration_ms':obj.get('duration_ms'), 'url':(obj.get('external_urls') or {}).get('spotify')}

    @staticmethod
    def album_obj(obj):
        if not isinstance(obj,dict): return None
        return {'type':'album','name':obj.get('name') or 'Album', 'uri':obj.get('uri'),
                'artists':', '.join(a.get('name','') for a in (obj.get('artists') or []) if isinstance(a,dict)),
                'cover':SpotifyWeb.image(obj), 'total':obj.get('total_tracks'),
                'url':(obj.get('external_urls') or {}).get('spotify')}

    @staticmethod
    def page(data, items, offset, limit):
        count=len(data.get('items') or [])
        return {'items':items,'total':data.get('total'), 'offset':offset, 'limit':limit,
                'has_more':bool(data.get('next')) and count > 0}

    async def saved_tracks(self, offset):
        limit=30
        data=await self.api_get('/me/tracks', {'offset':offset,'limit':limit},library=True)
        items=[self.track_obj(i.get('track')) for i in (data.get('items') or []) if isinstance(i,dict)]
        return self.page(data,[v for v in items if v],offset,limit)

    async def saved_albums(self, offset):
        limit=24
        data=await self.api_get('/me/albums', {'offset':offset,'limit':limit},library=True)
        items=[self.album_obj(i.get('album')) for i in (data.get('items') or []) if isinstance(i,dict)]
        return self.page(data,[v for v in items if v],offset,limit)

    @staticmethod
    def validate_track_uri(uri):
        if not isinstance(uri, str) or not re.fullmatch(r'spotify:track:[A-Za-z0-9]{22}', uri):
            raise web.HTTPBadRequest(text='URI brano non valido')

    async def track_saved(self, uri):
        self.validate_track_uri(uri)
        data = await self.api_get('/me/library/contains', {'uris': uri}, library=True)
        if not isinstance(data, list) or len(data) != 1 or type(data[0]) is not bool:
            raise web.HTTPBadGateway(text='Risposta preferiti Spotify non valida')
        return data[0]

    async def set_track_saved(self, uri, saved):
        self.validate_track_uri(uri)
        if 'user-library-modify' not in (self.token or {}).get('scope','').split():
            raise web.HTTPForbidden(text='Autorizza nuovamente la libreria Spotify dal telefono')
        token = await self.access_token()
        async with self.http.request('PUT' if saved else 'DELETE', API_ROOT + '/me/library',
                params={'uris': uri}, headers={'Authorization': 'Bearer ' + token},
                timeout=ClientTimeout(total=20)) as resp:
            if resp.status == 401:
                raise web.HTTPUnauthorized(text='Spotify: ricollega il tuo account')
            if resp.status == 403:
                raise web.HTTPForbidden(text='Spotify: permesso di modifica libreria negato')
            if resp.status == 429:
                raise web.HTTPTooManyRequests(text='Spotify rate limit', headers={'Retry-After':resp.headers.get('Retry-After','5')})
            if resp.status not in (200, 204):
                raise web.HTTPBadGateway(text=f'Spotify library HTTP {resp.status}')

    @staticmethod
    def playlist_obj(obj):
        if not isinstance(obj, dict) or not obj.get('uri'):
            return None
        owner = obj.get('owner') or {}
        return {'type':'playlist', 'id':obj.get('id'), 'name':obj.get('name') or 'Playlist',
                'uri':obj.get('uri'), 'cover':SpotifyWeb.image(obj),
                'artists':owner.get('display_name') or owner.get('id') or 'Playlist',
                'url':(obj.get('external_urls') or {}).get('spotify')}

    async def search(self, query, kind, offset):
        if not 2 <= len(query) <= 120:
            raise web.HTTPBadRequest(text='Inserisci da 2 a 120 caratteri')
        if kind not in ('track','album','artist','playlist'):
            raise web.HTTPBadRequest(text='Tipo di ricerca non supportato')
        limit=10  # Spotify Development Mode, February 2026
        data=await self.api_get('/search', {'q':query,'type':kind,'offset':offset,'limit':limit})
        result=data.get(kind+'s') or {}
        if kind == 'track': items=[self.track_obj(v) for v in result.get('items',[])]
        elif kind == 'album': items=[self.album_obj(v) for v in result.get('items',[])]
        elif kind == 'playlist': items=[self.playlist_obj(v) for v in result.get('items',[])]
        else:
            items=[{'type':'artist','name':v.get('name'),'uri':v.get('uri'),
                    'cover':self.image(v),'artists':'Artista',
                    'url':(v.get('external_urls') or {}).get('spotify')}
                    for v in result.get('items',[]) if isinstance(v,dict)]
        return self.page(result,[v for v in items if v],offset,limit)

    async def playlist_items(self, playlist_id, offset):
        import re
        if not re.fullmatch(r'[a-zA-Z0-9]{22}', playlist_id):
            raise web.HTTPBadRequest(text='ID playlist non valido')
        limit=30
        data=await self.api_get(f'/playlists/{playlist_id}/items', {'limit':limit,'offset':offset})
        items=[]
        for entry in data.get('items') or []:
            if not isinstance(entry,dict): continue
            # 2026: field `item`; legacy `track` accepted defensively
            t=self.track_obj(entry.get('item') or entry.get('track'))
            if t: items.append(t)
        return self.page(data,items,offset,limit)

    async def album_tracks(self, album_id, offset):
        import re
        if not re.fullmatch(r'[a-zA-Z0-9]{22}', album_id):
            raise web.HTTPBadRequest(text='ID album non valido')
        limit=30
        data=await self.api_get(f'/albums/{album_id}/tracks', {'limit':limit,'offset':offset})
        items=[]
        for entry in data.get('items') or []:
            t=self.track_obj(entry)
            if t: items.append(t)
        return self.page(data,items,offset,limit)

    def disconnect(self):
        self.token = None
        self.pending.clear()
        self._save()
