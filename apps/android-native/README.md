# Cadenza per Android

Client Android indipendente e non ufficiale per T3 Code, senza affiliazione con T3 Tools. Kotlin, Jetpack Compose e Material 3 Expressive. Questo progetto Gradle è autonomo. I client originali Expo e Nitro restano nel monorepo.

## Avvio

Apri questa cartella in Android Studio oppure usa JDK 17 e Android SDK 36.

```sh
export ANDROID_HOME="$HOME/Android/Sdk"
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Android 9 o successivo, ARM64 o x86-64. Il pacchetto è `io.github.sammydeni.cadenza` e può convivere con l'app ufficiale. La versione debug è per le prove locali. Una distribuzione release richiede una firma propria.

## Accesso con Google fuori casa

1. Scegli **Continua con Google → Verifica nel browser**. T3 può indicare il client pubblico CLI. Conferma soltanto il codice mostrato sul telefono.
2. Accedi con lo stesso account del computer e torna a Cadenza. La verifica serve a trovare gli indirizzi HTTPS gestiti da T3 Connect. Il token OAuth rimane in memoria per la ricerca.
3. Sul computer scelto tocca **Abbina telefono → Crea link su T3**. Genera un link monouso nelle impostazioni di accesso, incollalo in Cadenza e tocca **Collega e apri le chat**. Le volte successive basta **Apri chat**. Devi avere il permesso di creare abbinamenti.
4. Cadenza verifica l’identità del computer prima di usare il codice. Il dispositivo rimane abbinato anche se esci da Google. Per scollegarlo rimuovilo dall’elenco dei computer e revoca la sessione sul server.

Il fork usa il flusso OAuth per dispositivi e l’abbinamento del server. Il redirect Google nativo del client ufficiale è riservato ai pacchetti Android autorizzati da T3. Per usare direttamente la sessione web è disponibile **Apri le chat web**.

## Connessione

Sul computer genera un codice in T3 Code, nelle impostazioni di condivisione e accesso. Scansiona il QR oppure incolla il link completo. Puoi anche inserire l'indirizzo e il codice separatamente. Usa HTTPS o una rete privata affidabile. Se usi HTTP, credenziali e contenuti viaggiano in chiaro. I token salvati sono cifrati tramite Android Keystore.

L'app comunica tramite HTTP e WebSocket con server che parlano il protocollo di orchestrazione 2. Sono disponibili più computer, ricerca e filtri, progetti, chat in streaming, modelli e opzioni, worktree, allegati, coda, approvazioni e domande. Il pulsante cartella accanto alle impostazioni della conversazione apre i file, le modifiche Git e un terminale a righe. Le bozze restano in memoria finché è attiva la sessione dell'app.

## Funzioni della versione 0.5.0

- In Progetti le attività in corso sono in cima. Le sigle indicano il progetto e le piccole icone indicano gli agenti identificati dal computer. Su server senza cronologia potresti dover aprire una chat per vederli entrambi.
- La barra principale contiene Progetti, Utilizzo e Impostazioni e scompare dentro le chat. Utilizzo mostra le quote per tutti i progetti del computer selezionato. Alcuni provider non comunicano questo dato. Il comando Aggiorna richiede una nuova lettura.
- Tocca il nome di un progetto per sfogliarne le cartelle. Il terminale usa una conversazione esistente. Per un worktree apri gli strumenti direttamente dalla sua chat.
- In chat l’attività corrente scorre con i messaggi. Gli output lunghi hanno uno scorrimento interno e un pulsante per richiuderli. Tieni premuto un messaggio per citarlo, copiarlo, selezionare il testo, inserirlo nella bozza o condividerlo.
- In Sessione tocca il nome di un provider per espandere i suoi modelli o usa la ricerca. Puoi regolare il livello di ragionamento, i permessi e le altre opzioni supportate dal modello. Conferma con Applica.
- Puoi filtrare le conversazioni non lette, cercare nei messaggi caricati, copiare, condividere e ascoltare le risposte.
- Gli strumenti del progetto permettono di ripristinare conversazioni archiviate, consultare workflow, issue e pull request e gestire attività pianificate. Per intervenire su issue e pull request apri il collegamento al servizio.
- In File apri il menu accanto a un elemento per scaricarlo, copiarne nome o percorso oppure copiarlo in un’altra cartella. Per incollare, raggiungi la destinazione nello stesso progetto e tocca Incolla. Puoi cambiare il nome prima di confermare. Carica importa un file dal telefono. Nuovo file permette anche di creare le sottocartelle che lo conterranno.
- Copia e caricamento accettano fino a 8 MiB per file. Sui server senza trasferimento binario funzionano solo con testo UTF-8. Il download supporta anche file binari. Le cartelle si scaricano come ZIP. Copia e ZIP accettano fino a 2.000 elementi e 64 MiB per cartella, esclusi i percorsi che il server omette, come `.git` e i collegamenti interrotti.
- Le cartelle vuote si possono scaricare in ZIP ma impediscono la copia. I nomi occupati vengono controllati prima della scrittura. Il server non garantisce l’esclusività se un altro utente crea lo stesso file in quell’istante. Se interrompi una copia, i file già scritti restano nella destinazione.
- L’editor salva file di testo piccoli e completi su server abilitati alla scrittura. Se il contenuto remoto cambia, riapri il file prima di salvare.
- Le impostazioni includono tema, colori dinamici, dimensione del testo e avvisi in primo piano. Non sono disponibili notifiche push. Il terminale a righe non emula un terminale VT completo.

## Dettatura locale

TinyASR è il motore predefinito. Il riconoscimento vocale Android opzionale può trasmettere audio al servizio configurato sul telefono. Le indicazioni offline seguenti valgono per TinyASR.

Puoi aprire la bozza offline anche senza abbinamento. Seleziona italiano o inglese, tocca il microfono e parla. In chat TinyASR aggiorna il testo direttamente nel campo del messaggio, al cursore o al posto della selezione. Il quadrato ferma la dettatura e avvia una rilettura completa che inserisce il testo finale una sola volta. L’anteprima continua richiede più lavoro al processore e può aumentare il consumo della batteria. La X annulla e ripristina la bozza. La registrazione si interrompe dopo cinque minuti. L'audio rimane in memoria sul dispositivo. Il testo è modificabile e l'invio in chat è manuale. Per parlare con un agente è necessario il server.

Il modello Telegram TinyASR `en-es-it-pt` e Silero VAD sono inclusi nell'APK, insieme alle licenze Apache 2.0 e MIT. Per rigenerarli da [TinyASR](https://github.com/dkaraush/tinyasr/tree/c2e03f26442ab2e4b9e14c3919a85eede2f86d84) servono Rust, NDK r28 o successivo e i target Android.

```sh
rustup target add aarch64-linux-android x86_64-linux-android
./scripts/build-tinyasr.sh
```

## Verifica

```sh
./gradlew testDebugUnitTest lintDebug
./gradlew connectedDebugAndroidTest
```

Il test di dettatura usa audio sintetico Piper in italiano e inglese incluso solo nell'APK dei test. Il test di integrazione WorkspaceTest è facoltativo. Richiede un server isolato sulla porta 39421, il progetto Atlas con un repository Git e un file non tracciato sample.txt contenente Cadenza. Inoltra la porta con `adb reverse tcp:39421 tcp:39421` e passa un codice monouso come argomento di strumentazione `loopbackCode`.

## Limiti

Questa versione copre il flusso principale di lavoro remoto. Mancano ancora funzionalità dei client originali come accesso T3 Connect senza codice di abbinamento, notifiche push, browser integrato, gestione completa di issue e pull request, automazioni e provider vocali cloud. Il terminale testuale non emula un terminale VT completo. Il server non offre comandi per eliminare o rinominare file e cartelle.
