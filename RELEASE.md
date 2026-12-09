# Firmare e pubblicare WiFix (chiavi solo sul PC, protette con GPG)

Android firma gli APK solo con un certificato X.509 (file `.jks` di `keytool`): è il "timbro".
Timbro e password stanno in **`pass`**, quindi cifrati con la tua chiave GPG:

- `wifix/keystore-password` → la password
- `wifix/keystore-file` → il file `.jks` (salvato come testo base64)

GPG serve anche a **firmare** l'APK pubblicato (`.asc`) e i tag git. Le chiavi non escono mai
dal PC e non stanno mai in chiaro sul disco: si aprono solo in memoria (tmpfs) quando servono.

Nei comandi sostituisci `TUA_EMAIL` con l'email della tua chiave GPG.

---

## A. Configurazione (una volta sola)

### 1. Pacchetti (Arch)
```bash
sudo pacman -S --needed gnupg pass github-cli jdk17-openjdk
```

### 2. Controlla la tua chiave GPG
```bash
gpg --list-secret-keys --keyid-format long
```
Ti serve l'ID dopo `sec   rsa4096/` (o `ed25519/`), per esempio `ABCD1234EF567890`.
Se non hai una chiave: `gpg --full-generate-key`.
```bash
export GPGID=ABCD1234EF567890      # il tuo ID
```

### 3. Password del timbro, generata direttamente in `pass`
Solo lettere e numeri: alcuni simboli verrebbero letti male da `keystore.properties`.
```bash
pass ls >/dev/null || pass init "$GPGID"     # solo se pass non è ancora inizializzato
pass generate --no-symbols wifix/keystore-password 40
```

### 4. Crea il timbro in memoria (tmpfs), mai su disco
```bash
umask 077
TMP="$XDG_RUNTIME_DIR/wifix-key"; mkdir -p "$TMP"
PW="$(pass show wifix/keystore-password)"
keytool -genkeypair -v \
  -keystore "$TMP/wifix-release.jks" -storetype PKCS12 \
  -storepass "$PW" -keypass "$PW" \
  -alias wifix -keyalg RSA -keysize 4096 -validity 10000 \
  -dname "CN=WiFix, O=saxs2224"
```

### 5. Salva il timbro in `pass` e cancella il file in chiaro
```bash
base64 -w0 "$TMP/wifix-release.jks" | pass insert -m wifix/keystore-file
shred -u "$TMP/wifix-release.jks"; rmdir "$TMP"; unset PW
pass ls wifix
```

### 6. Verifica che si riapra
```bash
TMP="$XDG_RUNTIME_DIR/wifix-key"; mkdir -p -m 700 "$TMP"
pass show wifix/keystore-file | base64 -d > "$TMP/wifix-release.jks"
keytool -list -v -storetype PKCS12 -keystore "$TMP/wifix-release.jks" \
  -storepass "$(pass show wifix/keystore-password)" | grep -E "Alias|SHA256"
shred -u "$TMP/wifix-release.jks"; rmdir "$TMP"
```
Deve comparire `Alias name: wifix` e un'impronta SHA256: annotala.

### 7. Backup (fondamentale: se perdi il timbro non puoi più aggiornare l'app)
- la cartella `~/.password-store/` (o `pass git push`, se sincronizzi `pass` con git)
- la tua chiave GPG privata: `gpg --export-secret-keys --armor "$GPGID" > gpg-privata.asc`

Servono **entrambi**: lo store di `pass` senza la chiave GPG è illeggibile.

### 8. Firma GPG dei tag su GitHub (bollino "Verified")
```bash
git config --global user.signingkey "$GPGID"
git config --global tag.gpgSign true
gpg --armor --export "$GPGID"     # incolla in GitHub → Settings → SSH and GPG keys → New GPG key
```
L'email della chiave GPG deve essere tra le email del tuo account GitHub.

### 9. Login di `gh` (per caricare la release)
```bash
gh auth login
```

---

## B. Pubblicare una versione (ogni release)

### 1. Versione e changelog
- `app/build.gradle.kts`: `versionCode` +1 (sempre crescente), `versionName` (es. `1.0.1`)
- `fastlane/metadata/android/it-IT/changelogs/<versionCode>.txt` (e `en-US`)
- commit e push

### 2. Decifra la chiave in memoria e compila
```bash
cd ~/WiFix                      # la cartella del repository
VER=1.0.0                       # = versionName
umask 077
TMP="$XDG_RUNTIME_DIR/wifix-key"; mkdir -p "$TMP"
pass show wifix/keystore-file | base64 -d > "$TMP/wifix-release.jks"
PW="$(pass show wifix/keystore-password)"
cat > "$TMP/keystore.properties" <<EOF
storeFile=$TMP/wifix-release.jks
storePassword=$PW
keyAlias=wifix
keyPassword=$PW
EOF
ln -sf "$TMP/keystore.properties" keystore.properties   # il file vero resta in memoria
./gradlew clean assembleRelease
```

### 3. Pulisci subito chiave e password
```bash
shred -u "$TMP/keystore.properties" "$TMP/wifix-release.jks"; rm keystore.properties; rmdir "$TMP"; unset PW
```

### 4. Controlla la firma dell'APK
```bash
cp app/build/outputs/apk/release/app-release.apk "WiFix-$VER.apk"
"$ANDROID_HOME/build-tools/34.0.0/apksigner" verify --print-certs "WiFix-$VER.apk" | head -n 3
```
Deve comparire `CN=WiFix, O=saxs2224`, **non** `Android Debug`.

### 5. Firma GPG dell'APK + checksum
```bash
sha256sum "WiFix-$VER.apk" > "WiFix-$VER.apk.sha256"
gpg --armor --detach-sign --local-user "$GPGID" "WiFix-$VER.apk"
gpg --verify "WiFix-$VER.apk.asc" "WiFix-$VER.apk"
```

### 6. Tag firmato e release
```bash
git tag -s "v$VER" -m "WiFix $VER"
git push origin "v$VER"
gh release create "v$VER" \
  "WiFix-$VER.apk" "WiFix-$VER.apk.asc" "WiFix-$VER.apk.sha256" \
  --title "WiFix $VER" \
  --notes-file "fastlane/metadata/android/it-IT/changelogs/$(grep -oP 'versionCode = \K[0-9]+' app/build.gradle.kts).txt"
rm "WiFix-$VER.apk" "WiFix-$VER.apk.asc" "WiFix-$VER.apk.sha256"
```
Per una versione di test aggiungi `--prerelease`.

---

## Verifica per chi scarica
```bash
gpg --verify WiFix-1.0.0.apk.asc WiFix-1.0.0.apk
sha256sum -c WiFix-1.0.0.apk.sha256
```
