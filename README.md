# WiFix

Analizzatore Wi-Fi per Android (pensato per **Pixel 7a con GrapheneOS**), in Material You,
**senza Google e senza telemetria**.

Versione attuale: **1.0.0**.

## Funzioni

- **Reti**: tutti gli AP, con SSID, BSSID, RSSI, canale, banda (2.4/5/6 GHz), larghezza, standard
  (Wi-Fi 4–7), sicurezza e distanza stimata.
- **Canali**: grafico a campane per banda, con zoom (pizzica) e scorrimento. Il doppio tocco torna alla
  vista intera, il tocco su una campana apre il popup della rete.
- **Filtro globale** (icona in alto): nome o BSSID (anche con corrispondenza esatta), bande, sicurezza e
  segnale minimo. Vale per lista e grafico e resta salvato.
- **Distanza**: stimata dal segnale e, sugli AP che lo supportano, **misurata con Wi-Fi RTT** (802.11mc/az).
- **Collegamento a un BSSID preciso**, per esempio un singolo AP di eduroam: Personal, Open/OWE ed
  Enterprise (TTLS/PEAP), con import del profilo `.eap-config`.
- **Test di connettività**: ping ICMP/TCP (min/medio/max, jitter, perdita), DNS, latenza HTTP, download e
  upload multi-flusso, sulla connessione classica o sull'AP scelto. Il report si può copiare o condividere.
- **Stato**: dettagli della connessione, storico del segnale e registro del roaming.
- **Registro diagnostico** (Opzioni): eventi e crash dell'app, da condividere per segnalare problemi.

## Come funziona il collegamento a un BSSID

L'app usa l'API pubblica `WifiNetworkSpecifier`: chiede ad Android di associarsi esattamente a quel BSSID.
La connessione è riservata all'app, cioè ai test: le altre app restano sulla loro rete. Con **Disconnetti**
il telefono torna alla rete normale.

**Reti già salvate nelle Impostazioni.** Se SSID e sicurezza coincidono con una rete salvata, Android usa
quella e ignora il BSSID richiesto. Nel dialogo, l'interruttore **"Rete salvata nelle Impostazioni"**
(impostato in automatico) fa chiedere ad Android **solo il BSSID** per aggirare il conflitto. Se non basta,
puoi scegliere un'altra sicurezza (WPA2 invece di WPA3, se l'AP lo consente) oppure dimenticare
temporaneamente la rete.

**GrapheneOS.** Se è attivo "Disattiva automaticamente il Wi-Fi", impostalo almeno a 2–5 minuti, oppure su
"Mai". Altrimenti il sistema può spegnere il Wi-Fi durante il cambio di AP.

### eduroam

1. Scarica il profilo del tuo ente in formato **eap-config** da cat.eduroam.org.
2. Tocca un AP eduroam → **Connetti a questo AP** → **Importa .eap-config**.
3. Inserisci **identità** e **password** → **Connetti**.

Senza certificato CA e dominio del server l'app non si collega: con PAP le credenziali potrebbero finire a
un AP falso.

## Privacy

- Solo librerie open source AndroidX/Jetpack Compose e Kotlin. Nessun servizio Google, nessuna analytics,
  nessun crash reporter remoto.
- La rete viene usata solo per i test che avvii tu, verso i server indicati in Opzioni (speed test:
  Cloudflare oppure un server LibreSpeed tuo).
- Password cifrate con AES-256-GCM e chiave non esportabile nel Keystore hardware. Backup e trasferimento
  sono disattivati.
- Il registro diagnostico non contiene password e resta sul telefono finché non lo condividi.
- Il permesso Posizione è imposto da Android per leggere BSSID e scansioni: l'app non usa il GPS.

## Release firmate

Le release si firmano in locale con chiavi protette da GPG: vedi [RELEASE.md](RELEASE.md).

## Compilare e installare (Linux)

```bash
echo "sdk.dir=$HOME/Android/Sdk" > local.properties   # solo la prima volta
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Requisiti: JDK 17, Android SDK (platform 35, build-tools 34), Android 13+ sul telefono.

## Segnalare un problema durante il test

1. Riproduci il problema.
2. Opzioni → **Registro diagnostico** → **Condividi** (oppure **Copia**).
3. Allega il testo insieme a cosa hai fatto e cosa ti aspettavi.

Per i problemi di collegamento è utile anche il log di sistema:

```bash
adb logcat -d | grep -E "WifiNetworkFactory|WifiAutoOff|wpa_supplicant: wlan0|WiFix" | tail -n 200 > wifix.log
```
