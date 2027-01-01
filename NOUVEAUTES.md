# Nouveautés d'OldPhoneCam

## 0.32.0

### Améliorations

- **Après une mise à jour :** tant que la caméra n'est pas revenue, Alertes affiche qu'elle redémarre et depuis combien de temps, au lieu de « Injoignable ». À distance, par Tor, l'accès peut prendre plusieurs minutes. Sans réponse après 30 minutes, Alertes le signale.
- **Durée de la coupure :** l'historique indique combien de temps la liaison a mis à revenir après la mise à jour de la caméra, ou après celle d'Alertes. La première mesure pour la caméra viendra avec la mise à jour suivante.

## 0.31.0

### Améliorations

- **Recadrage :** un cadre se déplace et se redimensionne au doigt sur toute l'image, dans tous les sens, en gardant ses proportions. « Filmer ce cadre » l'enregistre, « Annuler » garde l'ancien. L'image se coupe environ une seconde à l'ouverture et à la validation. Pendant le réglage, la caméra filme l'image entière ; les masques restent actifs.
- **Accès et activité :** un bouton dans les réglages de chaque caméra ouvre directement son journal des connexions, des refus et des activations.

## 0.30.1

### Améliorations

- **Mise au point :** un bouton sous le direct de chaque caméra mène au réglage. L'accueil d'Alertes a aussi un bouton « Ouvrir les réglages de la caméra ».
- **Historique complet :** Alertes garde toutes les notifications qu'elle affiche, y compris celles qu'elle crée quand la caméra ne répond pas : caméra perdue, retour, accès refusé et mises à jour.
- **Nouveautés :** avant une mise à jour, Alertes ne montre que ce qui change depuis la version installée.
- **Retour d'une caméra :** Alertes réessaie plus souvent la liaison directe quand Tor ne répond pas.

### Corrections

- **Petite zone surveillée :** une zone d'une seule case ne pouvait jamais déclencher. Elle déclenche maintenant.
- **Alerte et vidéo :** une personne reconnue après la fin d'une vidéo est rattachée à la vidéo où elle a été vue, et non à la suivante.
- **Micro :** couper puis réactiver très vite la surveillance ne lance plus deux écoutes à la fois.
- **Horloge du téléphone :** si elle recule, la vidéo la plus récente n'est plus effacée comme si elle était ancienne.
- **Mises à jour simultanées :** la caméra n'en reçoit qu'une à la fois, pour ne pas manquer de mémoire.

## 0.30.0

### Corrections

- **Fausses alertes la nuit :** le soir et la nuit, une lumière qui s'allume ou s'éteint ne déclenche plus l'alerte « Caméra masquée, déplacée ou sans lumière ». En contrepartie, un cache posé la nuit n'est signalé que vers 10 h, si l'image est encore noire, et une caméra déplacée la nuit peut ne pas être signalée. En journée, rien ne change.

## 0.29.0

### Améliorations

- **Accès et activité :** le journal des connexions, des refus et des activations passe des réglages de la caméra à l'onglet Historique d'Alertes, pour toutes les caméras à la fois. Il se trie par type et par caméra. Dans un navigateur ou sur le téléphone-caméra, il reste dans les réglages.

## 0.28.0

### Améliorations

- **Mise au point bloquée :** derrière une vitre, chaque caméra peut rester réglée au loin, ou à 10, 5 ou 2 m environ, au lieu de viser les gouttes de pluie. À choisir dans les réglages de la caméra.
- **Droits par téléphone :** dans « Téléphones reconnus », chaque téléphone est en accès complet ou en consultation. En consultation, il reçoit les alertes et regarde le direct et les vidéos, mais la caméra refuse toute autre commande. La liste montre aussi la référence de chaque téléphone.
- **Confirmation avant de désactiver :** la page de la caméra demande maintenant une confirmation, comme l'accueil d'Alertes.
- **Notifications par caméra :** sur l'accueil d'Alertes, un bouton coupe ou réactive les notifications d'une caméra sur ce téléphone. La caméra continue de filmer et les alertes restent dans l'historique.

## 0.27.0

### Améliorations

- **Zones de détection plus précises :** la grille a quatre fois plus de cases. Les réglages existants sont conservés.
- **Journal de la caméra :** il indique la référence du téléphone qui se connecte et chaque activation ou désactivation de la surveillance.

### Corrections

- **Route exclue :** une personne ou un véhicule n'est retenu que si l'endroit où il touche le sol est dans une zone surveillée. Un véhicule qui passait sur une route exclue pouvait encore déclencher une alerte.

## 0.26.1

### Améliorations

- **Mise à jour d'une caméra :** la confirmation à l'écran n'est annoncée que pour une caméra sous Android 11. La caméra doit indiquer sa version d'Android, donc être déjà en 0.26.1.

## 0.26.0

Le cadrage et le zoom demandent une caméra en 0.26.0.

### Améliorations

- **Cadrage de la caméra :** bouton « Cadrer » sous le direct, pour ne filmer qu'une partie de la vue, jusqu'à 4 fois plus près. Ce qui est hors cadre n'est ni filmé ni surveillé. Les masques et les zones suivent le cadre.
- **Zoom à l'écran :** écartez deux doigts sur le direct, une vidéo ou une photo pour l'agrandir, puis faites-la glisser. L'enregistrement ne change pas.
- **Désactiver depuis l'accueil :** Alertes a un bouton pour couper la surveillance de chaque caméra, après confirmation.
- **Vocabulaire :** la surveillance est maintenant « activée » ou « désactivée », au lieu d'« armée » ou « désarmée ».

### Corrections

- **Surveillance activée ou désactivée :** l'accueil d'Alertes pouvait montrer l'ancien état pendant 50 secondes.

## 0.25.0

Le direct en vidéo demande une caméra en 0.25.0. Le suivi des mises à jour demande Alertes en 0.25.0.

### Améliorations

- **Direct fluide :** le direct est une vraie vidéo, avec environ une seconde de retard. Si la liaison ne suit pas, les photos reviennent et la vidéo est réessayée plus tard.
- **Son du direct :** bouton « Écouter » sous l'image, si le son des vidéos est activé sur la caméra.
- **Suivi des mises à jour :** une barre montre le téléchargement, l'envoi à la caméra, puis l'attente de son redémarrage. Le résultat reste affiché.

## 0.24.1

### Améliorations

- **Batterie des caméras :** l'accueil d'Alertes montre le niveau de chaque caméra et un symbole de prise si elle est branchée. La caméra doit être en 0.24.1.
- **Repère de lecture :** un trait rouge montre l'image lue par rapport à toute la vidéo.
- **Lecteur :** l'écran se place sur la vidéo dès qu'elle est ouverte.
- **Liaison lente :** la lecture s'arrête le temps de prendre de l'avance, et la page dit pourquoi une vidéo doit arriver entière.

### Corrections

- **Lecture immédiate :** un trou dans le son ne bloque plus la lecture jusqu'à la fin du chargement, pour les nouvelles vidéos.
- **Même vidéo :** la rouvrir pendant son chargement ne fait plus échouer la lecture.

## 0.24.0

Les anciennes vidéos restent lisibles, sans changement. Les nouvelles ne se lisent pas avec une caméra revenue à une version précédente.

### Améliorations

- **Lecture immédiate :** une nouvelle vidéo démarre dès sa première seconde reçue. Avancer ne charge que la partie utile.
- **Coupure de courant :** la vidéo en cours est écrite au fur et à mesure. Seules les dernières secondes peuvent manquer, et le lecteur le signale.
- **Moins d'écritures :** la caméra n'écrit plus plusieurs fois le début de chaque vidéo.

### Corrections

- **Stockage trop lent ou plein :** la partie déjà enregistrée d'une vidéo est conservée, au lieu de perdre toute la vidéo.

## 0.23.0

### Améliorations

- **Voitures la nuit :** une lumière qui avance droit et à vitesse régulière est classée « véhicule ». Les seuils restent à régler sur de vraies nuits.
- **Alertes plus simple :** barre Accueil, Historique, Partager et Réglages, et bouton Accueil quand une caméra est ouverte.
- **Partage par QR code :** un code installe Alertes sur un autre téléphone, un second lui donne accès à une caméra.
- **Tableau de bord :** Alertes liste chaque caméra avec son état et sa version, ainsi que la version d'Alertes, avec les boutons de mise à jour.
- **Moins de travail pour la caméra :** analyse de l'image allégée, reconnaissance espacée une fois une personne reconnue.
- **Page plus légère :** elle est envoyée compressée, et ne demande plus l'état de la caméra quand elle est cachée.

### Corrections

- **Tombée de la nuit :** elle ne déclenche plus l'alerte « Caméra masquée ». Une lumière qui s'éteint d'un coup le peut encore.
- **Caméra en retard :** Alertes propose encore de mettre à jour une caméra quand Alertes est déjà à jour.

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
