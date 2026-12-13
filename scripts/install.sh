#!/usr/bin/env bash
set -Eeuo pipefail
export DEBIAN_FRONTEND=noninteractive
progress() {
  printf '[teslaudio-setup] %s\n' "$*"
  if [[ -n "\${TESLAUDIO_PROGRESS_PORT:-}" && -n "\${TESLAUDIO_PROGRESS_TOKEN:-}" ]]; then
    local payload
    payload="$(printf '%s' "$*" | base64 | tr '+/' '-_' | tr -d '=\n')"
    (exec 3<>/dev/tcp/127.0.0.1/"$TESLAUDIO_PROGRESS_PORT"
     printf 'GET /progress/%s/%s HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n' "$TESLAUDIO_PROGRESS_TOKEN" "$payload" >&3
     exec 3>&-
    ) 2>/dev/null || true
  fi
}
ROOT=/root/teslaudio
cd "$ROOT"
progress 'Verifica pacchetti Debian (Python, PulseAudio, curl)...'
missing=()
for pkg in python3 python3-venv python3-pip pulseaudio pulseaudio-utils ca-certificates curl tar git; do
  if ! dpkg -s "$pkg" 2>/dev/null | grep -q '^Status: install ok installed
    missing+=("$pkg")
  fi
done
if (("${#missing[@]}" > 0)); then
  progress "Pacchetti mancanti: ${missing[*]}; aggiorno APT..."
  apt-get update -qq
  apt-get install -y --no-install-recommends "${missing[@]}"
else
  progress 'Pacchetti Debian già presenti: salto apt-get.'
fi
if [[ ! -x server/.venv/bin/python ]]; then progress 'Creazione ambiente virtuale Python...'; python3 -m venv server/.venv; fi
progress 'Installazione dipendenze Python con pip...'
server/.venv/bin/pip install --disable-pip-version-check -r server/requirements.txt
mkdir -p /root/.local/bin /root/.cache/teslaudio /root/.config/teslaudio
case "$(uname -m)" in
  aarch64|arm64) arch=arm64 ;;
  armv7l|armv8l) arch=arm32 ;;
  x86_64) arch=x86_64 ;;
  *) echo "Unsupported Soloist architecture: $(uname -m)" >&2; exit 1 ;;
esac
# Always verify the installed binary; official Soloist builds expire.
if [[ ! -x /root/.local/bin/soloist ]] || [[ "${TESLAUDIO_REFRESH_SOLOIST:-0}" == '1' ]]; then
 progress "Download di Spotify Soloist ufficiale ($arch)..."
 tempdir=$(mktemp -d)
 trap 'rm -rf "$tempdir"' EXIT
 curl --fail --location --retry 3 --connect-timeout 20 -o "$tempdir/soloist.tar.gz" "https://soloist-builds.spotifycdn.com/soloist_release_${arch}.tar.gz"
 tar -xzf "$tempdir/soloist.tar.gz" -C "$tempdir"
 test -f "$tempdir/soloist" || { echo 'Binary soloist missing from official archive' >&2; exit 1; }
 install -m 755 "$tempdir/soloist" /root/.local/bin/soloist
fi
progress 'Verifica della versione di Soloist...'
/root/.local/bin/soloist --version
printf '%s\n' "$(git rev-parse HEAD)" > /root/.cache/teslaudio/installed_revision
progress 'Installazione delle dipendenze completata.'
; then
    missing+=("$pkg")
  fi
done
if (("${#missing[@]}" > 0)); then
  progress "Pacchetti mancanti: ${missing[*]}; aggiorno APT..."
  apt-get update -qq
  apt-get install -y --no-install-recommends "${missing[@]}"
else
  progress 'Pacchetti Debian già presenti: salto apt-get.'
fi
if [[ ! -x server/.venv/bin/python ]]; then progress 'Creazione ambiente virtuale Python...'; python3 -m venv server/.venv; fi
progress 'Installazione dipendenze Python con pip...'
server/.venv/bin/pip install --disable-pip-version-check -r server/requirements.txt
mkdir -p /root/.local/bin /root/.cache/teslaudio /root/.config/teslaudio
case "$(uname -m)" in
  aarch64|arm64) arch=arm64 ;;
  armv7l|armv8l) arch=arm32 ;;
  x86_64) arch=x86_64 ;;
  *) echo "Unsupported Soloist architecture: $(uname -m)" >&2; exit 1 ;;
esac
# Always verify the installed binary; official Soloist builds expire.
if [[ ! -x /root/.local/bin/soloist ]] || [[ "${TESLAUDIO_REFRESH_SOLOIST:-0}" == '1' ]]; then
 progress "Download di Spotify Soloist ufficiale ($arch)..."
 tempdir=$(mktemp -d)
 trap 'rm -rf "$tempdir"' EXIT
 curl --fail --location --retry 3 --connect-timeout 20 -o "$tempdir/soloist.tar.gz" "https://soloist-builds.spotifycdn.com/soloist_release_${arch}.tar.gz"
 tar -xzf "$tempdir/soloist.tar.gz" -C "$tempdir"
 test -f "$tempdir/soloist" || { echo 'Binary soloist missing from official archive' >&2; exit 1; }
 install -m 755 "$tempdir/soloist" /root/.local/bin/soloist
fi
progress 'Verifica della versione di Soloist...'
/root/.local/bin/soloist --version
printf '%s\n' "$(git rev-parse HEAD)" > /root/.cache/teslaudio/installed_revision
progress 'Installazione delle dipendenze completata.'
