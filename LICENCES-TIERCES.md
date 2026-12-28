# Composants tiers

Le code propre à OldPhoneCam est sous GPL version 3 (fichier `LICENSE`). Les composants ci-dessous gardent leur licence.

| Composant | Rôle | Licence |
|---|---|---|
| Tor 0.4.9.18 (Tor Expert Bundle 16.0.4), avec libevent, OpenSSL, zlib et zstd | Accès à distance | Voir `licences/tor/` |
| LiteRT 1.4.2, Google | Exécute le modèle de reconnaissance | Apache 2.0 |
| ZXing core 3.5.3 | Crée et lit les QR codes | Apache 2.0 |
| Bibliothèque standard Kotlin | Langage | Apache 2.0 |
| Gradle Wrapper | Compilation | Apache 2.0 |
| JUnit 4.13.2 | Tests, absent de l'APK | EPL 1.0 |

Le texte de la licence Apache 2.0 est dans `licences/Apache-2.0.txt`.

## Téléchargé à la compilation

**Modèle EfficientDet-Lite2**, publié par TensorFlow (Google) et entraîné sur COCO. Il n'est pas dans ce dépôt : adresse et empreinte figurent dans `modele-PROVENANCE.txt`. Licence Apache 2.0, d'après [la page de TensorFlow sur Kaggle](https://www.kaggle.com/models/tensorflow/efficientdet/tfLite/lite2-detection-metadata), consultée le 28/12/2026. Il est inclus dans l'APK.

## Non fourni

**Messages parlés** : le téléphone les crée avec sa propre synthèse vocale. Ceux de `voix.ps1` utilisent une voix de Windows, dont le droit de redistribution n'est pas établi : ne les mettez pas dans un APK publié.
