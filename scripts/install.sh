#!/usr/bin/env bash
set -Eeuo pipefail
export DEBIAN_FRONTEND=noninteractive
ROOT=/root/teslaudio
cd "$ROOT"
echo '[setup] Pacchetti Debian...'
apt-get update -qq
apt-get install -y --no-install-recommends python3 python3-venv python3-pip pulseaudio pulseaudio-utils ca-certificates curl tar git
if [[ ! -x server/.venv/bin/python ]]; then python3 -m venv server/.venv; fi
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
 echo "[setup] Soloist ufficiale ($arch)..."
 tempdir=$(mktemp -d)
 trap 'rm -rf "$tempdir"' EXIT
 curl --fail --location --retry 3 --connect-timeout 20 -o "$tempdir/soloist.tar.gz" "https://soloist-builds.spotifycdn.com/soloist_release_${arch}.tar.gz"
 tar -xzf "$tempdir/soloist.tar.gz" -C "$tempdir"
 test -f "$tempdir/soloist" || { echo 'Binary soloist missing from official archive' >&2; exit 1; }
 install -m 755 "$tempdir/soloist" /root/.local/bin/soloist
fi
/root/.local/bin/soloist --version
printf '%s\n' "$(git rev-parse HEAD)" > /root/.cache/teslaudio/installed_revision
printf '[setup] Installazione completata\n'
