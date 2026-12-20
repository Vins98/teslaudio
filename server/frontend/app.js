const audio = document.querySelector('#audio');
const toggle = document.querySelector('#toggle');
const previousButton = document.querySelector('#previous');
const nextButton = document.querySelector('#next');
const disconnectButton = document.querySelector('#disconnect');
const playIcon = document.querySelector('#play-icon');
const pauseIcon = document.querySelector('#pause-icon');
const seekRange = document.querySelector('#seek');
const elapsedTime = document.querySelector('#elapsed');
const durationTime = document.querySelector('#duration');
const cover = document.querySelector('#cover');
const title = document.querySelector('#title');
const artist = document.querySelector('#artist');
const status = document.querySelector('#status-text');
const diagnostics = document.querySelector('#diagnostics');
const shuffleButton = document.querySelector('#shuffle');
const repeatButton = document.querySelector('#repeat');
const likeButton = document.querySelector('#like');
const optionsStatus = document.querySelector('#options-status');
let likeUri = null, liked = null, likeBusy = false, likeSequence = 0;
let optionsBusy = false, lastLikeCheck = 0;
let spotifyWebConnected = false, spotifyLibraryAuthorized = false, spotifyModifyAuthorized = false;
function currentTrackUri() {
  const uri = serverState.item?.uri ?? serverState.item?.entity?.uri;
  return serverState.connected && serverState.logged_in && /^spotify:track:[A-Za-z0-9]{22}$/.test(uri || '') ? uri : null;
}
function paintOptions() {
  const opts = serverState.options || {};
  const ready = serverState.connected && serverState.logged_in && serverState.is_active;
  shuffleButton.disabled = !ready || optionsBusy || typeof opts.shuffle !== 'boolean';
  repeatButton.disabled = !ready || optionsBusy || !['off','context','track'].includes(opts.repeat);
  shuffleButton.setAttribute('aria-pressed', String(opts.shuffle === true));
  shuffleButton.title = opts.shuffle ? 'Disattiva casuale' : 'Attiva casuale';
  repeatButton.setAttribute('aria-pressed', String(opts.repeat === 'context' || opts.repeat === 'track'));
  repeatButton.title = ({off:'Ripetizione disattivata',context:'Ripeti album o playlist',track:'Ripeti brano'})[opts.repeat] || 'Ripetizione non disponibile';
  document.querySelector('#repeat-one').hidden = opts.repeat !== 'track';
  likeButton.disabled = !currentTrackUri() || !spotifyModifyAuthorized || liked === null || likeBusy;
  likeButton.classList.toggle('liked', liked === true);
  if (liked === null) likeButton.removeAttribute('aria-pressed');
  else likeButton.setAttribute('aria-pressed', String(liked));
  likeButton.title = !spotifyModifyAuthorized ? 'Autorizza Preferiti nella scheda Playlist sul telefono' :
    liked === null ? 'Stato preferiti non disponibile' : liked ? 'Rimuovi dai preferiti' : 'Aggiungi ai preferiti';
}
async function refreshLike(force=false) {
  const uri = currentTrackUri();
  if (uri !== likeUri) {
    likeUri = uri; liked = null; likeBusy = false; lastLikeCheck = 0; ++likeSequence;
    optionsStatus.textContent = '';
  }
  paintOptions();
  if (!uri || !spotifyWebConnected || !spotifyLibraryAuthorized || likeBusy || (!force && Date.now()-lastLikeCheck < 30000)) return;
  lastLikeCheck = Date.now();
  const seq = ++likeSequence;
  likeBusy = true; paintOptions();
  try {
    const data = await requestJSON('/api/spotify/like?uri='+encodeURIComponent(uri));
    if (seq === likeSequence && uri === currentTrackUri()) liked = data.saved === true;
  } catch(e) {
    if (seq === likeSequence) { liked = null; optionsStatus.textContent = 'Preferiti: '+e.message; }
  } finally { if (seq === likeSequence) { likeBusy = false; paintOptions(); } }
}
likeButton.onclick = async () => {
  const uri = currentTrackUri();
  if (!uri || likeButton.disabled) return;
  const seq = ++likeSequence;
  const wanted = !liked;
  likeBusy = true; paintOptions();
  try {
    const data = await requestJSON('/api/spotify/like?uri='+encodeURIComponent(uri), {
      method:'PUT', headers:{'Content-Type':'application/json'}, body:JSON.stringify({saved:wanted})
    });
    if (seq === likeSequence && uri === currentTrackUri()) {
      liked = data.saved === true;
      optionsStatus.textContent = liked ? 'Aggiunto ai preferiti' : 'Rimosso dai preferiti';
      collections.tracks.loaded = false;
    }
  } catch(e) {
    if (seq === likeSequence) { liked = null; optionsStatus.textContent = 'Preferiti: '+e.message; }
  } finally { if (seq === likeSequence) { likeBusy = false; lastLikeCheck = 0; paintOptions(); } }
};
async function changeOption(name, enabled) {
  if (optionsBusy) return;
  optionsBusy = true; paintOptions();
  try { await command(name,{enabled}); optionsStatus.textContent = ''; }
  catch(e) { optionsStatus.textContent = e.message; }
  finally { optionsBusy = false; paintOptions(); }
}
async function changeRepeatMode(mode) {
  if (optionsBusy) return;
  // Soloist stores context-repeat and track-repeat as independent flags.
  // Always clear the other flag first; "off" must clear BOTH.
  const commands = {
    off: [['set_repeat_track', false], ['set_repeat_context', false]],
    context: [['set_repeat_track', false], ['set_repeat_context', true]],
    track: [['set_repeat_context', false], ['set_repeat_track', true]]
  }[mode];
  if (!commands) return;
  optionsBusy = true; paintOptions();
  try {
    for (const [name, enabled] of commands) await command(name, {enabled});
    optionsStatus.textContent = '';
  } catch(e) {
    optionsStatus.textContent = 'Ripetizione: ' + e.message;
  } finally {
    optionsBusy = false;
    paintOptions();
  }
}
shuffleButton.onclick = () => void changeOption('set_shuffle', !serverState.options.shuffle);
repeatButton.onclick = () => {
  const mode = serverState.options?.repeat;
  const next = ({off:'context', context:'track', track:'off'})[mode];
  void changeRepeatMode(next);
};
const queueUpcoming = document.querySelector('#queue-upcoming');
const queuePrevious = document.querySelector('#queue-previous');
const queueStatus = document.querySelector('#queue-status');
const queueMessage = document.querySelector('#queue-message');
const queueRefresh = document.querySelector('#queue-refresh');
const queueForm = document.querySelector('#queue-form');
const queueUri = document.querySelector('#queue-uri');
const defaultArtwork = new URL('/static/artwork.png', location.href).href;

let sessionActive = false;
let connectionAttempt = false;
let wavSessionId = null;
function newWavSessionId() {
  return (globalThis.crypto?.randomUUID?.() ||
    `${Date.now().toString(36)}_${Math.random().toString(36).slice(2)}_${Math.random().toString(36).slice(2)}`);
}
let autoConnectAttempted = false;
let serverState = {};
let queueState = {previous: [], upcoming: [], updated_at: null};
let lastEventAt = 0;
let lastError = '-';
let previousPress = 0;
let actionBusy = false;
let resumeWatchdog = null;
let resumeAttempt = 0;
let seekDragging = false;
let seekPendingUntil = 0;
let seekPendingMs = null;
let lastSeekRequest = 0;
// WAV audio clock is independent of Spotify's timeline. Monitor how many
// seconds the server has sent versus how many seconds the browser played.
let lastTrackIdentity = null;
let streamResyncTimer = null;
let resyncInProgress = false;
let lastResyncAt = 0;
let consecutiveHighLag = 0;
let measuredLag = null;
let lastClockCheckAt = 0;
let localPausedAt = null;
let resumeTransition = false;
const MAX_LAG_SECONDS = 4.0;
const RESYNC_COOLDOWN_MS = 9000;
const mediaSupported = 'mediaSession' in navigator && 'MediaMetadata' in window;

function info(message) {
  status.textContent = message;
  status.dataset.connecting = String(/Connessione WAV|Buffering WAV/.test(message));
}
function mediaAction(name, handler) {
  if (!mediaSupported) return;
  try { navigator.mediaSession.setActionHandler(name, handler); }
  catch (e) { console.warn('MediaSession handler:', name, e); }
}
async function command(name, extras = {}) {
  const response = await fetch('/api/control', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({command: name, ...extras}),
    cache: 'no-store'
  });
  if (!response.ok) throw new Error(`${name}: ${await response.text()}`);
  return response.json();
}
function entityInfo(item) {
  const decorations = item?.decorations || {};
  const parent = decorations.parent?.entity?.decorations || {};
  const covers = decorations.visual_identity?.cover || parent.visual_identity?.cover || [];
  const best = covers.find(x => x.size === 'large') || covers.find(x => x.size === 'default') || covers[0];
  const creators = decorations.creators || [];
  return {
    title: decorations.identity?.name || 'Spotify Live',
    artist: creators.map(c => c.entity?.decorations?.identity?.name).filter(Boolean).join(', ') || 'Spotify Soloist',
    album: parent.identity?.name || 'Teslaudio',
    artwork: best?.url || defaultArtwork,
    durationMs: decorations.playback?.duration_ms ?? null
  };
}
function positionSeconds() {
  const p = serverState.position;
  if (!p || !Number.isFinite(Number(p.position_ms))) return null;
  let position = Number(p.position_ms) / 1000;
  if (serverState.status === 'playing' && Number.isFinite(Number(p.timestamp_ms))) {
    position += Math.max(0, (Date.now() - Number(p.timestamp_ms)) / 1000) * Number(p.speed ?? 1);
  }
  const duration = entityInfo(serverState.item).durationMs;
  return Math.max(0, duration ? Math.min(position, duration / 1000) : position);
}
function setMediaState() {
  if (!mediaSupported) return;
  // Android often derives the notification play/pause icon from the actual
  // HTMLMediaElement. Explicit MediaSession state must agree with it.
  const spotifyPaused = serverState.status !== 'playing';
  navigator.mediaSession.playbackState = sessionActive
    ? ((audio.paused || spotifyPaused) ? 'paused' : 'playing')
    : 'none';
}
function syncPosition() {
  if (!mediaSupported || !sessionActive) return;
  const durationMs = entityInfo(serverState.item).durationMs;
  const pos = positionSeconds();
  if (!Number.isFinite(Number(durationMs)) || Number(durationMs) <= 0 || pos === null) return;
  try {
    // IMPORTANT: playbackRate=0 throws TypeError; playbackState controls pause.
    navigator.mediaSession.setPositionState({
      duration: Number(durationMs) / 1000,
      position: Math.min(pos, Number(durationMs) / 1000),
      playbackRate: 1
    });
  } catch (e) { console.warn('setPositionState:', e); }
}
function formatClock(seconds) {
  if (!Number.isFinite(seconds) || seconds < 0) return '0:00';
  const s = Math.floor(seconds);
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`;
}
function paintRange(input, percentage) {
  const progress = Math.max(0, Math.min(100, Number(percentage) || 0));
  input.style.setProperty('--fill', `${progress}%`);
}
function paintTransport() {
  // L'icona indica lo stato reale del lettore WAV nel browser.
  // Non legarla a serverState.status: gli eventi Soloist possono essere
  // ritardati o usare uno stato differente, pur con audio HTML già attivo.
  // I comandi Play/Pausa continuano a sincronizzare Soloist e il WAV.
  const playing = sessionActive && !audio.paused && serverState.status === 'playing';
  // SVGElement.hidden non e' affidabile in tutti i browser Chromium/Android.
  // Usiamo classi CSS reali e rimuoviamo gli attributi hidden legacy.
  playIcon.classList.toggle('icon-hidden', playing);
  pauseIcon.classList.toggle('icon-hidden', !playing);
  toggle.setAttribute('aria-label', playing ? 'Metti in pausa' : 'Avvia o riprendi');
  toggle.setAttribute('aria-pressed', String(playing));
  toggle.title = playing ? 'Pausa' : 'Play';
  disconnectButton.hidden = !sessionActive;
  previousButton.disabled = !serverState.connected;
  nextButton.disabled = !serverState.connected;
}
function updateTimeline() {
  const durationMs = Number(entityInfo(serverState.item).durationMs);
  const validDuration = Number.isFinite(durationMs) && durationMs > 0;
  const rawPosition = positionSeconds();
  const showPending = !seekDragging && seekPendingMs !== null && Date.now() < seekPendingUntil;
  let position = showPending ? seekPendingMs / 1000 : rawPosition;
  if (position === null || !Number.isFinite(position)) position = 0;
  const duration = validDuration ? durationMs / 1000 : 0;
  if (!seekDragging) {
    position = Math.max(0, Math.min(position, duration || position));
    seekRange.value = validDuration ? String(Math.round(position / duration * 1000)) : '0';
    elapsedTime.textContent = formatClock(position);
  }
  durationTime.textContent = formatClock(duration);
  seekRange.disabled = !validDuration || !serverState.connected;
  paintRange(seekRange, Number(seekRange.value) / 10);
}
function syncUI() {
  const item = entityInfo(serverState.item);
  title.textContent = item.title;
  artist.textContent = item.artist;
  if (cover.src !== item.artwork) cover.src = item.artwork;
  void refreshLike();
  if (mediaSupported && sessionActive) {
    navigator.mediaSession.metadata = new MediaMetadata({
      title: item.title, artist: item.artist, album: item.album,
      artwork: [{src: item.artwork}]
    });
    setMediaState();
    syncPosition();
  }
  updateTimeline();
  paintTransport();
  updateDiagnostics();
}
function clearResumeWatchdog() {
  if (resumeWatchdog !== null) clearTimeout(resumeWatchdog);
  resumeWatchdog = null;
}
function loadLiveWav() {
  clearResumeWatchdog();
  wavSessionId = newWavSessionId();
  measuredLag = null;
  consecutiveHighLag = 0;
  audio.src = '/live.wav?session=' + encodeURIComponent(wavSessionId) + '&t=' + Date.now();
  audio.load();
}
// HTMLAudioElement with a declared-length WAV can buffer seconds ahead.
// Clearing its src discards the stale buffer, then a NEW parec monitor starts
// at the current live Soloist output. Do not seek in the fake six-hour WAV.
async function restartLiveWav(reason) {
  if (!sessionActive || resyncInProgress || connectionAttempt) return;
  if (audio.paused || serverState.status !== 'playing') return;
  resyncInProgress = true;
  lastResyncAt = Date.now();
  consecutiveHighLag = 0;
  measuredLag = null;
  info(`Sincronizzazione audio: ${reason}…`);
  try {
    clearResumeWatchdog();
    loadLiveWav();
    await audio.play();
    if (audio.paused) throw new Error('Il browser non ha ripreso il WAV');
    info('WAV sincronizzato');
  } catch (e) {
    lastError = `Sincronizzazione WAV: ${e.message}`;
    info('Audio da riattivare: tocca Play');
    console.warn(lastError);
  } finally {
    resyncInProgress = false;
    updateDiagnostics();
  }
}
function scheduleResync(reason, delay = 260) {
  if (!sessionActive) return;
  if (streamResyncTimer !== null) clearTimeout(streamResyncTimer);
  streamResyncTimer = setTimeout(() => {
    streamResyncTimer = null;
    void restartLiveWav(reason);
  }, delay);
}
// v0.8.3: DISABLED automatic buffer-triggered stream resets. The server
// writes PCM into the HTTP transport, while HTMLAudioElement.currentTime
// advances only when playing. During a pause, their difference grows even
// though there is no actual audible drift. Never use that difference to
// forcibly restart a stream after Play. Explicit track/seek changes still
// invalidate previously buffered WAV data.
async function checkWavLag() {
  if (!sessionActive || audio.paused || serverState.status !== 'playing' ||
      !wavSessionId || resumeTransition) return;
  const id = wavSessionId;
  try {
    const response = await fetch('/api/wav/clock?session=' + encodeURIComponent(id),
      {cache: 'no-store'});
    if (!response.ok) return;
    const clock = await response.json();
    if (!clock.active || id !== wavSessionId || audio.paused) return;
    const difference = clock.sent_seconds - audio.currentTime;
    // For display only: includes audio written while HTML was paused and
    // network buffering. Not a reliable measurement of audible latency.
    measuredLag = Number.isFinite(difference) ? Math.max(0, difference) : null;
  } catch (_) { /* clock is optional diagnostics */ }
}
async function ensureAudioPlaying() {
  if (!sessionActive) return;
  if (!audio.getAttribute('src') || audio.error) loadLiveWav();
  await audio.play();
  if (audio.paused) throw new Error('Il browser non ha ripreso il player WAV');
}
async function spotifyPause() {
  if (!sessionActive || actionBusy) return;
  actionBusy = true;
  try {
    await command('pause');
    audio.pause();
    localPausedAt = Date.now();
    if (streamResyncTimer !== null) clearTimeout(streamResyncTimer);
    streamResyncTimer = null;
    clearResumeWatchdog();
    measuredLag = null;
    serverState.status = 'paused';
    info('In pausa');
    setMediaState();
    syncPosition();
    paintTransport();
  } catch (e) {
    lastError = `Pausa: ${e.message}`;
    info(lastError);
    console.error(e);
  } finally { actionBusy = false; updateDiagnostics(); }
}
async function spotifyPlay() {
  if (!sessionActive || actionBusy) return;
  actionBusy = true;
  resumeTransition = true;
  try {
    // PAUSE can leave many seconds of previously buffered WAV (silence).
    // Discard it BEFORE restarting Spotify, never 2–10s after playback.
    const pausedFor = localPausedAt === null ? 0 : Date.now() - localPausedAt;
    if (pausedFor > 1500 || audio.error) {
      info('Preparazione WAV per ripresa…');
      loadLiveWav();
    }
    await ensureAudioPlaying();
    serverState.status = 'playing';
    await command('play');
    localPausedAt = null;
    measuredLag = null;
    info('Riproduzione in corso');
    setMediaState();
    syncPosition();
    paintTransport();
  } catch (e) {
    lastError = `Ripresa: ${e.message}`;
    info(lastError);
    console.error(e);
    setMediaState();
    paintTransport();
  } finally {
    resumeTransition = false;
    actionBusy = false;
    updateDiagnostics();
  }
}
async function safeCommand(name, data={}) {
  try { await command(name, data); }
  catch (e) { lastError = `${name}: ${e.message}`; info(lastError); console.error(e); }
}
function setupMediaActions() {
  if (!mediaSupported) return;
  mediaAction('play', () => { void spotifyPlay(); });
  mediaAction('pause', () => { void spotifyPause(); });
  mediaAction('nexttrack', () => { void safeCommand('skip_next').then(() => scheduleResync('brano successivo', 400)); });
  mediaAction('previoustrack', () => { void skipPrevious(); });
  mediaAction('seekto', event => {
    if (Number.isFinite(event.seekTime)) void safeCommand('seek', {position_ms: Math.floor(event.seekTime * 1000)}).then(() => scheduleResync('seek remoto', 350));
  });
  mediaAction('stop', stop);
}
function clearMedia() {
  if (!mediaSupported) return;
  for (const key of ['play','pause','nexttrack','previoustrack','seekto','stop']) mediaAction(key, null);
  navigator.mediaSession.metadata = null;
  navigator.mediaSession.playbackState = 'none';
}
async function start({automatic = false} = {}) {
  if (sessionActive || connectionAttempt) return;
  connectionAttempt = true;
  toggle.disabled = true;
  sessionActive = true;
  paintTransport();
  info('Connessione WAV in corso…');
  try {
    loadLiveWav();
    // The browser may refuse this on page load without a user gesture.
    // In that case the existing Play button becomes the fallback.
    await audio.play();
    // Crucial: auto-connection must NEVER send 'play' to Spotify. It only
    // attaches the local WAV player to the current Soloist output.
    if (!automatic && serverState.status === 'paused') {
      await command('play');
      serverState.status = 'playing';
    }
    setupMediaActions();
    syncUI();
    info(serverState.status === 'paused'
      ? 'WAV connesso · Spotify resta in pausa'
      : 'WAV live connesso');
  } catch (e) {
    lastError = `${e.name}: ${e.message}`;
    // Close the incomplete stream, but do not change Spotify's state.
    clearResumeWatchdog();
    sessionActive = false;
    audio.pause();
    audio.removeAttribute('src');
    audio.load();
    clearMedia();
    if (e.name === 'NotAllowedError') {
      info('Il browser richiede un tocco: premi Play per attivare l’audio');
    } else {
      info(`Connessione WAV fallita: ${e.message} · Premi Play per riprovare`);
    }
  } finally {
    connectionAttempt = false;
    toggle.disabled = false;
    paintTransport();
    updateDiagnostics();
  }
}
function releaseWavSession() {
  // Also used on browser/tab close: does not depend on JS running afterward.
  if (!wavSessionId) return;
  try { navigator.sendBeacon('/api/wav/release?session=' + encodeURIComponent(wavSessionId)); }
  catch (_) { /* Server still sees the closed HTTP stream. */ }
}
function stop() {
  clearResumeWatchdog();
  if (streamResyncTimer !== null) clearTimeout(streamResyncTimer);
  streamResyncTimer = null;
  sessionActive = false;
  audio.pause();
  audio.removeAttribute('src');
  audio.load();
  releaseWavSession();
  clearMedia();
  info('WAV disconnesso · Spotify verrà messo in pausa');
  paintTransport();
  updateDiagnostics();
}
toggle.addEventListener('click', () => {
  if (actionBusy || toggle.disabled || connectionAttempt) return;
  if (!sessionActive) void start({automatic: false});
  else if (serverState.status === 'playing') void spotifyPause();
  else void spotifyPlay();
});
disconnectButton.addEventListener('click', stop);
window.addEventListener('pagehide', () => {
  if (sessionActive) releaseWavSession();
});
async function skipPrevious() {
  const now = Date.now();
  const twice = now - previousPress <= 1500;
  previousPress = now;
  await safeCommand(twice ? 'skip_prev' : 'seek', twice ? {} : {position_ms: 0});
  scheduleResync(twice ? 'brano precedente' : 'ritorno a inizio brano', 400);
}
previousButton.addEventListener('click', () => { void skipPrevious(); });
nextButton.addEventListener('click', async () => {
  await safeCommand('skip_next');
  scheduleResync('brano successivo', 400);
});
seekRange.addEventListener('input', () => {
  seekDragging = true;
  const duration = Number(entityInfo(serverState.item).durationMs) / 1000;
  const position = (Number(seekRange.value) / 1000) * duration;
  elapsedTime.textContent = formatClock(position);
  paintRange(seekRange, Number(seekRange.value) / 10);
});
seekRange.addEventListener('change', async () => {
  const durationMs = Number(entityInfo(serverState.item).durationMs);
  if (!Number.isFinite(durationMs) || durationMs <= 0) { seekDragging = false; return; }
  const positionMs = Math.round(Number(seekRange.value) / 1000 * durationMs);
  seekPendingMs = positionMs;
  seekPendingUntil = Date.now() + 2200;
  lastSeekRequest = Date.now();
  try {
    await command('seek', {position_ms: positionMs});
    scheduleResync('spostamento nel brano', 350);
  } catch (e) {
    seekPendingUntil = 0;
    lastError = `Seek: ${e.message}`;
    info(lastError);
  } finally {
    seekDragging = false;
    updateTimeline();
  }
});
cover.onerror = () => { cover.onerror = null; cover.src = defaultArtwork; };

// These events represent actual HTML audio buffering, not Spotify playback state.
audio.addEventListener('waiting', () => {
  if (sessionActive && !audio.paused && serverState.status === 'playing') info('Buffering WAV…');
});
audio.addEventListener('stalled', () => {
  if (sessionActive && !audio.paused && serverState.status === 'playing') info('WAV in stallo');
});
audio.addEventListener('play', () => {
  if (sessionActive) paintTransport();
});
audio.addEventListener('playing', () => {
  if (sessionActive) {
    clearResumeWatchdog();
    info('WAV live attivo');
    setMediaState();
    paintTransport();
  }
});
audio.addEventListener('canplay', () => {
  if (sessionActive && !audio.paused) info('WAV pronto');
});
audio.addEventListener('pause', () => { if (sessionActive) { info('In pausa'); setMediaState(); paintTransport(); } });
audio.addEventListener('ended', () => { if (sessionActive) { stop(); info('Sessione WAV terminata'); } });
audio.addEventListener('error', () => {
  if (audio.error && sessionActive) { lastError = `MediaError ${audio.error.code}`; info(lastError); }
});

const events = new EventSource('/events');
events.onmessage = message => {
  try {
    const event = JSON.parse(message.data);
    if (event.type === 'queue') {
      queueState = event.queue || queueState;
      renderQueue();
    }
    if (event.type === 'state') {
      const prior = serverState.status;
      const oldTrack = lastTrackIdentity;
      serverState = event.state;
      // Identify actual changes, not periodic position_sync updates.
      const newItem = serverState.item;
      const newTrack = newItem ? JSON.stringify([
        newItem.uri ?? newItem.entity?.uri ?? newItem.id ?? null,
        newItem.entity?.decorations?.identity?.name ?? null,
        newItem.entity?.decorations?.playback?.duration_ms ?? null
      ]) : null;
      if (oldTrack !== null && newTrack !== null && newTrack !== oldTrack && sessionActive) {
        scheduleResync('cambio brano', 300);
      }
      lastTrackIdentity = newTrack;
      if (seekPendingMs !== null && serverState.position && Number.isFinite(Number(serverState.position.position_ms))) {
        if (Math.abs(Number(serverState.position.position_ms) - seekPendingMs) < 1500) seekPendingUntil = 0;
      }
      lastEventAt = Date.now();
      // If Soloist is paused by another Spotify client, synchronize the
      // physical audio element too so Android's notification state updates.
      if (sessionActive && serverState.status === 'paused' && prior !== 'paused' && !audio.paused) {
        audio.pause();
        localPausedAt = Date.now();
        measuredLag = null;
      }
      // An external play command may resume Soloist; HTML audio needs its
      // own resume, but browser autoplay policy may require a user gesture.
      if (sessionActive && prior === 'paused' && serverState.status === 'playing' && audio.paused) {
        void (async () => {
          if (localPausedAt !== null && Date.now() - localPausedAt > 1500) loadLiveWav();
          await ensureAudioPlaying();
          localPausedAt = null;
        })().catch(e => {
          lastError = `Ripresa esterna: ${e.message}`;
          info('Spotify riproduce; tocca Play per riattivare WAV');
        });
      }
      syncUI();
    }
  } catch (e) { console.error('Invalid state event', e); }
};
events.onerror = () => { info('Connessione stato Soloist interrotta: riconnessione…'); };

function updateDiagnostics() {
  const duration = entityInfo(serverState.item).durationMs;
  diagnostics.textContent = [
    'Soloist WS: ' + (serverState.connected ? 'connected' : 'disconnected'),
    'Spotify authenticated: ' + Boolean(serverState.logged_in),
    'Spotify device active: ' + Boolean(serverState.is_active),
    'Spotify status: ' + (serverState.status || '-'),
    'Spotify position: ' + (positionSeconds()?.toFixed(1) ?? '-') + ' s',
    'Spotify duration: ' + (duration ? (duration / 1000).toFixed(1) : '-') + ' s',
    'Spotify volume: ' + (serverState.volume ?? '-'),
    'HTML WAV: ' + (audio.paused ? 'paused' : 'playing'),
    'WAV readyState: ' + audio.readyState + ' / networkState: ' + audio.networkState,
    'WAV time/duration: ' + audio.currentTime.toFixed(1) + ' / ' + audio.duration,
    'Differenza trasporto WAV (solo diagnostica): ' + (measuredLag === null ? '-' : measuredLag.toFixed(1) + ' s'),
    'Ultimo reset WAV: ' + (lastResyncAt ? new Date(lastResyncAt).toLocaleTimeString() : '-'),
    'MediaSession: ' + (mediaSupported ? navigator.mediaSession.playbackState : 'unavailable'),
    'Page: ' + document.visibilityState,
    'Last Soloist event: ' + (lastEventAt ? new Date(lastEventAt).toLocaleTimeString() : '-'),
    'Last error: ' + lastError
  ].join('\n');
}
setInterval(() => { updateTimeline(); syncPosition(); paintTransport(); updateDiagnostics(); }, 250);
// No periodic automatic reset: it caused a second interruption after Play.
// Optional clock diagnostics are refreshed only with an explicit request.
updateTimeline();
paintTransport();
updateDiagnostics();


// === Teslaudio v0.6: Soloist queue (read-only history + add-to-queue) ===
function queueEntryInfo(entry) {
  const item = entry?.item || {};
  const meta = entityInfo(item);
  return {
    title: item.decorations?.identity?.name || meta.title || 'Brano sconosciuto',
    artist: meta.artist === 'Spotify Soloist' ? 'Artista non disponibile' : meta.artist,
    artwork: meta.artwork,
    source: entry?.source === 'queue' ? 'Aggiunto alla coda' :
            entry?.source === 'autoplay' ? 'Autoplay' : 'Playlist / contesto',
  };
}
function queueRows(element, entries, emptyText) {
  element.replaceChildren();
  if (!entries.length) {
    const li = document.createElement('li');
    li.className = 'queue-empty';
    li.textContent = emptyText;
    element.append(li);
    return;
  }
  entries.forEach((entry, i) => {
    const meta = queueEntryInfo(entry);
    const li = document.createElement('li'); li.className = 'queue-row';
    const index = document.createElement('span'); index.className = 'queue-index'; index.textContent = String(i + 1);
    const img = document.createElement('img'); img.className = 'queue-thumb'; img.alt = ''; img.loading = 'lazy';
    img.src = meta.artwork; img.onerror = () => { img.onerror = null; img.src = defaultArtwork; };
    const wrapper = document.createElement('div'); wrapper.className = 'queue-text';
    const title = document.createElement('div'); title.className = 'queue-title'; title.textContent = meta.title;
    const artist = document.createElement('div'); artist.className = 'queue-artist'; artist.textContent = meta.artist;
    const source = document.createElement('div'); source.className = 'queue-source'; source.textContent = meta.source;
    wrapper.append(title, artist, source);
    li.append(index, img, wrapper); element.append(li);
  });
}
function renderQueue() {
  const previous = Array.isArray(queueState.previous) ? queueState.previous : [];
  const upcoming = Array.isArray(queueState.upcoming) ? queueState.upcoming : [];
  queueRows(queueUpcoming, upcoming, 'Nessun prossimo brano disponibile.');
  queueRows(queuePrevious, previous, 'Nessun brano precedente disponibile.');
  const updated = queueState.updated_at ? new Date(queueState.updated_at).toLocaleTimeString() : '—';
  queueStatus.textContent = `Prossimi: ${upcoming.length} · Precedenti: ${previous.length} · Aggiornata: ${updated}`;
}
async function refreshQueue() {
  queueRefresh.disabled = true;
  try {
    const response = await fetch('/api/queue?refresh=1', {cache: 'no-store'});
    if (!response.ok) throw new Error(await response.text());
    queueMessage.textContent = 'Aggiornamento richiesto a Soloist…';
  } catch (e) { queueMessage.textContent = `Coda: ${e.message}`; }
  finally { queueRefresh.disabled = false; }
}
function trackURI(value) {
  const raw = value.trim();
  if (/^spotify:track:[A-Za-z0-9]{22}$/.test(raw)) return raw;
  try {
    const url = new URL(raw);
    if (!['open.spotify.com', 'play.spotify.com'].includes(url.hostname)) return null;
    const match = url.pathname.match(/^\/(?:intl-[a-z]{2}\/)?track\/([A-Za-z0-9]{22})\/?$/);
    return match ? `spotify:track:${match[1]}` : null;
  } catch { return null; }
}
queueRefresh.addEventListener('click', () => { void refreshQueue(); });
queueForm.addEventListener('submit', async e => {
  e.preventDefault();
  const uri = trackURI(queueUri.value);
  if (!uri) { queueMessage.textContent = 'Inserisci un URI spotify:track:… o un link open.spotify.com/track/…'; return; }
  const button = queueForm.querySelector('button'); button.disabled = true;
  try {
    await command('add_to_queue', {uri});
    queueMessage.textContent = 'Richiesta inviata a Soloist. La coda si aggiornerà dopo la conferma.';
    queueUri.value = '';
    setTimeout(() => { void refreshQueue(); }, 1200);
  } catch (err) { queueMessage.textContent = `Errore: ${err.message}`; }
  finally { button.disabled = false; }
});
renderQueue();


// === Teslaudio v0.7: User playlists via Spotify Web API + Soloist playback ===
const playlistConnect = document.querySelector('#playlist-connect');
const playlistDisconnect = document.querySelector('#playlist-disconnect');
const playlistMore = document.querySelector('#playlist-more');
const playlistReload = document.querySelector('#playlist-reload');
const playlistStatus = document.querySelector('#playlist-status');
const playlistList = document.querySelector('#playlist-list');
let playlistOffset = 0;
let playlistLoading = false;

async function requestJSON(url, options = {}) {
  const resp = await fetch(url, {cache:'no-store', ...options});
  if (!resp.ok) throw new Error(`${resp.status}: ${await resp.text()}`);
  return await resp.json();
}
function playlistCard(playlist) {
  const card = document.createElement('div'); card.className = 'playlist-card';
  const image = document.createElement('img'); image.loading = 'lazy'; image.alt = '';
  image.src = playlist.cover || defaultArtwork;
  const details = document.createElement('div'); details.className = 'playlist-details';
  const name = document.createElement('div'); name.className = 'playlist-name'; name.textContent = playlist.name || 'Playlist';
  const sub = document.createElement('div'); sub.className = 'playlist-sub';
  sub.textContent = [playlist.owner, Number.isFinite(playlist.total) ? `${playlist.total} brani` : null].filter(Boolean).join(' · ');
  details.append(name, sub);
  const button = document.createElement('button'); button.type = 'button'; button.textContent = 'Riproduci';
  button.addEventListener('click', async () => {
    if (!/^spotify:playlist:[A-Za-z0-9]{22}$/.test(playlist.uri || '')) {
      playlistStatus.textContent = 'URI playlist assente o non valido'; return;
    }
    button.disabled = true;
    try {
      await command('play', {uri:playlist.uri});
      playlistStatus.textContent = `Riproduzione richiesta: ${playlist.name}. Controlla lo stato di Soloist.`;
      // If the web player is not active, opening the WAV here requires a gesture.
      if (!sessionActive) await start();
    } catch (e) { playlistStatus.textContent = `Errore riproduzione: ${e.message}`; }
    finally { button.disabled = false; }
  });
  const browse = document.createElement('button'); browse.type='button'; browse.textContent='Brani';
  browse.className='browse-btn'; browse.addEventListener('click', () => openPlaylist(playlist));
  card.append(image, details, browse, button);
  return card;
}
async function loadPlaylists(reset=false) {
  if (playlistLoading) return;
  playlistLoading = true;
  if (reset) { playlistOffset = 0; playlistList.replaceChildren(); }
  playlistMore.disabled = true;
  playlistReload.disabled = true;
  try {
    const data = await requestJSON(`/api/spotify/playlists?offset=${playlistOffset}`);
    for (const playlist of data.items || []) playlistList.append(playlistCard(playlist));
    playlistOffset += (data.items || []).length;
    playlistMore.hidden = !data.has_more || !(data.items || []).length;
    playlistStatus.textContent = `${playlistOffset} playlist caricate su ${data.total ?? '?'} disponibili`;
    document.querySelector('#playlist-detail').hidden = true;
    playlistList.hidden = false;
    if (playlistOffset === 0) playlistStatus.textContent = 'Non ci sono playlist da visualizzare.';
  } catch (e) { playlistStatus.textContent = `Playlist: ${e.message}`; }
  finally { playlistLoading = false; playlistMore.disabled = false; playlistReload.disabled = false; }
}
async function initSpotifyPlaylists() {
  try {
    const data = await requestJSON('/api/spotify/status');
    if (!data.configured) {
      spotifyWebConnected = spotifyLibraryAuthorized = spotifyModifyAuthorized = false;
      ++likeSequence; liked = null; likeBusy = false; paintOptions();
      playlistStatus.textContent = 'Configura SPOTIFY_CLIENT_ID e registra il Redirect URI nel Spotify Developer Dashboard.';
      playlistConnect.hidden = true; return;
    }
    playlistConnect.hidden = data.connected;
    playlistDisconnect.hidden = !data.connected;
    playlistReload.hidden = !data.connected;
    spotifyWebConnected = data.connected;
    spotifyLibraryAuthorized = Boolean(data.library_authorized);
    spotifyModifyAuthorized = Boolean(data.library_modify_authorized);
    if (!data.connected) { ++likeSequence; liked = null; likeBusy = false; }
    void refreshLike(true);
    renderAuthReminder();
    if (data.connected) await loadPlaylists(true);
    else playlistStatus.textContent = 'Collega Spotify Web API per leggere le tue playlist.';
  } catch (e) { playlistStatus.textContent = `Spotify Web API: ${e.message}`; }
}
playlistConnect.addEventListener('click', () => {
  if (!['127.0.0.1', '::1'].includes(location.hostname)) {
    playlistStatus.textContent = 'Per OAuth apri http://127.0.0.1:8080 sullo stesso telefono e premi Collega Spotify.';
    return;
  }
  location.assign('/auth/spotify/start');
});
playlistDisconnect.addEventListener('click', async () => {
  if (!confirm('Disconnettere Spotify Web API da Teslaudio?')) return;
  try {
    await requestJSON('/api/spotify/disconnect', {method:'POST'});
    playlistList.replaceChildren(); playlistMore.hidden = true;
    await initSpotifyPlaylists();
  } catch (e) { playlistStatus.textContent = `Disconnessione: ${e.message}`; }
});
playlistMore.addEventListener('click', () => void loadPlaylists(false));
playlistReload.addEventListener('click', () => void loadPlaylists(true));
void initSpotifyPlaylists();


// === Teslaudio v0.7.1: presentational navigation (no audio changes) ===
const uiTabs = Array.from(document.querySelectorAll('.content-tabs .tab'));
function showPanel(name) {
  for (const tab of uiTabs) {
    const selected = tab.dataset.view === name;
    tab.classList.toggle('active', selected);
    tab.setAttribute('aria-selected', String(selected));
    tab.tabIndex = selected ? 0 : -1;
  }
  for (const panel of document.querySelectorAll('.tab-view')) {
    const selected = panel.id === `view-${name}`;
    panel.classList.toggle('active', selected);
    panel.hidden = !selected;
  }
}
uiTabs.forEach((tab, index) => {
  tab.addEventListener('click', () => showPanel(tab.dataset.view));
  tab.addEventListener('keydown', e => {
    if (e.key !== 'ArrowRight' && e.key !== 'ArrowLeft') return;
    e.preventDefault();
    const direction = e.key === 'ArrowRight' ? 1 : -1;
    const next = uiTabs[(index + direction + uiTabs.length) % uiTabs.length];
    showPanel(next.dataset.view);
    next.focus();
  });
});



// === v0.8 – Spotify Library (Web API only, WAV/Soloist player unchanged) ===
let currentDetail = null;
const collections = {
  tracks:{endpoint:'/api/spotify/tracks',offset:0,loading:false,loaded:false},
  albums:{endpoint:'/api/spotify/albums',offset:0,loading:false,loaded:false},
  search:{endpoint:'/api/spotify/search',offset:0,loading:false,loaded:false},
  'playlist-detail':{endpoint:'',offset:0,loading:false,loaded:false},
  'album-detail':{endpoint:'',offset:0,loading:false,loaded:false}
};
const $ = (id) => document.getElementById(id);

function renderAuthReminder(){
  const text = !spotifyWebConnected ? 'Collega Spotify dalla scheda Playlist sul telefono.' :
    !spotifyLibraryAuthorized ? 'Serve il permesso per leggere la Libreria: tocca “Autorizza Libreria” dal telefono.' : '';
  for(const name of ['tracks','albums']) {
    if (!collections[name].loaded) $(name+'-status').textContent = text || 'Apri la sezione per caricare i contenuti.';
  }
  if (!spotifyWebConnected) {
    playlistConnect.textContent = 'Collega Spotify';
  } else if (!spotifyLibraryAuthorized || !spotifyModifyAuthorized) {
    playlistConnect.hidden = false;
    playlistConnect.textContent = 'Autorizza Libreria';
    playlistStatus.textContent = 'Playlist collegate. Per leggere e modificare Preferiti e Album rinnova l’autorizzazione Spotify sul telefono.';
  } else if (spotifyWebConnected) {
    playlistConnect.hidden = true;
    playlistConnect.textContent = 'Collega Spotify';
  }
}

async function playSpotifyURI(uri, messageElement) {
  if (!/^spotify:(track|album|playlist):[a-zA-Z0-9]{22}$/.test(uri || '')) throw Error('URI Spotify non valido');
  await command('play',{uri});
  if (messageElement) messageElement.textContent = 'Riproduzione richiesta a Soloist.';
  if (!sessionActive) await start();
}
async function addTrackToQueue(uri,messageElement) {
  await command('add_to_queue',{uri});
  if (messageElement) messageElement.textContent = 'Richiesta inviata a Soloist.';
}
function libraryRow(item, statusElement){
  const row=document.createElement('div'); row.className='library-row';
  const image=document.createElement('img'); image.src=item.cover||defaultArtwork; image.loading='lazy'; image.alt='';
  const text=document.createElement('div'); text.className='library-row-text';
  const name=document.createElement('div');name.className='library-row-title';name.textContent=item.name||'Senza titolo';
  const sub=document.createElement('div');sub.className='library-row-sub';sub.textContent=item.artists || (item.type==='album'?'Album':'Spotify');
  text.append(name,sub);
  const actions=document.createElement('div');actions.className='library-row-actions';
  if (item.type==='track' || item.type==='album' || item.type==='playlist') {
    const play=document.createElement('button');play.className='library-action primary';play.textContent='▶';play.title='Riproduci';play.setAttribute('aria-label',`Riproduci ${item.name}`);
    play.onclick=async()=>{play.disabled=true;try{await playSpotifyURI(item.uri,statusElement);}catch(e){statusElement.textContent=e.message;}finally{play.disabled=false;}};
    actions.append(play);
  }
  if(item.type==='track') {
    const add=document.createElement('button');add.className='library-action';add.textContent='+';add.title='Aggiungi alla coda';add.setAttribute('aria-label',`Aggiungi ${item.name} alla coda`);
    add.onclick=async()=>{add.disabled=true;try{await addTrackToQueue(item.uri,statusElement);}catch(e){statusElement.textContent=e.message;}finally{add.disabled=false;}};
    actions.append(add);
  }
  if(item.type==='album') {
    const browse=document.createElement('button');browse.className='library-action';browse.textContent='Brani';browse.onclick=()=>{showPanel('albums');openAlbum(item);};actions.append(browse);
  }
  if(item.type==='playlist') {
    const browse=document.createElement('button');browse.className='library-action';browse.textContent='Brani';
    browse.onclick=()=>{showPanel('playlists');openPlaylist(item);};actions.append(browse);
  }
  if(item.url && /^https:\/\/open\.spotify\.com\//.test(item.url)) {
    const link=document.createElement('a');link.href=item.url;link.target='_blank';link.rel='noopener noreferrer';link.textContent='↗';link.className='library-action library-link';link.setAttribute('aria-label',`Apri ${item.name} in Spotify`);actions.append(link);
  }
  row.append(image,text,actions);return row;
}
async function loadCollection(name,reset=false) {
  const c=collections[name]; if(c.loading)return;
  c.loading=true; const el=$(name+'-list'), statusEl=$(name+'-status'), more=$(name+'-more');
  if(reset){c.offset=0; c.loaded=false;el.replaceChildren();more.hidden=true;}
  const url=name==='search' ? `${c.endpoint}?q=${encodeURIComponent(c.query||'')}&type=${c.kind||'track'}&offset=${c.offset}` : `${c.endpoint}${c.endpoint.includes('?')?'&':'?'}offset=${c.offset}`;
  statusEl.textContent='Caricamento…'; more.disabled=true;
  try {
    const data=await requestJSON(url);
    for(const item of data.items || [])el.append(libraryRow(item,statusEl));
    const count=Number(data.limit)||0;
    c.offset+=count; c.loaded=true;
    more.hidden=!data.has_more; c.hasMore=Boolean(data.has_more);
    statusEl.textContent=`${el.children.length} elementi visualizzati${data.total!=null?' · '+data.total+' disponibili':''}`;
    if (!el.children.length)statusEl.textContent='Nessun elemento disponibile.';
  }catch(e){
    statusEl.textContent=`Errore: ${e.message}`;
    if (e.message.includes('403') && !spotifyLibraryAuthorized && (name==='tracks'||name==='albums')) {
      statusEl.textContent='Permesso Libreria mancante: vai in Playlist e premi Autorizza Libreria.';
    }
  }finally{c.loading=false;more.disabled=false;}
}
function openPlaylist(playlist){
  if(!/^spotify:playlist:[A-Za-z0-9]{22}$/.test(playlist.uri||''))return;
  $('playlist-detail').hidden=false;playlistList.hidden=true;
  $('playlist-detail-title').textContent=playlist.name||'Playlist';
  $('playlist-detail-status').textContent='I brani delle playlist seguite ma non proprie potrebbero essere inaccessibili.';
  collections['playlist-detail'].endpoint=`/api/spotify/playlists/${playlist.id}/items`;
  void loadCollection('playlist-detail',true);
}
$('playlist-back').onclick=()=>{$('playlist-detail').hidden=true;playlistList.hidden=false;};
function openAlbum(album){
  if(!/^spotify:album:[A-Za-z0-9]{22}$/.test(album.uri||''))return;
  $('album-detail').hidden=false;$('albums-list').hidden=true;$('albums-more').hidden=true;
  $('album-detail-title').textContent=album.name||'Album';
  collections['album-detail'].endpoint=`/api/spotify/albums/${album.uri.split(':')[2]}/tracks`;
  void loadCollection('album-detail',true);
}
$('album-back').onclick=()=>{$('album-detail').hidden=true;$('albums-list').hidden=false;$('albums-more').hidden = !collections.albums.hasMore;};
for(const name of ['tracks','albums']) {
  $(name+'-reload').onclick=()=>void loadCollection(name,true);
  $(name+'-more').onclick=()=>void loadCollection(name,false);
}
for(const name of ['playlist-detail','album-detail'])$(name+'-more').onclick=()=>void loadCollection(name,false);
$('search-form').onsubmit=e=>{
  e.preventDefault();
  collections.search.query=$('search-text').value.trim();
  collections.search.kind=$('search-kind').value;
  if(collections.search.query.length<2)return;
  void loadCollection('search',true);
};
$('search-more').onclick=()=>void loadCollection('search',false);

// Load saved items only when the corresponding tab is opened.
const initialShowPanel=showPanel;
showPanel=function(name){
  initialShowPanel(name);
  if ((name==='tracks'||name==='albums')&&!collections[name].loaded && !collections[name].loading && !(name==='albums' && !$('album-detail').hidden)) {
    if (spotifyWebConnected && spotifyLibraryAuthorized) void loadCollection(name,true);
    else renderAuthReminder();
  }
};


// v0.8.1 — connect the WAV player as soon as the frontend opens.
// Explicitly preserve Spotify's current play/pause state.
async function autoConnectWav() {
  if (autoConnectAttempted) return;
  autoConnectAttempted = true;
  info('Connessione WAV automatica…');
  try {
    const reply = await fetch('/health', {cache: 'no-store'});
    if (reply.ok) {
      const health = await reply.json();
      if (!lastEventAt && health.status) serverState.status = health.status;
    }
  } catch (err) {
    console.warn('Health unavailable before auto-connect:', err);
  }
  await start({automatic: true});
}
void autoConnectWav();

 // Independent of the audio session; never reload or pause WAV for an update.
 async function refreshSoloistUpdate() {
   try {
     const response = await fetch('/health', {cache:'no-store'});
     if (!response.ok) return;
     const update = (await response.json()).soloist_update;
     if (!update) return;
     const banner = document.querySelector('#soloist-update-banner');
     const details = document.querySelector('#soloist-update-details');
     const message = update.error ? update.error :
       update.expired ? 'Build Soloist scaduta: in attesa di aggiornamento' :
       update.staged ? 'Aggiornamento Soloist pronto · applicazione a player inattivo o al riavvio' :
       update.checking ? 'Verifica aggiornamenti Soloist…' :
       update.days_remaining !== null && update.days_remaining <= 30 ? 'Soloist: '+update.days_remaining+' giorni alla scadenza' : '';
     banner.textContent = message;
     banner.hidden = !message;
     details.textContent = [
       'Build: '+(update.build_date || 'non rilevata'),
       'Scadenza: '+(update.expires_at || 'non rilevata'),
       'Ultima verifica: '+(update.last_check ? new Date(update.last_check*1000).toLocaleString() : 'non ancora effettuata'),
       message || 'Nessun aggiornamento richiesto'
     ].join(' · ');
   } catch (_) { /* Offline UI remains usable. */ }
 }
 void refreshSoloistUpdate();
 setInterval(refreshSoloistUpdate, 15000);
