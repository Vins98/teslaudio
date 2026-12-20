#!/usr/bin/env bash
set -Eeuo pipefail
cd /root/teslaudio
config=/root/.config/teslaudio/credentials.env
[[ -f "$config" ]] || { echo 'Configurazione mancante' >&2; exit 1; }
set -a
source "$config"
set +a
export SOLOIST_BINARY=/root/.local/bin/soloist
export XDG_RUNTIME_DIR=/tmp/runtime
export TESLAUDIO_RUNTIME_DIR=/tmp/runtime
unset PULSE_SERVER
mkdir -p /root/.cache/teslaudio
# Python owns the PID file and exclusive startup lock.
exec /root/teslaudio/server/.venv/bin/python /root/teslaudio/server/backend/main.py
