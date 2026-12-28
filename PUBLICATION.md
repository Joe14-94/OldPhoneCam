# Publier une version

## Clé de signature

Android n'accepte une mise à jour que si elle porte la même signature. **Clé perdue : plus aucune mise à jour possible. Clé volée : quelqu'un peut publier une fausse mise à jour.** Gardez deux copies hors ligne et ne la mettez jamais dans le dépôt.

1. Créez la clé une seule fois :

   ```
   keytool -genkeypair -v -keystore ../sentinelle-publication.jks -alias sentinelle -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Sentinelle"
   ```

2. Copiez `signature.properties.exemple` en `signature.properties` et complétez-le. Ce fichier est ignoré par Git.
3. Lancez `bash publier.sh`. Il fait les tests, compile, signe et place dans `dist/` les deux APK et leurs empreintes. Le nom affiché doit être celui de votre clé, pas `Android Debug`.

### Remplacer une ancienne clé

Des téléphones ont déjà une version signée avec une autre clé ? Créez une fois la preuve de passage, puis ajoutez `lignee=` dans `signature.properties`. La mise à jour garde alors les vidéos et les réglages.

```
apksigner rotate --out ../sentinelle-lignee.bin \
  --old-signer --ks ancienne.keystore --set-installed-data true --set-shared-uid false --set-permission false --set-rollback false --set-auth false \
  --new-signer --ks ../sentinelle-publication.jks
```

## Avant chaque version

- Augmenter `versionCode` et `versionName` dans `app/build.gradle.kts` **et** `alertes/build.gradle.kts`.
- Faire réussir les tests et les contrôles, puis essayer une mise à jour par-dessus la version précédente.
- Créer une « release » GitHub (un simple envoi de code ne prévient personne) avec l'étiquette `vX.Y.Z`, égale à `versionName`, et y joindre les fichiers de `dist/`, sans changer leurs noms : `oldphonecam-camera.apk` et `oldphonecam-alertes.apk`. Alertes la cherche chaque jour et prévient l'utilisateur.
- Joindre aussi une archive du dossier `licences/`.
- Vérifier l'absence de clé, d'adresse personnelle et d'image réelle dans les fichiers et les captures.
