package it.teslaudio.android

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Publishes Soloist's REAL HTTP ZeroConf port, not its WebSocket port.
 * The Python backend verifies /zc?action=getInfo before exposing the port.
 * This only publishes DNS-SD; successful registration does not guarantee
 * tethering downstream announcements or TCP reachability.
 */
class SpotifyDiscovery(private val context: Context) {
    private val manager=context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val main=Handler(Looper.getMainLooper())
    private val active=AtomicBoolean(false)
    private var currentPort:Int?=null
    private var listener:NsdManager.RegistrationListener?=null
    private var registered=false
    private var hotspotBridge:HotspotConnectBridge?=null

    private fun state(message:String) {
        context.getSharedPreferences(TeslaVpnService.PREF,Context.MODE_PRIVATE)
            .edit().putString("spotify_discovery",message).apply()
        Log.i("TeslaudioNsd",message)
    }

    fun start() {
        if(!active.compareAndSet(false,true))return
        state("Ricerca della porta HTTP ZeroConf di Soloist…")
        thread(name="teslaudio-zeroconf-poll",isDaemon=true) {
            while(active.get()) {
                val port=checkBackend()
                main.post {
                    if(!active.get())return@post
                    val hotspot=HotspotConnectBridge.findHotspot()
                    val mustSwitch=port != currentPort ||
                        ((hotspot!=null) != (hotspotBridge!=null))
                    if(mustSwitch) {
                        unregister()
                        hotspotBridge?.close()
                        hotspotBridge=null
                        if(port==null){
                            state("Soloist ZeroConf in attesa: nessuna porta HTTP verificata")
                        }else if(hotspot!=null){
                            val bridge=HotspotConnectBridge(port)
                            if(bridge.start()){
                                hotspotBridge=bridge
                                currentPort=port
                            }else{
                                state("Hotspot: "+bridge.status)
                            }
                        }else{
                            register(port)
                        }
                    }
                    hotspotBridge?.let { bridge ->
                        val summary="Hotspot: "+bridge.status+
                            " · Endpoint di verifica http://"+bridge.ip+":"+bridge.port+"/zc?action=getInfo"
                        val preferences=context.getSharedPreferences(TeslaVpnService.PREF,Context.MODE_PRIVATE)
                        if(preferences.getString("spotify_discovery","") != summary) state(summary)
                    }
                }
                try{Thread.sleep(6000)}catch(_:InterruptedException){break}
            }
        }
    }

    private fun checkBackend():Int? {
        var c:HttpURLConnection?=null
        return try{
            c=(URL("http://127.0.0.1:8080/api/zeroconf").openConnection() as HttpURLConnection).apply{
                connectTimeout=1300
                readTimeout=1300
                useCaches=false
            }
            if(c.responseCode!=200)return null
            val obj=JSONObject(c.inputStream.bufferedReader().use{it.readText()})
            if(obj.optBoolean("ready",false) &&
                obj.optString("path")=="/zc" &&
                obj.optString("service_type")=="_spotify-connect._tcp.") {
                obj.optInt("port",0).takeIf{it in 1024..65535 && it!=9090 && it!=8080}
            }else null
        }catch(_:Exception){null}finally{c?.disconnect()}
    }

    private fun register(port:Int) {
        currentPort=port
        val info=NsdServiceInfo().apply{
            serviceName="Teslaudio"
            serviceType="_spotify-connect._tcp."
            setPort(port)
            setAttribute("CPath","/zc")
            setAttribute("VERSION","1.0")
            setAttribute("Stack","SP")
        }
        val callback=object:NsdManager.RegistrationListener{
            override fun onServiceRegistered(serviceInfo:NsdServiceInfo){
                registered=true
                state("Servizio Spotify Connect pubblicato: ${serviceInfo.serviceName}, TCP $port (mDNS sperimentale)")
            }
            override fun onRegistrationFailed(serviceInfo:NsdServiceInfo,errorCode:Int){
                registered=false
                state("Impossibile pubblicare Spotify Connect: NSD error $errorCode")
                main.post {
                    if(listener===this) {
                        listener=null
                        currentPort=null
                    }
                }
            }
            override fun onServiceUnregistered(serviceInfo:NsdServiceInfo){
                registered=false
                state("Annuncio Spotify Connect ritirato")
            }
            override fun onUnregistrationFailed(serviceInfo:NsdServiceInfo,errorCode:Int){
                state("Errore di rimozione annuncio Spotify: $errorCode")
            }
        }
        listener=callback
        try{
            manager.registerService(info,NsdManager.PROTOCOL_DNS_SD,callback)
            state("Pubblicazione Spotify Connect richiesta: ZeroConf HTTP $port, /zc")
        }catch(e:Exception){
            listener=null
            currentPort=null
            state("Errore DNS-SD: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun unregister(){
        val existing=listener ?: run {currentPort=null;return}
        listener=null
        currentPort=null
        registered=false
        try{manager.unregisterService(existing)}
        catch(e:Exception){Log.w("TeslaudioNsd","Unregister failed",e)}
    }

    fun stop(){
        active.set(false)
        main.post {
            hotspotBridge?.close()
            hotspotBridge=null
            unregister()
            state("Discovery Spotify Connect disattivata")
        }
    }
}
