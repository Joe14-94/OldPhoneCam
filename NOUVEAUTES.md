# Nouveautés d'OldPhoneCam

## 0.22.0

### Améliorations

- **Historique des alertes :** Alertes garde 30 jours d'alertes avec leurs photos, triables par type et par caméra, lisibles même si la caméra est injoignable.

### Corrections

- **Notifications :** un mouvement sans personne ni véhicule ne remplace plus la notification d'une personne.
- **Son coupé :** un choc très fort ne déclenche plus d'alerte quand la détection du bruit est coupée.
- **Anciennes alertes :** elles ne reviennent plus après deux redémarrages de la caméra.
- **Limite de charge :** la caméra signale un réglage root lancé mais sans effet. Il faut le réglage `batterie/` de cette version.
- **QR code :** il ne s'affiche plus si l'écran est quitté pendant la vérification de la phrase secrète.
- **Maisons masquées :** une image prise juste avant un changement de masque n'est plus utilisée pour une photo.
- **Parler en direct :** le micro du téléphone est libéré si la liaison ne démarre pas.

## 0.21.2

### Corrections

- **Accueil d'Alertes :** une nouvelle version et le bouton « Mettre à jour » apparaissent en premier, sans faire défiler l'écran.

## 0.21.1

### Corrections

- **Véhicules :** un véhicule qui change de place entre deux analyses est classé « véhicule », même si sa couleur unie montre peu de mouvement.
- **Mises à jour :** la notification et l'écran indiquent les deux étapes, la caméra puis Alertes.

## 0.21.0

### Améliorations

- **Maisons voisines masquées :** dessinez les parties à cacher ; elles le sont dans le direct, les photos, les notifications et les nouvelles vidéos.
- **Véhicules au loin :** un petit objet qui avance est analysé, et enregistré seulement s'il est reconnu.
- **Sélection rapide :** un appui de 2 secondes sur une vidéo permet d'en choisir plusieurs, puis de les archiver ou de les supprimer.
- **Chargement des vidéos :** l'avancement s'affiche, et une liaison coupée reprend où elle en était.

### Corrections

- Le lecteur ne reste plus sur une image sans bouton : la lecture part seule, ou un bouton « Lire » apparaît.
- L'écran de la caméra précise que le root ne suffit pas pour limiter la charge.

## 0.20.0

### Améliorations

- **Plusieurs caméras :** Alertes suit jusqu'à 8 téléphones caméra. Chacun a son nom, ses vidéos, ses alertes et ses accès, séparés des autres.
- **Synthèse des versions :** Alertes affiche les améliorations et les corrections avant une mise à jour.
- **Sensibilité au bruit :** nouveau niveau « Très faible », et réglage toujours visible avec son effet.
- **Sensibilité de l'image :** faible, normale ou élevée.
- **Avertissements groupés :** une seule ligne résume l'état de toutes les caméras.

### Corrections

- Relier de nouveau une caméra ne coupe plus l'ancien accès si l'appairage échoue.
- L'ombre d'un nuage est mieux distinguée d'un vrai mouvement.
- Oublier une caméra éteinte ne bloque plus l'écran.

## 0.19.1

### Améliorations

- **Appairage par Tor :** le QR code de la caméra fonctionne même si un VPN ou le Wi-Fi bloque la liaison directe.

### Corrections

- Si la caméra ne répond pas, le message est en français, dit quoi vérifier et signale un VPN actif.
- Un QR code expiré n'est plus remplacé tout seul.

## 0.19.0

### Améliorations

- **Espace pour les vidéos :** réglable de 1 à 200 Go.
- **Photo depuis la notification :** visible avant de charger la vidéo.

### Corrections

- Le lecteur montre la miniature, puis la première image, au lieu d'un écran noir.

## 0.18.0

Première version téléchargeable.
