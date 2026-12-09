# Firmare e pubblicare WiFix (chiavi solo sul PC, protette con GPG)

Android firma gli APK solo con un certificato X.509 (file `.jks` di `keytool`).
GPG serve a **cifrare** quel file e la sua password, a **firmare** l'APK pubblicato (`.asc`)
e a **firmare** i tag git. Le chiavi non escono mai dal PC.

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

### 3. Portafoglio delle password (`pass`, cifrato con la tua chiave GPG)
Se non usi già `pass`:
```bash
pass init "$GPGID"
```
Genera e salva la password della chiave Android (40 caratteri casuali, solo lettere e numeri:
alcuni simboli, come `\`, verrebbero letti male da `keystore.properties`):
```bash
pass generate --no-symbols wifix/keystore 40
```

### 4. Crea la chiave Android direttamente in memoria (tmpfs), non su disco
```bash
umask 077
TMP="$XDG_RUNTIME_DIR/wifix-key"; mkdir -p "$TMP"
PW="$(pass show wifix/keystore)"
keytool -genkeypair -v \
  -keystore "$TMP/wifix-release.jks" -storetype PKCS12 \
  -storepass "$PW" -keypass "$PW" \
  -alias wifix -keyalg RSA -keysize 4096 -validity 10000 \
  -dname "CN=WiFix, O=saxs2224"
```

### 5. Cifrala con GPG e cancella l'originale in chiaro
```bash
mkdir -p ~/.android-keys && chmod 700 ~/.android-keys
gpg --encrypt --recipient "$GPGID" \
  --output ~/.android-keys/wifix-release.jks.gpg "$TMP/wifix-release.jks"
shred -u "$TMP/wifix-release.jks"; rmdir "$TMP"; unset PW
```

### 6. Verifica che si decifri (e annota l'impronta del certificato)
```bash
gpg --decrypt ~/.android-keys/wifix-release.jks.gpg | \
  keytool -list -v -storetype PKCS12 -keystore /dev/stdin -storepass "$(pass show wifix/keystore)" | \
  grep -E "Alias|SHA256"
```

### 7. Backup (fondamentale: se perdi la chiave non puoi più aggiornare l'app)
Copia su una chiavetta offline:
- `~/.android-keys/wifix-release.jks.gpg`
- `~/.password-store/` (contiene `wifix/keystore.gpg`)
- un export della chiave GPG privata: `gpg --export-secret-keys --armor "$GPGID" > gpg-privata.asc`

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
gpg --decrypt --output "$TMP/wifix-release.jks" ~/.android-keys/wifix-release.jks.gpg
PW="$(pass show wifix/keystore)"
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
shred -u keystore.properties "$TMP/wifix-release.jks"; rmdir "$TMP"; unset PW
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
