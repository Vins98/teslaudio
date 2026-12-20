#!/usr/bin/env bash
set -Eeuo pipefail
cd /root/teslaudio
# Manual Termux starts use the same updater. Re-exec after a possible checkout change.
if [[ "${TESLAUDIO_AUTO_UPDATE_DONE:-0}" != 1 && -f scripts/auto-update.sh ]]; then
    export TESLAUDIO_AUTO_UPDATE_DONE=1
    bash scripts/auto-update.sh || echo '[Teslaudio] Verifica aggiornamenti interrotta; avvio locale.' >&2
    exec /bin/bash /root/teslaudio/scripts/run.sh
fi
config=/root/.config/teslaudio/credentials.env
[[ -f "$config" ]] || { echo 'Configurazione mancante' >&2; exit 1; }
set -a
source "$config"
set +a
export SOLOIST_BINARY=/root/.local/bin/soloist
export TESLAUDIO_RUNTIME_DIR=/tmp/ta
unset PULSE_SERVER
mkdir -p /root/.cache/teslaudio
# Select the prepared environment only when its requirements match this checkout.
cache=/root/.cache/teslaudio
hash="$(sha256sum server/requirements.txt | cut -d' ' -f1)"
python=/root/teslaudio/server/.venv/bin/python
prepared="$cache/venvs/$hash"
if [[ "$(cat "$cache/installed_requirements" 2>/dev/null || true)" != "$hash" && -f "$prepared/.ready" && -x "$prepared/bin/python" ]]; then
    python="$prepared/bin/python"
fi
export TESLAUDIO_REVISION="$(git rev-parse --short=12 HEAD 2>/dev/null || echo local)"
# Python owns the PID file and exclusive startup lock.
exec "$python" /root/teslaudio/server/backend/main.py
