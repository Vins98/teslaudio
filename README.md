## Android · automazioni e release

- Scorciatoie launcher **Avvia / Arresta** e azioni Tasker / Routine Samsung: [docs/AUTOMATIONS.md](docs/AUTOMATIONS.md).
- Prima release Android firmata con certificato dedicato, workflow GitHub e istruzioni per i secret: [docs/RELEASING.md](docs/RELEASING.md).
- Le automazioni esterne devono essere abilitate una volta in **Impostazioni → Automazioni**. La firma release è diversa da quella debug; l'installazione della prima APK release potrebbe richiedere la disinstallazione della debug.

## Hotspot Spotify discovery — UDP 5353 (diagnostica)

Il relay HTTP `/zc?action=getInfo` è stato verificato dal laptop attraverso l'hotspot, ma `avahi-browse -rt _spotify-connect._tcp` non mostra alcun annuncio. Nel bridge precedente il mittente mDNS usava una porta UDP effimera: una risposta mDNS deve invece provenire da **UDP 5353** (RFC 6762). Il bridge ora utilizza un socket multicast condiviso, associato a UDP 5353, per ricevere le query e inviare risposte e annunci, e mantiene contatori `TX` / `RX` visibili nella Home.

Test: con hotspot e Teslaudio attivi, annota `mDNS UDP 5353: socket attivo; TX=X, RX=Y`. Dal laptop Linux esegui `avahi-browse -rt _spotify-connect._tcp`, oppure osserva `sudo tcpdump -ni <interfaccia-wifi-laptop> udp port 5353`. `TX>0` dimostra soltanto che Android ha accettato l'invio, **non** che i pacchetti siano arrivati al laptop. Se `TX>0` ma tcpdump non vede risposte dal Samsung, sospettare filtraggio del firmware/hotspot; se tcpdump vede le risposte ma Avahi non elenca il servizio, controllare validità e visibilità dei record DNS-SD. La presenza di ZeroConf HTTP e la raggiungibilità del relay sono verifiche distinte dalla discovery mDNS.

## Avvio/arresto controllato (Android)

La Home usa quattro stati espliciti: `STOPPED`, `STARTING`, `RUNNING`, `STOPPING`. Il pulsante Avvia è abilitato solo a backend fermo e Arresta solo quando il backend è attivo. Entrambi sono disabilitati durante transizioni e non è possibile lanciare richieste duplicate.

**Arresta Teslaudio** usa `proot-distro ps` per trovare le sole sessioni Debian avviate con `/root/teslaudio/scripts/run.sh` e invoca `proot-distro kill --signal TERM PID`. Se la sessione non scompare, prova `KILL` **soltanto sul medesimo PID**. Non usa `proot-distro kill debian`, che interromperebbe anche altre sessioni Debian create dall'utente. Il comando termina e torna a Termux automaticamente, senza dover inviare manualmente `exit`. Questo arresta il processo proot gestito da Teslaudio e i suoi figli, non force-stoppa l'intera app Termux o eventuali altre sue sessioni. Verifica sia la conferma del comando Termux sia la scomparsa dell'endpoint HTTP `/health`; se mancano, mostra un errore diagnosticabile anziché restare indefinitamente in attesa.

## Spotify Connect su hotspot Samsung — bridge diretto (beta)

Nel firmware Samsung, una registrazione `NsdManager` corretta non garantisce annunci mDNS su `swlan0`: questa interfaccia è downstream tethering e potrebbe non essere un normale Android `Network`. Il controller ora preferisce un bridge specifico per hotspot quando `swlan0` (o altra interfaccia AP riconosciuta) possiede un IPv4.

Il bridge apre un **relay TCP sulla sola interfaccia hotspot**, verso l'endpoint HTTP ZeroConf Soloist effettivo `127.0.0.1:<porta-dinamica>/zc`, e pubblica su quella interfaccia i record DNS-SD `_spotify-connect._tcp.local` (PTR, SRV, TXT, A). Gli annunci vengono inviati periodicamente, anche quando il sistema non consente di ricevere query UDP 5353. Non pubblica la porta WebSocket 9090 e non accede al payload delle credenziali HTTP: inoltra i dati TCP senza registrarli.

**Test da un laptop collegato all'hotspot:** avvia Teslaudio, in Home leggi il campo `Hotspot: Hotspot IP:PORTA`, poi dal laptop verifica `curl -i 'http://IP:PORTA/zc?action=getInfo'`. In presenza di una risposta `brandDisplayName=Soloist`, il relay è raggiungibile. Testa quindi discovery DNS-SD `_spotify-connect._tcp` con un browser mDNS o `avahi-browse -rt _spotify-connect._tcp` (Linux). Se il relay è raggiungibile ma mDNS non compare, è probabile un filtro multicast del firmware/hotspot; l'app deve segnalarlo e non confondere la riuscita della registrazione con la disponibilità reale su Spotify.

**Privacy:** il pairing Spotify Connect può trasferire dati di autenticazione attraverso HTTP ZeroConf sulla rete hotspot protetta. Non rendere l'hotspot pubblico e non condividere JSON completo di `getInfo` (include `authInfo` e `publicKey`). La porta relay viene chiusa con l'arresto di Teslaudio. Si tratta di una beta da validare sul dispositivo reale.

## Spotify Connect su hotspot Samsung (sperimentale)

La documentazione ufficiale di Soloist richiede un primo login tramite discovery Spotify Connect. L'opzione `--pair` richiede comunque la selezione del dispositivo nell'app Spotify: non è disponibile un login OAuth o WebSocket diretto per inizializzare la sessione.

Per migliorare la discovery in Android, la VPN Teslaudio acquisisce un `WifiManager.MulticastLock` quando parte e lo rilascia all'arresto. Il permesso `CHANGE_WIFI_MULTICAST_STATE` è dichiarato nel Manifest. Nella Home compare lo stato del lock. **Il lock facilita la ricezione del multicast Wi-Fi ma non garantisce il funzionamento del routing/annuncio mDNS tra Samsung, hotspot e client.** Non viene registrato alcun falso servizio Spotify Connect.

Test consigliato: collega lo stesso Samsung a una rete Wi-Fi normale, avvia Teslaudio, cerca il dispositivo `Teslaudio` nell'app Spotify, quindi ripeti con hotspot e VPN attivi. Per un controllo ulteriore usa una seconda macchina collegata all'hotspot e verifica l'annuncio DNS-SD `_spotify-connect._tcp` con un browser mDNS. Se non compaiono servizi, raccogli informazioni sulle interfacce di rete prima di ipotizzare un proxy mDNS.

# Teslaudio — Android Controller v1.0 beta

**Rootless controller + repository deployable per Teslaudio v0.9**.

## Contenuto
- `app/`: progetto Kotlin Android Studio con UI dark, credenziali cifrate Android Keystore, verifica Termux/Wi-Fi/hotspot, installazione con RUN_COMMAND, monitor HTTP `/health`, avvio e arresto.
- `app/.../TeslaVpnService.kt`: **riuso del codice del PoC VPN verificato su Samsung/Tesla**, senza server di prova porta 18080.
- `server/`: codice Teslaudio v0.9, con l'unica modifica funzionale di nascondere le schede Spotify Web API quando `SPOTIFY_CLIENT_ID` è vuoto.
- `scripts/install.sh`: dipendenze in Debian proot, virtualenv e download **ufficiale** Soloist per architettura Linux, non ridistribuito nel repository.
- `scripts/run.sh`, `scripts/stop.sh`: avvio e arresto controllato.

## APK automatici e GitHub Releases

Non serve Android Studio per compilare dopo ogni modifica:
- **Ogni push su `main`**: GitHub Actions compila `app-debug.apk` e lo rende scaricabile dalla scheda [Actions](https://github.com/Vins98/teslaudio/actions).
- **Ogni tag `v*`**: GitHub Actions compila un APK **release firmato** e lo pubblica nelle [Releases](https://github.com/Vins98/teslaudio/releases), dopo aver configurato una tantum quattro GitHub Secrets per il keystore.
- **Avvio manuale**: Actions → Android · build & release → Run workflow.

Per generare e conservare in sicurezza la chiave di firma e pubblicare un tag, segui **[docs/RELEASING.md](docs/RELEASING.md)**.

> La pipeline verifica la compilazione, ma i primi test completi su Samsung/Termux/Tesla restano necessari.

## Prima di compilare
1. Crea **tu** un repository GitHub pubblico, es. `https://github.com/TUO-ACCOUNT/teslaudio.git`. Non è stato creato un repository remoto in automatico. Carica **il contenuto della cartella principale** di questo ZIP (`server/`, `scripts/`, `app/`, ...). **Non caricare credenziali**.
2. Apri questa cartella in Android Studio (AGP 8.7.3, Kotlin 2.0.21, compileSdk 35, JDK 17). Non è incluso il JAR del Gradle Wrapper: usa la distribuzione Gradle dell'IDE o genera il wrapper con Gradle 8.9.
3. Compila e installa l'app. È un progetto sorgente, **non un APK già compilato**. Non è stato possibile testarlo su un Samsung reale in questo ambiente.

## Configurazione Termux (una volta)
Installa Termux da F-Droid, GitHub o Play Store, poi aprilo e digita:

```sh
mkdir -p ~/.termux
printf '\nallow-external-apps=true\n' >> ~/.termux/termux.properties
```

In **Impostazioni Android → App → Teslaudio → Permessi aggiuntivi** concedi **Esegui comandi nell'ambiente Termux** (`com.termux.permission.RUN_COMMAND`). Termux deve supportare `RUN_COMMAND_STDIN` e i risultati tramite PendingIntent (versione >= 0.109). Non è necessario Termux:API, ma Android e alcuni OEM possono richiedere esclusioni dal risparmio energetico.

## Uso dell'app
1. Apri **Impostazioni** nell'app, inserisci `SOLOIST_API_KEY` (**obbligatoria**) e `SPOTIFY_CLIENT_ID` (**facoltativo**), quindi premi **Salva credenziali**. La Home contiene soltanto stato e controlli. La guida **Termux** offre un pulsante per copiare il comando iniziale, e il tab viene nascosto quando RUN_COMMAND è autorizzato (la guida resta accessibile dalle Impostazioni).
2. Il repository `https://github.com/Vins98/teslaudio.git` è già configurato nel codice: non devi inserire URL GitHub.
3. Attiva l'hotspot Samsung oppure connetti telefono e Tesla alla stessa rete Wi-Fi. Se Android non riesce a segnalare la presenza di un hotspot, la verifica di rete può richiedere ulteriore adattamento al dispositivo.
4. Premi **Avvia Teslaudio**. L'app verifica prima le distribuzioni esistenti con `proot-distro list --quiet`: **riutilizza Debian già installata senza reset**, altrimenti installa Debian. Poi clona/aggiorna il repository, configura Python/Soloist e avvia il backend e la VPN. Durante l'installazione la Home mostra un indicatore di attività, il tempo trascorso e i messaggi delle fasi via loopback `127.0.0.1`; non c'è più un timeout automatico di 3 minuti. Tieni aperta Teslaudio per visualizzare gli aggiornamenti di stato.
5. Dopo l'installazione: `git pull --ff-only`, aggiorna dipendenze soltanto se cambia la revisione e avvia il server.
6. Apri sulla Tesla `http://6.6.6.6:8080` (come da PoC originale, **indirizzo sperimentale che non possediamo**).
7. **Arresta Teslaudio** invia `SIGTERM` al processo Python e chiude la VPN.

## Credenziali e sicurezza
- Le chiavi sono salvate nell'app con AES-GCM e una chiave nel **Android Keystore**.
- Il passaggio Termux usa `RUN_COMMAND_STDIN`; le chiavi viaggiano nella richiesta locale Termux, poi vengono salvate in `/root/.config/teslaudio/credentials.env` con permessi `0600`. Non sono caricate su GitHub.
- Spotify Soloist viene scaricato **direttamente da Spotify**, rispettando il divieto di ridistribuirne gli archivi nel repo. I build scadono periodicamente e vanno aggiornati. Per forzare l'aggiornamento: `TESLAUDIO_REFRESH_SOLOIST=1 bash /root/teslaudio/scripts/install.sh` dentro Debian.
- HTTP e l'IP `6.6.6.6` sono sperimentali: le API del player **non hanno autenticazione HTTP**. Usa soltanto reti private fidate, senza dispositivi ospiti non autorizzati. Non esporre pubblicamente la porta 8080. Questo NON è un servizio VPN di protezione della navigazione.
- L'OAuth Web API richiede l'autorizzazione dal browser del **Samsung** su `http://127.0.0.1:8080`. La Tesla non può completare il callback loopback del telefono.

## Diagnosticare "Soloist WebSocket unavailable"

La porta WS di Soloist viene attivata con `--ws 127.0.0.1:9090`. Se il frontend indica `Coda: Soloist WebSocket unavailable`, il backend HTTP può essere in esecuzione mentre Soloist è terminato oppure la sua porta WS non è raggiungibile.

Dopo aver aggiornato e riavviato il backend, apri **Termux sul Samsung** e usa:

```bash
curl -sS http://127.0.0.1:8080/health
curl -sS http://127.0.0.1:8080/api/diagnostics
proot-distro login debian -- /root/.local/bin/soloist ctl status
```

`/health` espone soltanto uno stato sintetico; `/api/diagnostics` mostra gli ultimi log Soloist ma **risponde esclusivamente a chiamate loopback** (`127.0.0.1` o `::1`). Il backend maschera la chiave Soloist quando compare nei log. Non inviare pubblicamente le credenziali.

Il codice 10 di Soloist indica un **binario scaduto**. Per scaricare la build ufficiale aggiornata, dentro Debian:

```bash
proot-distro login debian
TESLAUDIO_REFRESH_SOLOIST=1 bash /root/teslaudio/scripts/install.sh
```

Dopo l'aggiornamento riavvia Teslaudio dall'app. Non cancellare i dati Soloist o la distro Debian per tentare di risolvere un errore WebSocket.

## Limiti della beta
- Nessun APK firmato/compilato incluso; **compilazione e prova su dispositivo ancora necessarie**.
- Termux può rifiutare i comandi se l'utente non ha impostato `allow-external-apps` e concesso RUN_COMMAND.
- Gli aggiornamenti dell'installazione mostrano **milestone**, non ogni riga di stdout/stderr. I log completi di un comando terminato sono ancora riportati nella diagnostica Termux. Se Android interrompe il processo dell'app, il canale di avanzamento live non resta attivo.
- La rilevazione di hotspot via API pubbliche potrebbe variare su One UI; se la rete hotspot non viene riconosciuta, occorre adattare la diagnostica senza utilizzare API privilegiate.
- La doppia interfaccia TUN eredita la tecnica **sperimentale** del PoC già funzionante e non è garantita da Android.
- Le chiamate di avvio in background sono limitate da Android; l'app è progettata per essere avviata esplicitamente dall'utente, con UI aperta durante la configurazione.
- Il codice Termux `run.sh` resta in foreground nel servizio Termux per conservare la sessione proot; Android potrebbe terminare tali processi con gestione batteria aggressiva.
- La latenza e le attuali scelte WAV/Media Session sono le stesse di Teslaudio v0.9, senza regressioni deliberate.

## Documentazione
- RUN_COMMAND: https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent
- Spotify Soloist: https://developer.spotify.com/documentation/soloist/reference/downloads-and-updates
- VPN Android: https://developer.android.com/reference/android/net/VpnService
