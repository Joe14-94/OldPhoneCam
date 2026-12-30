# Installer OldPhoneCam

## 1. Protéger la batterie

Une batterie gardée à 100 % jour et nuit, surtout au chaud, s'use vite, peut gonfler et prendre feu. C'est le principal danger.

- **Solution conseillée : limiter la charge entre 40 et 60 %.** Android ne le permet pas à une application ordinaire. Il faut rooter le téléphone, puis installer un réglage propre au modèle. Celui du dossier `batterie/` n'a été essayé que sur le Xiaomi Mi 8 : **ne l'utilisez pas tel quel sur un autre modèle**.
- **Avant de rooter :** l'opération efface le téléphone, peut le rendre inutilisable et affaiblit ses protections. Consacrez-le à OldPhoneCam.
- **Sans root :** activez la limite de charge d'Android si elle existe (80 ou 85 %), ou utilisez une prise programmable. La protection est moins bonne.
- **Toujours :** retirez la coque, posez le téléphone sur une surface qui ne brûle pas, évitez le soleil et contrôlez-le chaque mois. S'il gonfle, ne l'utilisez plus et ne le percez pas.

## 2. Installer la caméra

1. Sur le téléphone qui filme, téléchargez [OldPhoneCam](https://github.com/Joe14-94/OldPhoneCam/releases/latest/download/oldphonecam-camera.apk) et ouvrez le fichier. Android demande d'autoriser votre navigateur à installer des applications : acceptez, puis retirez cette autorisation ensuite.
2. Suivez les cinq étapes et accordez les autorisations demandées.
3. Choisissez une phrase secrète d'au moins 14 caractères, par exemple cinq mots au hasard. **Notez-la en lieu sûr : elle ne peut être ni retrouvée ni changée.**
4. Sur l'accueil d'OldPhoneCam, touchez « Garder les autorisations » et désactivez l'option d'Android pour les applications inutilisées. Sinon, Android peut retirer l'accès à la caméra après quelques mois.

## 3. Relier votre téléphone

1. Sur votre téléphone, téléchargez et installez [OldPhoneCam Alertes](https://github.com/Joe14-94/OldPhoneCam/releases/latest/download/oldphonecam-alertes.apk). Les deux applications doivent venir de la même source.
2. Sur la caméra, touchez « Afficher le QR code » et saisissez la phrase secrète.
3. Sur votre téléphone, connectez-vous de préférence au même Wi-Fi que la caméra et **coupez votre VPN** : certains bloquent la liaison directe. Vous le réactiverez ensuite.
4. Scannez le code dans les dix minutes avec OldPhoneCam Alertes. Si la caméra ne répond pas sur le Wi-Fi, la liaison passe par Tor, ce qui peut prendre quelques minutes. Ne photographiez jamais ce code : tant qu'il est valable, il donne accès à la caméra, même à distance.
5. **Touchez « Activer la surveillance » sur l'accueil d'OldPhoneCam ou d'Alertes. Après l'installation, la surveillance est désactivée et rien n'est filmé.** L'état reste affiché sur les deux accueils.

Pour suivre plusieurs téléphones qui filment, touchez « Relier une autre caméra » dans Alertes et recommencez avec chacun (8 au plus). Donnez-leur un nom dans « Réglages de cette caméra ».

## 4. Vérifier avant de partir

- Passez devant la caméra et attendez l'alerte.
- Attendez que l'accès à distance soit prêt, coupez le Wi-Fi de votre téléphone, puis ouvrez l'image.
- Redémarrez la caméra et vérifiez que la surveillance reprend seule.
- Laissez tourner quelques jours chez vous.

**Maisons voisines :** orientez d'abord la caméra vers chez vous. Pour ce qui dépasse, ouvrez Direct, touchez « Masquer », choisissez les cases à cacher, puis « Enregistrer ». Refaites ce réglage si la caméra bouge.

## Accès à distance

- **Tor**, inclus : rien à régler et aucun port à ouvrir. Seuls les téléphones reliés ont la clé nécessaire pour joindre la caméra. L'image est plus lente.
- **VPN privé** (WireGuard, Tailscale) : à installer vous-même sur les deux téléphones. Indiquez ensuite l'adresse VPN de la caméra dans Alertes.

N'ouvrez jamais de port sur votre box pour OldPhoneCam.

## Mises à jour

Alertes cherche une nouvelle version sur GitHub une fois par jour et vous prévient. Touchez la notification, puis « Mettre à jour » : Alertes envoie d'abord la nouvelle version à la caméra, puis se met à jour elle-même quelques minutes après. Si une notification demande une confirmation, touchez-la. Les deux téléphones doivent avoir la même version. Android peut demander une confirmation sur l'écran de la caméra. GitHub voit alors l'adresse Internet de votre téléphone. Vous pouvez arrêter cette recherche dans Alertes.

## Téléphone perdu ou volé

- **Téléphone d'Alertes :** révoquez-le dans les réglages de la caméra. S'il était déverrouillé, considérez que les vidéos existantes ont pu être lues.
- **Caméra :** les vidéos restent illisibles sans la phrase, mais leurs dates et leur type sont visibles pour qui accède au stockage.
