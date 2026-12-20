#!/usr/bin/env bash
# Bundled in the APK so it works even when upgrading an older Debian checkout.
# Runs only before the backend starts. Network/validation errors are nonfatal.
set -uo pipefail
ROOT="${1:-/root/teslaudio}"
REMOTE="${2:-https://github.com/Vins98/teslaudio.git}"
cache="$HOME/.cache/teslaudio"
stage=""
progress() {
    printf '[Teslaudio update] %s\n' "$*"
    if [[ -n "${TESLAUDIO_PROGRESS_PORT:-}" && -n "${TESLAUDIO_PROGRESS_TOKEN:-}" ]]; then
        local payload
        payload="$(printf '%s' "$*" | base64 | tr '+/' '-_' | tr -d '=\n')" || return 0
        ( exec 3<>/dev/tcp/127.0.0.1/"$TESLAUDIO_PROGRESS_PORT"
          printf 'GET /progress/%s/%s HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n' "$TESLAUDIO_PROGRESS_TOKEN" "$payload" >&3
          exec 3>&-
        ) 2>/dev/null || true
    fi
}
skip() { progress "$*"; exit 0; }
cleanup() { if [[ -n "$stage" ]]; then rm -rf -- "$stage"; fi; }
trap cleanup EXIT
trap 'exit 143' TERM
trap 'exit 130' INT
cd "$ROOT" || skip 'Repository non disponibile; avvio locale.'
mkdir -p "$cache" || skip 'Cache non disponibile; avvio locale.'
for cmd in git timeout flock sha256sum tar; do
    command -v "$cmd" >/dev/null || skip 'Strumenti di aggiornamento mancanti; avvio locale.'
done
# Same lock used by the Python backend. Do not change files while it is active.
exec 9>"$cache/server.lock" || skip 'Lock non disponibile; avvio locale.'
flock -n 9 || skip 'Backend già attivo; aggiornamento saltato.'
[[ "$(git symbolic-ref --quiet --short HEAD)" == main ]] || skip 'Branch locale diverso da main; aggiornamento saltato.'
dirty="$(git status --porcelain --untracked-files=no)" || skip 'Verifica repository non riuscita; avvio locale.'
[[ -z "$dirty" ]] || skip 'Modifiche locali presenti; aggiornamento saltato.'
old="$(git rev-parse HEAD)" || skip 'Revisione locale non disponibile; avvio locale.'
progress 'Verifica aggiornamenti Teslaudio…'
export GIT_TERMINAL_PROMPT=0 GIT_ASKPASS=/bin/false
if ! timeout -k 2s 8s git -c credential.helper= -c http.sslVerify=true fetch --no-tags --no-recurse-submodules "$REMOTE" refs/heads/main >/dev/null 2>&1; then
    skip 'GitHub non raggiungibile; avvio con la versione locale.'
fi
candidate="$(git rev-parse --verify FETCH_HEAD)" || skip 'Revisione remota non valida; avvio locale.'
[[ "$old" != "$candidate" ]] || skip 'Teslaudio è già aggiornato.'
git merge-base --is-ancestor "$old" "$candidate" || skip 'Cronologia divergente; aggiornamento saltato.'
git diff --quiet "$old" "$candidate" -- server scripts
diff_rc=$?
[[ "$diff_rc" == 1 ]] || skip 'Nessun aggiornamento backend/frontend applicabile.'
progress "Nuova versione rilevata: ${candidate:0:12}. Verifica in corso…"
stage="$(mktemp -d "$cache/update.XXXXXXXX")" || skip 'Spazio di staging non disponibile; avvio locale.'
if ! git archive "$candidate" server scripts | tar -xf - -C "$stage"; then
    skip 'Download incompleto; mantengo la versione locale.'
fi
for file in server/backend/main.py server/frontend/index.html server/frontend/app.js server/frontend/style.css server/requirements.txt scripts/run.sh scripts/stop.sh; do
    [[ -s "$stage/$file" ]] || skip "File mancante ($file); mantengo la versione locale."
done
old_hash="$(sha256sum server/requirements.txt | cut -d' ' -f1)" || skip 'Dipendenze locali non verificabili; avvio locale.'
new_hash="$(sha256sum "$stage/server/requirements.txt" | cut -d' ' -f1)" || skip 'Dipendenze remote non verificabili; avvio locale.'
[[ "$old_hash" =~ ^[a-f0-9]{64}$ && "$new_hash" =~ ^[a-f0-9]{64}$ ]] || skip 'Hash dipendenze non valido; avvio locale.'
base_hash="$(cat "$cache/installed_requirements" 2>/dev/null || true)"
env_dir="$cache/venvs/$new_hash"
python="$ROOT/server/.venv/bin/python"
if [[ "$base_hash" != "$new_hash" ]]; then
    if [[ -f "$env_dir/.ready" && -x "$env_dir/bin/python" ]]; then
        python="$env_dir/bin/python"
    elif [[ "$old_hash" != "$new_hash" ]]; then
        progress 'Aggiornamento delle sole dipendenze Python…'
        # Build at its permanent path. Never mutate the working virtualenv.
        rm -rf -- "$env_dir" || skip 'Cache dipendenze non accessibile; avvio locale.'
        mkdir -p "$cache/venvs" || skip 'Cache dipendenze non accessibile; avvio locale.'
        if ! timeout -k 2s 15s python3 -m venv "$env_dir" ||
           ! timeout -k 2s 50s "$env_dir/bin/python" -m pip --disable-pip-version-check --no-input install --timeout 5 --retries 1 -r "$stage/server/requirements.txt" ||
           ! timeout -k 2s 8s "$env_dir/bin/python" -m pip check; then
            rm -rf -- "$env_dir"
            skip 'Dipendenze non aggiornate; mantengo la versione locale.'
        fi
        touch "$env_dir/.ready" || skip 'Dipendenze non confermate; avvio locale.'
        python="$env_dir/bin/python"
    fi
fi
[[ -x "$python" ]] || skip 'Ambiente Python mancante; usa Ripara installazione.'
# Validate before touching the checkout. No credentials, processes or sockets needed.
if ! timeout -k 2s 10s "$python" - "$stage" <<'PY'
import os
import sys
from pathlib import Path
root = Path(sys.argv[1])
backend = root / 'server' / 'backend'
sys.dont_write_bytecode = True
sys.path.insert(0, str(backend))
for path in backend.rglob('*.py'):
    compile(path.read_bytes(), str(path), 'exec')
import main
app = main.make_app()
assert app is not None
PY
then
    skip 'Verifica backend fallita; mantengo la versione locale.'
fi
for script in "$stage"/scripts/*.sh; do
    bash -n "$script" || skip 'Script non valido; mantengo la versione locale.'
done
# Recheck after staging; never discard user changes or rewrite history.
[[ "$(git rev-parse HEAD)" == "$old" ]] || skip 'Repository modificato durante la verifica; avvio locale.'
dirty="$(git status --porcelain --untracked-files=no)" || skip 'Verifica repository fallita; avvio locale.'
[[ -z "$dirty" ]] || skip 'Modifiche locali presenti; aggiornamento saltato.'
if ! git -c core.hooksPath=/dev/null merge --ff-only --no-edit --no-overwrite-ignore "$candidate"; then
    skip 'Applicazione aggiornamento non riuscita; avvio locale.'
fi
printf '%s\n' "$candidate" > "$cache/installed_revision" || true
progress "Teslaudio aggiornato a ${candidate:0:12}. Avvio dei servizi…"
