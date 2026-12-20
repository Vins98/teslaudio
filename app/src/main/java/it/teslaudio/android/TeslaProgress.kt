package it.teslaudio.android

import android.util.Base64
import android.util.Log
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Local-only installation progress receiver. No credentials are transmitted.
 * Bash sends short diagnostic milestones to this random-port loopback endpoint.
 */
class TeslaProgress(private val onLine:(String)->Unit): AutoCloseable {
    val token:String = UUID.randomUUID().toString().replace("-","")
    private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    val port:Int = socket.localPort
    private val active=AtomicBoolean(true)

    init {
        thread(name="teslaudio-install-progress",isDaemon=true) {
            while(active.get()) {
                val client=try{socket.accept()}catch(_:Exception){break}
                thread(name="teslaudio-progress-client",isDaemon=true) { receive(client) }
            }
        }
    }

    private fun receive(client:Socket) {
        client.use {
            try {
                it.soTimeout=1500
                val request=it.getInputStream().bufferedReader(Charsets.US_ASCII).readLine() ?: return
                val path=request.split(' ').getOrNull(1) ?: return
                val prefix="/progress/$token/"
                if(!path.startsWith(prefix))return
                val payload=path.removePrefix(prefix)
                if(payload.length>2500 || !payload.matches(Regex("[A-Za-z0-9_-]+")))return
                val bytes=Base64.decode(payload,Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                val line=bytes.toString(Charsets.UTF_8).take(450)
                    .replace(Regex("[\\u0000-\\u001f]")," ")
                if(line.isNotBlank())onLine(line)
                it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            }catch(e:Exception) {
                Log.d("TeslaudioProgress","Progress connection: ${e.message}")
            }
        }
    }

    override fun close() {
        active.set(false)
        try{socket.close()}catch(_:Exception){}
    }
}


/** Process-owned receiver: never retains an Activity. */
object TeslaProgressRuntime {
    private var receiver:TeslaProgress?=null
    private var owner=""
    @Synchronized fun open(context:android.content.Context, requestId:String, stage:String):TeslaProgress {
        close()
        val app=context.applicationContext
        val prefs=app.getSharedPreferences("startup_runtime",android.content.Context.MODE_PRIVATE)
        owner=requestId
        return TeslaProgress { line ->
            synchronized(this) {
                if(owner==requestId && prefs.getString("request_id","")==requestId &&
                    prefs.getString("stage","")==stage) {
                    if(stage=="run") prefs.edit().putBoolean("run_ack",true).putString("run_progress",line).apply()
                    else append(app,line)
                }
            }
        }.also { receiver=it }
    }
    @Synchronized fun append(context:android.content.Context,line:String) {
        val prefs=context.applicationContext.getSharedPreferences("startup_runtime",android.content.Context.MODE_PRIVATE)
        val lines=(prefs.getString("install_progress","").orEmpty().lines().filter{it.isNotBlank()}+line).takeLast(60)
        prefs.edit().putString("install_progress",lines.joinToString("\n")).apply()
    }
    @Synchronized fun close() {
        owner=""
        receiver?.close()
        receiver=null
    }
}
