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
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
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
    companion object {
        const val REPO_URL = "https://github.com/Vins98/teslaudio.git"
        const val TESLA_URL = "http://6.6.6.6:8080"
        const val ACTION_CONFIRM_STOP = "it.teslaudio.android.CONFIRM_STOP"
        const val ACTION_AUTOMATION_START = "it.teslaudio.android.action.START"
        const val ACTION_AUTOMATION_STOP = "it.teslaudio.android.action.STOP"
    }
    private val accent=Color.rgb(30,215,96)
    private val bg=Color.rgb(10,12,16)
    private val panel=Color.rgb(24,28,34)
    private val muted=Color.rgb(153,162,174)
    private val handler=Handler(Looper.getMainLooper())
    private val pool=Executors.newSingleThreadExecutor()
    private lateinit var vault:Secrets
    private lateinit var prefs:android.content.SharedPreferences
    private val startupPrefs by lazy { getSharedPreferences("startup_runtime",MODE_PRIVATE) }
    private var startRequestId=""
    private lateinit var status:TextView
    private lateinit var message:TextView
    private lateinit var start:Button
    private lateinit var stop:Button
    private lateinit var soloistUpdateLabel:TextView
    private lateinit var installLabel:TextView
    private lateinit var progressPanel:LinearLayout
    private lateinit var progressSpinner:ProgressBar
    private lateinit var progressStage:TextView
    private lateinit var progressOutput:TextView
    private val progressLines=ArrayDeque<String>()
    private lateinit var networkLabel:TextView
    private lateinit var discoveryLabel:TextView
    private lateinit var termuxLabel:TextView
    private lateinit var optionalWarning:TextView
    private lateinit var homeClientWarning:TextView
    private lateinit var keyField:EditText
    private lateinit var clientField:EditText
    private lateinit var homePage:LinearLayout
    private lateinit var settingsPage:LinearLayout
    private lateinit var termuxPage:LinearLayout
    private lateinit var homeTab:Button
    private lateinit var settingsTab:Button
    private lateinit var termuxTab:Button
    private lateinit var termuxPermissionHint:TextView
    private var allowAutomationsToggle:CheckBox?=null
    private var selectedPage=0
    private val termuxSetupCommand = """
        mkdir -p ~/.termux
        touch ~/.termux/termux.properties
        sed -i '/^allow-external-apps=/d' ~/.termux/termux.properties
        printf '%s\n' 'allow-external-apps=true' >> ~/.termux/termux.properties
    """.trimIndent()
    private var lastError: String? = null
    private enum class BackendPhase { STOPPED, STARTING, RUNNING, STOPPING }
    private var phase=BackendPhase.STOPPED
    private var stopAcknowledged=false
    private var stopStartedAt=0L
    private var stopCommandDetail=""
    private var pendingTermuxStart=false
    private var batteryPromptedForStart=false
    private var batterySettingsPending=false
    private var pendingAutomationStop=false
    private var running=false
    private var consecutiveHealthFailures=0
    private var startupQueued=false
    private var pendingStartup=false
    private var vpnConsentGranted=false
    private var previousResultAt=0L
    private var installStartAt=0L
    private var installTimeoutShown=false
    private var serviceStartAt=0L
    private var startupTimeoutShown=false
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
        val pendingStage=startupPrefs.getString("stage","").orEmpty()
        val previousDefault=if(pendingStage.isNotEmpty()) 0L
            else getSharedPreferences("execution",MODE_PRIVATE).getLong("at",0L)
        previousResultAt=startupPrefs.getLong("last_handled_at",previousDefault)
        val outer=vertical().apply {setBackgroundColor(bg);setPadding(dp(22),dp(26),dp(22),dp(26))}
        val header=LinearLayout(this).apply {orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
        val img=ImageView(this).apply {setImageResource(it.teslaudio.android.R.mipmap.ic_launcher);scaleType=ImageView.ScaleType.FIT_CENTER}
        header.addView(img,LinearLayout.LayoutParams(dp(64),dp(64)))
        val brand=vertical().apply {setPadding(dp(12),0,0,0)}
        brand.addView(label("TESLAUDIO",23f,Color.WHITE,true))
        brand.addView(label("YOUR MUSIC. YOUR DRIVE.",10f,muted,true))
        header.addView(brand)
        outer.addView(header)
        gap(outer,22)
        val tabs=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL }
        homeTab=button("Home")
        settingsTab=button("⚙ Impostazioni")
        termuxTab=button("Termux")
        tabs.addView(homeTab, LinearLayout.LayoutParams(0,dp(45),1f).apply{rightMargin=dp(4)})
        tabs.addView(settingsTab, LinearLayout.LayoutParams(0,dp(45),1.4f).apply{leftMargin=dp(4);rightMargin=dp(4)})
        tabs.addView(termuxTab, LinearLayout.LayoutParams(0,dp(45),1f).apply{leftMargin=dp(4)})
        outer.addView(tabs)
        gap(outer,24)
        homePage=vertical()
        settingsPage=vertical()
        termuxPage=vertical()
        outer.addView(homePage)
        outer.addView(settingsPage)
        outer.addView(termuxPage)
        homeTab.setOnClickListener{showPage(0)}
        settingsTab.setOnClickListener{showPage(1)}
        termuxTab.setOnClickListener{showPage(2)}
        status=label("Pronto a configurare",27f,Color.WHITE,true)
        homePage.addView(status)
        gap(homePage,9)
        message=label("Streaming lossless dal tuo Samsung alla Tesla.",14f,muted)
        homePage.addView(message)
        gap(homePage,22)
        val connection=card()
        connection.addView(label("CONNESSIONE",12f,accent,true));gap(connection,14)
        termuxLabel=label("Termux · Verifica in corso",14f)
        networkLabel=label("Wi-Fi / hotspot · Verifica in corso",14f)
        discoveryLabel=label("Spotify Connect · Discovery in attesa",13f,muted)
        installLabel=label("Backend · Da installare",14f)
        connection.addView(termuxLabel);gap(connection,11)
        connection.addView(networkLabel);gap(connection,11)
        connection.addView(installLabel);gap(connection,11)
        connection.addView(discoveryLabel)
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
        homePage.addView(connection)
        progressPanel=card()
        progressPanel.addView(label("INSTALLAZIONE · ATTIVITÀ",12f,accent,true))
        gap(progressPanel,12)
        val progressRow=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
        progressSpinner=ProgressBar(this).apply{isIndeterminate=true}
        progressRow.addView(progressSpinner,LinearLayout.LayoutParams(dp(26),dp(26)))
        progressStage=label("Preparazione…",14f,Color.WHITE,true).apply{setPadding(dp(13),0,0,0)}
        progressRow.addView(progressStage,LinearLayout.LayoutParams(0,-2,1f))
        progressPanel.addView(progressRow)
        gap(progressPanel,12)
        progressOutput=label("",12f,muted).apply{
            typeface=Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(dp(12),dp(12),dp(12),dp(12))
            background=rounded(Color.rgb(13,16,20),10)
        }
        progressPanel.addView(progressOutput)
        gap(progressPanel,8)
        progressPanel.addView(label("Le fasi possono durare diversi minuti. I log qui mostrano gli eventi d'installazione; Termux può continuare a lavorare in background.",12f,muted))
        progressPanel.visibility=View.GONE
        homePage.addView(progressPanel)
        homeClientWarning=label("ⓘ Spotify Client ID non configurato. Apri Impostazioni per abilitare playlist, libreria e ricerca.",12f,Color.rgb(236,190,103)).apply {
            setPadding(dp(13),dp(13),dp(13),dp(13))
            background=rounded(Color.rgb(38,39,34),12)
            setOnClickListener{showPage(1)}
        }
        homePage.addView(homeClientWarning)
        gap(homePage,12)
        settingsPage.addView(label("Impostazioni",26f,Color.WHITE,true))
        gap(settingsPage,8)
        settingsPage.addView(label("Gestisci le credenziali Spotify e i permessi di integrazione.",13f,muted))
        gap(settingsPage,20)
        val credentials=card()
        credentials.addView(label("CREDENZIALI SPOTIFY",12f,accent,true));gap(credentials,13)
        val keyRow=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        keyRow.addView(label("Soloist API key",15f,Color.WHITE,true),LinearLayout.LayoutParams(0,-2,1f))
        val infoSoloist=button("ⓘ")
        keyRow.addView(infoSoloist,LinearLayout.LayoutParams(dp(54),dp(43)))
        credentials.addView(keyRow)
        gap(credentials,10)
        keyField=textField("Inserisci la Soloist API Key",true).apply{setText(vault.read("soloist"))}
        credentials.addView(keyField);gap(credentials,19)
        val clientRow=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        clientRow.addView(label("Spotify Client ID · opzionale",15f,Color.WHITE,true),LinearLayout.LayoutParams(0,-2,1f))
        val infoClient=button("ⓘ")
        clientRow.addView(infoClient,LinearLayout.LayoutParams(dp(54),dp(43)))
        credentials.addView(clientRow)
        gap(credentials,10)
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
        settingsPage.addView(credentials)
        val repositoryInfo=card()
        repositoryInfo.addView(label("CODICE TESLAUDIO",12f,accent,true))
        gap(repositoryInfo,9)
        repositoryInfo.addView(label("Repository ufficiale · Vins98/teslaudio",14f,Color.WHITE,true))
        gap(repositoryInfo,5)
        repositoryInfo.addView(label("Teslaudio verifica automaticamente gli aggiornamenti del backend e del frontend ad ogni avvio. Se GitHub non è disponibile, usa la versione locale. Ripara installazione resta disponibile per interventi manuali.",12f,muted))
        gap(repositoryInfo,12)
        val repairButton=button("Ripara / aggiorna installazione")
        repositoryInfo.addView(repairButton)
        repairButton.setOnClickListener {
            if(phase!=BackendPhase.STOPPED) {
                toast("Arresta Teslaudio prima di eseguire la riparazione.")
            }else{
                android.app.AlertDialog.Builder(this)
                    .setTitle("Riparare Teslaudio?")
                    .setMessage("Il prossimo avvio riconfigurerà Debian, verificherà le dipendenze e aggiornerà il codice. Le credenziali e la distribuzione Debian esistente non verranno cancellate.")
                    .setPositiveButton("Ripara"){_,_->
                        prefs.edit().putBoolean("installed",false).apply()
                        showPage(0)
                        startTeslaudio()
                    }
                    .setNegativeButton("Annulla",null)
                    .show()
            }
        }
        settingsPage.addView(repositoryInfo)
        val soloistInfo=card()
        soloistInfo.addView(label("AGGIORNAMENTI SOLOIST",12f,accent,true))
        gap(soloistInfo,9)
        soloistUpdateLabel=label("Stato disponibile quando Teslaudio è attivo.",13f,muted)
        soloistInfo.addView(soloistUpdateLabel)
        settingsPage.addView(soloistInfo)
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
        start.setOnClickListener{startTeslaudio()}
        stop.setOnClickListener{stopTeslaudio()}
        updateControlButtons()
        homePage.addView(control)
        val permissionInfo=card()
        permissionInfo.addView(label("PERMESSI E AMBIENTE",12f,accent,true))
        gap(permissionInfo,10)
        termuxPermissionHint=label("Termux · Controllo autorizzazioni",13f,muted)
        permissionInfo.addView(termuxPermissionHint)
        gap(permissionInfo,11)
        val openTermuxGuide=button("Apri guida Termux")
        permissionInfo.addView(openTermuxGuide)
        openTermuxGuide.setOnClickListener{showPage(2)}
        gap(permissionInfo,10)
        val requestTermuxPermission=button("Richiedi permesso Termux (fallback)")
        permissionInfo.addView(requestTermuxPermission)
        requestTermuxPermission.setOnClickListener{requestTermuxPermission()}
        gap(permissionInfo,10)
        val batterySettingsButton=button("Gestisci ottimizzazione batteria")
        permissionInfo.addView(batterySettingsButton)
        batterySettingsButton.setOnClickListener{showBatteryDialog(false)}
        settingsPage.addView(permissionInfo)
        val automationCard=card()
        automationCard.addView(label("AUTOMAZIONI",12f,accent,true))
        gap(automationCard,12)
        automationCard.addView(label("Scorciatoie launcher, Tasker e Routine Samsung",14f,Color.WHITE,true))
        gap(automationCard,8)
        automationCard.addView(label("Consenti alle app esterne di avviare e arrestare Teslaudio senza ulteriori conferme dopo la configurazione iniziale. Qualsiasi app in grado di inviare questi intent espliciti potrà controllare Teslaudio.",12f,muted))
        gap(automationCard,10)
        val allowAutomations=CheckBox(this).apply{
            text="Abilita comandi esterni"
            setTextColor(Color.WHITE)
            isChecked=prefs.getBoolean("automation_enabled",false)
        }
        allowAutomationsToggle=allowAutomations
        automationCard.addView(allowAutomations)
        allowAutomations.setOnCheckedChangeListener{_,checked->
            prefs.edit().putBoolean("automation_enabled",checked).apply()
            toast(if(checked)"Automazioni abilitate" else "Automazioni disabilitate")
        }
        settingsPage.addView(automationCard)

        termuxPage.addView(label("Configura Termux",25f,Color.WHITE,true))
        gap(termuxPage,10)
        termuxPage.addView(label("Questi passaggi servono una sola volta per consentire a Teslaudio di avviare Debian da Android.",13f,muted))
        gap(termuxPage,18)
        val setup=card()
        setup.addView(label("1 · ABILITA I COMANDI ESTERNI",12f,accent,true))
        gap(setup,12)
        setup.addView(label("Apri Termux, copia il comando seguente, incollalo nel terminale e premi Invio:",13f,Color.WHITE))
        gap(setup,10)
        val commandPreview=label(termuxSetupCommand,12f,Color.WHITE).apply {
            typeface=Typeface.MONOSPACE
            setPadding(dp(13),dp(13),dp(13),dp(13))
            background=rounded(Color.rgb(38,43,51),12)
            setTextIsSelectable(true)
        }
        setup.addView(commandPreview)
        gap(setup,11)
        val copyCommand=button("⧉ Copia comando Termux",true)
        setup.addView(copyCommand)
        copyCommand.setOnClickListener{copyText("Configurazione Termux",termuxSetupCommand)}
        gap(setup,13)
        setup.addView(label("2 · AUTORIZZA TESLAUDIO",12f,accent,true))
        gap(setup,9)
        setup.addView(label("Apri Impostazioni Android → App → Teslaudio → Permessi aggiuntivi → Esegui comandi nell'ambiente Termux. Concedi il permesso e torna all'app. Se hai appena cambiato termux.properties, riavvia Termux.",13f,Color.WHITE))
        gap(setup,11)
        gap(setup,14)
        setup.addView(label("SCARICA TERMUX",12f,accent,true))
        gap(setup,8)
        addLink(setup,"Termux · F-Droid","https://f-droid.org/packages/com.termux/")
        addLink(setup,"Termux · GitHub","https://github.com/termux/termux-app/releases")
        addLink(setup,"Termux · Google Play","https://play.google.com/store/apps/details?id=com.termux")
        termuxPage.addView(setup)
        gap(termuxPage,16)
        termuxPage.addView(label("Rootless • Nessun dominio • Solo rete locale",12f,muted))
        showPage(0)
        setContentView(ScrollView(this).apply{isFillViewport=true;addView(outer)})
        restorePendingStart(savedInstanceState)
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),200)
        handler.post { handleLaunchAction(intent) }
    }
    private fun saveStartupStage(stage:String,requestId:String,startedAt:Long) {
        startRequestId=requestId
        startupPrefs.edit()
            .putString("stage",stage)
            .putString("request_id",requestId)
            .putLong("started_at",startedAt)
            .commit()
    }

    private fun clearStartupStage() {
        startupPrefs.edit()
            .remove("stage").remove("request_id").remove("started_at")
            .apply()
    }

    private fun restorePendingStart(savedInstanceState:Bundle?) {
        pendingTermuxStart=savedInstanceState?.getBoolean("pending_termux_start") ?: false
        batterySettingsPending=savedInstanceState?.getBoolean("pending_battery") ?: false
        batteryPromptedForStart=savedInstanceState?.getBoolean("battery_prompted") ?: false
        val savedStop=startupPrefs.getLong("stop_started_at",0L)
        if(savedStop>0L && startupPrefs.getString("stop_id","").orEmpty().isNotBlank()) {
            stopStartedAt=savedStop
            stopAcknowledged=startupPrefs.getBoolean("stop_ack",false)
            stopCommandDetail=startupPrefs.getString("stop_detail","").orEmpty()
            setPhase(BackendPhase.STOPPING)
            status.text="Arresto Teslaudio…"
            message.text="Ripristino la verifica dell'arresto."
            return
        }
        val stage=startupPrefs.getString("stage","").orEmpty()
        val started=startupPrefs.getLong("started_at",0L)
        val age=System.currentTimeMillis()-started
        if(stage.isEmpty()) {
            if(pendingTermuxStart || batterySettingsPending) setPhase(BackendPhase.STARTING)
            return
        }
        // Keep the command identity across Activity recreation, but never
        // hold the UI in an ancient STARTING state after a process was killed.
        val maxAge=4*60*60*1000L
        if(started<=0L || age<0L || age>maxAge) {
            clearStartupStage()
            TeslaProgressRuntime.close()
            return
        }
        startRequestId=startupPrefs.getString("request_id","").orEmpty()
        setPhase(BackendPhase.STARTING)
        if(stage=="install") {
            pendingStartup=true
            installStartAt=started
            progressPanel.visibility=View.VISIBLE
            progressStage.text="Installazione in corso in Termux…"
            progressLines.clear()
            startupPrefs.getString("install_progress","").orEmpty().lines().filter{it.isNotBlank()}.takeLast(60).forEach{progressLines.addLast(it)}
            progressOutput.text=progressLines.joinToString("\n").ifBlank{"Installazione recuperata dopo la riapertura dell’app."}
            progressSpinner.visibility=View.VISIBLE
            status.text="Preparazione Teslaudio…"
            message.text="Attendo la conclusione della configurazione Termux."
        }else if(stage=="run") {
            startupQueued=true
            serviceStartAt=started
            status.text="Avvio servizi in corso…"
            message.text="Attendo il backend e verifico la risposta HTTP."
        }
    }

    override fun onSaveInstanceState(outState:Bundle) {
        outState.putBoolean("pending_termux_start",pendingTermuxStart)
        outState.putBoolean("pending_battery",batterySettingsPending)
        outState.putBoolean("battery_prompted",batteryPromptedForStart)
        super.onSaveInstanceState(outState)
    }

    private fun hasTermuxPermission():Boolean =
        checkSelfPermission("com.termux.permission.RUN_COMMAND")==PackageManager.PERMISSION_GRANTED

    private fun showPage(page:Int) {
        selectedPage=page
        homePage.visibility=if(page==0)View.VISIBLE else View.GONE
        settingsPage.visibility=if(page==1)View.VISIBLE else View.GONE
        termuxPage.visibility=if(page==2)View.VISIBLE else View.GONE
        for((index,tab) in listOf(homeTab,settingsTab,termuxTab).withIndex()){
            val active=index==page
            tab.setTextColor(if(active)Color.BLACK else Color.WHITE)
            tab.background=rounded(if(active)accent else Color.rgb(45,50,59),14)
        }
    }

    private fun copyText(description:String, value:String) {
        val clipboard=getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText(description,value))
        toast("Copiato negli appunti")
    }

    private fun requestTermuxPermission(){
        if(!TermuxBridge.installed(this)){
            showError("Termux non installato","Installa Termux usando uno dei collegamenti in questa pagina, poi aprilo almeno una volta.")
            return
        }
        if(hasTermuxPermission()){
            toast("Permesso RUN_COMMAND già concesso")
            refreshTermuxNavigation()
            return
        }
        requestPermissions(arrayOf("com.termux.permission.RUN_COMMAND"),201)
    }

    private fun refreshTermuxNavigation(){
        val granted=hasTermuxPermission()
        termuxTab.visibility=if(granted)View.GONE else View.VISIBLE
        termuxPermissionHint.text=if(granted)
            "● RUN_COMMAND autorizzato · guida disponibile se serve"
            else "○ RUN_COMMAND non autorizzato · completare la configurazione"
        termuxPermissionHint.setTextColor(if(granted)accent else muted)
    }

    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray){
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(requestCode==201){
            refreshTermuxNavigation()
            val resumeStart=pendingTermuxStart
            pendingTermuxStart=false
            if(hasTermuxPermission()){
                if(resumeStart) handler.post { continueStartAfterPermissions() }
            }else{
                if(resumeStart)setPhase(BackendPhase.STOPPED)
                showError("Permesso Termux non concesso",
                    "Per avviare Teslaudio è necessario autorizzare RUN_COMMAND. Puoi concederlo da Android → App → Teslaudio → Permessi aggiuntivi. Nelle Impostazioni di Teslaudio trovi il pulsante di fallback.")
            }
        }
    }

    private fun installEvent(line:String) {
        TeslaProgressRuntime.append(applicationContext,line)
        renderInstallProgress()

        progressStage.text=line
        if(pendingStartup) {
            status.text="Installazione in corso"
            message.text=line
        }
    }

    private fun renderInstallProgress() {
        val history=startupPrefs.getString("install_progress","").orEmpty()
        if(history.isBlank())return
        progressOutput.text=history
        if(pendingStartup) {
            val line=history.lineSequence().last()
            progressStage.text=line
            message.text=line
        }
    }

    private fun finishProgress(success:Boolean) {
        progressSpinner.visibility=View.GONE
        progressStage.text=if(success)"Installazione completata" else "Installazione interrotta"
        TeslaProgressRuntime.close()
    }

    private fun showError(title:String,detail:String) {
        lastError="$title\\n$detail"
        status.text=title
        status.setTextColor(Color.rgb(255,136,136))
        message.text=detail
        android.app.AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(detail)
            .setPositiveButton("Ho capito",null)
            .setNeutralButton("Copia dettagli"){_,_->
                val clipboard=getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Teslaudio error",lastError))
                toast("Dettagli copiati")
            }
            .show()
    }
    private fun showInfo(title:String,body:String,url:String) {
        android.app.AlertDialog.Builder(this).setTitle(title).setMessage(body)
            .setPositiveButton("Apri guida"){_,_->openUrl(url)}.setNegativeButton("Chiudi",null).show()
    }
    private fun openUrl(url:String) {startActivity(Intent(Intent.ACTION_VIEW,android.net.Uri.parse(url)))}
    private fun toast(text:String)=Toast.makeText(this,text,Toast.LENGTH_LONG).show()
    private fun saveCredentials(showConfirmation:Boolean = true) {
        val key=keyField.text.toString().trim()
        val client=clientField.text.toString().trim()
        val changed=vault.read("soloist")!=key || vault.read("client")!=client
        vault.save("soloist",key)
        vault.save("client",client)
        // Configuration is intentionally skipped on normal startup. If keys
        // change, sync them to Debian once during the next start instead.
        if(changed && prefs.getBoolean("installed",false)) {
            prefs.edit().putBoolean("installed",false).apply()
        }
        if(showConfirmation) toast(if(changed)"Credenziali salvate. Saranno applicate al prossimo avvio." else "Credenziali salvate")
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
    private fun hasNetwork()=hasWifi() || hotspotInterfaceVisible()
    private fun updateNetwork() {
        networkLabel.text=if(hasNetwork())"● Wi-Fi / hotspot · Rete disponibile" else "○ Wi-Fi / hotspot · Non rilevato"
        networkLabel.setTextColor(if(hasNetwork())accent else muted)
    }
    private fun refresh() {
        val installed=TermuxBridge.installed(this)
        refreshTermuxNavigation()
        termuxLabel.text=if(installed)"● Termux · Installato" else "○ Termux · Da installare"
        termuxLabel.setTextColor(if(installed)accent else muted)
        optionalWarning.visibility=if(vault.read("client").isBlank())View.VISIBLE else View.GONE
        homeClientWarning.visibility=optionalWarning.visibility
        updateNetwork()
        val discovery=getSharedPreferences(TeslaVpnService.PREF,MODE_PRIVATE)
        val multicast=discovery.getBoolean("multicast_lock",false)
        val multicastError=discovery.getString("multicast_error","").orEmpty()
        val zeroconfStatus=discovery.getString("spotify_discovery","").orEmpty()
        discoveryLabel.text=when {
            zeroconfStatus.isNotBlank() -> "Spotify Connect · $zeroconfStatus" +
                (if(multicast)"\n● Multicast Wi-Fi abilitato" else "")
            multicast -> "● Discovery Wi-Fi · Ricezione multicast abilitata (sperimentale)"
            multicastError.isNotBlank() -> "○ Discovery Wi-Fi · Errore MulticastLock: $multicastError"
            else -> "○ Discovery Wi-Fi · Servizio non attivo"
        }
        discoveryLabel.setTextColor(if(multicast)accent else muted)
        val install=prefs.getBoolean("installed",false)
        installLabel.text=if(install)"● Backend · Configurato" else "○ Backend · Prima installazione necessaria"
        installLabel.setTextColor(if(install)accent else muted)
        val activeId=when {
            phase==BackendPhase.STOPPING -> startupPrefs.getString("stop_id","").orEmpty()
            startupPrefs.getString("stage","")=="install" -> startupPrefs.getString("request_id","").orEmpty()
            else -> startupPrefs.getString("run_id","").orEmpty()
        }
        val specific=getSharedPreferences("execution_by_id",MODE_PRIVATE)
        val payload=if(activeId.isNotBlank()) specific.getString(activeId,null) else null
        val result=getSharedPreferences("execution",MODE_PRIVATE)
        val record=payload?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }
        val at=record?.optLong("at") ?: result.getLong("at",0)
        val candidateId=record?.optString("request_id") ?: result.getString("request_id","").orEmpty()
        fun resultInt(key:String,default:Int)=record?.optInt(key,default) ?: result.getInt(key,default)
        fun resultString(key:String)=record?.optString(key) ?: result.getString(key,"").orEmpty()
        if(activeId.isNotBlank() && candidateId==activeId && (record!=null || at>previousResultAt)) {
            previousResultAt=at
            startupPrefs.edit().putLong("last_handled_at",at).apply()
            val resultKind=resultString("kind")
            val callbackId=candidateId
            val matchingSetup=resultKind=="install" &&
                startupPrefs.getString("stage","")=="install" &&
                callbackId.isNotBlank() && callbackId==startupPrefs.getString("request_id","")
            if(matchingSetup) {
                val exit=resultInt("exit",-999)
                if(exit==0) {
                    installStartAt=0L
                    finishProgress(true)
                    installEvent("Configurazione terminata. Avvio dei servizi…")
                    prefs.edit().putBoolean("installed",true).apply()
                    if(pendingStartup){pendingStartup=false;startServices()}
                    else clearStartupStage()
                } else {
                    clearStartupStage()
                    pendingStartup=false
                    installStartAt=0L
                    finishProgress(false)
                    setPhase(BackendPhase.STOPPED)
                    val code=resultInt("exit",-999)
                    val internal=resultInt("internal_error",-1)
                    val detail=resultString("detail")
                    val mirrorFailure=code==100 && (detail.contains("429 Too Many Requests",ignoreCase=true) || detail.contains("Failed to fetch",ignoreCase=true))
                    if(mirrorFailure) {
                        showError("Mirror Termux temporaneamente non disponibile",
                            "Il server dei pacchetti Termux sta limitando le richieste (HTTP 429). Non è un errore delle credenziali Spotify e non devi reinstallare Debian.\\n\\nApri Termux, esegui termux-change-repo e scegli un mirror differente. Poi riprova Avvia Teslaudio. Con le dipendenze già presenti, questa versione evita le chiamate non necessarie al mirror.")
                    }else showError("Installazione Debian/Teslaudio non riuscita",
                        "Codice uscita: $code\\nErrore Termux: $internal\\n\\n" +
                        (if(detail.isBlank()) "Termux non ha restituito un messaggio diagnostico. Controlla il permesso RUN_COMMAND, la rete e i log di Termux." else "Dettagli restituiti da Termux:\\n$detail") +
                        "\\n\\nSe il problema persiste, verifica che Termux possa usare pkg, proot-distro e git.")
                }
            } else if(resultKind=="run" &&
                callbackId.isNotBlank() && callbackId==startupPrefs.getString("run_id","") &&
                !startupPrefs.getBoolean("expected_stop",false)) {
                // RUN_COMMAND returns this only after the backend process exits.
                // Previously it was never surfaced: the UI only waited for HTTP.
                val exit=resultInt("exit",-999)
                val internal=resultInt("internal_error",-1)
                val detail=resultString("detail")
                if(phase!=BackendPhase.STOPPING) {
                    startupQueued=false
                    serviceStartAt=0L
                    TeslaProgressRuntime.close()
                    clearStartupStage()
                    setPhase(BackendPhase.STOPPED)
                    stopVpnAfterFailure()
                    startupPrefs.edit().remove("run_id").apply()
                    val setupMissing=exit==31 || exit==32 ||
                        detail.contains("No such file or directory",true)
                    val explanation=when {
                        detail.contains("PulseAudio",true) -> "Errore durante l'avvio di PulseAudio. Controlla i log qui sotto. Se hai appena aggiornato l'app, usa Impostazioni → Ripara / aggiorna installazione per aggiornare anche il backend."
                        detail.contains("Teslaudio backend already running",true) -> "Un backend Teslaudio è già attivo. Arrestalo prima di avviare un'altra istanza."
                        setupMissing -> "I file di avvio o Debian non risultano disponibili. Apri Impostazioni → Ripara / aggiorna installazione."
                        exit==137 || exit==9 || detail.contains("SIGKILL",true) -> "Possibile terminazione forzata (SIGKILL). Verifica le restrizioni batteria su Teslaudio e Termux e i log Android. Il codice non identifica da solo il Phantom Process Killer."
                        else -> "Il processo Termux/proot è terminato. Verifica eventuali restrizioni batteria su Teslaudio e Termux."
                    }
                    showError("Backend terminato durante l'avvio",
                        "Exit code: $exit · Errore Termux: $internal\\n\\n$explanation\\n\\n$detail")
                }
            } else if(resultKind=="stop" && phase==BackendPhase.STOPPING) {
                val exit=resultInt("exit",-999)
                stopAcknowledged=exit==0
                stopCommandDetail=resultString("detail")
                startupPrefs.edit().putBoolean("stop_ack",stopAcknowledged).putString("stop_detail",stopCommandDetail).commit()
                if(exit!=0) {
                    clearStopState()
                    stopStartedAt=0L
                    setPhase(if(running)BackendPhase.RUNNING else BackendPhase.STOPPED)
                    showError("Arresto Termux non riuscito",
                        "Il comando di arresto è fallito (exit $exit).\\n\\n$stopCommandDetail")
                } else {
                    status.text="Verifica arresto…"
                    message.text="Comando Termux completato. Verifico che il backend non risponda più."
                }
            }
            if(record!=null) specific.edit().remove(activeId).apply()
        }
        if(pendingStartup && installStartAt>0L) {
            renderInstallProgress()
            val elapsed=(System.currentTimeMillis()-installStartAt)/1000L
            val minutes=elapsed/60
            val seconds=elapsed%60
            installLabel.text="◌ Backend · Installazione (${minutes}m ${seconds}s)"
            installLabel.setTextColor(Color.rgb(236,190,103))
            if(elapsed>=180 && !installTimeoutShown) {
                installTimeoutShown=true
                installEvent("L'installazione richiede più tempo del solito: Termux è ancora al lavoro. Nessuna interruzione automatica.")
            }
        }
        pool.execute {
            var soloistConnected=false
            var soloistIssue:String?=null
            var soloistUpdateText:String?=null
            var soloistUpdateWarning:String?=null
            val healthy=try {
                val c=URL("http://127.0.0.1:8080/health").openConnection() as HttpURLConnection
                c.connectTimeout=1200;c.readTimeout=1200
                val ok=c.responseCode==200
                if(ok) {
                    val health=org.json.JSONObject(c.inputStream.bufferedReader().use{it.readText()})
                    health.optJSONObject("soloist_update")?.let { update ->
                        val remaining=if(update.isNull("days_remaining")) "?" else update.optInt("days_remaining").toString()
                        val build=update.optString("build_date","").take(10)
                        val expiry=update.optString("expires_at","").take(10)
                        val error=update.optString("error","").takeIf{it.isNotBlank() && it!="null"}
                        soloistUpdateWarning=error ?: when {
                            update.optBoolean("expired") -> "Build Soloist scaduta"
                            update.optBoolean("staged") -> "Aggiornamento Soloist pronto; in attesa di player inattivo"
                            update.optBoolean("checking") -> "Verifica aggiornamenti Soloist…"
                            else -> null
                        }
                        soloistUpdateText="Build: $build · Scadenza: $expiry · Giorni residui: $remaining\n"+(soloistUpdateWarning ?: "Nessun aggiornamento richiesto")
                    }
                    soloistConnected=health.optBoolean("soloist_ws",false)
                    soloistIssue=health.optString("soloist_error").takeIf{it.isNotBlank() && it!="null"}
                }
                c.disconnect();ok
            }catch (_:Exception){false}
            handler.post {
                running=healthy
                if(soloistUpdateText!=null)soloistUpdateLabel.text=soloistUpdateText
                consecutiveHealthFailures=if(healthy) 0 else (consecutiveHealthFailures+1).coerceAtMost(3)
                if(pendingAutomationStop) {
                    pendingAutomationStop=false
                    if(phase==BackendPhase.STOPPING || (phase==BackendPhase.STARTING && !healthy)) return@post
                    if(healthy && phase!=BackendPhase.STOPPING) {
                        setPhase(BackendPhase.RUNNING)
                        stopTeslaudio()
                        return@post
                    }
                    if(!healthy) {
                        setPhase(BackendPhase.STOPPED)
                        status.text="Teslaudio già arrestato"
                        message.text="Il backend non è attivo."
                    }
                }
                if(phase==BackendPhase.STOPPING) {
                    // Ignore a stale positive /health while termination is in progress.
                    if(stopAcknowledged && !healthy) {
                        clearStopState()
                        startupPrefs.edit().remove("run_id").apply()
                        stopStartedAt=0L
                        stopAcknowledged=false
                        lastError=null
                        setPhase(BackendPhase.STOPPED)
                        status.text="Teslaudio arrestato"
                        status.setTextColor(Color.WHITE)
                        message.text="Backend e sessione Debian di Teslaudio terminati."
                    } else if(stopStartedAt>0L &&
                        System.currentTimeMillis()-stopStartedAt>30000L) {
                        stopStartedAt=0L
                        val details=stopCommandDetail
                        clearStopState()
                        setPhase(if(healthy)BackendPhase.RUNNING else BackendPhase.STOPPED)
                        showError("Arresto non confermato",
                            "Non ho ricevuto una conferma completa dell'arresto entro 30 secondi. " +
                            "Backend HTTP: ${if(healthy)"ancora attivo" else "non raggiungibile"}. " +
                            "Controlla Termux e la notifica del task prima di ritentare.\\n\\n$details")
                    } else {
                        status.text="Arresto Teslaudio…"
                        status.setTextColor(Color.rgb(236,190,103))
                        message.text=if(stopAcknowledged)
                            "Sessione Termux arrestata, verifico il backend HTTP…"
                            else "Termino la sessione proot di Teslaudio…"
                    }
                } else if(healthy) {
                    lastError=null
                    if(startupQueued) {
                        clearStartupStage()
                        TeslaProgressRuntime.close()
                    }
                    startupQueued=false
                    startupTimeoutShown=false
                    setPhase(BackendPhase.RUNNING)
                    if(soloistConnected){
                        status.text="Teslaudio è in esecuzione"
                        status.setTextColor(accent)
                        message.text=soloistUpdateWarning ?: "Soloist WebSocket connesso. Apri http://6.6.6.6:8080 sulla Tesla."
                    }else{
                        status.text="Teslaudio avviato · Soloist non connesso"
                        status.setTextColor(Color.rgb(236,190,103))
                        message.text=soloistIssue ?: "Il backend risponde, ma il WebSocket Soloist non è collegato. Verifica Soloist da Termux."
                    }
                } else if(phase==BackendPhase.STARTING &&
                    startupQueued && !startupTimeoutShown && serviceStartAt>0L &&
                    System.currentTimeMillis()-serviceStartAt>45000L) {
                    startupTimeoutShown=true
                    val acknowledged=startupPrefs.getBoolean("run_ack",false)
                    // A slow command is still in flight; do not allow duplicate starts.
                    status.text="Avvio servizi in ritardo…"
                    message.text=if(acknowledged) "Termux ha ricevuto il comando; attendo il backend." else "Attendo conferma da Termux."
                    installEvent("Il backend non risponde ancora dopo 45 secondi.")
                } else if(phase==BackendPhase.STARTING && startupQueued && serviceStartAt>0L &&
                    System.currentTimeMillis()-serviceStartAt>180000L) {
                    // Use the ordinary verified shutdown path before permitting another start.
                    setPhase(BackendPhase.RUNNING)
                    stopTeslaudio()
                } else if(phase==BackendPhase.STARTING && startupQueued) {
                    val latest=startupPrefs.getString("run_progress","").orEmpty()
                    if(latest.isNotBlank())message.text=latest
                } else if(phase==BackendPhase.RUNNING && !healthy && consecutiveHealthFailures>=3) {
                    setPhase(BackendPhase.STOPPED)
                    stopVpnAfterFailure()
                    if(lastError==null){
                        status.text="Teslaudio non attivo"
                        status.setTextColor(Color.WHITE)
                        message.text="Il backend non risponde più."
                    }
                } else if(phase==BackendPhase.STOPPED && lastError==null) {
                    status.text="Teslaudio non attivo"
                    status.setTextColor(Color.WHITE)
                }
                updateControlButtons()
            }
        }
    }
    private fun updateControlButtons() {
        start.isEnabled=phase==BackendPhase.STOPPED
        stop.isEnabled=phase==BackendPhase.RUNNING
        start.alpha=if(start.isEnabled)1f else 0.42f
        stop.alpha=if(stop.isEnabled)1f else 0.42f
        start.text=when(phase){
            BackendPhase.STARTING -> "Avvio in corso…"
            BackendPhase.RUNNING -> "Teslaudio attivo"
            BackendPhase.STOPPING -> "Arresto in corso…"
            BackendPhase.STOPPED -> "Avvia Teslaudio"
        }
        stop.text=if(phase==BackendPhase.STOPPING)"Arresto in corso…" else "Arresta Teslaudio"
    }

    private fun setPhase(value:BackendPhase) {
        phase=value
        updateControlButtons()
    }

    private fun stopVpnAfterFailure() {
        try {
            startService(Intent(this,TeslaVpnService::class.java).apply{action=TeslaVpnService.ACTION_STOP})
        }catch(_:Exception){}
    }

    private fun startTeslaudio() {
        if(phase!=BackendPhase.STOPPED)return
        lastError=null
        if(!TermuxBridge.installed(this)) {
            showError("Termux non installato", "Non trovo il pacchetto com.termux sul telefono. Installa Termux da F-Droid, GitHub o Play Store, aprilo almeno una volta e torna in Teslaudio. Trovi i link nella sezione dedicata in basso.")
            return
        }
        if(vault.read("soloist").isBlank()) {
            showPage(1)
            showError("Soloist API Key mancante", "La chiave SOLOIST_API_KEY è obbligatoria. Apri Impostazioni, tocca il pulsante informazioni accanto alla chiave, incollala e premi Salva credenziali. Torna nella Home per avviare Teslaudio.")
            return
        }
        if(!hasNetwork()) {
            showError("Connessione locale non rilevata", "Il Samsung e la Tesla devono essere collegati alla stessa rete. Attiva l'hotspot del Samsung e collega la Tesla, oppure collega entrambi a una rete Wi-Fi esterna.\\n\\nSe l'hotspot è già attivo, One UI potrebbe non esporre la sua interfaccia alle API standard: apri le impostazioni hotspot, verifica che sia realmente attivo e riprova.")
            return
        }
        setPhase(BackendPhase.STARTING)
        if(!hasTermuxPermission()) {
            pendingTermuxStart=true
            status.text="Autorizzazione Termux richiesta…"
            message.text="Concedi il permesso RUN_COMMAND per continuare automaticamente l'avvio."
            requestPermissions(arrayOf("com.termux.permission.RUN_COMMAND"),201)
            return
        }
        continueStartAfterPermissions()
    }

    private fun continueStartAfterPermissions() {
        if(phase!=BackendPhase.STARTING)return
        if(!batteryPromptedForStart && !prefs.getBoolean("battery_onboarding_shown",false)) {
            batteryPromptedForStart=true
            prefs.edit().putBoolean("battery_onboarding_shown",true).apply()
            // Existing installations have already been configured; don't interrupt
            // their first unattended automation with a power-settings prompt.
            if(!prefs.getBoolean("installed",false) && showBatteryDialog(true))return
        }
        continueStartAfterBattery()
    }

    private fun showBatteryDialog(continueStartup:Boolean):Boolean {
        val pm=getSystemService(PowerManager::class.java)
        if(Build.VERSION.SDK_INT<23 || pm.isIgnoringBatteryOptimizations(packageName)) {
            if(!continueStartup) toast("Ottimizzazione batteria già esclusa")
            return false
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Mantieni Teslaudio attivo")
            .setMessage("Per evitare che Android sospenda il bridge Spotify Connect e lo streaming durante l'utilizzo, puoi escludere Teslaudio dall'ottimizzazione batteria. È facoltativo e puoi revocarlo nelle impostazioni Android.")
            .setPositiveButton("Apri richiesta Android"){_,_->
                if(continueStartup)batterySettingsPending=true
                try {
                    val request=Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        android.net.Uri.parse("package:$packageName"))
                    startActivityForResult(request,102)
                }catch(e:Exception) {
                    batterySettingsPending=false
                    try {startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))}
                    catch(_:Exception){toast("Apri manualmente le impostazioni batteria di Android")}
                    if(continueStartup)continueStartAfterBattery()
                }
            }
            .setNegativeButton("Non ora"){_,_->if(continueStartup)continueStartAfterBattery()}
            .setCancelable(false)
            .show()
        return true
    }

    private fun continueStartAfterBattery() {
        if(phase!=BackendPhase.STARTING)return
        val consent=VpnService.prepare(this)
        if(consent!=null) {
            status.text="In attesa dell'autorizzazione VPN"
            message.text="Accetta la richiesta Android per creare l'indirizzo virtuale 6.6.6.6."
            startActivityForResult(consent,100)
            return
        }
        launchConfiguredOrInstall()
    }

    private fun launchConfiguredOrInstall() {
        // Normal startup checks GitHub with a bounded timeout; no APT or full reinstall.
        if(prefs.getBoolean("installed",false)) startServices()
        else beginInstall()
    }

    @Deprecated("VPN system consent")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==102) {
            if(batterySettingsPending) {
                batterySettingsPending=false
                continueStartAfterBattery()
            }
        }
        if(requestCode==100) {
            if(resultCode==RESULT_OK)launchConfiguredOrInstall()
            else {
                setPhase(BackendPhase.STOPPED)
                showError("VPN non autorizzata", "Android ha rifiutato o annullato la richiesta VPN. Teslaudio richiede VpnService per raggiungere 6.6.6.6 dal browser Tesla. Premi Avvia e autorizza la VPN di Teslaudio.")
            }
        }
    }
    private fun beginInstall() {
        batteryPromptedForStart=false
        setPhase(BackendPhase.STARTING)
        lastError=null
        status.text="Preparazione Teslaudio…"
        message.text="Termux sta verificando o installando Debian, Soloist e le dipendenze."
        pendingStartup=true
        installStartAt=System.currentTimeMillis()
        val requestId=java.util.UUID.randomUUID().toString()
        saveStartupStage("install",requestId,installStartAt)
        installTimeoutShown=false
        progressPanel.visibility=View.VISIBLE
        progressSpinner.visibility=View.VISIBLE
        progressLines.clear()
        startupPrefs.edit().remove("install_progress").apply()
        progressOutput.text=""
        installEvent("Preparazione del comando Termux…")
        try {
            val receiver=TeslaProgressRuntime.open(applicationContext,requestId,"install")
            TermuxBridge.execute(this,TermuxBridge.bootstrap(REPO_URL,
                vault.read("soloist"),vault.read("client"),receiver.port,receiver.token),"install",requestId)
        }catch(e:Exception) {
            clearStartupStage()
            pendingStartup=false
            installStartAt=0L
            finishProgress(false)
            setPhase(BackendPhase.STOPPED)
            showError("Impossibile inviare il comando a Termux", "Verifica che Termux sia stato aperto almeno una volta, che RUN_COMMAND sia autorizzato e che allow-external-apps=true sia configurato.\\n\\nEccezione: ${e.javaClass.simpleName}: ${e.message}")
        }
    }
    private fun startServices() {
        pendingStartup=false
        serviceStartAt=System.currentTimeMillis()
        val requestId=java.util.UUID.randomUUID().toString()
        saveStartupStage("run",requestId,serviceStartAt)
        startupPrefs.edit().putString("run_id",requestId)
            .putBoolean("expected_stop",false).putBoolean("run_ack",false).remove("run_progress").commit()
        startupQueued=true
        startupTimeoutShown=false
        setPhase(BackendPhase.STARTING)
        status.text="Avvio dei servizi…"
        message.text="Verifico gli aggiornamenti e avvio il backend."
        try {
            val receiver=TeslaProgressRuntime.open(applicationContext,requestId,"run")
            TermuxBridge.execute(this,TermuxBridge.launch(this,receiver.port,receiver.token),"run",requestId)
            val vpn=Intent(this,TeslaVpnService::class.java).apply{action=TeslaVpnService.ACTION_START}
            startForegroundService(vpn)
        }catch(e:Exception){
            TeslaProgressRuntime.close()
            clearStartupStage()
            startupPrefs.edit().remove("run_id").apply()
            serviceStartAt=0L
            startupQueued=false
            setPhase(BackendPhase.STOPPED)
            try {
                startService(Intent(this,TeslaVpnService::class.java).apply{action=TeslaVpnService.ACTION_STOP})
            }catch(_:Exception){}
            showError("Impossibile avviare i servizi",
                "Android o Termux ha rifiutato il comando di avvio.\\n\\nEccezione: ${e.javaClass.simpleName}: ${e.message}")
        }
    }
    private fun clearStopState() {
        startupPrefs.edit().remove("stop_id").remove("stop_started_at").remove("stop_ack")
            .remove("stop_detail").remove("expected_stop").apply()
    }

    private fun stopTeslaudio() {
        if(phase!=BackendPhase.RUNNING)return
        lastError=null
        stopAcknowledged=false
        stopStartedAt=System.currentTimeMillis()
        stopCommandDetail=""
        startupPrefs.edit().putBoolean("expected_stop",true).apply()
        clearStartupStage()
        setPhase(BackendPhase.STOPPING)
        status.text="Arresto Teslaudio…"
        message.text="Termino la sessione Debian di Teslaudio e verifico la chiusura del backend."
        try {
            val stopId=java.util.UUID.randomUUID().toString()
            startupPrefs.edit().putString("stop_id",stopId).putLong("stop_started_at",stopStartedAt)
                .putBoolean("stop_ack",false).remove("stop_detail").commit()
            TermuxBridge.execute(this,TermuxBridge.shutdown(),"stop",stopId)
        }catch(e:Exception) {
            clearStopState()
            stopStartedAt=0L
            setPhase(if(running)BackendPhase.RUNNING else BackendPhase.STOPPED)
            showError("Arresto Termux non riuscito",
                "Non riesco a inviare il comando di arresto.\\n\\n${e.javaClass.simpleName}: ${e.message}")
            return
        }
        // Stop the VPN independently. Only the matching proot session is killed.
        try {
            startService(Intent(this,TeslaVpnService::class.java).apply{action=TeslaVpnService.ACTION_STOP})
        }catch(e:Exception){
            stopCommandDetail="Chiusura VPN: ${e.javaClass.simpleName}: ${e.message}"
        }
        startupQueued=false;pendingStartup=false
        TeslaProgressRuntime.close()
        progressSpinner.visibility=View.GONE
        serviceStartAt=0L
    }
    private fun handleLaunchAction(received:Intent?) {
        val requestedAction=received?.action ?: return
        if(requestedAction!=ACTION_AUTOMATION_START && requestedAction!=ACTION_AUTOMATION_STOP) {
            handleNotificationIntent(received)
            return
        }
        // Consume once: rotating or restoring the Activity must not replay it.
        received.action=Intent.ACTION_MAIN
        showPage(0)
        if(!prefs.getBoolean("automation_enabled",false)) {
            android.app.AlertDialog.Builder(this)
                .setTitle("Abilitare le automazioni?")
                .setMessage("Le scorciatoie e le app esterne (Tasker, Routine) potranno avviare e arrestare Teslaudio senza chiedere conferma ogni volta. Questa autorizzazione è disattivabile in Impostazioni → Automazioni.")
                .setPositiveButton("Abilita"){_,_->
                    prefs.edit().putBoolean("automation_enabled",true).apply()
                    allowAutomationsToggle?.isChecked=true
                    dispatchAutomationAction(requestedAction)
                }
                .setNegativeButton("Annulla",null)
                .show()
            return
        }
        dispatchAutomationAction(requestedAction)
    }

    private fun dispatchAutomationAction(action:String) {
        if(action==ACTION_AUTOMATION_STOP) {
            // A cold-started Activity has not yet polled /health.
            // Stop only after the backend health check confirms it is active.
            pendingAutomationStop=true
            refresh()
        } else if(action==ACTION_AUTOMATION_START) {
            // Prevent accidentally launching a second Debian process if the UI
            // has not yet completed its first /health request.
            pool.execute {
                val healthy=try {
                    val connection=URL("http://127.0.0.1:8080/health").openConnection() as HttpURLConnection
                    connection.connectTimeout=850
                    connection.readTimeout=850
                    val live=connection.responseCode==200
                    connection.disconnect()
                    live
                }catch(_:Exception){false}
                handler.post {
                    if(phase==BackendPhase.STOPPING || phase==BackendPhase.STARTING) return@post
                    if(healthy) {
                        setPhase(BackendPhase.RUNNING)
                        status.text="Teslaudio già in esecuzione"
                        status.setTextColor(accent)
                    }else if(phase==BackendPhase.STOPPED) startTeslaudio()
                }
            }
        }
    }

    private fun handleNotificationIntent(received:Intent?) {
        if(received?.action!=ACTION_CONFIRM_STOP)return
        // Consume this launch request: activity recreation must not re-open dialog.
        received.action=Intent.ACTION_MAIN
        showPage(0)
        android.app.AlertDialog.Builder(this)
            .setTitle("Arrestare Teslaudio?")
            .setMessage("Vuoi interrompere lo streaming, il bridge Spotify Connect e la VPN locale? L'operazione fermerà il backend Teslaudio ma non le altre sessioni Termux.")
            .setPositiveButton("Arresta Teslaudio"){_,_->
                // The foreground notification itself identifies an active VPN.
                // The UI can still be in STOPPED before the first health poll.
                if(phase==BackendPhase.STOPPED) setPhase(BackendPhase.RUNNING)
                if(phase==BackendPhase.RUNNING) stopTeslaudio()
            }
            .setNegativeButton("Annulla",null)
            .show()
    }

    override fun onNewIntent(newIntent:Intent?) {
        super.onNewIntent(newIntent)
        setIntent(newIntent)
        handleLaunchAction(newIntent)
    }

    override fun onResume() {super.onResume();refreshTermuxNavigation();handler.post(ticker)}
    override fun onPause() {handler.removeCallbacks(ticker);super.onPause()}
    override fun onDestroy() {handler.removeCallbacksAndMessages(null);pool.shutdownNow();super.onDestroy()}
}
