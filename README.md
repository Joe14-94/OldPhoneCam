<img src="logo.svg" alt="" width="96">

# OldPhoneCam

> Turn your old Android phone into a private security camera: no account, no subscription, no third-party server.

Transforme un ancien téléphone Android en caméra de surveillance, sans compte, sans abonnement et sans serveur tiers.

- **OldPhoneCam** s'installe sur le téléphone qui filme.
- **OldPhoneCam Alertes** s'installe sur votre téléphone : notifications avec photo, image en direct, vidéos et réglages. Elle est contenue dans OldPhoneCam.

> **État du projet : version d'essai.** L'application a été essayée sur un seul téléphone-caméra réel (Xiaomi Mi 8, Android 15) et sur des téléphones virtuels Android 11. Ne comptez pas uniquement sur elle pour votre sécurité.

## Ce qu'elle fait

- Détecte les mouvements et les bruits, puis reconnaît sur place les personnes et les véhicules (voiture, camion, bus, moto, vélo). Aucune image n'est envoyée à un service d'analyse.
- Chiffre chaque vidéo dès son enregistrement. Si le téléphone s'éteint, la vidéo en cours est conservée, moins ses dernières secondes en cas de coupure brutale.
- Montre une grande photo de la détection avant de télécharger la vidéo, et télécharge toutes les vidéos d'une période.
- Montre dans la visionneuse et sur la photo d'alerte où la détection a eu lieu.
- Trie et filtre les vidéos par déclencheur et par caméra. Supprime les plus anciennes, jamais les archives.
- Se relie par QR code à usage unique ou par phrase secrète, et tient un journal des connexions.
- Fonctionne à distance par Tor (inclus) ou par votre propre VPN.

## Ce qu'il faut

- Un téléphone **Android 11 ou plus récent, processeur 64 bits (arm64)**, branché et connecté au Wi-Fi.
- Un second téléphone Android 11 ou plus pour recevoir les alertes.

## Installation

Télécharger la dernière version : [OldPhoneCam pour le téléphone qui filme](https://github.com/Joe14-94/OldPhoneCam/releases/latest/download/oldphonecam-camera.apk), [OldPhoneCam Alertes pour votre téléphone](https://github.com/Joe14-94/OldPhoneCam/releases/latest/download/oldphonecam-alertes.apk).

Voir [INSTALLATION.md](INSTALLATION.md). **Lisez d'abord la partie sur la batterie** : un vieux téléphone branché en permanence peut voir sa batterie gonfler et prendre feu.

## Compiler

Il faut un JDK 17 et le SDK Android 36. Le premier lancement télécharge le modèle de reconnaissance et vérifie son empreinte.

```
./gradlew :app:testDebugUnitTest :app:assembleRelease
```

L'APK se trouve dans `app/build/outputs/apk/release/`. Sans clé de publication, il est signé avec la clé d'essai de votre PC : gardez-le pour vous. Pour le distribuer, suivez [PUBLICATION.md](PUBLICATION.md).

Les messages parlés sont créés par la synthèse vocale du téléphone qui filme : une voix française doit y être installée. Pour en fournir d'autres dans votre APK : `powershell -File voix.ps1` sous Windows, pour votre usage seulement, ou vos propres enregistrements WAV (16 bits) dans `app/src/main/assets/voix/`, sous les noms `filme.wav` et `police.wav`.

## Organisation

| Dossier | Contenu |
|---|---|
| `app/` | Application caméra et page web de réglage |
| `app/.../coeur/` | Logique sans Android : chiffrement, serveur, détection. Couverte par les tests |
| `alertes/` | Application du téléphone qui reçoit les alertes |
| `commun/`, `commun-res/` | Écrans et explications partagés |
| `natif/` | Tor, tel que publié par le projet Tor |
| `batterie/` | Limite de charge pour Xiaomi Mi 8 rooté seulement |

L'application s'appelait « Sentinelle » : ce nom reste dans les identifiants techniques (`local.sentinelle.camera`), pour permettre la mise à jour des installations existantes.

## Limites connues

- Une personne ou un véhicule peut ne pas être reconnu, surtout de nuit ou de loin.
- Le type de véhicule est indicatif : le modèle confond parfois voiture et camion.
- Au plus 8 caméras par application Alertes.
- La phrase secrète ne peut pas être changée. Sans elle et sans téléphone relié, les vidéos sont perdues.
- Tous les téléphones reliés ont les mêmes droits et la même clé de lecture.
- Certaines marques arrêtent les applications ouvertes longtemps.

## Vie privée

Filmez votre propriété, pas la rue ni vos voisins, et prévenez les personnes qui vivent ou travaillent sur place. Les règles dépendent de votre pays.

## Sécurité et licences

OldPhoneCam est un logiciel libre, sous [licence GPL version 3](LICENSE) (`GPL-3.0-only`). Vous pouvez l'utiliser, le modifier et le redistribuer, à condition de fournir le code source de vos versions distribuées sous la même licence. Il est fourni **sans aucune garantie**.

Faille de sécurité : [SECURITY.md](SECURITY.md). Composants tiers : [LICENCES-TIERCES.md](LICENCES-TIERCES.md).
