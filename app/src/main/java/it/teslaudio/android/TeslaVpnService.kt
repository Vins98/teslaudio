package it.teslaudio.android

import android.app.Notification
import android.app.PendingIntent
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.net.VpnService
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.Closeable
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Rootless compatibility-address experiment inspired by WheelPlay's published technique.
 * Not a VPN providing Internet access. No TUN forwarding or packet loop is provided.
 * Re-establishing twice and retaining an old interface is implementation-dependent.
 */
class TeslaVpnService : VpnService() {
    companion object {
        const val ACTION_START = "it.teslaudio.android.START"
        const val ACTION_STOP = "it.teslaudio.android.STOP"
        const val PREF = "teslaudio_vpn_status"
        const val ADDRESS = "6.6.6.6"  // Experimental compatibility address, NOT owned by Teslaudio.
        const val DUMMY = "192.168.229.229"  // Secondary compatibility TUN.
        const val PORT = 18080
        private const val CHANNEL_ID = "teslaudio_vpn"
    }

    private var multicastLock: WifiManager.MulticastLock? = null
    private var spotifyDiscovery:SpotifyDiscovery?=null
    private var first: ParcelFileDescriptor? = null
    private var firstDup: ParcelFileDescriptor? = null
    private var second: ParcelFileDescriptor? = null
    private var serverSocket: ServerSocket? = null
    private var serverThread: Thread? = null
    private val running = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = super.onBind(intent)

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Teslaudio — Rete locale", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopEverything("Arrestato manualmente")
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action != ACTION_START) return START_NOT_STICKY

        // Notification opens the app; the Stop action asks for confirmation
        // inside MainActivity. It never directly kills playback from a tap.
        val openIntent=Intent(this,MainActivity::class.java).apply {
            action=Intent.ACTION_MAIN
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val confirmStopIntent=Intent(this,MainActivity::class.java).apply {
            action=MainActivity.ACTION_CONFIRM_STOP
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val openPending=PendingIntent.getActivity(this,101,openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stopPending=PendingIntent.getActivity(this,102,confirmStopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Teslaudio — Rete locale")
            .setContentText("Spotify Connect e streaming · 6.6.6.6:8080")
            .setStyle(Notification.BigTextStyle().bigText(
                "Teslaudio è attivo sulla rete locale. Tocca per aprire l'app oppure Arresta per confermare la chiusura del servizio."))
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(openPending)
            .addAction(Notification.Action.Builder(
                android.R.drawable.ic_media_pause,"Arresta",stopPending).build())
            .setOngoing(true)
            .build()
        startForeground(42, notification)

        if (running.get()) return START_NOT_STICKY
        running.set(true)
        acquireMulticast()
        spotifyDiscovery=SpotifyDiscovery(this).also{it.start()}
        saveState("Avvio in corso…")
        thread(name = "poc-startup", isDaemon = true) {
            try {
                val primary = Builder()
                    .setSession("Teslaudio address")
                    .setMtu(1500)
                    .addAddress(ADDRESS, 32)
                    .addRoute(ADDRESS, 32)
                    .allowFamily(android.system.OsConstants.AF_INET)
                    .allowFamily(android.system.OsConstants.AF_INET6)
                    .allowBypass()
                    .establish() ?: error("Android ha rifiutato la prima VPN")
                first = primary
                // Keep a duplicate of the old descriptor, as done by the documented experiment.
                firstDup = primary.dup()

                val fallback = Builder()
                    .setSession("Teslaudio compatibility")
                    .setMtu(1500)
                    .addAddress(DUMMY, 32)
                    .addRoute(DUMMY, 32)
                    .allowFamily(android.system.OsConstants.AF_INET)
                    .allowFamily(android.system.OsConstants.AF_INET6)
                    .allowBypass()
                    .establish() ?: error("Android ha rifiutato la seconda VPN")
                second = fallback
                // The diagnostic HTTP server is deliberately not started. Python owns port 8080.
                saveState("VPN attiva · indirizzo 6.6.6.6")
            } catch (e: Exception) {
                Log.e("TeslaudioPoC", "VPN startup failed", e)
                stopEverything("Errore: ${e.javaClass.simpleName}: ${e.message}")
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startHttpServer() {
        serverSocket = ServerSocket(PORT, 16)
        serverThread = thread(name = "poc-http", isDaemon = true) {
            while (running.get()) {
                val client = try { serverSocket?.accept() ?: break } catch (_: Exception) { break }
                try { serveClient(client) } catch (e: Exception) { Log.w("TeslaudioPoC", "HTTP request failed", e) }
                finally { try { client.close() } catch (_: Exception) { } }
            }
        }
    }

    private fun serveClient(client: Socket) {
        client.soTimeout = 3000
        // Consume the request headers with a bounded read, avoiding indefinite blocking.
        val input = client.getInputStream()
        val request = ByteArray(4096)
        val n = input.read(request)
        if (n <= 0) return
        val body = """<!doctype html><html><head><meta name="viewport" content="width=device-width, initial-scale=1"/></head>
            <body style="background:#101318;color:white;font:18px system-ui;padding:32px">
            <h1 style="color:#1ed760">Teslaudio VPN PoC</h1>
            <p>Il server HTTP sul Samsung è raggiungibile.</p>
            <p>Client: ${client.inetAddress.hostAddress}</p>
            <p>IP virtuale test: $ADDRESS — porta $PORT</p>
            <p>Questo test non usa HTTPS e non trasmette audio.</p></body></html>""".trimIndent().toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n"
        client.getOutputStream().write(header.toByteArray(Charsets.US_ASCII))
        client.getOutputStream().write(body)
        client.getOutputStream().flush()
        saveState("HTTP raggiunto da ${client.inetAddress.hostAddress}")
    }

    private fun acquireMulticast() {
        try {
            val wifi=getSystemService(WIFI_SERVICE) as WifiManager
            val lock=wifi.createMulticastLock("Teslaudio-SpotifyConnect-mDNS").apply {
                setReferenceCounted(false)
                acquire()
            }
            multicastLock=lock
            getSharedPreferences(PREF, MODE_PRIVATE).edit()
                .putBoolean("multicast_lock",lock.isHeld)
                .putString("multicast_error","")
                .apply()
            Log.i("TeslaudioVPN","Wi-Fi multicast reception lock acquired: ${lock.isHeld}")
        } catch(e:Exception) {
            multicastLock=null
            val error="${e.javaClass.simpleName}: ${e.message}"
            getSharedPreferences(PREF, MODE_PRIVATE).edit()
                .putBoolean("multicast_lock",false)
                .putString("multicast_error",error)
                .apply()
            Log.w("TeslaudioVPN","Multicast lock unavailable: $error")
        }
    }

    private fun releaseMulticast() {
        try {
            if(multicastLock?.isHeld==true)multicastLock?.release()
        }catch(e:Exception){
            Log.w("TeslaudioVPN","Multicast lock release failed",e)
        }
        multicastLock=null
        getSharedPreferences(PREF, MODE_PRIVATE).edit()
            .putBoolean("multicast_lock",false)
            .apply()
    }

    private fun saveState(message: String) {
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putString("state", message).putLong("updated", System.currentTimeMillis()).apply()
        Log.i("TeslaudioVPN", message)
        sendBroadcast(Intent("it.teslaudio.android.VPN_STATE").setPackage(packageName))
    }

    private fun stopEverything(message: String) {
        running.set(false)
        spotifyDiscovery?.stop()
        spotifyDiscovery=null
        releaseMulticast()
        try { serverSocket?.close() } catch (_: Exception) { }
        serverSocket = null
        try { second?.close() } catch (_: Exception) { }
        try { firstDup?.close() } catch (_: Exception) { }
        try { first?.close() } catch (_: Exception) { }
        first = null; firstDup = null; second = null
        saveState(message)
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onRevoke() {
        stopEverything("Autorizzazione VPN revocata")
        stopSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopEverything("Servizio terminato")
        super.onDestroy()
    }
}
