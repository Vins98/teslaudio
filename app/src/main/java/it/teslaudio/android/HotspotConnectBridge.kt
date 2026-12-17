package it.teslaudio.android
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Bridges the actual Soloist ZeroConf TCP endpoint onto the hotspot Wi-Fi interface. */
class HotspotConnectBridge(private val upstreamPort: Int) : AutoCloseable {
    private val active=AtomicBoolean(false)
    private var ingress:ServerSocket?=null
    private var httpAlias:ServerSocket?=null
    @Volatile private var aliasStatus="non verificato"
    private var receiver:MulticastSocket?=null
    private var mdnsIssue:String?=null
    private var sent=0L
    private var received=0L
    private var address:Inet4Address?=null
    private val host="teslaudio-bridge.local."
    private val alias="teslaudio.local."
    private val service="_spotify-connect._tcp.local."
    private val instance="Teslaudio._spotify-connect._tcp.local."
    val port:Int get()=ingress?.localPort ?: -1
    val ip:String get()=address?.hostAddress ?: "unknown"
    val status:String get()= "Hotspot $ip:$port · mDNS UDP 5353: " +
        (if(receiver!=null) "socket attivo; TX=$sent, RX=$received" else "non disponibile") +
        (mdnsIssue?.let { " · $it" } ?: "") + " · Alias HTTP: $aliasStatus"

    companion object {
        fun findHotspot():Pair<NetworkInterface,Inet4Address>? {
            val interfaces=NetworkInterface.getNetworkInterfaces() ?: return null
            return interfaces.toList().firstNotNullOfOrNull { net ->
                if(!net.isUp || !Regex("^(swlan[0-9]+|ap[0-9]+|softap[0-9]*|wlan[1-9][0-9]*)$").matches(net.name))
                    return@firstNotNullOfOrNull null
                net.inetAddresses.toList().filterIsInstance<Inet4Address>()
                    .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }?.let { net to it }
            }
        }
    }

    fun start():Boolean {
        if(active.get())return true
        return try {
            val (network,addr)=findHotspot() ?: return false
            address=addr
            ingress=ServerSocket().apply {
                reuseAddress=true
                bind(InetSocketAddress(addr,0),16)
            }
            active.set(true)
            thread(isDaemon=true,name="teslaudio-zc-accept") {
                while(active.get()){
                    val client=try{ingress?.accept() ?: break}catch(_:Exception){break}
                    thread(isDaemon=true,name="teslaudio-zc-client"){relay(client)}
                }
            }
            openHttpAlias(addr)
            openMdns(network)
            true
        }catch(e:Exception){
            mdnsIssue="Bridge: ${e.javaClass.simpleName}: ${e.message}"
            close()
            false
        }
    }

    private fun openHttpAlias(addr:Inet4Address) {
        try {
            val socket=ServerSocket().apply {
                reuseAddress=true
                bind(InetSocketAddress(addr,80),16)
            }
            httpAlias=socket
            aliasStatus="porta 80 attiva"
            thread(isDaemon=true,name="teslaudio-http-alias") {
                while(active.get()) {
                    val client=try{socket.accept()}catch(_:Exception){break}
                    client.use {
                        try {
                            it.soTimeout=1500
                            val response="HTTP/1.1 302 Found\r\nLocation: http://6.6.6.6:8080/\r\nCache-Control: no-store\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                            val buf=ByteArray(4096)
                            if(it.getInputStream().read(buf)>0) {
                                it.getOutputStream().write(response.toByteArray(Charsets.US_ASCII))
                                it.getOutputStream().flush()
                            }
                        }catch(_:Exception){}
                    }
                }
            }
        }catch(e:Exception) {
            aliasStatus="porta 80 non disponibile (${e.javaClass.simpleName}); prova :8080"
            Log.i("TeslaudioHotspot",aliasStatus)
        }
    }

    private fun relay(client:Socket){
        client.use { incoming ->
            try {
                Socket().use { upstream ->
                    incoming.soTimeout=20000
                    upstream.connect(InetSocketAddress("127.0.0.1",upstreamPort),2000)
                    upstream.soTimeout=20000
                    val t=thread(isDaemon=true,name="teslaudio-zc-upload") {
                        try { incoming.getInputStream().copyTo(upstream.getOutputStream())
                              upstream.shutdownOutput() }catch(_:Exception){}
                    }
                    try{upstream.getInputStream().copyTo(incoming.getOutputStream())}catch(_:Exception){}
                    t.join(300)
                }
            }catch(e:Exception){Log.d("TeslaudioHotspot","ZeroConf relay ended: ${e.javaClass.simpleName}")}
        }
    }

    private fun openMdns(network:NetworkInterface){
        val group=InetAddress.getByName("224.0.0.251")
        try{
            // RFC 6762: multicast DNS RESPONSES MUST originate from UDP 5353.
            // Use one shared socket for sending and receiving, not an ephemeral
            // sender that compliant DNS-SD browsers discard.
            receiver=MulticastSocket(null).apply {
                reuseAddress=true
                bind(InetSocketAddress(5353))
                networkInterface=network
                timeToLive=255
                joinGroup(InetSocketAddress(group,5353),network)
                soTimeout=1800
            }
            thread(isDaemon=true,name="teslaudio-zc-mdns-receive") {
                val bytes=ByteArray(4096)
                while(active.get()){
                    val packet=DatagramPacket(bytes,bytes.size)
                    try {
                        receiver?.receive(packet) ?: break
                        received++
                        val txt=String(packet.data,packet.offset,packet.length,Charsets.ISO_8859_1).lowercase()
                        if(packet.length>=12 && (packet.data[packet.offset+2].toInt() and 0x80)==0 &&
                            (txt.contains("_spotify-connect") || txt.contains("teslaudio-bridge") || txt.contains("teslaudio"))) announce()
                    }catch(_:SocketTimeoutException){}catch(_:Exception){break}
                }
            }
        }catch(e:Exception){
            mdnsIssue="Impossibile aprire UDP 5353: ${e.javaClass.simpleName}: ${e.message}"
            Log.w("TeslaudioHotspot",mdnsIssue,e)
            try{receiver?.close()}catch(_:Exception){}
            receiver=null
        }
        thread(isDaemon=true,name="teslaudio-zc-mdns-announce") {
            while(active.get()){
                announce()
                try{Thread.sleep(1500)}catch(_:InterruptedException){break}
            }
        }
    }

    private fun name(w:DataOutputStream,n:String){
        n.trimEnd('.').split('.').forEach {
            val b=it.toByteArray(Charsets.UTF_8)
            require(b.size in 1..63)
            w.writeByte(b.size);w.write(b)
        }
        w.writeByte(0)
    }
    private fun encodedName(n:String):ByteArray{
        val out=ByteArrayOutputStream()
        DataOutputStream(out).use {name(it,n)}
        return out.toByteArray()
    }
    private fun packetBytes():ByteArray{
        val addr=address ?: return byteArrayOf()
        val out=ByteArrayOutputStream()
        val w=DataOutputStream(out)
        w.writeShort(0);w.writeShort(0x8400);w.writeShort(0)
        w.writeShort(5);w.writeShort(0);w.writeShort(0)
        fun record(owner:String,type:Int,value:ByteArray,flush:Boolean=false){
            name(w,owner);w.writeShort(type);w.writeShort(1 or (if(flush)0x8000 else 0))
            w.writeInt(120);w.writeShort(value.size);w.write(value)
        }
        record(service,12,encodedName(instance))
        val srv=ByteArrayOutputStream()
        DataOutputStream(srv).use{it.writeShort(0);it.writeShort(0);it.writeShort(port);name(it,host)}
        record(instance,33,srv.toByteArray(),true)
        val txt=ByteArrayOutputStream()
        listOf("CPath=/zc","VERSION=1.0","Stack=SP").forEach {
            val b=it.toByteArray(Charsets.UTF_8);txt.write(b.size);txt.write(b)
        }
        record(instance,16,txt.toByteArray(),true)
        record(host,1,addr.address,true)
        record(alias,1,addr.address,true)
        return out.toByteArray()
    }
    private fun announce(){
        try {
            val data=packetBytes()
            if(data.isNotEmpty()) {
                receiver?.send(DatagramPacket(data,data.size,InetAddress.getByName("224.0.0.251"),5353))
                sent++
            }
        }catch(e:Exception){
            mdnsIssue="Invio mDNS: ${e.javaClass.simpleName}: ${e.message}"
            Log.w("TeslaudioHotspot",mdnsIssue,e)
        }
    }
    override fun close(){
        active.set(false)
        try{ingress?.close()}catch(_:Exception){}
        try{receiver?.close()}catch(_:Exception){}
        try{httpAlias?.close()}catch(_:Exception){}
        httpAlias=null
        ingress=null;receiver=null;address=null
    }
}
