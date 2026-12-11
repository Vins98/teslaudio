# Build e Release Android senza Android Studio

Il workflow [Android · build & release](../.github/workflows/android.yml) esegue Gradle 8.9 con JDK 17 e Android SDK 35 su GitHub Actions.

## Build automatica (APK di prova)

Ogni push su `main` che modifica l'app o la configurazione di build genera `app-debug.apk`:
1. Apri **Actions → Android · build & release**.
2. Seleziona un'esecuzione completata con successo.
3. Scarica l'artefatto `teslaudio-debug-<numero>` da **Artifacts**.
4. Estrai lo ZIP e installa `app-debug.apk` sul telefono.

Puoi anche avviare un'esecuzione manuale con **Run workflow** senza aprire Android Studio.

**Attenzione:** la firma debug generata dai runner di GitHub non è garantita stabile tra build differenti. Questi APK servono ai test e potrebbero richiedere la disinstallazione prima dell'aggiornamento. Per gli aggiornamenti installabili senza disinstallare, configura la firma release qui sotto.

## Firma release: configurazione una tantum

Genera un keystore **sul tuo computer**, non su GitHub:

```bash
keytool -genkeypair -v -keystore teslaudio-release.jks -alias teslaudio -keyalg RSA -keysize 3072 -validity 10000
```

Imposta password forti e conserva **keystore, alias e password in un backup sicuro**. La perdita del keystore impedisce di aggiornare le installazioni firmate con quella chiave.

Crea questi quattro secret in **GitHub → Settings → Secrets and variables → Actions → New repository secret**:

| Nome secret | Valore |
|---|---|
| `TESLAUDIO_KEYSTORE_BASE64` | Output di `base64 < teslaudio-release.jks | tr -d '\\n'` (deve essere un'unica riga) |
| `TESLAUDIO_KEYSTORE_PASSWORD` | Password del keystore |
| `TESLAUDIO_KEY_ALIAS` | `teslaudio` |
| `TESLAUDIO_KEY_PASSWORD` | Password della chiave (può coincidere con quella del keystore) |

Il file `.jks` e le password **non devono mai essere committati nel repository**. Il runner decodifica il keystore in uno spazio temporaneo e lo cancella al termine del build.

## Pubblicare una nuova Release

Dopo aver configurato i secret:

```bash
git checkout main
git pull --ff-only
git tag -a v1.0.0-beta.1 -m "Teslaudio Android 1.0 beta 1"
git push origin v1.0.0-beta.1
```

Il workflow compila `app-release.apk`, lo firma usando il keystore salvato nei secret, lo rinomina `teslaudio-v1.0.0-beta.1.apk` e lo allega automaticamente alla **GitHub Release**.

Visita https://github.com/Vins98/teslaudio/releases

Usa un nuovo tag a ogni release (`v1.0.0-beta.2`, `v1.0.0`, ...). I tag contenenti `-` vengono pubblicati come prerelease. L'APK sarà scaricabile direttamente dalla Release.

Se mancano i secret, la build da tag **fallisce intenzionalmente** e non pubblica un APK unsigned o debug come release definitiva.

Il numero di versione Android deriva dal tag; il `versionCode` aumenta con il numero delle esecuzioni GitHub Actions. Per mantenere aggiornabilità, crea sempre i tag dopo i precedenti.

**Nota:** gli APK debug e release hanno certificati differenti. Per passare dalla beta debug alla prima release firmata potrebbe essere necessario disinstallare l'app. Le release successive useranno lo stesso certificato.

## Risoluzione problemi

- Se la build fallisce, apri la scheda **Actions**, poi il job **Build Android APK** e il log del passaggio fallito.
- Un workflow verde indica soltanto che la compilazione è riuscita; non sostituisce i test reali su Termux e browser Tesla.
- Se ricevi "Resource not accessible by integration" durante la pubblicazione, verifica che Actions possa creare Release e che `GITHUB_TOKEN` disponga di `contents: write`.
