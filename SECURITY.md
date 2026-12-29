# Politique de sécurité

## Signaler une faille

**N'ouvrez pas de ticket public.** Utilisez l'onglet « Security » de ce dépôt, puis « Report a vulnerability » : le message reste privé.

Indiquez la version, le modèle de téléphone, les étapes et l'effet constaté. N'envoyez ni vidéo, ni phrase secrète, ni QR code, ni adresse de caméra. Ce projet est tenu bénévolement : aucun délai n'est garanti.

Seule la dernière version publiée est corrigée.

## Modèle de protection

- **Liaison :** TLS 1.2 ou 1.3. La clé est créée sur la caméra et son empreinte est vérifiée par Alertes.
- **Vidéos :** chiffrées sur la caméra. La phrase secrète n'y est pas conservée.
- **Historique d'Alertes :** alertes et photos gardées 30 jours sur le téléphone qui les reçoit, chiffrées par une clé d'Android. Aucune phrase secrète n'est demandée : toute personne qui utilise ce téléphone déverrouillé peut les voir.
- **Accès :** QR code à usage unique valable dix minutes, ou phrase secrète avec attente croissante après cinq échecs.
- **À distance :** service caché Tor réservé aux clés des téléphones reliés.

## Limites connues

- Les téléphones reliés ont tous les mêmes droits et la même clé de lecture des vidéos. Révoquer un téléphone coupe son accès, mais n'efface pas ce qu'il a déjà copié.
- La phrase secrète et la clé des vidéos ne peuvent pas être changées.
- Un appareil présent sur le même Wi-Fi peut perturber la caméra ou provoquer l'attente entre deux essais de phrase.
- Un téléphone qui en invite un autre par Tor connaît la clé Tor de l'invité.
- Un téléphone rooté ou infecté peut contourner les protections d'Android.
- Les dates et types de vidéos sont visibles dans les noms de fichiers.
