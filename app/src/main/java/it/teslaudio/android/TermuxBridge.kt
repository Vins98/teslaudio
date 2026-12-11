package it.teslaudio.android

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Base64
import java.util.concurrent.atomic.AtomicInteger

object TermuxBridge {
    private const val PREFIX = "/data/data/com.termux/files/usr/bin/"
    private val seq=AtomicInteger(100)
    fun installed(ctx:Context):Boolean = try {
        ctx.packageManager.getPackageInfo("com.termux",0);true
    }catch (_:Exception){false}
    private fun encoded(x:String)=Base64.encodeToString(x.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
    fun execute(ctx:Context,script:String, kind:String) {
        val intent=Intent("com.termux.RUN_COMMAND").apply {
            setClassName("com.termux","com.termux.app.RunCommandService")
            putExtra("com.termux.RUN_COMMAND_PATH",PREFIX+"bash")
            putExtra("com.termux.RUN_COMMAND_ARGUMENTS",arrayOf("-s"))
            putExtra("com.termux.RUN_COMMAND_STDIN",script)
            putExtra("com.termux.RUN_COMMAND_WORKDIR","/data/data/com.termux/files/home")
            putExtra("com.termux.RUN_COMMAND_BACKGROUND",true)
            putExtra("com.termux.RUN_COMMAND_COMMAND_LABEL","Teslaudio · $kind")
        }
        if(kind != "run") {
            val i=Intent(ctx,TermuxResultService::class.java).putExtra("kind",kind)
            val result=PendingIntent.getService(ctx,seq.incrementAndGet(),i,
                PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_MUTABLE)
            intent.putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", result)
        }
        ctx.startService(intent)
    }
    fun bootstrap(repo:String,key:String,clientId:String, progressPort:Int, progressToken:String):String {
        require(repo.matches(Regex("https://github\\.com/[A-Za-z0-9._-]+/[A-Za-z0-9._-]+(?:\\.git)?")))
        require(progressPort in 1..65535)
        require(progressToken.matches(Regex("[a-f0-9]{32}")))
        val k=encoded(key)
        val c=encoded(clientId)
        return """
            set -Eeuo pipefail
            export DEBIAN_FRONTEND=noninteractive
            export TESLAUDIO_PROGRESS_PORT='$progressPort'
            export TESLAUDIO_PROGRESS_TOKEN='$progressToken'
            teslaudio_progress() {
                echo "[Teslaudio] $*" 
                local payload
                payload="$(printf %s "$*" | base64 | tr '+/' '-_' | tr -d '=\n')"
                ( exec 3<>/dev/tcp/127.0.0.1/${'$'}TESLAUDIO_PROGRESS_PORT
                  printf 'GET /progress/%s/%s HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n' "${'$'}TESLAUDIO_PROGRESS_TOKEN" "${'$'}payload" >&3
                  exec 3>&-
                ) 2>/dev/null || true
            }
            trap 'teslaudio_progress "Errore durante preparazione Termux (riga ${'$'}LINENO, exit $?)"' ERR
            teslaudio_progress "Verifica delle dipendenze Termux: git, proot-distro..."
            pkg install -y git proot-distro
            teslaudio_progress "Controllo delle distribuzioni proot già installate..."
            if proot-distro list --quiet | grep -Fxq 'debian'; then
                teslaudio_progress "Debian già installata: la riutilizzo senza modificarne l'installazione."
            else
                teslaudio_progress "Debian assente: installazione della distribuzione (può richiedere diversi minuti)..."
                proot-distro install debian
                teslaudio_progress "Distribuzione Debian installata."
            fi
            teslaudio_progress "Avvio Debian esistente e verifica delle dipendenze..."
            proot-distro login debian -- /usr/bin/env TESLAUDIO_PROGRESS_PORT='$progressPort' TESLAUDIO_PROGRESS_TOKEN='$progressToken' /bin/bash -s <<'TESLAUDIO_DEBIAN_SETUP'
            set -Eeuo pipefail
            export DEBIAN_FRONTEND=noninteractive
            teslaudio_progress() {
                echo "[Teslaudio] $*"
                local payload
                payload="$(printf %s "$*" | base64 | tr '+/' '-_' | tr -d '=\n')"
                ( exec 3<>/dev/tcp/127.0.0.1/${'$'}TESLAUDIO_PROGRESS_PORT
                  printf 'GET /progress/%s/%s HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n' "${'$'}TESLAUDIO_PROGRESS_TOKEN" "${'$'}payload" >&3
                  exec 3>&-
                ) 2>/dev/null || true
            }
            trap 'teslaudio_progress "Errore durante setup Debian (riga ${'$'}LINENO, exit $?)"' ERR
            teslaudio_progress "Debian avviata. Aggiornamento degli indici apt..."
            apt-get update -qq
            teslaudio_progress "Verifica pacchetti Debian: git e certificati..."
            apt-get install -y --no-install-recommends git ca-certificates
            if [[ ! -d /root/teslaudio/.git ]]; then
                teslaudio_progress "Clonazione del repository Teslaudio..."
                if [[ -e /root/teslaudio ]]; then
                    teslaudio_progress "La cartella /root/teslaudio esiste ma non è un repository Git; non sarà sovrascritta."
                    exit 12
                fi
                git clone --depth 1 '$repo' /root/teslaudio
                changed=1
            else
                teslaudio_progress "Repository locale presente. Verifica degli aggiornamenti..."
                cd /root/teslaudio
                before="$(git rev-parse HEAD)"
                if git pull --ff-only; then
                    after="$(git rev-parse HEAD)"
                    [[ "${'$'}before" == "${'$'}after" ]] && changed=0 || changed=1
                else
                    teslaudio_progress "GitHub non raggiungibile: utilizzo il codice già installato."
                    changed=0
                fi
            fi
            teslaudio_progress "Configurazione locale delle credenziali..."
            mkdir -p /root/.config/teslaudio /root/.cache/teslaudio
            umask 077
            {
                printf 'SOLOIST_API_KEY=%q\n' "$(printf %s '$k' | base64 -d)"
                printf 'SPOTIFY_CLIENT_ID=%q\n' "$(printf %s '$c' | base64 -d)"
            } > /root/.config/teslaudio/credentials.env
            chmod 600 /root/.config/teslaudio/credentials.env
            if [[ "${'$'}changed" == 1 || ! -x /root/teslaudio/server/.venv/bin/python || ! -x /root/.local/bin/soloist ]]; then
                teslaudio_progress "Installazione Python, ambiente virtuale e Spotify Soloist..."
                bash /root/teslaudio/scripts/install.sh
                teslaudio_progress "Dipendenze Python e Soloist configurati."
            else
                teslaudio_progress "Dipendenze già presenti: non occorre reinstallare."
            fi
            teslaudio_progress "Installazione Teslaudio completata."
            echo 'TESLAUDIO_SETUP_OK'
            TESLAUDIO_DEBIAN_SETUP
        """.trimIndent().replace("            TESLAUDIO_DEBIAN_SETUP","TESLAUDIO_DEBIAN_SETUP") + "\n"
    }
    fun launch() = """
        set -Eeuo pipefail
        exec proot-distro login debian -- /bin/bash /root/teslaudio/scripts/run.sh
    """.trimIndent() + "\n"
    fun shutdown() = """
        set -Eeuo pipefail
        echo '[Teslaudio] Arresto del processo Python tramite PID file...'
        stop_result=0
        proot-distro login debian -- /bin/bash /root/teslaudio/scripts/stop.sh || stop_result=${'?
        echo "[Teslaudio] Esito stop.sh: $stop_result"
        # Kill remaining Teslaudio proot sessions only, never the entire Debian distro.
        sessions="$(proot-distro ps)"
        echo "[Teslaudio] Sessioni proot correnti:"
        printf '%s\n' "$sessions"
        targets="$(printf '%s\n' "$sessions" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $targets; do
            case "$pid" in *[!0-9]*|'') echo "PID proot non valido: $pid" >&2; exit 2;; esac
            echo "[Teslaudio] Chiusura proot Teslaudio PID $pid..."
            proot-distro kill --signal TERM "$pid" || true
        done
        for attempt in 1 2 3 4 5 6 7 8; do
            current="$(proot-distro ps)"
            remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
            [ -z "$remaining" ] && break
            sleep 1
        done
        current="$(proot-distro ps)"
        remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}?
        echo "[Teslaudio] Esito stop.sh: ${'stop_result"
        # Kill remaining Teslaudio proot sessions only, never the entire Debian distro.
        sessions="$(proot-distro ps)"
        echo "[Teslaudio] Sessioni proot correnti:"
        printf '%s\n' "$sessions"
        targets="$(printf '%s\n' "$sessions" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $targets; do
            case "$pid" in *[!0-9]*|'') echo "PID proot non valido: $pid" >&2; exit 2;; esac
            echo "[Teslaudio] Chiusura proot Teslaudio PID $pid..."
            proot-distro kill --signal TERM "$pid" || true
        done
        for attempt in 1 2 3 4 5 6 7 8; do
            current="$(proot-distro ps)"
            remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
            [ -z "$remaining" ] && break
            sleep 1
        done
        current="$(proot-distro ps)"
        remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}stop_result"
        # Kill remaining Teslaudio proot sessions only, never the entire Debian distro.
        sessions="${'(proot-distro ps)"
        echo "[Teslaudio] Sessioni proot correnti:"
        printf '%s\n' "$sessions"
        targets="$(printf '%s\n' "$sessions" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $targets; do
            case "$pid" in *[!0-9]*|'') echo "PID proot non valido: $pid" >&2; exit 2;; esac
            echo "[Teslaudio] Chiusura proot Teslaudio PID $pid..."
            proot-distro kill --signal TERM "$pid" || true
        done
        for attempt in 1 2 3 4 5 6 7 8; do
            current="$(proot-distro ps)"
            remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
            [ -z "$remaining" ] && break
            sleep 1
        done
        current="$(proot-distro ps)"
        remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}(proot-distro ps)"
        echo "[Teslaudio] Sessioni proot correnti:"
        printf '%s\n' "${'sessions"
        targets="$(printf '%s\n' "$sessions" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $targets; do
            case "$pid" in *[!0-9]*|'') echo "PID proot non valido: $pid" >&2; exit 2;; esac
            echo "[Teslaudio] Chiusura proot Teslaudio PID $pid..."
            proot-distro kill --signal TERM "$pid" || true
        done
        for attempt in 1 2 3 4 5 6 7 8; do
            current="$(proot-distro ps)"
            remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
            [ -z "$remaining" ] && break
            sleep 1
        done
        current="$(proot-distro ps)"
        remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}sessions"
        targets="${'(printf '%s\n' "$sessions" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $targets; do
            case "$pid" in *[!0-9]*|'') echo "PID proot non valido: $pid" >&2; exit 2;; esac
            echo "[Teslaudio] Chiusura proot Teslaudio PID $pid..."
            proot-distro kill --signal TERM "$pid" || true
        done
        for attempt in 1 2 3 4 5 6 7 8; do
            current="$(proot-distro ps)"
            remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
            [ -z "$remaining" ] && break
            sleep 1
        done
        current="$(proot-distro ps)"
        remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}(printf '%s\n' "${'sessions" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $targets; do
            case "$pid" in *[!0-9]*|'') echo "PID proot non valido: $pid" >&2; exit 2;; esac
            echo "[Teslaudio] Chiusura proot Teslaudio PID $pid..."
            proot-distro kill --signal TERM "$pid" || true
        done
        for attempt in 1 2 3 4 5 6 7 8; do
            current="$(proot-distro ps)"
            remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
            [ -z "$remaining" ] && break
            sleep 1
        done
        current="$(proot-distro ps)"
        remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}sessions" | awk '${'2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $targets; do
            case "$pid" in *[!0-9]*|'') echo "PID proot non valido: $pid" >&2; exit 2;; esac
            echo "[Teslaudio] Chiusura proot Teslaudio PID $pid..."
            proot-distro kill --signal TERM "$pid" || true
        done
        for attempt in 1 2 3 4 5 6 7 8; do
            current="$(proot-distro ps)"
            remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
            [ -z "$remaining" ] && break
            sleep 1
        done
        current="$(proot-distro ps)"
        remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}2=="debian" && index(${'0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $targets; do
            case "$pid" in *[!0-9]*|'') echo "PID proot non valido: $pid" >&2; exit 2;; esac
            echo "[Teslaudio] Chiusura proot Teslaudio PID $pid..."
            proot-distro kill --signal TERM "$pid" || true
        done
        for attempt in 1 2 3 4 5 6 7 8; do
            current="$(proot-distro ps)"
            remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
            [ -z "$remaining" ] && break
            sleep 1
        done
        current="$(proot-distro ps)"
        remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}0,"/root/teslaudio/scripts/run.sh")>0 {print ${'1}')"
        for pid in $targets; do
            case "$pid" in *[!0-9]*|'') echo "PID proot non valido: $pid" >&2; exit 2;; esac
            echo "[Teslaudio] Chiusura proot Teslaudio PID $pid..."
            proot-distro kill --signal TERM "$pid" || true
        done
        for attempt in 1 2 3 4 5 6 7 8; do
            current="$(proot-distro ps)"
            remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
            [ -z "$remaining" ] && break
            sleep 1
        done
        current="$(proot-distro ps)"
        remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}1}')"
        for pid in ${'targets; do
            case "$pid" in *[!0-9]*|'') echo "PID proot non valido: $pid" >&2; exit 2;; esac
            echo "[Teslaudio] Chiusura proot Teslaudio PID $pid..."
            proot-distro kill --signal TERM "$pid" || true
        done
        for attempt in 1 2 3 4 5 6 7 8; do
            current="$(proot-distro ps)"
            remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
            [ -z "$remaining" ] && break
            sleep 1
        done
        current="$(proot-distro ps)"
        remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}targets; do
            case "${'pid" in *[!0-9]*|'') echo "PID proot non valido: $pid" >&2; exit 2;; esac
            echo "[Teslaudio] Chiusura proot Teslaudio PID $pid..."
            proot-distro kill --signal TERM "$pid" || true
        done
        for attempt in 1 2 3 4 5 6 7 8; do
            current="$(proot-distro ps)"
            remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
            [ -z "$remaining" ] && break
            sleep 1
        done
        current="$(proot-distro ps)"
        remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}pid" in *[!0-9]*|'') echo "PID proot non valido: ${'pid" >&2; exit 2;; esac
            echo "[Teslaudio] Chiusura proot Teslaudio PID $pid..."
            proot-distro kill --signal TERM "$pid" || true
        done
        for attempt in 1 2 3 4 5 6 7 8; do
            current="$(proot-distro ps)"
            remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
            [ -z "$remaining" ] && break
            sleep 1
        done
        current="$(proot-distro ps)"
        remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}pid" >&2; exit 2;; esac
            echo "[Teslaudio] Chiusura proot Teslaudio PID ${'pid..."
            proot-distro kill --signal TERM "$pid" || true
        done
        for attempt in 1 2 3 4 5 6 7 8; do
            current="$(proot-distro ps)"
            remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
            [ -z "$remaining" ] && break
            sleep 1
        done
        current="$(proot-distro ps)"
        remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}pid..."
            proot-distro kill --signal TERM "${'pid" || true
        done
        for attempt in 1 2 3 4 5 6 7 8; do
            current="$(proot-distro ps)"
            remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
            [ -z "$remaining" ] && break
            sleep 1
        done
        current="$(proot-distro ps)"
        remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}pid" || true
        done
        for attempt in 1 2 3 4 5 6 7 8; do
            current="${'(proot-distro ps)"
            remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
            [ -z "$remaining" ] && break
            sleep 1
        done
        current="$(proot-distro ps)"
        remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}(proot-distro ps)"
            remaining="${'(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
            [ -z "$remaining" ] && break
            sleep 1
        done
        current="$(proot-distro ps)"
        remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}(printf '%s\n' "${'current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
            [ -z "$remaining" ] && break
            sleep 1
        done
        current="$(proot-distro ps)"
        remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}current" | awk '${'2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
            [ -z "$remaining" ] && break
            sleep 1
        done
        current="$(proot-distro ps)"
        remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}2=="debian" && index(${'0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
            [ -z "$remaining" ] && break
            sleep 1
        done
        current="$(proot-distro ps)"
        remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}0,"/root/teslaudio/scripts/run.sh")>0 {print ${'1}')"
            [ -z "$remaining" ] && break
            sleep 1
        done
        current="$(proot-distro ps)"
        remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}1}')"
            [ -z "${'remaining" ] && break
            sleep 1
        done
        current="$(proot-distro ps)"
        remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}remaining" ] && break
            sleep 1
        done
        current="${'(proot-distro ps)"
        remaining="$(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}(proot-distro ps)"
        remaining="${'(printf '%s\n' "$current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}(printf '%s\n' "${'current" | awk '$2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}current" | awk '${'2=="debian" && index($0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}2=="debian" && index(${'0,"/root/teslaudio/scripts/run.sh")>0 {print $1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}0,"/root/teslaudio/scripts/run.sh")>0 {print ${'1}')"
        for pid in $remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}1}')"
        for pid in ${'remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot $pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}remaining; do
            echo "[Teslaudio] Sessione ancora attiva, SIGKILL a proot ${'pid..."
            proot-distro kill --signal KILL "$pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}pid..."
            proot-distro kill --signal KILL "${'pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=$stop_result" >&2
        exit 9}pid" || true
        done
        backend_alive() {
            ( exec 3<>/dev/tcp/127.0.0.1/8080 ) 2>/dev/null
        }
        for attempt in 1 2 3 4 5 6; do
            if ! backend_alive; then
                echo '[Teslaudio] Arresto verificato: porta backend 8080 chiusa.'
                exit 0
            fi
            sleep 1
        done
        echo '[Teslaudio] ERRORE: il backend risponde ancora sulla porta 8080.' >&2
        echo "[Teslaudio] Il backend potrebbe non appartenere a una sessione proot tracciata. stop.sh exit=${'stop_result" >&2
        exit 9}stop_result" >&2
        exit 9
    """.trimIndent() + "\n"
}
