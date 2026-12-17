# Beta.4 — verifica prima della release

Baseline: beta.3, nove test ordinari superati sul Samsung e sulla Tesla (risultati riportati dall'utente). Ripeterli sull'APK release firmato beta.4, senza cancellare i dati.

## Regressione ordinaria

- [ ] Aggiornamento dalla beta.3 senza perdita di dati.
- [ ] Avvio con hotspot attivo senza riconfigurazione Debian.
- [ ] Riproduzione Spotify sulla Tesla.
- [ ] Arresto e riavvio.
- [ ] Avvio tramite automazione.
- [ ] Riproduzione con schermo spento.
- [ ] Avvio senza Internet con hotspot attivo.
- [ ] Cambio credenziali: una sola riconfigurazione.

## Lifecycle ed errori

- [ ] Ricreare l'Activity durante una prima installazione o riparazione: nessun comando duplicato, progresso precedente e nuovi messaggi visibili.
- [ ] Ricreare l'Activity durante l'avvio: stesso request ID, un solo backend.
- [ ] Ricreare l'Activity durante l'arresto: ripristino STOPPING e verifica chiusura HTTP.
- [ ] Inviare START ripetuti durante avvio/arresto: nessun nuovo processo.
- [ ] Verificare che un callback di una richiesta precedente non venga attribuito a quella corrente.
- [ ] Se un avvio supera 45 secondi, mostrare avviso senza riabilitare START; a 180 secondi tentare arresto e verifica.
- [ ] Verificare diagnostica e chiusura VPN in caso di terminazione imprevista del backend; un singolo errore HTTP non deve interrompere il servizio.
- [ ] Verificare la diagnostica SIGKILL senza attribuire automaticamente la causa al Phantom Process Killer.

La ricezione live sopravvive alla ricreazione dell'Activity, non alla terminazione dell'intero processo Android. Lo storico salvato rimane disponibile. Non disabilitare globalmente le protezioni Android per eseguire questi test.

Prima del rilascio: CI verde, verifica firma APK tramite workflow release, test reali. Un APK debug firmato con certificato diverso non è un aggiornamento della beta.3: non disinstallare la release funzionante soltanto per installare un debug.
