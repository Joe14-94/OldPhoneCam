package local.sentinelle.commun

/** Un sujet explique a l'ecran : un titre et des blocs courts. Chaque affirmation doit correspondre au code. */
class Sujet(val titre: String, val blocs: List<Pair<String, String>>)

object Explications {
    val DEPART = Sujet("Avant de commencer", listOf(
        "Ce que fait OldPhoneCam" to
            "Ce téléphone devient une caméra de surveillance. Il filme quand quelque chose bouge, et prévient votre autre téléphone par l'application OldPhoneCam Alertes.\n\n" +
            "Il n'y a ni compte, ni abonnement, ni serveur d'OldPhoneCam. Les vidéos restent sur ce téléphone.",
        "Ce qu'il vous faut" to
            "• Une prise électrique et un Wi-Fi à portée.\n" +
            "• Un support stable, à l'abri de la pluie, du plein soleil et de la chaleur.\n" +
            "• Un second téléphone Android pour recevoir les alertes.",
        "Tous les téléphones ne se valent pas" to
            "OldPhoneCam s'adapte à chaque modèle, mais ne peut pas être essayée sur tous. Sur certains, une seule caméra peut filmer à la fois, ou la reconnaissance des personnes est lente.\n\n" +
            "Certaines marques arrêtent aussi les applications restées ouvertes longtemps. Laissez OldPhoneCam tourner quelques jours chez vous avant de compter sur elle.",
        "Ne comptez pas uniquement sur elle" to
            "Une coupure de courant prolongée, une panne d'Internet ou un téléphone arrêté empêchent les alertes. Une personne ou un véhicule peut aussi ne pas être reconnu, surtout de nuit ou de loin. La nuit, une caméra masquée ou déplacée n'est pas signalée : une lampe qui s'éteint donne la même image. Si sa vue est encore noire à 10 h, l'alerte part à ce moment-là.",
        "Respectez la vie privée des autres" to
            "Filmez votre propriété, pas la rue ni chez vos voisins. Prévenez les personnes qui vivent ou travaillent sur place. Les règles dépendent de votre pays.",
    ))

    val BATTERIE = Sujet("Batterie : à lire absolument", listOf(
        "Le risque" to
            "Une batterie gardée à 100 % jour et nuit, surtout au chaud, s'use vite et peut gonfler. Une batterie gonflée peut prendre feu. Sur un vieux téléphone branché en permanence, c'est le principal danger.",
        "La meilleure protection : limiter la charge" to
            "Garder la batterie entre 40 et 60 % réduit beaucoup cette usure. Android ne permet pas à une application ordinaire de couper la charge : il faut les droits « root », c'est-à-dire l'accès complet au téléphone.\n\n" +
            "C'est donc la solution conseillée pour une caméra branchée en permanence, si votre modèle le permet.",
        "Rooter ne suffit pas" to
            "Il faut ensuite installer un réglage de charge propre au modèle, car la commande change d'un téléphone à l'autre. OldPhoneCam ne coupe pas la charge elle-même. Le réglage fourni par le projet n'a été essayé que sur le Xiaomi Mi 8.",
        "Avant de rooter" to
            "• Déverrouiller le téléphone efface tout son contenu : sauvegardez-le avant.\n" +
            "• Certains modèles ne peuvent pas être rootés, et une erreur peut rendre le téléphone inutilisable.\n" +
            "• La garantie peut être perdue, et des applications bancaires peuvent refuser de marcher.\n" +
            "• Le root affaiblit les protections d'Android : consacrez ce téléphone à OldPhoneCam, n'accordez le root à rien d'autre et n'y laissez aucune donnée personnelle.",
        "Sans root" to
            "• Cherchez dans les réglages de batterie d'Android une limite de charge, souvent à 80 ou 85 %, et activez-la.\n" +
            "• Sinon, une prise programmable peut couper le courant plusieurs heures par jour. Vérifiez que la batterie tient entre deux charges.\n" +
            "Ces solutions protègent moins bien qu'une limite à 60 %.",
        "Dans tous les cas" to
            "• Retirez la coque, et posez le téléphone sur une surface qui ne brûle pas, loin des rideaux et du papier.\n" +
            "• Utilisez un chargeur en bon état, de préférence celui d'origine.\n" +
            "• Regardez le téléphone chaque mois. Si l'écran se soulève, si le dos bombe ou si une odeur apparaît, n'utilisez plus ce téléphone, ne le percez pas et déposez-le dans un point de collecte.\n" +
            "• Évitez le soleil direct, surtout derrière une vitre. Si le téléphone chauffe, OldPhoneCam espace ses analyses dès 43 °C, puis ne garde qu'une caméra à 46 °C. Cela ne remplace pas l'ombre.\n" +
            "• OldPhoneCam vous prévient à 45 °C, à 30, 15 et 5 % de batterie et si la prise est débranchée. Elle ne détecte pas une batterie gonflée.",
    ))

    val SECURITE = Sujet("Comment la connexion est protégée", listOf(
        "L'essentiel" to
            "Alertes parle directement à votre caméra. La liaison est chiffrée d'un téléphone à l'autre, que vous passiez par le Wi-Fi, par Tor ou par un VPN. Ces réseaux transportent les données sans pouvoir les lire.",
        "1. L'empreinte : être sûr de parler à votre caméra" to
            "À l'installation, la caméra crée sa propre clé, gardée par Android. Le QR code transmet son empreinte à Alertes, qui la vérifie seule. Si vous reliez le téléphone avec la phrase secrète, comparez vous-même l'empreinte affichée des deux côtés.\n\n" +
            "Ensuite, Alertes refuse toute autre empreinte. Si quelqu'un se place entre les deux, la liaison est coupée. La technique est la même que pour les sites bancaires (HTTPS, TLS 1.2 ou 1.3), mais avec votre propre clé.",
        "2. La phrase secrète protège les vidéos" to
            "Chaque vidéo est chiffrée dès son enregistrement. Pour la lire, il faut la phrase secrète ou un téléphone déjà relié. La caméra ne garde pas la phrase, et Alertes ne la lui envoie jamais. Sans la phrase ni aucun téléphone relié, les vidéos sont perdues.\n\n" +
            "Après cinq essais ratés, la caméra impose une attente de plus en plus longue.",
        "3. Le QR code : relier un téléphone" to
            "Le QR code contient une clé aléatoire de 256 bits, impossible à deviner. Il sert une seule fois et expire après dix minutes. La caméra demande la phrase secrète avant de l'afficher, pour qu'un voleur ne puisse pas relier son téléphone.\n\n" +
            "Un téléphone relié peut en inviter un autre. Chaque téléphone a son propre accès, que vous pouvez retirer sans toucher aux autres. La clé qui ouvre les vidéos est la même pour tous.\n\n" +
            "Ne montrez ce code qu'à la personne à qui vous donnez accès : elle pourra voir la caméra, lire toutes les vidéos et modifier les réglages.",
        "4. Le journal des connexions" to
            "Dans Alertes, Historique puis « Accès et activité » liste les connexions réussies et refusées, avec leur date, leur chemin et la référence du téléphone quand il la donne. La liste montre aussi chaque activation ou désactivation de la surveillance. Cette référence aide à s'y retrouver, mais un appareil peut mentir. Ni la phrase ni les clés essayées n'y sont notées. Par Tor, l'adresse d'origine est inconnue.",
        "Par le Wi-Fi, à la maison" to
            "Les deux téléphones se parlent directement, sans passer par Internet. N'ouvrez aucun port sur votre box : OldPhoneCam n'en a pas besoin.",
        "Par Tor, à distance (inclus et automatique)" to
            "Tor fait passer la liaison par plusieurs relais tenus par des bénévoles. Le contenu reste chiffré jusqu'à votre téléphone, et aucun relais ne connaît à la fois votre téléphone et votre caméra.\n\n" +
            "La caméra n'a pas d'adresse publique. Elle reçoit une adresse cachée, et connaître cette adresse ne suffit pas : seuls les téléphones que vous avez reliés ont la clé qui permet de la joindre. Il reste ensuite l'empreinte et la phrase secrète.\n\n" +
            "Limites : la connexion peut prendre une minute et l'image est plus lente. Votre fournisseur d'accès peut voir que vous utilisez Tor, mais pas ce que vous faites. Certains réseaux bloquent Tor.",
        "Par un VPN, à distance (facultatif)" to
            "Un VPN privé, comme WireGuard ou Tailscale, crée un tunnel chiffré entre vos deux téléphones. La liaison chiffrée d'OldPhoneCam passe à l'intérieur : il y a donc deux protections. C'est souvent plus rapide que Tor.\n\n" +
            "Il n'est pas fourni. Vous l'installez sur les deux téléphones, puis vous indiquez dans Alertes l'adresse VPN de la caméra.\n\n" +
            "Limites : Android n'accepte qu'un seul VPN à la fois. Avec un service comme Tailscale, l'entreprise connaît vos appareils et leurs adresses, mais ne voit pas vos images. Protégez bien ce compte : celui qui le contrôle peut ajouter un appareil au réseau.\n\n" +
            "Un VPN commercial, vendu pour naviguer sur Internet, ne donne pas accès à la caméra.",
        "Tor ou VPN ?" to
            "Tor convient à la plupart des gens : rien à installer, pas de compte et pas de place de VPN occupée. Choisissez un VPN privé si vous en avez déjà un ou si l'image à distance est trop lente.",
        "Les nouvelles versions" to
            "Une fois par jour, Alertes demande à GitHub, où OldPhoneCam est publiée, s'il existe une nouvelle version. GitHub voit alors l'adresse Internet de ce téléphone, mais rien sur votre caméra. Vous pouvez arrêter cette recherche sur l'accueil d'Alertes.",
        "Ce qui n'est pas protégé" to
            "• Téléphone d'Alertes perdu déverrouillé : il donne accès aux vidéos. Mettez-lui un code et, s'il est perdu, retirez-le des téléphones reconnus dans les réglages de la caméra.\n" +
            "• Caméra volée : les vidéos restent illisibles sans la phrase, mais leurs dates et leur type (personne, véhicule, bruit) sont visibles pour qui accède au stockage.\n" +
            "• Phrase trop simple : elle peut être devinée. Prenez cinq mots au hasard.\n" +
            "• Logiciel malveillant ou téléphone rooté sans précaution : il peut contourner les protections d'Android.\n" +
            "• Fausse application : installez OldPhoneCam seulement depuis une source sûre. Android refuse ensuite toute mise à jour qui n'a pas la même signature.",
    ))
}

/** Affiche un sujet entier, un bloc par carte. */
fun Page.expliquer(s: Sujet) = s.blocs.forEach { (nom, contenu) -> carte(nom); texte(contenu) }
