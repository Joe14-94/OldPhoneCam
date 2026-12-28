# Publier une version

## Clé de signature

Android n'accepte une mise à jour que si elle porte la même signature. **Clé perdue : plus aucune mise à jour possible. Clé volée : quelqu'un peut publier une fausse mise à jour.** Gardez deux copies hors ligne et ne la mettez jamais dans le dépôt.

1. Créez la clé une seule fois :

   ```
   keytool -genkeypair -v -keystore ../sentinelle-publication.jks -alias sentinelle -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Sentinelle"
   ```

2. Copiez `signature.properties.exemple` en `signature.properties` et complétez-le. Ce fichier est ignoré par Git.
3. Compilez, puis contrôlez la signature :

   ```
   ./gradlew :app:testDebugUnitTest :app:assembleRelease :app:lintRelease :alertes:lintRelease
   apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
   ```

   Le nom affiché doit être celui de votre clé, pas `Android Debug`.

## Avant chaque version

- Augmenter `versionCode` et `versionName` dans `app/build.gradle.kts` **et** `alertes/build.gradle.kts`.
- Faire réussir les tests et les contrôles, puis essayer une mise à jour par-dessus la version précédente.
- Joindre les APK et leurs empreintes SHA-256 à la version GitHub, avec les textes du dossier `licences/`.
- Vérifier l'absence de clé, d'adresse personnelle et d'image réelle dans les fichiers et les captures.
