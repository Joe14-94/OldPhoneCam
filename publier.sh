#!/bin/bash
# Compile et signe les deux APK a joindre a une version GitHub, dans dist/. Ne met rien en ligne.
# Reglages lus dans signature.properties. JAVA_HOME et ANDROID_HOME doivent etre definis.
set -e
cd "$(dirname "$0")"
lire() { sed -n "s/^$1=//p" signature.properties | tr -d '\r'; }
[ -f signature.properties ] || { echo "signature.properties manque : voir PUBLICATION.md"; exit 1; }
ls app/src/main/assets/voix/{filme,police}.wav 2>/dev/null && { echo "Voix de Windows presente : lancez ce script depuis la copie publique."; exit 1; }
outil=$(ls -d "$ANDROID_HOME"/build-tools/*/lib/apksigner.jar | tail -1)
CLE_PASSE=$(lire motDePasse); export CLE_PASSE
lignee=$(lire lignee)
signer() {
  # Android 11 et plus : le schema v3 suffit, et lui seul accepte un changement de cle.
  "$JAVA_HOME/bin/java" -jar "$outil" sign --ks "$(lire fichier)" --ks-key-alias "$(lire alias)" --ks-pass env:CLE_PASSE \
    --v1-signing-enabled false --v2-signing-enabled false --v3-signing-enabled true --v4-signing-enabled false \
    ${lignee:+--lineage "$lignee" --rotation-min-sdk-version 30} --out "$2" "$1"
}
rm -rf dist; mkdir dist
./gradlew --console=plain "$@" :app:testDebugUnitTest :app:lintRelease :alertes:lintRelease :alertes:assembleRelease
signer alertes/build/outputs/apk/release/alertes-release.apk dist/oldphonecam-alertes.apk
./gradlew --console=plain "$@" :app:assembleRelease -PalertesSignee="$(pwd -W 2>/dev/null || pwd)/dist/oldphonecam-alertes.apk"
signer app/build/outputs/apk/release/app-release.apk dist/oldphonecam-camera.apk
for f in dist/*.apk; do echo "$f"; "$JAVA_HOME/bin/java" -jar "$outil" verify --min-sdk-version 30 --print-certs "$f" | grep -E "DN|certificate SHA-256"; done
unzip -p dist/oldphonecam-camera.apk assets/alertes.apk | cmp - dist/oldphonecam-alertes.apk && echo "Alertes embarquee : identique"
(cd dist && sha256sum *.apk | tee SHA256SUMS.txt)
