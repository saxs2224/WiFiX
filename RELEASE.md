# Firmare e pubblicare WiFix (chiavi solo sul PC, protette con GPG)

Android firma gli APK solo con un certificato X.509 (file `.jks` di `keytool`).
La chiave Android **e** la sua password vengono salvate insieme in un unico file cifrato con la
tua chiave GPG (`~/.android-keys/wifix-signing.tar.gpg`). GPG serve anche a **firmare** l'APK
pubblicato (`.asc`) e i tag git. Le chiavi non escono mai dal PC e non stanno mai in chiaro sul disco.

Nei comandi sostituisci `TUA_EMAIL` con l'email della tua chiave GPG.

---

## A. Configurazione (una volta sola)

### 1. Pacchetti (Arch)
```bash
sudo pacman -S --needed gnupg github-cli jdk17-openjdk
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

### 3. Crea chiave Android e password in memoria (tmpfs), mai su disco
Password: 40 caratteri casuali, solo lettere e numeri (alcuni simboli verrebbero letti male da
`keystore.properties`).
```bash
umask 077
TMP="$XDG_RUNTIME_DIR/wifix-key"; mkdir -p "$TMP"
LC_ALL=C tr -dc 'A-Za-z0-9' < /dev/urandom | head -c 40 > "$TMP/password.txt"
PW="$(cat "$TMP/password.txt")"
keytool -genkeypair -v \
  -keystore "$TMP/wifix-release.jks" -storetype PKCS12 \
  -storepass "$PW" -keypass "$PW" \
  -alias wifix -keyalg RSA -keysize 4096 -validity 10000 \
  -dname "CN=WiFix, O=saxs2224"
```

### 4. Salva chiave + password dentro GPG e cancella i file in chiaro
```bash
mkdir -p ~/.android-keys && chmod 700 ~/.android-keys
tar -C "$TMP" -cf - wifix-release.jks password.txt | \
  gpg --encrypt --recipient "$GPGID" --output ~/.android-keys/wifix-signing.tar.gpg
shred -u "$TMP/wifix-release.jks" "$TMP/password.txt"; rmdir "$TMP"; unset PW
```

### 5. Verifica che si decifri
```bash
TMP="$XDG_RUNTIME_DIR/wifix-key"; mkdir -p -m 700 "$TMP"
gpg --decrypt ~/.android-keys/wifix-signing.tar.gpg | tar -C "$TMP" -xf -
keytool -list -v -storetype PKCS12 -keystore "$TMP/wifix-release.jks" \
  -storepass "$(cat "$TMP/password.txt")" | grep -E "Alias|SHA256"
shred -u "$TMP/wifix-release.jks" "$TMP/password.txt"; rmdir "$TMP"
```
Deve comparire `Alias name: wifix` e un'impronta SHA256: annotala.

### 6. Backup (fondamentale: se perdi la chiave non puoi più aggiornare l'app)
Su una chiavetta offline:
- `~/.android-keys/wifix-signing.tar.gpg`
- la tua chiave GPG privata: `gpg --export-secret-keys --armor "$GPGID" > gpg-privata.asc`

Servono **entrambi**: il primo senza la chiave GPG è illeggibile.

### 7. Firma GPG dei tag su GitHub (bollino "Verified")
```bash
git config --global user.signingkey "$GPGID"
git config --global tag.gpgSign true
gpg --armor --export "$GPGID"     # incolla in GitHub → Settings → SSH and GPG keys → New GPG key
```
L'email della chiave GPG deve essere tra le email del tuo account GitHub.

### 8. Login di `gh` (per caricare la release)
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
gpg --decrypt ~/.android-keys/wifix-signing.tar.gpg | tar -C "$TMP" -xf -
PW="$(cat "$TMP/password.txt")"
cat > keystore.properties <<EOF
storeFile=$TMP/wifix-release.jks
storePassword=$PW
keyAlias=wifix
keyPassword=$PW
EOF
./gradlew clean assembleRelease
```

### 3. Pulisci subito chiave e password
```bash
shred -u keystore.properties "$TMP/wifix-release.jks" "$TMP/password.txt"; rmdir "$TMP"; unset PW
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
