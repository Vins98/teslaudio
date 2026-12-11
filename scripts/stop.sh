#!/usr/bin/env bash
set -euo pipefail
pidfile=/root/.cache/teslaudio/server.pid
if [ -f "$pidfile" ]; then
 pid=$(cat "$pidfile")
 case "$pid" in *[!0-9]*|'') exit 1;; esac
 # Ensure it is a Teslaudio process, not a recycled PID.
 if [ -r "/proc/$pid/cmdline" ] && tr '\0' ' ' < "/proc/$pid/cmdline" | grep -q '/root/teslaudio/server/backend/main.py'; then
   kill -TERM "$pid" || true
 fi
 rm -f "$pidfile"
fi
