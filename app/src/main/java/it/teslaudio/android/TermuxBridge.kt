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
    fun bootstrap(repo:String,key:String,clientId:String):String {
        require(repo.matches(Regex("https://github\\.com/[A-Za-z0-9._-]+/[A-Za-z0-9._-]+(?:\\.git)?")))
        val k=encoded(key)
        val c=encoded(clientId)
        return """
            set -Eeuo pipefail
            export DEBIAN_FRONTEND=noninteractive
            pkg install -y git proot-distro
            if ! proot-distro list --installed | grep -q debian; then proot-distro install debian; fi
            proot-distro login debian -- /bin/bash -s <<'TESLAUDIO_DEBIAN_SETUP'
            set -Eeuo pipefail
            export DEBIAN_FRONTEND=noninteractive
            apt-get update -qq
            apt-get install -y --no-install-recommends git ca-certificates
            if [[ ! -d /root/teslaudio/.git ]]; then
                git clone --depth 1 '$repo' /root/teslaudio
                changed=1
            else
                cd /root/teslaudio
                before="${'$'}(git rev-parse HEAD)"
                if git pull --ff-only; then
                    after="${'$'}(git rev-parse HEAD)"
                    [[ "${'$'}before" == "${'$'}after" ]] && changed=0 || changed=1
                else
                    echo 'Repository non raggiungibile: uso versione installata.' >&2
                    changed=0
                fi
            fi
            mkdir -p /root/.config/teslaudio /root/.cache/teslaudio
            umask 077
            {
                printf 'SOLOIST_API_KEY=%q\n' "${'$'}(printf %s '$k' | base64 -d)"
                printf 'SPOTIFY_CLIENT_ID=%q\n' "${'$'}(printf %s '$c' | base64 -d)"
            } > /root/.config/teslaudio/credentials.env
            chmod 600 /root/.config/teslaudio/credentials.env
            if [[ "${'$'}changed" == 1 || ! -x /root/teslaudio/server/.venv/bin/python || ! -x /root/.local/bin/soloist ]]; then
                bash /root/teslaudio/scripts/install.sh
            fi
            echo 'TESLAUDIO_SETUP_OK'
            TESLAUDIO_DEBIAN_SETUP
        """.trimIndent().replace("            TESLAUDIO_DEBIAN_SETUP","TESLAUDIO_DEBIAN_SETUP") + "\n"
    }
    fun launch() = """
        set -Eeuo pipefail
        exec proot-distro login debian -- /bin/bash /root/teslaudio/scripts/run.sh
    """.trimIndent() + "\n"
    fun shutdown() = """
        set -e
        proot-distro login debian -- /bin/bash /root/teslaudio/scripts/stop.sh
    """.trimIndent() + "\n"
}
