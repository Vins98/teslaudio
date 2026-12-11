# Automazioni Teslaudio — Tasker / Routine Samsung / scorciatoie

Teslaudio espone due azioni esplicite attraverso `it.teslaudio.android.MainActivity`:

| Comando | Action Android |
|---|---|
| Avvia | `it.teslaudio.android.action.START` |
| Arresta | `it.teslaudio.android.action.STOP` |

L'app è `it.teslaudio.android`, il componente completo è `it.teslaudio.android/.MainActivity`.

## Prima configurazione (una sola volta)

Apri normalmente Teslaudio, configura Termux, concedi RUN_COMMAND e VPN, inserisci la Soloist API Key e completa almeno un avvio. In **Impostazioni → Automazioni** abilita **Comandi esterni**. È una scelta esplicita di sicurezza: qualsiasi altra app che possa inviare un Intent all'Activity esportata potrà avviare/arrestare Teslaudio; puoi revocarla in qualsiasi momento.

Le scorciatoie **Avvia** e **Arresta** sono presenti anche nel menu che appare tenendo premuta l'icona di Teslaudio nel launcher. Una volta abilitata l'automazione, non mostrano conferme per ogni azione. Non ripetono la prima configurazione se già completata. Le azioni sono idempotenti: Avvia su un servizio già attivo, o Arresta su un servizio già fermo, non avviano altri backend.

## Tasker — Send Intent

1. Crea un Task → **Send Intent**.
2. **Action:** `it.teslaudio.android.action.START` (oppure `it.teslaudio.android.action.STOP`).
3. **Package:** `it.teslaudio.android`.
4. **Class:** `it.teslaudio.android.MainActivity`.
5. **Target:** `Activity`.

È anche possibile usare, con ADB o in shell:

```bash
am start -n it.teslaudio.android/.MainActivity -a it.teslaudio.android.action.START
am start -n it.teslaudio.android/.MainActivity -a it.teslaudio.android.action.STOP
```

## Samsung Modes and Routines

Quando One UI offre l'avvio di una **scorciatoia dell'app**, usa le azioni **Avvia** o **Arresta** pubblicate da Teslaudio. La disponibilità dipende dalla versione di One UI e dai trigger/azioni supportati; non tutte le Routine consentono di lanciare Intent personalizzati o scorciatoie senza passare dall'interfaccia utente.

## Limiti Android

Le azioni sono gestite da una Activity, quindi **possono portare Teslaudio in primo piano**. Android limita gli avvii di Activity e foreground service effettuati da app in background (specialmente da Android 14): l'esecuzione completamente invisibile non può essere garantita a Tasker/Routine in ogni circostanza. I permessi Termux, VPN e ottimizzazione batteria devono essere già configurati per l'esecuzione senza richieste all'utente. Il comando della notifica **Arresta** resta separato e chiede conferma, perché è un comando umano e non un'automazione autorizzata.

## Sicurezza

Nessuna credenziale Spotify viene trasferita negli Intent di automazione. L'opzione **Comandi esterni** è disabilitata per impostazione predefinita e richiede una conferma una tantum. Non esportare i servizi Termux o VPN senza protezioni: i soli Intent di Activity sono la superficie pubblica prevista.
