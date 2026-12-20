#!/usr/bin/env bash
set -Eeuo pipefail
updater="$(realpath scripts/auto-update.sh)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
export HOME="$tmp/home"
mkdir -p "$HOME"
remote="$tmp/remote"
localrepo="$tmp/local"
git init -q -b main "$remote"
git -C "$remote" config user.name 'Teslaudio CI'
git -C "$remote" config user.email 'ci@example.invalid'
mkdir -p "$remote/server/backend" "$remote/server/frontend" "$remote/scripts"
printf 'def make_app(): return object()\n' > "$remote/server/backend/main.py"
printf '<html>old</html>\n' > "$remote/server/frontend/index.html"
printf 'console.log("old");\n' > "$remote/server/frontend/app.js"
printf 'body{}\n' > "$remote/server/frontend/style.css"
printf '# no external dependencies\n' > "$remote/server/requirements.txt"
printf '#!/bin/bash\ntrue\n' > "$remote/scripts/run.sh"
cp "$remote/scripts/run.sh" "$remote/scripts/stop.sh"
printf '**/.venv/\n' > "$remote/.gitignore"
git -C "$remote" add .
git -C "$remote" commit -qm initial
git clone -q --depth 1 "file://$remote" "$localrepo"
mkdir -p "$localrepo/server/.venv/bin"
ln -s "$(command -v python3)" "$localrepo/server/.venv/bin/python"
headrev() { git -C "$localrepo" rev-parse HEAD; }
remote_rev() { git -C "$remote" rev-parse HEAD; }
commit_remote() { git -C "$remote" add .; git -C "$remote" commit -qm "$1"; }
run_update() { bash "$updater" "$localrepo" "file://$remote"; }
initial="$(headrev)"
run_update
[[ "$(headrev)" == "$initial" ]]
printf 'Android-only change\n' > "$remote/android.txt"
commit_remote android
run_update
[[ "$(headrev)" == "$initial" ]]
printf '<html>new</html>\n' > "$remote/server/frontend/index.html"
commit_remote frontend
run_update
[[ "$(headrev)" == "$(remote_rev)" ]]
grep -q new "$localrepo/server/frontend/index.html"
good="$(headrev)"
printf 'def broken(:\n' > "$remote/server/backend/main.py"
commit_remote invalid
run_update
[[ "$(headrev)" == "$good" ]]
printf '# fixed backend\ndef make_app(): return object()\n' > "$remote/server/backend/main.py"
commit_remote fixed
printf '# local edit\n' >> "$localrepo/server/backend/main.py"
run_update
[[ "$(headrev)" == "$good" ]]
grep -q 'local edit' "$localrepo/server/backend/main.py"
git -C "$localrepo" restore server/backend/main.py
bash "$updater" "$localrepo" "$tmp/nonexistent-remote"
[[ "$(headrev)" == "$good" ]]
(
    flock -n 8
    run_update
    [[ "$(headrev)" == "$good" ]]
) 8>"$HOME/.cache/teslaudio/server.lock"
run_update
[[ "$(headrev)" == "$(remote_rev)" ]]
printf '# changed requirements, still no network dependencies\n' > "$remote/server/requirements.txt"
commit_remote dependencies
run_update
[[ "$(headrev)" == "$(remote_rev)" ]]
hash="$(sha256sum "$localrepo/server/requirements.txt" | cut -d' ' -f1)"
[[ -f "$HOME/.cache/teslaudio/venvs/$hash/.ready" ]]
[[ -x "$localrepo/server/.venv/bin/python" ]]
good="$(headrev)"
printf 'not a valid requirement !!!\n' > "$remote/server/requirements.txt"
commit_remote invalid-dependencies
run_update
[[ "$(headrev)" == "$good" ]]
[[ -f "$HOME/.cache/teslaudio/venvs/$hash/.ready" ]]
echo 'Automatic update scenarios passed'
