# Teslaudio

**La tua musica Spotify, sullo schermo della Tesla.** 🎵🚘

Teslaudio è un progetto gratuito e open source che trasforma uno smartphone Android in un piccolo centro di streaming musicale per il browser della Tesla. Il telefono gestisce la riproduzione tramite Spotify Connect; sullo schermo dell'auto trovi copertina, informazioni sul brano e controlli. Funziona nella rete locale creata dall'hotspot del telefono, senza acquistare un dominio e senza root.

> **Stato del progetto:** prima versione Android beta. È stata provata la comunicazione con il browser Tesla e la rilevazione di Spotify Connect attraverso l'hotspot di un Samsung. Su altri dispositivi e versioni Android il comportamento può variare.

## Cosa ti serve

- Uno **smartphone Android**, preferibilmente Samsung, con hotspot Wi-Fi.
- **Termux**, installato da [F-Droid](https://f-droid.org/packages/com.termux/) o dalle [release ufficiali](https://github.com/termux/termux-app/releases).
- Un account **Spotify Premium** e una **Soloist API Key**, ottenibile dal [portale Spotify for Developers](https://developer.spotify.com/dashboard/soloist).
- Una Tesla con browser e connessione Wi-Fi all'hotspot del telefono.

**Facoltativo:** uno Spotify Client ID per le funzioni aggiuntive di libreria, playlist e ricerca. Per ascoltare musica non è necessario.

## Installazione rapida

1. **Scarica Teslaudio** dall'ultima [GitHub Release](https://github.com/Vins98/teslaudio/releases) e installa l'APK Android. Se prima avevi una versione di prova *debug*, potrebbe essere necessario disinstallarla prima di installare quella ufficialmente firmata.
2. **Installa e apri Termux** almeno una volta. Nell'app Teslaudio apri la **Guida Termux**, copia il comando di configurazione mostrato e incollalo in Termux. Questo passaggio serve una sola volta.
3. **Inserisci le credenziali** in Teslaudio → **Impostazioni**: incolla la **Soloist API Key** e tocca **Salva credenziali**. Il pulsante **ⓘ** accanto al campo spiega come ottenerla.
4. **Attiva l'hotspot** sul telefono e collega la Tesla a quella rete Wi-Fi.
5. Torna nella Home di Teslaudio e premi **Avvia Teslaudio**. Concedi i permessi richiesti a Termux e alla VPN locale. La prima configurazione scarica e prepara automaticamente i componenti necessari.
6. Apri **Spotify** e seleziona **Teslaudio** tra i dispositivi Spotify Connect. Puoi utilizzare anche Spotify da un altro dispositivo collegato alla stessa rete, ad esempio un laptop.
7. Sul browser della Tesla apri **[http://6.6.6.6:8080](http://6.6.6.6:8080)** per visualizzare il player.

**Quando hai finito**, premi **Arresta Teslaudio** nell'app. Puoi anche utilizzare l'azione Arresta dalla notifica: l'app ti chiederà conferma.

**Dagli avvii successivi** Teslaudio usa direttamente il backend già installato: non serve reinstallare Debian, aggiornare i pacchetti o scaricare nuovamente il progetto. Per aggiornare il codice o sistemare un'installazione danneggiata, apri **Impostazioni → Ripara / aggiorna installazione**. Non cancella la distribuzione Debian né le credenziali. Se cambi la Soloist API Key o il Client ID, Teslaudio applicherà automaticamente le nuove credenziali al primo avvio successivo, eseguendo una sola riconfigurazione.

## Come funziona (in breve)

```text
Spotify sul telefono / laptop
             │
             ▼
Spotify Connect → Soloist sul telefono Android
                         │
                         ▼
                Teslaudio (audio e controlli)
                         │
                     Hotspot Wi-Fi
                         │
                         ▼
                  Browser della Tesla
```

Teslaudio utilizza **Termux** per eseguire il motore audio sul telefono, **Soloist** per ricevere i brani da Spotify Connect e un piccolo servizio locale per inviare l'audio al browser della Tesla. L'app Android configura i componenti, gestisce avvio/arresto, pubblica il dispositivo nella rete hotspot e abilita l'indirizzo locale usato dal browser. La VPN serve soltanto a questo collegamento locale: **non è una VPN per la navigazione Internet**.

La musica rimane nella tua rete locale: non serve un server remoto Teslaudio. Usa un hotspot protetto da password e non esporre l'indirizzo del player su reti pubbliche.

## Avvio rapido e automazioni

Dopo la prima configurazione, puoi:

- Tenere premuta l'icona **Teslaudio** nel launcher Android e scegliere **Avvia** o **Arresta**.
- Creare azioni in **Tasker** oppure, dove supportato, nelle **Routine Samsung**.

Per autorizzare il controllo da app esterne, abilita **Impostazioni → Automazioni**. La prima attivazione richiede conferma; in seguito i comandi funzionano senza nuovi prompt, se i permessi Android sono già stati concessi.

Trovi i dettagli pratici in [Automazioni e scorciatoie](docs/AUTOMATIONS.md).

## Domande frequenti

**Devo lasciare aperto Spotify?** Usa Spotify per scegliere e controllare il dispositivo Teslaudio. La riproduzione viene gestita dal telefono che ospita Teslaudio.

**Devo rootare lo smartphone?** No, Teslaudio è progettato per funzionare senza root.

**Il Client ID Spotify è obbligatorio?** No. È richiesto soltanto per alcune funzioni aggiuntive.

**Perché Android chiede una VPN?** Serve a rendere raggiungibile il player dal browser della Tesla usando l'indirizzo locale `6.6.6.6:8080`.

**L'app può rimanere attiva in background?** Sì, ma le impostazioni di risparmio energetico di Android possono limitarla. Teslaudio propone l'esclusione dall'ottimizzazione batteria, che rimane facoltativa.

**Termux mostra HTTP 429 / Too Many Requests?** Il mirror dei pacchetti è temporaneamente sovraccarico o ha limitato le richieste. Se Teslaudio era già configurato, aggiorna l'APK alla versione corretta che riutilizza le dipendenze presenti. In caso di installazione iniziale, apri Termux, esegui `termux-change-repo`, scegli un altro mirror e riprova. **Non cancellare Debian e non disabilitare le verifiche di sicurezza APT.**

**Non vedo Teslaudio in Spotify?** Assicurati che l'hotspot sia attivo, che il backend sia avviato e che il dispositivo da cui usi Spotify sia collegato alla stessa rete Wi-Fi. Se il problema persiste, consulta le informazioni di stato nella Home.

**Posso aggiornare Teslaudio senza perdere la configurazione?** Le versioni release firmate con lo stesso certificato possono aggiornarsi normalmente. Il passaggio da debug a release può richiedere la disinstallazione, con conseguente perdita delle impostazioni locali.

## Per sviluppatori

Il progetto è open source. Per build da sorgente, firma degli APK e diagnostica avanzata consulta:

- [Guida a build e release](docs/RELEASING.md)
- [Tasker e Routine Samsung](docs/AUTOMATIONS.md)
- [Workflow GitHub Actions](.github/workflows/android.yml)

---

*Teslaudio è un progetto indipendente, non ufficialmente affiliato a Tesla o Spotify. Spotify e Tesla sono marchi dei rispettivi proprietari.*
