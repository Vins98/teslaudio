"""Soloist build lifecycle; downloads only from Spotify's official CDN."""
import asyncio
import contextlib
import json
import logging
import os
import platform
import re
import tarfile
import tempfile
import time
from pathlib import Path
from datetime import datetime, timezone

from aiohttp import ClientTimeout

DAY = 86400
LIFETIME = 90 * DAY
WINDOW = 30 * DAY
MAX_ARCHIVE = 128 * 1024 * 1024
log = logging.getLogger('teslaudio.soloist_update')


def parse_build(output):
    # Official --version reports a Unix build timestamp, not installation time.
    match = re.search(r'\bbuild(?:\s+(?:date|timestamp))?\s*[:=]?\s*\(?(\d{10})(?!\d)', output, re.I)
    if not match:
        raise ValueError('Timestamp build Soloist non riconosciuto')
    stamp = int(match.group(1))
    if not 1600000000 <= stamp <= time.time() + DAY:
        raise ValueError('Timestamp build Soloist non valido')
    return stamp


async def build_date(path):
    proc = await asyncio.create_subprocess_exec(str(path), '--version',
        stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE)
    try:
        out, err = await asyncio.wait_for(proc.communicate(), 8)
    except BaseException:
        if proc.returncode is None:
            with contextlib.suppress(ProcessLookupError):
                proc.kill()
            await proc.wait()
        raise
    if proc.returncode not in (0, 10):
        raise ValueError('Impossibile leggere la versione di Soloist')
    return parse_build((out + b'\n' + err).decode(errors='replace'))


def safe_inactive(state, known, wav_sessions):
    return (known and state.get('connected') is True
            and state.get('is_active') is False
            and state.get('status') in ('idle', 'stopped', 'paused')
            and not wav_sessions)


class SoloistUpdate:
    def __init__(self, binary):
        self.binary = Path(binary)
        self.pending = self.binary.with_name(self.binary.name + '.pending')
        self.previous = self.binary.with_name(self.binary.name + '.previous')
        self.record = self.binary.with_name(self.binary.name + '.update.json')
        self.build = None
        self.staged = None
        self.last_check = 0
        self.error = None
        self.checking = False
        self.rejected = None
        try:
            data = json.loads(self.record.read_text())
            self.last_check = float(data.get('last_check', 0))
            self.error = data.get('error')
            self.rejected = data.get('rejected')
        except (OSError, ValueError, TypeError):
            pass
        if self.last_check > time.time():
            self.last_check = 0

    def save(self):
        tmp = self.record.with_suffix('.tmp')
        try:
            tmp.write_text(json.dumps({'last_check': self.last_check, 'error': self.error,
                                      'rejected': self.rejected}))
            os.replace(tmp, self.record)
        except OSError:
            log.warning('Could not persist Soloist update state')

    def status(self):
        remaining = self.build + LIFETIME - time.time() if self.build else None
        return {'build_date': datetime.fromtimestamp(self.build, timezone.utc).isoformat() if self.build else None,
                'expires_at': datetime.fromtimestamp(self.build + LIFETIME, timezone.utc).isoformat() if self.build else None,
                'days_remaining': max(0, int((remaining + DAY - 1) // DAY)) if remaining is not None else None,
                'expired': remaining is not None and remaining <= 0,
                'staged': bool(self.staged), 'checking': self.checking,
                'error': self.error, 'last_check': int(self.last_check) or None}

    async def inspect(self):
        try:
            self.build = await build_date(self.binary)
        except (OSError, ValueError, asyncio.TimeoutError) as exc:
            self.error = str(exc) or 'Data build non disponibile'
        if self.pending.is_file():
            try:
                stamp = await build_date(self.pending)
                if stamp + LIFETIME > time.time() and (self.build is None or stamp > self.build) and stamp != self.rejected:
                    self.staged = stamp
                else:
                    self.pending.unlink()
            except (OSError, ValueError, asyncio.TimeoutError):
                self.pending.unlink(missing_ok=True)

    def due(self):
        return (not self.staged and
                (self.build is None or self.build + LIFETIME - time.time() <= WINDOW)
                and time.time() - self.last_check >= DAY)

    async def check(self, http):
        if not self.due():
            return
        self.checking = True
        self.last_check = time.time()
        self.save()
        try:
            arch = {'aarch64':'arm64','arm64':'arm64','armv7l':'arm32',
                    'armv8l':'arm32','x86_64':'x86_64'}.get(platform.machine())
            if not arch:
                raise ValueError('Architettura Soloist non supportata')
            url = f'https://soloist-builds.spotifycdn.com/soloist_release_{arch}.tar.gz'
            with tempfile.TemporaryDirectory(prefix='.soloist-', dir=self.binary.parent) as temp:
                archive = Path(temp) / 'download.tar.gz'
                candidate = Path(temp) / 'soloist'
                async with http.get(url, timeout=ClientTimeout(total=90), allow_redirects=False) as resp:
                    if resp.status != 200:
                        raise ValueError(f'Download ufficiale Soloist HTTP {resp.status}')
                    size = 0
                    with archive.open('wb') as out:
                        async for chunk in resp.content.iter_chunked(65536):
                            size += len(chunk)
                            if size > MAX_ARCHIVE:
                                raise ValueError('Archivio Soloist troppo grande')
                            out.write(chunk)
                # Extract only the expected regular file; never unpack archive paths.
                with tarfile.open(archive, 'r:gz') as tar:
                    members = [m for m in tar if m.name in ('soloist', './soloist') and m.isfile()]
                    if len(members) != 1 or not 0 < members[0].size <= MAX_ARCHIVE:
                        raise ValueError('Archivio Soloist non valido')
                    with tar.extractfile(members[0]) as src, candidate.open('wb') as dst:
                        while chunk := src.read(65536):
                            dst.write(chunk)
                candidate.chmod(0o755)
                stamp = await build_date(candidate)
                if stamp == self.rejected or stamp + LIFETIME <= time.time() or (self.build is not None and stamp <= self.build):
                    raise ValueError('Spotify non ha pubblicato una build Soloist più recente e utilizzabile')
                os.replace(candidate, self.pending)
                self.staged = stamp
                self.error = None
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            self.error = str(exc)[:250] or 'Aggiornamento Soloist non disponibile'
            log.warning('Soloist update: %s', self.error)
        finally:
            self.checking = False
            self.save()

    def apply(self):
        if not self.staged or not self.pending.is_file():
            return False
        if self.staged + LIFETIME <= time.time():
            self.pending.unlink(missing_ok=True)
            self.staged = None
            self.error = 'Build Soloist scaricata ormai scaduta'
            self.save()
            return False
        # Hard link the old executable before atomic replacement, same filesystem.
        try:
            self.previous.unlink(missing_ok=True)
            os.link(self.binary, self.previous)
            os.replace(self.pending, self.binary)
        except OSError as exc:
            self.error = f'Sostituzione Soloist non riuscita: {exc}'
            self.save()
            return False
        self.build, self.staged = self.staged, None
        self.error = None
        self.save()
        return True

    async def rollback(self):
        if not self.previous.is_file():
            return False
        try:
            stamp = await build_date(self.previous)
            if stamp + LIFETIME <= time.time():
                return False
            self.rejected = self.build
            os.replace(self.previous, self.binary)
            self.build = stamp
            self.error = 'Nuova build Soloist non avviabile: ripristinata la precedente'
            self.save()
            return True
        except (OSError, ValueError, asyncio.TimeoutError):
            return False
