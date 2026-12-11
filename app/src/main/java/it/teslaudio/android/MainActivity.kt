package it.teslaudio.android

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TetheringManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class MainActivity: Activity() {
    private val accent=Color.rgb(30,215,96)
    private val bg=Color.rgb(10,12,16)
    private val panel=Color.rgb(24,28,34)
    private val muted=Color.rgb(153,162,174)
    private val handler=Handler(Looper.getMainLooper())
    private val pool=Executors.newSingleThreadExecutor()
    private lateinit var vault:Secrets
    private lateinit var prefs:android.content.SharedPreferences
    private lateinit var status:TextView
    private lateinit var message:TextView
    private lateinit var start:Button
    private lateinit var stop:Button
    private lateinit var installLabel:TextView
    private lateinit var networkLabel:TextView
    private lateinit var termuxLabel:TextView
    private lateinit var optionalWarning:TextView
    private lateinit var keyField:EditText
    private lateinit var clientField:EditText
    private lateinit var repoField:EditText
    private var running=false
    private var startupQueued=false
    private var tetherWifi=false
    private var pendingStartup=false
    private var vpnConsentGranted=false
    private var previousResultAt=0L
    private val ticker=object:Runnable {
        override fun run() { refresh();handler.postDelayed(this,1800) }
    }
    private fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
    private fun rounded(color:Int,r:Int=18)=GradientDrawable().apply { setColor(color);cornerRadius=dp(r).toFloat() }
    private fun label(text:String,size:Float=15f,color:Int=Color.WHITE,bold:Boolean=false)=TextView(this).apply {
        this.text=text;textSize=size;setTextColor(color);includeFontPadding=false
        if(bold)setTypeface(null,Typeface.BOLD)
    }
    private fun vertical():LinearLayout=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL}
    private fun gap(parent:LinearLayout,n:Int) { parent.addView(View(this), LinearLayout.LayoutParams(1,dp(n))) }
    private fun card():LinearLayout=vertical().apply {
        setPadding(dp(20),dp(20),dp(20),dp(20));background=rounded(panel)
        layoutParams=LinearLayout.LayoutParams(-1,-2).also{it.bottomMargin=dp(12)}
    }
    private fun button(text:String,primary:Boolean=false)=Button(this).apply {
        this.text=text;textSize=14f;isAllCaps=false;setTextColor(if(primary)Color.BLACK else Color.WHITE)
        background=rounded(if(primary)accent else Color.rgb(45,50,59),14)
        minHeight=dp(52);setPadding(dp(12),0,dp(12),0)
    }
    private fun textField(hint:String,password:Boolean=false)=EditText(this).apply {
        setTextColor(Color.WHITE);setHintTextColor(muted);setSingleLine(true);textSize=15f
        this.hint=hint;setPadding(dp(14),0,dp(14),0)
        background=rounded(Color.rgb(38,43,51),12)
        minHeight=dp(51)
        inputType=if(password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
    }
    private fun addLink(parent:LinearLayout,text:String,url:String) {
        val v=label(text,13f,accent,true).apply {
            setPadding(0,dp(8),0,dp(8));setOnClickListener{openUrl(url)}
        };parent.addView(v)
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor=bg;window.navigationBarColor=bg
        vault=Secrets(this);prefs=getSharedPreferences("settings",MODE_PRIVATE)
        val outer=vertical().apply {setBackgroundColor(bg);setPadding(dp(22),dp(26),dp(22),dp(26))}
        val header=LinearLayout(this).apply {orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
        val img=ImageView(this).apply {setImageResource(it.teslaudio.android.R.mipmap.ic_launcher);scaleType=ImageView.ScaleType.FIT_CENTER}
        header.addView(img,LinearLayout.LayoutParams(dp(64),dp(64)))
        val brand=vertical().apply {setPadding(dp(12),0,0,0)}
        brand.addView(label("TESLAUDIO",23f,Color.WHITE,true))
        brand.addView(label("YOUR MUSIC. YOUR DRIVE.",10f,muted,true))
        header.addView(brand)
        outer.addView(header)
        gap(outer,27)
        status=label("Pronto a configurare",27f,Color.WHITE,true)
        outer.addView(status)
        gap(outer,9)
        message=label("Streaming lossless dal tuo Samsung alla Tesla.",14f,muted)
        outer.addView(message)
        gap(outer,22)
        val connection=card()
        connection.addView(label("CONNESSIONE",12f,accent,true));gap(connection,14)
        termuxLabel=label("Termux · Verifica in corso",14f)
        networkLabel=label("Wi-Fi / hotspot · Verifica in corso",14f)
        installLabel=label("Backend · Da installare",14f)
        connection.addView(termuxLabel);gap(connection,11)
        connection.addView(networkLabel);gap(connection,11)
        connection.addView(installLabel)
        gap(connection,16)
        val networkButtons=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
        val wifiSettings=button("Apri rete Wi-Fi")
        val hotspotSettings=button("Apri hotspot")
        networkButtons.addView(wifiSettings,LinearLayout.LayoutParams(0,dp(48),1f).apply{rightMargin=dp(6)})
        networkButtons.addView(hotspotSettings,LinearLayout.LayoutParams(0,dp(48),1f).apply{leftMargin=dp(6)})
        wifiSettings.setOnClickListener{startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))}
        hotspotSettings.setOnClickListener{
            try{startActivity(Intent("android.settings.TETHER_SETTINGS"))}
            catch(_:Exception){startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS))}
        }
        connection.addView(networkButtons)
        outer.addView(connection)
        val credentials=card()
        credentials.addView(label("CREDENZIALI SPOTIFY",12f,accent,true));gap(credentials,13)
        val keyRow=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        keyRow.addView(label("Soloist API key",15f,Color.WHITE,true),LinearLayout.LayoutParams(0,-2,1f))
        val infoSoloist=button("ⓘ")
        keyRow.addView(infoSoloist,LinearLayout.LayoutParams(dp(54),dp(43)))
        credentials.addView(keyRow)
        keyField=textField("Inserisci la Soloist API Key",true).apply{setText(vault.read("soloist"))}
        credentials.addView(keyField);gap(credentials,15)
        val clientRow=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        clientRow.addView(label("Spotify Client ID · opzionale",15f,Color.WHITE,true),LinearLayout.LayoutParams(0,-2,1f))
        val infoClient=button("ⓘ")
        clientRow.addView(infoClient,LinearLayout.LayoutParams(dp(54),dp(43)))
        credentials.addView(clientRow)
        clientField=textField("Abilita playlist, libreria e ricerca").apply{setText(vault.read("client"))}
        credentials.addView(clientField);gap(credentials,13)
        optionalWarning=label("Per playlist, preferiti, album e ricerca imposta anche Spotify Client ID.",12f,Color.rgb(236,190,103))
        credentials.addView(optionalWarning)
        gap(credentials,12)
        val save=button("Salva credenziali")
        credentials.addView(save)
        save.setOnClickListener { saveCredentials();refresh() }
        infoSoloist.setOnClickListener{showInfo("Soloist API Key",
            "1. Accedi con Spotify Premium al portale Spotify for Developers.\n2. Apri Soloist API Key.\n3. Genera la chiave e incollala qui.\n\nLa chiave viene cifrata localmente sul telefono.",
            "https://developer.spotify.com/dashboard/soloist")}
        infoClient.setOnClickListener{showInfo("Spotify Client ID",
            "1. Apri Spotify Developer Dashboard.\n2. Crea un'app e copia il Client ID (non il Client Secret).\n3. Aggiungi questo Redirect URI: http://127.0.0.1:8080/auth/spotify/callback\n4. Collega l'account dal browser del Samsung, non dalla Tesla.",
            "https://developer.spotify.com/dashboard")}
        outer.addView(credentials)
        val configuration=card()
        configuration.addView(label("REPOSITORY · AGGIORNAMENTI",12f,accent,true));gap(configuration,11)
        configuration.addView(label("Inserisci l'indirizzo del repository GitHub pubblico con il codice Teslaudio.",13f,muted))
        gap(configuration,12)
        repoField=textField("https://github.com/utente/teslaudio.git").apply{setText(prefs.getString("repo",""))}
        configuration.addView(repoField)
        gap(configuration,11)
        configuration.addView(label("Al primo avvio viene clonato; in seguito gli aggiornamenti vengono verificati automaticamente.",12f,muted))
        outer.addView(configuration)
        val control=card()
        control.addView(label("CONTROLLO",12f,accent,true));gap(control,12)
        start=button("Avvia Teslaudio",true)
        stop=button("Arresta Teslaudio")
        control.addView(start,LinearLayout.LayoutParams(-1,dp(58)))
        gap(control,11)
        control.addView(stop,LinearLayout.LayoutParams(-1,dp(54)))
        gap(control,12)
        val address=label("TESLA · http://6.6.6.6:8080",15f,Color.WHITE,true)
        control.addView(address)
        val copy=button("Copia indirizzo")
        control.addView(copy)
        copy.setOnClickListener{
            (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(
                android.content.ClipData.newPlainText("Teslaudio", "http://6.6.6.6:8080"))
            toast("Indirizzo copiato")
        }
        start.setOnClickListener{onStart()}
        stop.setOnClickListener{onStop()}
        outer.addView(control)
        val setup=card()
        setup.addView(label("PRIMA CONFIGURAZIONE DI TERMUX",12f,accent,true));gap(setup,11)
        setup.addView(label("Apri Termux almeno una volta ed esegui:\n\nmkdir -p ~/.termux\necho 'allow-external-apps=true' >> ~/.termux/termux.properties\n\nPoi autorizza Teslaudio nelle impostazioni Android → App → Teslaudio → Permessi aggiuntivi → Esegui comandi in Termux.",13f,Color.WHITE))
        addLink(setup,"Installa Termux · F-Droid","https://f-droid.org/packages/com.termux/")
        addLink(setup,"Scarica Termux · GitHub","https://github.com/termux/termux-app/releases")
        addLink(setup,"Termux · Google Play","https://play.google.com/store/apps/details?id=com.termux")
        outer.addView(setup)
        gap(outer,15)
        outer.addView(label("Rootless • Nessun dominio • Solo rete locale",12f,muted))
        setContentView(ScrollView(this).apply{fillViewport=true;addView(outer)})
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),200)
        if(Build.VERSION.SDK_INT>=30) {
            try {
                val tether=getSystemService(TetheringManager::class.java)
                tether.registerTetheringEventCallback(mainExecutor, object:TetheringManager.TetheringEventCallback() {
                    override fun onTetheredInterfacesChanged(interfaces:Set<TetheringManager.TetheringInterface>) {
                        tetherWifi=interfaces.any { it.type == TetheringManager.TETHERING_WIFI }
                        updateNetwork()
                    }
                })
            }catch(_:Exception){}
        }
    }
    private fun showInfo(title:String,body:String,url:String) {
        android.app.AlertDialog.Builder(this).setTitle(title).setMessage(body)
            .setPositiveButton("Apri guida"){_,_->openUrl(url)}.setNegativeButton("Chiudi",null).show()
    }
    private fun openUrl(url:String) {startActivity(Intent(Intent.ACTION_VIEW,android.net.Uri.parse(url)))}
    private fun toast(text:String)=Toast.makeText(this,text,Toast.LENGTH_LONG).show()
    private fun saveCredentials() {
        vault.save("soloist",keyField.text.toString().trim())
        vault.save("client",clientField.text.toString().trim())
        prefs.edit().putString("repo",repoField.text.toString().trim()).apply()
        toast("Configurazione salvata")
    }
    private fun hasWifi():Boolean {
        val cm=getSystemService(ConnectivityManager::class.java)
        return cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)==true }
    }
    private fun hotspotInterfaceVisible():Boolean = try {
        java.net.NetworkInterface.getNetworkInterfaces().toList().any { iface ->
            iface.isUp && Regex("^(ap[0-9]+|swlan[0-9]+|softap[0-9]*|wlan[1-9][0-9]*)$")
                .matches(iface.name) && iface.inetAddresses.toList().any { it is java.net.Inet4Address }
        }
    } catch(_:Exception){false}
    private fun hasNetwork()=hasWifi() || tetherWifi || hotspotInterfaceVisible()
    private fun updateNetwork() {
        networkLabel.text=if(hasNetwork())"● Wi-Fi / hotspot · Rete disponibile" else "○ Wi-Fi / hotspot · Non rilevato"
        networkLabel.setTextColor(if(hasNetwork())accent else muted)
    }
    private fun refresh() {
        val installed=TermuxBridge.installed(this)
        termuxLabel.text=if(installed)"● Termux · Installato" else "○ Termux · Da installare"
        termuxLabel.setTextColor(if(installed)accent else muted)
        optionalWarning.visibility=if(vault.read("client").isBlank())View.VISIBLE else View.GONE
        updateNetwork()
        val install=prefs.getBoolean("installed",false)
        installLabel.text=if(install)"● Backend · Configurato" else "○ Backend · Prima installazione necessaria"
        installLabel.setTextColor(if(install)accent else muted)
        val result=getSharedPreferences("execution",MODE_PRIVATE)
        val at=result.getLong("at",0)
        if(at>previousResultAt) {
            previousResultAt=at
            if(result.getString("kind","")=="install") {
                val exit=result.getInt("exit",-999)
                if(exit==0) {
                    prefs.edit().putBoolean("installed",true).apply()
                    if(pendingStartup){pendingStartup=false;startServices()}
                } else {
                    pendingStartup=false
                    status.text="Installazione non riuscita"
                    message.text="Termux: ${result.getString("detail","")?.takeLast(250)}"
                }
            }
        }
        pool.execute {
            val healthy=try {
                val c=URL("http://127.0.0.1:8080/health").openConnection() as HttpURLConnection
                c.connectTimeout=850;c.readTimeout=850
                val ok=c.responseCode==200
                c.disconnect();ok
            }catch (_:Exception){false}
            handler.post {
                running=healthy
                if(healthy){status.text="Teslaudio è in esecuzione";status.setTextColor(accent);message.text="Apri http://6.6.6.6:8080 sul display Tesla."}
                else if(!startupQueued && !pendingStartup) {status.setTextColor(Color.WHITE);status.text="Teslaudio non attivo"}
                start.isEnabled=!startupQueued && !pendingStartup && !healthy
                stop.isEnabled=healthy || startupQueued
            }
        }
    }
    private fun onStart() {
        saveCredentials()
        if(!TermuxBridge.installed(this)){status.text="Installa prima Termux";return}
        if(vault.read("soloist").isBlank()){status.text="Soloist API Key obbligatoria";return}
        if(!hasNetwork()){status.text="Attiva Wi-Fi o hotspot";message.text="Samsung e Tesla devono essere sulla stessa rete.";return}
        val repo=prefs.getString("repo","")?:""
        if(!repo.matches(Regex("https://github\\.com/[A-Za-z0-9._-]+/[A-Za-z0-9._-]+(?:\\.git)?"))) {
            status.text="Configura il repository GitHub";return
        }
        if(checkSelfPermission("com.termux.permission.RUN_COMMAND")!=PackageManager.PERMISSION_GRANTED) {
            try{requestPermissions(arrayOf("com.termux.permission.RUN_COMMAND"),201)}catch(_:Exception){}
            status.text="Autorizza il permesso Termux e riprova";return
        }
        val consent=VpnService.prepare(this)
        if(consent!=null) { startActivityForResult(consent,100);return }
        beginInstall()
    }
    @Deprecated("VPN system consent")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==100 && resultCode==RESULT_OK)beginInstall()
    }
    private fun beginInstall() {
        status.text="Preparazione Teslaudio…"
        message.text="Termux sta verificando o installando Debian, Soloist e le dipendenze."
        pendingStartup=true
        try {
            TermuxBridge.execute(this,TermuxBridge.bootstrap(prefs.getString("repo","")!!,
                vault.read("soloist"),vault.read("client")),"install")
        }catch(e:Exception) {
            pendingStartup=false;status.text="Errore avvio Termux";message.text=e.message?:"Controlla i permessi Termux"
        }
    }
    private fun startServices() {
        try {
            TermuxBridge.execute(this,TermuxBridge.launch(),"run")
            val vpn=Intent(this,TeslaVpnService::class.java).apply{action=TeslaVpnService.ACTION_START}
            startForegroundService(vpn)
            startupQueued=true
            status.text="Avvio dei servizi…"
            message.text="Attendo che il backend Python risponda su /health."
            handler.postDelayed({startupQueued=false},15000)
        }catch(e:Exception){startupQueued=false;status.text="Avvio non riuscito";message.text=e.message?:"Errore"}
    }
    private fun onStop() {
        try {TermuxBridge.execute(this,TermuxBridge.shutdown(),"stop")}
        catch(e:Exception){message.text="Errore Termux: ${e.message}"}
        startService(Intent(this,TeslaVpnService::class.java).apply{action=TeslaVpnService.ACTION_STOP})
        startupQueued=false;pendingStartup=false
        status.text="Arresto richiesto…"
        message.text="In attesa della chiusura del backend."
    }
    override fun onResume() {super.onResume();handler.post(ticker)}
    override fun onPause() {handler.removeCallbacks(ticker);super.onPause()}
    override fun onDestroy() {pool.shutdownNow();super.onDestroy()}
}
