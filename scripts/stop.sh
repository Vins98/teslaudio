#!/usr/bin/env bash
set -Eeuo pipefail

pidfile=/root/.cache/teslaudio/server.pid
expected='/root/teslaudio/server/backend/main.py'

is_our_backend() {
  local pid="$1"
  [[ "$pid" =~ ^[0-9]+$ ]] || return 1
  [[ -r "/proc/$pid/cmdline" ]] || return 1
  tr '\0' ' ' < "/proc/$pid/cmdline" | grep -Fq "$expected"
}

if [[ ! -f "$pidfile" ]]; then
  echo '[Teslaudio] PID file backend mancante; impossibile confermare lo stop del processo.' >&2
  exit 4
fi
pid="$(cat "$pidfile")"
if [[ ! "$pid" =~ ^[0-9]+$ ]]; then
  echo '[Teslaudio] PID file invalido.' >&2
  exit 4
fi
if ! kill -0 "$pid" 2>/dev/null; then
  rm -f "$pidfile"
  echo "[Teslaudio] Backend già terminato (PID $pid)."
  exit 0
fi
if ! is_our_backend "$pid"; then
  echo "[Teslaudio] Il PID $pid non corrisponde al backend Teslaudio. Non invio segnali." >&2
  exit 5
fi

echo "[Teslaudio] Invio SIGTERM al backend Python PID $pid."
kill -TERM "$pid"
for _ in {1..12}; do
  if ! kill -0 "$pid" 2>/dev/null; then
    rm -f "$pidfile"
    echo '[Teslaudio] Backend arrestato correttamente.'
    exit 0
  fi
  # The proot/Android process may briefly remain a zombie while being reaped.
  state="$(ps -o stat= -p "$pid" 2>/dev/null || true)"
  if [[ "$state" == Z* ]]; then
    rm -f "$pidfile"
    echo '[Teslaudio] Backend terminato (processo zombie in attesa di reap).'
    exit 0
  fi
  sleep 0.5
done
if is_our_backend "$pid"; then
  echo "[Teslaudio] Backend non terminato: SIGKILL al PID $pid."
  kill -KILL "$pid"
fi
for _ in {1..6}; do
  if ! kill -0 "$pid" 2>/dev/null; then
    rm -f "$pidfile"
    echo '[Teslaudio] Backend terminato dopo SIGKILL.'
    exit 0
  fi
  sleep 0.5
done
echo "[Teslaudio] Il backend PID $pid risulta ancora attivo dopo SIGKILL." >&2
exit 6
