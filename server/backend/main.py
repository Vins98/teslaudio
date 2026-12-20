"""Teslaudio v0.8.3: WAV transport with explicit-only sync resets."""
import asyncio
import contextlib
import fcntl
import tempfile
import json
import logging
import os
import re
import shutil
import struct
import time
from pathlib import Path

from aiohttp import ClientSession, ClientTimeout, WSMsgType, web
from spotify_web import SpotifyWeb, is_loopback
from soloist_update import SoloistUpdate, safe_inactive

BASE = Path(__file__).resolve().parent.parent
WEB = BASE / 'frontend'
REVISION = os.getenv('TESLAUDIO_REVISION', 'local')
if not re.fullmatch(r'[A-Za-z0-9._-]{1,64}', REVISION):
    REVISION = 'local'
HOST = os.getenv('TESLAUDIO_HOST', '0.0.0.0')
PORT = int(os.getenv('TESLAUDIO_PORT', '8080'))
SOLOIST_WS_PORT = int(os.getenv('SOLOIST_WS_PORT', '9090'))
SOLOIST_BINARY = os.getenv('SOLOIST_BINARY', '/root/soloist')
SOLOIST_NAME = os.getenv('SOLOIST_DEVICE_NAME', 'Teslaudio')
SOLOIST_KEY = os.getenv('SOLOIST_API_KEY', '')
RUNTIME_DIR = os.getenv('TESLAUDIO_RUNTIME_DIR', '/tmp/ta')
SAMPLE_RATE, CHANNELS, BITS = 44100, 2, 16
BYTES_PER_SECOND = SAMPLE_RATE * CHANNELS * BITS // 8
SESSION_SECONDS = int(os.getenv('TESLAUDIO_SESSION_SECONDS', str(6 * 60 * 60)))
DATA_LENGTH = SESSION_SECONDS * BYTES_PER_SECOND
assert 1 <= SESSION_SECONDS and DATA_LENGTH + 36 <= 0xFFFFFFFF, 'WAV duration exceeds RIFF limit'

logging.basicConfig(level=logging.INFO, format='%(asctime)s %(levelname)s %(name)s: %(message)s')
log = logging.getLogger('teslaudio')


def wav_header(nbytes):
    return (b'RIFF' + struct.pack('<I', 36 + nbytes) + b'WAVEfmt '
            + struct.pack('<IHHIIHH', 16, 1, CHANNELS, SAMPLE_RATE,
                          BYTES_PER_SECOND, CHANNELS * BITS // 8, BITS)
            + b'data' + struct.pack('<I', nbytes))


class Runtime:
    def __init__(self):
        self.env = os.environ.copy()
        self.runtime_path = None
        self.pulse_log = []
        self.pulse_log_tasks = []
        self.pulse = None
        self.soloist = None
        self.soloist_log = []
        self.soloist_error = "In attesa di Soloist"
        self.soloist_started_at = None
        self.soloist_update = None
        self.soloist_update_task = None
        self.soloist_binary = None
        self.device_state_known = False
        self.switching_soloist = False
        self.soloist_trial = False
        self.zeroconf_port = None
        self.zeroconf_probe_task = None
        self.log_tasks = []
        self.ws_task = None
        self.http = None
        self.subscribers = set()
        self.ws = None
        self.queue = {'previous': [], 'upcoming': [], 'updated_at': None}
        self.queue_refresh_task = None
        self.spotify_web = None
        # Active stream IDs, not SSE or frontend tabs. Only the final WAV
        # disconnect may pause Soloist (after a short reconnect grace period).
        self.wav_sessions = {}
        self.wav_pause_task = None
        self.state = {'connected': False, 'logged_in': False, 'status': 'idle',
                      'item': None, 'position': None, 'volume': None,
                      'available_actions': {}, 'options': {}, 'is_active': False}

    async def run_process(self, *cmd, capture=False):
        return await asyncio.create_subprocess_exec(
            *cmd, env=self.env,
            stdout=asyncio.subprocess.PIPE if capture else asyncio.subprocess.DEVNULL,
            stderr=asyncio.subprocess.PIPE if capture else asyncio.subprocess.DEVNULL)

    async def read_soloist_log(self, stream, channel):
        """Keep subprocess pipes drained so Soloist cannot block on a full pipe."""
        if stream is None:
            return
        while True:
            data = await stream.readline()
            if not data:
                break
            line = data.decode('utf-8', errors='replace').strip()
            if not line:
                continue
            # The Soloist key is a CLI argument; never persist or expose it in logs.
            if SOLOIST_KEY:
                line = line.replace(SOLOIST_KEY, '[REDACTED]')
            line = line[:600]
            self.soloist_log.append(f'{channel}: {line}')
            self.soloist_log = self.soloist_log[-80:]
            if any(word in line.lower() for word in ('error', 'failed', 'warning', 'expired', 'already running', 'bind')):
                log.warning('Soloist %s: %s', channel, line)
            else:
                log.info('Soloist %s: %s', channel, line)

    async def read_pulse_log(self, stream, channel):
        while True:
            data = await stream.readline()
            if not data:
                break
            line = data.decode('utf-8', errors='replace').strip()
            if SOLOIST_KEY:
                line = line.replace(SOLOIST_KEY, '[REDACTED]')
            if line:
                self.pulse_log.append(f'{channel}: {line[:600]}')
                self.pulse_log = self.pulse_log[-60:]
                log.info('PulseAudio %s: %s', channel, line[:600])

    def pulse_failure(self, message):
        return RuntimeError(f'{message}: ' + (' | '.join(self.pulse_log[-8:]) or 'No PulseAudio output'))

    def soloist_diagnostic(self):
        if self.soloist is not None and self.soloist.returncode is not None:
            code = self.soloist.returncode
            if code == 10:
                return 'Soloist terminato (codice 10): build scaduta. Aggiorna il binario ufficiale.'
            return f'Soloist terminato (codice {code}). Controlla i log in /api/diagnostics da localhost.'
        return self.soloist_error or 'WebSocket di Soloist non connesso: controlla /api/diagnostics da localhost.'

    async def command(self, *cmd, timeout=5):
        proc = await self.run_process(*cmd, capture=True)
        try:
            stdout, stderr = await asyncio.wait_for(proc.communicate(), timeout)
        except asyncio.TimeoutError:
            proc.kill()
            await proc.wait()
            raise RuntimeError(f'{cmd[0]} timed out')
        if proc.returncode:
            raise RuntimeError(f'{cmd[0]} exited {proc.returncode}: {stderr.decode(errors="replace")[-300:]}')
        return stdout.decode(errors='replace')

    async def start(self):
        if not SOLOIST_KEY:
            raise RuntimeError('SOLOIST_API_KEY missing; export your own key before starting')
        binary = shutil.which(SOLOIST_BINARY) if '/' not in SOLOIST_BINARY else SOLOIST_BINARY
        if not binary or not Path(binary).is_file():
            raise RuntimeError(f'Soloist not found: {SOLOIST_BINARY}. Set SOLOIST_BINARY.')
        self.soloist_binary = binary
        self.soloist_update = SoloistUpdate(binary)
        await self.soloist_update.inspect()
        self.soloist_trial = self.soloist_update.apply()
        # A previous SIGKILL can leave a stale PID and socket. Never reuse them.
        base = Path(RUNTIME_DIR)
        base.mkdir(mode=0o700, parents=True, exist_ok=True)
        self.runtime_path = Path(tempfile.mkdtemp(prefix='td-', dir=base))
        # Short Unix socket paths avoid sockaddr_un limits under PRoot.
        pulse_path = self.runtime_path
        socket_path = pulse_path / 'native'
        self.env['XDG_RUNTIME_DIR'] = str(self.runtime_path)
        self.env['PULSE_RUNTIME_PATH'] = str(pulse_path)
        self.env['PULSE_SERVER'] = f'unix:{socket_path}'
        # --daemonize=no keeps PulseAudio owned by this Python process.
        self.pulse = await self.run_process(
            'pulseaudio', '-n', '--daemonize=no', '--use-pid-file=no',
            '--exit-idle-time=-1', '--disable-shm=yes', '--log-target=stderr',
            '-L', f'module-native-protocol-unix socket={socket_path}',
            '-L', 'module-null-sink sink_name=soloist rate=44100 channels=2',
            capture=True)
        self.pulse_log_tasks = [
            asyncio.create_task(self.read_pulse_log(self.pulse.stdout, 'stdout')),
            asyncio.create_task(self.read_pulse_log(self.pulse.stderr, 'stderr')),
        ]
        last_error = ''
        for _ in range(40):
            if self.pulse.returncode is not None:
                await asyncio.gather(*self.pulse_log_tasks, return_exceptions=True)
                raise self.pulse_failure(f'PulseAudio exited: {self.pulse.returncode}')
            try:
                await self.command('pactl', 'info', timeout=2)
                await self.command('pactl', 'set-default-sink', 'soloist', timeout=2)
                break
            except Exception as exc:
                last_error = str(exc)
                await asyncio.sleep(.25)
        else:
            raise self.pulse_failure(f'PulseAudio did not become ready ({last_error})')
        log.info('PulseAudio ready; sink=soloist')
        try:
            await self.launch_soloist()
        except OSError:
            if not self.soloist_trial or not await self.soloist_update.rollback():
                raise
            self.soloist_trial = False
            await self.launch_soloist()
        self.http = ClientSession(timeout=ClientTimeout(total=None))
        self.spotify_web = SpotifyWeb(self.http, PORT)
        self.ws_task = asyncio.create_task(self.ws_loop())
        self.queue_refresh_task = asyncio.create_task(self.queue_refresh_loop())
        self.zeroconf_probe_task = asyncio.create_task(self.discover_zeroconf())
        self.soloist_update_task = asyncio.create_task(self.maintain_soloist())

    async def launch_soloist(self):
        self.device_state_known = False
        self.soloist = await self.run_process(
            self.soloist_binary, '--device-name', SOLOIST_NAME, '--api-key', SOLOIST_KEY,
            '--initial-volume', '100',
            '--ws', f'127.0.0.1:{SOLOIST_WS_PORT}', capture=True)
        self.soloist_started_at = time.monotonic()
        self.soloist_error = 'In attesa della connessione WebSocket a Soloist'
        self.log_tasks.append(asyncio.create_task(self.read_soloist_log(self.soloist.stdout, 'stdout')))
        self.log_tasks.append(asyncio.create_task(self.read_soloist_log(self.soloist.stderr, 'stderr')))
        log.info('Started Soloist (pid=%s) with local WS', self.soloist.pid)

    async def replace_soloist(self, rollback=False):
        self.switching_soloist = True
        try:
            # Do not stop a healthy player unless the replacement was committed.
            if not (await self.soloist_update.rollback() if rollback else self.soloist_update.apply()):
                return
            self.soloist_trial = not rollback
            for task in (self.ws_task, self.zeroconf_probe_task):
                if task:
                    task.cancel()
                    await asyncio.gather(task, return_exceptions=True)
            self.ws = None
            self.zeroconf_port = None
            self.state.update(connected=False, logged_in=False, is_active=False, status='idle',
                              item=None, position=None, options={}, available_actions={})
            self.publish({'type':'state', 'state':self.state.copy()})
            if self.soloist and self.soloist.returncode is None:
                with contextlib.suppress(ProcessLookupError):
                    self.soloist.terminate()
                try:
                    await asyncio.wait_for(self.soloist.wait(), 3)
                except asyncio.TimeoutError:
                    with contextlib.suppress(ProcessLookupError):
                        self.soloist.kill()
                    await self.soloist.wait()
            await asyncio.gather(*self.log_tasks, return_exceptions=True)
            self.log_tasks.clear()
            try:
                await self.launch_soloist()
            except OSError:
                if not self.soloist_trial or not await self.soloist_update.rollback():
                    raise
                self.soloist_trial = False
                await self.launch_soloist()
            self.ws_task = asyncio.create_task(self.ws_loop())
            self.zeroconf_probe_task = asyncio.create_task(self.discover_zeroconf())
        finally:
            self.switching_soloist = False

    async def maintain_soloist(self):
        inactive_since = None
        updater = self.soloist_update
        while True:
            try:
                dead = self.soloist is not None and self.soloist.returncode is not None
                if self.soloist_trial and dead and self.soloist.returncode not in (0, 10):
                    self.soloist_trial = False
                    await self.replace_soloist(rollback=True)
                if self.soloist_trial and not dead and self.state.get('connected') and (
                        self.state.get('status') == 'playing' or time.monotonic() - self.soloist_started_at >= 300):
                    self.soloist_trial = False
                await updater.check(self.http)
                dead = self.soloist is not None and self.soloist.returncode is not None
                if safe_inactive(self.state, self.device_state_known, self.wav_sessions):
                    inactive_since = inactive_since or time.monotonic()
                else:
                    inactive_since = None
                if updater.staged and (dead or (inactive_since is not None and time.monotonic() - inactive_since >= 60)):
                    await self.replace_soloist()
                    inactive_since = None
            except asyncio.CancelledError:
                raise
            except Exception:
                log.exception('Soloist update maintenance failed')
            await asyncio.sleep(15)

    async def probe_zeroconf_port(self, port, semaphore):
        async with semaphore:
            try:
                reader, writer = await asyncio.wait_for(
                    asyncio.open_connection('127.0.0.1', port), 0.16)
                writer.close()
                with contextlib.suppress(Exception):
                    await writer.wait_closed()
            except (OSError, asyncio.TimeoutError):
                return None
            try:
                async with self.http.get(
                    f'http://127.0.0.1:{port}/zc?action=getInfo',
                    timeout=ClientTimeout(total=0.8)) as response:
                    if response.status != 200:
                        return None
                    data = await response.json(content_type=None)
                    if isinstance(data, dict) and data.get('brandDisplayName') == 'Soloist' and data.get('remoteName') == SOLOIST_NAME:
                        return port
            except Exception:
                return None
        return None

    async def discover_zeroconf(self):
        """Auto-detect Soloist's dynamic Spotify Connect HTTP port; never announce 9090."""
        while True:
            if self.soloist and self.soloist.returncode is not None:
                self.zeroconf_port = None
                await asyncio.sleep(10)
                continue
            if self.zeroconf_port is not None:
                await asyncio.sleep(15)
                try:
                    async with self.http.get(
                        f'http://127.0.0.1:{self.zeroconf_port}/zc?action=getInfo',
                        timeout=ClientTimeout(total=1)) as response:
                        data = await response.json(content_type=None)
                        if response.status == 200 and data.get('brandDisplayName') == 'Soloist' and data.get('remoteName') == SOLOIST_NAME:
                            continue
                except Exception:
                    pass
                self.zeroconf_port = None
                continue
            sem = asyncio.Semaphore(160)
            # Bounded worker pool avoids creating 64k async tasks on Android.
            port_iter = iter(list(range(32768, 65536)) + list(range(1024, 32768)))
            found = asyncio.Event()
            async def worker():
                while not found.is_set():
                    try:
                        port = next(port_iter)
                    except StopIteration:
                        return
                    result = await self.probe_zeroconf_port(port, sem)
                    if result and not found.is_set():
                        self.zeroconf_port = result
                        log.info('Discovered Soloist ZeroConf endpoint: /zc on port %d', result)
                        found.set()
            tasks = [asyncio.create_task(worker()) for _ in range(160)]
            try:
                await asyncio.gather(*tasks)
            finally:
                for task in tasks:
                    if not task.done():
                        task.cancel()
                await asyncio.gather(*tasks, return_exceptions=True)
            if self.zeroconf_port is None:
                log.warning('Soloist ZeroConf endpoint not found; retrying discovery')
                await asyncio.sleep(15)

    def register_wav(self, session_id):
        if self.wav_pause_task:
            self.wav_pause_task.cancel()
            self.wav_pause_task = None
        self.wav_sessions[session_id] = {'sent': 0, 'started': time.monotonic()}
        log.info('WAV registered session=%s active=%s', session_id[:8], len(self.wav_sessions))

    def release_wav(self, session_id):
        if not self.wav_sessions.pop(session_id, None):
            return
        log.info('WAV released session=%s active=%s', session_id[:8], len(self.wav_sessions))
        if not self.wav_sessions:
            if self.wav_pause_task:
                self.wav_pause_task.cancel()
            self.wav_pause_task = asyncio.create_task(self.pause_when_no_audio_clients())

    async def pause_when_no_audio_clients(self):
        try:
            # Grace for a normal reload, range retry, or browser stream restart.
            await asyncio.sleep(1.5)
            if self.wav_sessions or self.state.get('status') != 'playing':
                return
            if not self.ws or self.ws.closed:
                log.warning('No WAV clients but Soloist WS is unavailable: cannot pause')
                return
            await self.control('pause', {})
            log.info('No WAV clients: pause sent to Spotify Soloist')
        except asyncio.CancelledError:
            raise
        except Exception:
            log.exception('Failed to pause Soloist after WAV disconnect')
        finally:
            if self.wav_pause_task is asyncio.current_task():
                self.wav_pause_task = None

    async def stop(self):
        if self.soloist_update_task:
            self.soloist_update_task.cancel()
            await asyncio.gather(self.soloist_update_task, return_exceptions=True)
        if self.wav_pause_task:
            self.wav_pause_task.cancel()
            with contextlib.suppress(asyncio.CancelledError):
                await self.wav_pause_task
            self.wav_pause_task = None
        if self.queue_refresh_task:
            self.queue_refresh_task.cancel()
            with contextlib.suppress(asyncio.CancelledError):
                await self.queue_refresh_task
        if self.zeroconf_probe_task:
            self.zeroconf_probe_task.cancel()
            with contextlib.suppress(asyncio.CancelledError):
                await self.zeroconf_probe_task
        if self.ws_task:
            self.ws_task.cancel()
            with contextlib.suppress(asyncio.CancelledError):
                await self.ws_task
        for proc in (self.soloist, self.pulse):
            if proc and proc.returncode is None:
                with contextlib.suppress(ProcessLookupError):
                    proc.terminate()
                try:
                    await asyncio.wait_for(proc.wait(), 3)
                except asyncio.TimeoutError:
                    with contextlib.suppress(ProcessLookupError):
                        proc.kill()
                    await proc.wait()
        if self.pulse_log_tasks:
            await asyncio.gather(*self.pulse_log_tasks, return_exceptions=True)
            self.pulse_log_tasks.clear()
        if self.runtime_path is not None:
            shutil.rmtree(self.runtime_path, ignore_errors=True)
            self.runtime_path = None
        if self.log_tasks:
            await asyncio.gather(*self.log_tasks, return_exceptions=True)
            self.log_tasks.clear()
        if self.http:
            await self.http.close()
        for q in list(self.subscribers):
            with contextlib.suppress(asyncio.QueueFull):
                q.put_nowait(None)
        log.info('Teslaudio services stopped')

    def publish(self, event):
        for q in tuple(self.subscribers):
            if q.full():
                with contextlib.suppress(asyncio.QueueEmpty):
                    q.get_nowait()
            with contextlib.suppress(asyncio.QueueFull):
                q.put_nowait(event)

    def apply(self, event):
        kind = event.get('type')
        if kind == 'queue_changed':
            self.queue = {
                'previous': event.get('previous') if isinstance(event.get('previous'), list) else [],
                'upcoming': event.get('upcoming') if isinstance(event.get('upcoming'), list) else [],
                'updated_at': int(time.time() * 1000),
            }
            self.publish({'type': 'queue', 'queue': self.queue.copy()})
            return
        if kind == 'auth_state':
            if type(event.get('is_active')) is bool:
                self.device_state_known = True
            self.state['logged_in'] = bool(event.get('logged_in'))
            if type(event.get('is_active')) is bool:
                self.state['is_active'] = event['is_active']
            if not self.state['logged_in']:
                self.state['options'] = {}
                self.state['item'] = None
        elif kind == 'playback_state':
            if type(event.get('is_active')) is bool:
                self.device_state_known = True
            for key in ('status', 'item', 'position', 'volume', 'is_active', 'available_actions', 'options'):
                if key in event:
                    self.state[key] = event[key]
        elif kind == 'options_changed':
            self.state['options'] = event.get('options') or {}
        elif kind == 'track_changed':
            self.state['item'] = event.get('item')
            self.state['position'] = None
        elif kind == 'playback_changed':
            self.state['status'] = event.get('status', 'idle')
        elif kind == 'position_sync':
            self.state['position'] = event.get('position')
        elif kind == 'volume_changed':
            self.state['volume'] = event.get('volume')
        elif kind == 'device_changed':
            if type(event.get('is_active')) is bool:
                self.device_state_known = True
            self.state['is_active'] = bool(event.get('is_active'))
        else:
            return
        self.publish({'type': 'state', 'state': self.state.copy()})

    async def ws_loop(self):
        url = f'ws://127.0.0.1:{SOLOIST_WS_PORT}'
        while True:
            try:
                if self.soloist and self.soloist.returncode is not None:
                    raise RuntimeError(f'Soloist exited {self.soloist.returncode}')
                async with self.http.ws_connect(url, heartbeat=20, timeout=5) as ws:
                    self.ws = ws
                    self.state['connected'] = True
                    self.soloist_error = None
                    self.publish({'type': 'state', 'state': self.state.copy()})
                    log.info('Connected to Soloist WebSocket')
                    await ws.send_json({'type': 'command', 'command': 'get_state'})
                    await ws.send_json({'type': 'command', 'command': 'get_queue', 'limit': 0})
                    async for message in ws:
                        if message.type == WSMsgType.TEXT:
                            event = json.loads(message.data)
                            if event.get('type') == 'error':
                                log.warning('Soloist API: %s', event.get('message'))
                            self.apply(event)
                        elif message.type in (WSMsgType.ERROR, WSMsgType.CLOSED):
                            break
            except asyncio.CancelledError:
                raise
            except Exception as exc:
                if self.soloist and self.soloist.returncode is not None:
                    self.soloist_error = self.soloist_diagnostic()
                else:
                    self.soloist_error = f'WebSocket di Soloist non raggiungibile su 127.0.0.1:{SOLOIST_WS_PORT} ({type(exc).__name__}).'
                log.warning('Soloist WS unavailable: %s', self.soloist_error)
            finally:
                self.queue = {'previous': [], 'upcoming': [], 'updated_at': None}
                self.publish({'type': 'queue', 'queue': self.queue.copy()})
                self.ws = None
                self.device_state_known = False
                self.state['connected'] = False
                self.state['options'] = {}
                self.publish({'type': 'state', 'state': self.state.copy()})
            await asyncio.sleep(2)

    async def queue_refresh_loop(self):
        # Broadcast events normally update immediately; this also refreshes the
        # complete queue beyond Soloist's 10-entry broadcast event limit.
        while True:
            await asyncio.sleep(30)
            if self.ws and not self.ws.closed and self.state.get('logged_in'):
                with contextlib.suppress(Exception):
                    await self.request_queue()

    async def request_queue(self):
        if not self.ws or self.ws.closed:
            raise web.HTTPServiceUnavailable(text=self.soloist_diagnostic())
        await self.ws.send_json({'type': 'command', 'command': 'get_queue', 'limit': 0})

    async def control(self, name, data):
        if self.switching_soloist:
            raise web.HTTPServiceUnavailable(text='Aggiornamento Soloist in corso, riprova tra poco')
        if not self.ws or self.ws.closed:
            raise web.HTTPServiceUnavailable(text='Soloist WebSocket unavailable')
        commands = {'play', 'pause', 'skip_next', 'skip_prev', 'seek', 'set_volume', 'activate', 'add_to_queue', 'set_shuffle', 'set_repeat_context', 'set_repeat_track'}
        if name not in commands:
            raise web.HTTPBadRequest(text='Unsupported command')
        payload = {'type': 'command', 'command': name}
        if name == 'play' and data.get('uri') is not None:
            uri = data.get('uri')
            if not isinstance(uri, str) or not __import__('re').fullmatch(r'spotify:(playlist|album|track):[A-Za-z0-9]{22}', uri):
                raise web.HTTPBadRequest(text='URI Spotify non valido (playlist, album o brano)')
            payload['uri'] = uri
        if name == 'seek':
            position = data.get('position_ms')
            if type(position) not in (int, float) or not 0 <= position <= 86400000:
                raise web.HTTPBadRequest(text='Invalid position_ms')
            payload['position_ms'] = int(position)
        if name == 'set_volume':
            volume = data.get('volume')
            if type(volume) not in (int, float) or not 0 <= volume <= 100:
                raise web.HTTPBadRequest(text='Invalid volume')
            if volume != 100:
                raise web.HTTPBadRequest(text='Teslaudio volume is fixed at 100%')
            payload['volume'] = 100
        if name in ('set_shuffle', 'set_repeat_context', 'set_repeat_track'):
            if type(data.get('enabled')) is not bool:
                raise web.HTTPBadRequest(text='Invalid enabled flag')
            payload['enabled'] = data['enabled']
        if name == 'add_to_queue':
            uri = data.get('uri')
            if not isinstance(uri, str) or not __import__('re').fullmatch(r'spotify:track:[A-Za-z0-9]{22}', uri):
                raise web.HTTPBadRequest(text='Expected a valid spotify:track:ID URI')
            payload['uri'] = uri
        await self.ws.send_json(payload)


async def startup(app):
    runtime = Runtime()
    app['runtime'] = runtime
    try:
        await runtime.start()
    except BaseException:
        try:
            await runtime.stop()
        except Exception:
            log.exception('Cleanup after failed startup')
        raise


async def cleanup(app):
    if 'runtime' in app:
        await app['runtime'].stop()


async def index(_):
    page = (WEB / 'index.html').read_text(encoding='utf-8')
    # Tie frontend assets to the installed revision rather than a hardcoded UI version.
    page = re.sub(r'(/static/(?:app\.js|style\.css))(?:\?v=[^"\s]*)?', lambda m: m[1] + '?v=' + REVISION, page)
    if not os.getenv('SPOTIFY_CLIENT_ID', '').strip():
        css = '<style>#tab-playlists,#tab-tracks,#tab-albums,#tab-search{display:none!important}</style>'
        page = page.replace('</head>', css + '</head>', 1)
    return web.Response(text=page, content_type='text/html', headers={'Cache-Control':'no-store'})


async def health(request):
    rt = request.app['runtime']
    return web.json_response({'version': '0.8.2', 'revision': REVISION, 'soloist_ws': rt.state['connected'],
                              'status': rt.state['status'], 'soloist_error': None if rt.state['connected'] else rt.soloist_diagnostic(),
                              'audio': 'wav_live_6h', 'wav_clients': len(rt.wav_sessions),
                              'soloist_update': rt.soloist_update.status() if rt.soloist_update else None})


async def zeroconf_info(request):
    if request.remote not in ('127.0.0.1', '::1'):
        raise web.HTTPForbidden(text='Disponibile soltanto da localhost')
    rt = request.app['runtime']
    return web.json_response({
        'ready': bool(rt.zeroconf_port and rt.state['connected']),
        'port': rt.zeroconf_port if rt.state['connected'] else None,
        'path': '/zc',
        'service_type': '_spotify-connect._tcp.',
        'name': SOLOIST_NAME,
    }, headers={'Cache-Control': 'no-store'})


async def diagnostics(request):
    """Detailed process logs are only accessible from this device."""
    if request.remote not in ('127.0.0.1', '::1'):
        raise web.HTTPForbidden(text='Diagnostica disponibile solo da localhost')
    rt = request.app['runtime']
    return web.json_response({
        'pulse_pid': rt.pulse.pid if rt.pulse else None,
        'pulse_returncode': rt.pulse.returncode if rt.pulse else None,
        'pulse_logs': rt.pulse_log[-60:],
        'soloist_connected': rt.state['connected'],
        'soloist_pid': rt.soloist.pid if rt.soloist else None,
        'soloist_returncode': rt.soloist.returncode if rt.soloist else None,
        'soloist_error': rt.soloist_diagnostic() if not rt.state['connected'] else None,
        'soloist_logs': rt.soloist_log[-60:],
        'soloist_ws_port': SOLOIST_WS_PORT,
        'soloist_update': rt.soloist_update.status() if rt.soloist_update else None,
    }, headers={'Cache-Control': 'no-store'})


async def events(request):
    rt = request.app['runtime']
    q = asyncio.Queue(maxsize=8)
    rt.subscribers.add(q)
    response = web.StreamResponse(headers={
        'Content-Type': 'text/event-stream', 'Cache-Control': 'no-store',
        'Connection': 'keep-alive', 'X-Accel-Buffering': 'no'})
    await response.prepare(request)
    try:
        await response.write(('data: ' + json.dumps({'type': 'state', 'state': rt.state}) + '\n\n').encode())
        await response.write(('data: ' + json.dumps({'type': 'queue', 'queue': rt.queue}) + '\n\n').encode())
        while True:
            try:
                item = await asyncio.wait_for(q.get(), timeout=15)
            except asyncio.TimeoutError:
                await response.write(b': heartbeat\n\n')
                continue
            if item is None:
                break
            await response.write(('data: ' + json.dumps(item) + '\n\n').encode())
    except (ConnectionResetError, asyncio.CancelledError):
        pass
    finally:
        rt.subscribers.discard(q)
    return response


async def control(request):
    # Same-origin requests only; not a substitute for auth on untrusted networks.
    origin = request.headers.get('Origin')
    if origin and origin != f'{request.scheme}://{request.host}':
        raise web.HTTPForbidden(text='Cross-origin control disabled')
    data = await request.json()
    if not isinstance(data, dict):
        raise web.HTTPBadRequest(text='Expected JSON object')
    await request.app['runtime'].control(data.get('command'), data)
    return web.json_response({'accepted': True})


async def get_queue(request):
    rt = request.app['runtime']
    if request.query.get('refresh') == '1':
        await rt.request_queue()
    return web.json_response(rt.queue, headers={'Cache-Control': 'no-store'})


async def capture_probe(request):
    """Check whether the managed PulseAudio monitor actually produces samples."""
    rt = request.app['runtime']
    proc = await asyncio.create_subprocess_exec(
        'parec', '--device=soloist.monitor', '--raw', '--format=s16le',
        '--rate=44100', '--channels=2', '--client-name=teslaudio-probe',
        '--stream-name=teslaudio-probe', env=rt.env,
        stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE)
    data = b''
    error = ''
    try:
        data = await asyncio.wait_for(proc.stdout.readexactly(4096), timeout=6)
    except asyncio.TimeoutError:
        error = 'No PCM in 6 seconds'
    except asyncio.IncompleteReadError as exc:
        data = exc.partial
        error = 'parec exited before producing a full block'
    finally:
        if proc.returncode is None:
            proc.terminate()
        try:
            await asyncio.wait_for(proc.wait(), timeout=2)
        except asyncio.TimeoutError:
            proc.kill()
            await proc.wait()
        if proc.stderr:
            error = (error + ' ' + (await proc.stderr.read()).decode(errors='replace')[-600:]).strip()
    peak = max((abs(int.from_bytes(data[i:i+2], 'little', signed=True))
                for i in range(0, len(data)-1, 2)), default=0)
    try:
        sinks = await rt.command('pactl', 'list', 'short', 'sinks')
        inputs = await rt.command('pactl', 'list', 'short', 'sink-inputs')
        sources = await rt.command('pactl', 'list', 'short', 'sources')
    except Exception as exc:
        sinks, inputs, sources = '', '', ''
        error += f' pactl: {exc}'
    return web.json_response({
        'pcm_bytes':len(data), 'peak_pcm_16bit':peak,
        'parec_exit_code':proc.returncode, 'error':error,
        'sinks':sinks, 'sink_inputs':inputs, 'sources':sources,
        'spotify_status':rt.state['status'], 'soloist_ws':rt.state['connected']
    })


async def wav_release(request):
    # sendBeacon on pagehide: prompt release, even if the network connection
    # takes time to be detected as closed. Session ID is a per-page random token.
    origin = request.headers.get('Origin')
    if origin and origin != f'{request.scheme}://{request.host}':
        raise web.HTTPForbidden(text='Cross-origin release disabled')
    session_id = request.query.get('session', '')
    if not re.fullmatch(r'[a-zA-Z0-9_-]{16,80}', session_id):
        raise web.HTTPBadRequest(text='Invalid session')
    request.app['runtime'].release_wav(session_id)
    return web.Response(status=204)


async def live_wav(request):
    # This deliberately follows the known-good v0.4 response order:
    # HTTP headers -> WAV header -> live PCM. Do not prebuffer parec before HTTP.
    range_header = request.headers.get('Range')
    log.info('WAV request from %s Range=%r UA=%r',
             request.remote, range_header, request.headers.get('User-Agent', '')[:150])
    if range_header:
        # We cannot seek through a live, non-persisted stream. HTTP permits a
        # server to ignore Range and respond with the complete representation.
        # Crucially, do NOT return 416: some Chromium media loads send Range.
        log.info('WAV ignoring Range=%r and sending 200 from byte 0', range_header)

    rt = request.app['runtime']
    session_id = request.query.get('session', '')
    if not re.fullmatch(r'[a-zA-Z0-9_-]{16,80}', session_id):
        # Older clients can still stream, tracked with a unique server ID.
        session_id = os.urandom(16).hex()
    response = web.StreamResponse(status=200, headers={
        'Content-Type': 'audio/wav',
        'Content-Length': str(44 + DATA_LENGTH),
        'Accept-Ranges': 'none',
        'Cache-Control': 'no-store, no-transform',
        'X-Content-Type-Options': 'nosniff',
    })
    proc = None
    sent = 0
    registered = False
    try:
        proc = await asyncio.create_subprocess_exec(
            'parec', '--device=soloist.monitor', '--raw', '--format=s16le',
            '--rate=44100', '--channels=2', '--client-name=teslaudio',
            '--stream-name=teslaudio', env=rt.env,
            stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.DEVNULL)
        log.info('WAV session started pid=%s', proc.pid)
        await response.prepare(request)
        rt.register_wav(session_id)
        registered = True
        log.info('WAV HTTP 200 ready: content_length=%d, range_ignored=%s',
                 44 + DATA_LENGTH, bool(range_header))
        await response.write(wav_header(DATA_LENGTH))
        log.info('WAV header sent (44 bytes); expecting %s PCM bytes', DATA_LENGTH)
        while sent < DATA_LENGTH:
            count = min(4096, DATA_LENGTH - sent)
            chunk = await proc.stdout.readexactly(count)
            await response.write(chunk)
            sent += len(chunk)
            active = rt.wav_sessions.get(session_id)
            if active is not None:
                active['sent'] = sent
            if sent == 4096:
                log.info('WAV first PCM block sent (4096 bytes)')
        await response.write_eof()
    except asyncio.IncompleteReadError:
        log.warning('parec ended early after %.1fs of PCM', sent / BYTES_PER_SECOND)
    except (ConnectionResetError, asyncio.CancelledError):
        log.info('WAV client disconnected after %.1fs of PCM', sent / BYTES_PER_SECOND)
    except Exception:
        log.exception('WAV stream failed after %.1fs of PCM', sent / BYTES_PER_SECOND)
    finally:
        if registered:
            rt.release_wav(session_id)
        if proc is not None and proc.returncode is None:
            proc.terminate()
            try:
                await asyncio.wait_for(proc.wait(), 2)
            except asyncio.TimeoutError:
                proc.kill()
                await proc.wait()
    return response


async def wav_clock(request):
    """Server-side count of PCM sent to this HTTP WAV connection.

    This is not Spotify track time; it measures how much of the current
    transport WAV stream was written to the HTTP client. The browser compares
    it with HTMLMediaElement.currentTime to estimate downstream buffering.
    """
    session_id = request.query.get('session', '')
    if not re.fullmatch(r'[a-zA-Z0-9_-]{16,80}', session_id):
        raise web.HTTPBadRequest(text='Invalid session')
    record = request.app['runtime'].wav_sessions.get(session_id)
    if record is None:
        return web.json_response({'active': False}, headers={'Cache-Control': 'no-store'})
    return web.json_response({
        'active': True,
        'sent_seconds': round(record['sent'] / BYTES_PER_SECOND, 3),
        'uptime_seconds': round(time.monotonic() - record['started'], 3),
    }, headers={'Cache-Control': 'no-store'})


async def debug_wav_header(_request):
    raw = wav_header(DATA_LENGTH)
    return web.json_response({
        'header_length':len(raw), 'hex':raw.hex(),
        'riff': raw[:4].decode('ascii'), 'wave':raw[8:12].decode('ascii'),
        'format':raw[12:16].decode('ascii'),
        'data_tag':raw[36:40].decode('ascii'),
        'content_length':44+DATA_LENGTH,
        'sample_rate':SAMPLE_RATE,
        'channels':CHANNELS,
        'bits':BITS
    })



# The OAuth flow must start AND finish in the phone's loopback browser.
# This is deliberately separate from the Soloist API key.
def web_api(request):
    obj = request.app['runtime'].spotify_web
    if not obj:
        raise web.HTTPServiceUnavailable(text='Web API in avvio')
    return obj


async def spotify_status(request):
    return web.json_response(web_api(request).status(), headers={'Cache-Control':'no-store'})


async def spotify_login(request):
    if not is_loopback(request):
        raise web.HTTPForbidden(text='Apri http://127.0.0.1:8080 sul telefono per il login Spotify')
    return web.HTTPFound(web_api(request).auth_url())


async def spotify_callback(request):
    if not is_loopback(request):
        raise web.HTTPForbidden(text='OAuth callback deve essere locale')
    if request.query.get('error'):
        raise web.HTTPBadRequest(text='Login Spotify negato: ' + request.query.get('error',''))
    await web_api(request).complete(request.query.get('code',''), request.query.get('state',''))
    return web.HTTPFound('/?spotify_connected=1')


async def spotify_playlists(request):
    try:
        offset = int(request.query.get('offset','0'))
    except ValueError:
        raise web.HTTPBadRequest(text='Offset non valido')
    if not 0 <= offset <= 100000:
        raise web.HTTPBadRequest(text='Offset fuori intervallo')
    return web.json_response(await web_api(request).playlists(offset),
            headers={'Cache-Control':'no-store'})


async def spotify_logout(request):
    if not is_loopback(request):
        raise web.HTTPForbidden(text='Disconnessione solo da loopback')
    origin = request.headers.get('Origin')
    if origin and origin != f'{request.scheme}://{request.host}':
        raise web.HTTPForbidden(text='Cross-origin request vietata')
    web_api(request).disconnect()
    return web.json_response({'connected':False})



def parse_offset(request):
    try:
        value=int(request.query.get('offset','0'))
    except (TypeError, ValueError):
        raise web.HTTPBadRequest(text='Offset non valido')
    if not 0 <= value <= 100000:
        raise web.HTTPBadRequest(text='Offset fuori intervallo')
    return value

async def spotify_tracks(request):
    return web.json_response(await web_api(request).saved_tracks(parse_offset(request)),
                             headers={'Cache-Control':'no-store'})

async def spotify_albums(request):
    return web.json_response(await web_api(request).saved_albums(parse_offset(request)),
                             headers={'Cache-Control':'no-store'})

async def spotify_search(request):
    query=(request.query.get('q') or '').strip()
    kind=(request.query.get('type') or 'track').strip()
    return web.json_response(await web_api(request).search(query, kind, parse_offset(request)),
                             headers={'Cache-Control':'no-store'})

async def spotify_like(request):
    uri = request.query.get('uri', '')
    api = web_api(request)
    if request.method == 'GET':
        saved = await api.track_saved(uri)
    else:
        origin = request.headers.get('Origin')
        if origin and origin != f'{request.scheme}://{request.host}':
            raise web.HTTPForbidden(text='Cross-origin request vietata')
        if request.content_type != 'application/json':
            raise web.HTTPBadRequest(text='Expected JSON')
        try:
            data = await request.json()
        except ValueError:
            raise web.HTTPBadRequest(text='Invalid JSON')
        if not isinstance(data, dict) or type(data.get('saved')) is not bool:
            raise web.HTTPBadRequest(text='Invalid saved flag')
        await api.set_track_saved(uri, data['saved'])
        saved = await api.track_saved(uri)
    return web.json_response({'uri': uri, 'saved': saved},
                             headers={'Cache-Control': 'no-store'})


async def spotify_playlist_items(request):
    return web.json_response(await web_api(request).playlist_items(
        request.match_info['playlist_id'], parse_offset(request)),
        headers={'Cache-Control':'no-store'})

async def spotify_album_tracks(request):
    return web.json_response(await web_api(request).album_tracks(
        request.match_info['album_id'], parse_offset(request)),
        headers={'Cache-Control':'no-store'})

def make_app():
    app = web.Application()
    app.router.add_get('/', index)
    app.router.add_get('/health', health)
    app.router.add_get('/api/diagnostics', diagnostics)
    app.router.add_get('/api/zeroconf', zeroconf_info)
    app.router.add_get('/debug/audio', capture_probe)
    app.router.add_get('/debug/wav-header', debug_wav_header)
    app.router.add_get('/events', events)
    app.router.add_post('/api/control', control)
    app.router.add_get('/api/queue', get_queue)
    app.router.add_get('/api/spotify/status', spotify_status)
    app.router.add_get('/api/spotify/playlists', spotify_playlists)
    app.router.add_get('/api/spotify/tracks', spotify_tracks)
    app.router.add_get('/api/spotify/albums', spotify_albums)
    app.router.add_get('/api/spotify/search', spotify_search)
    app.router.add_get('/api/spotify/like', spotify_like)
    app.router.add_put('/api/spotify/like', spotify_like)
    app.router.add_get('/api/spotify/playlists/{playlist_id}/items', spotify_playlist_items)
    app.router.add_get('/api/spotify/albums/{album_id}/tracks', spotify_album_tracks)
    app.router.add_get('/auth/spotify/start', spotify_login)
    app.router.add_get('/auth/spotify/callback', spotify_callback)
    app.router.add_post('/api/spotify/disconnect', spotify_logout)
    app.router.add_get('/live.wav', live_wav)
    app.router.add_post('/api/wav/release', wav_release)
    app.router.add_get('/api/wav/clock', wav_clock)
    app.router.add_static('/static/', WEB, show_index=False)
    app.on_startup.append(startup)
    app.on_cleanup.append(cleanup)
    return app


def main():
    # Keep a stable advisory lock across runs. Kernel releases it even on SIGKILL.
    cache = Path.home() / '.cache' / 'teslaudio'
    cache.mkdir(mode=0o700, parents=True, exist_ok=True)
    pidfile = cache / 'server.pid'
    with (cache / 'server.lock').open('a') as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise SystemExit('Teslaudio backend already running; stop the existing instance first')
        pidfile.write_text(str(os.getpid()) + '\n')
        try:
            web.run_app(make_app(), host=HOST, port=PORT, access_log=None)
        finally:
            pidfile.unlink(missing_ok=True)


if __name__ == '__main__':
    main()
