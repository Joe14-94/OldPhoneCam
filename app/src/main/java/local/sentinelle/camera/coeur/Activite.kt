package local.sentinelle.camera.coeur

/** Une ligne du journal d'une camera, telle qu'Alertes l'affiche. [acces] est un code de [Journal.Acces]. */
data class Activite(val acces: String, val reussi: Boolean, val origine: String, val telephone: String, val modele: String, val debut: Long, val fin: Long, val fois: Int) {
    enum class Tri(val nom: String) { TOUT("Tout"), SURVEILLANCE("Activations et désactivations"), CONNEXIONS("Connexions"), ECHECS("Échecs seulement") }

    private val surveillance get() = acces == Journal.Acces.ACTIVE.code || acces == Journal.Acces.DESACTIVE.code

    fun garde(t: Tri) = when (t) {
        Tri.TOUT -> true
        Tri.SURVEILLANCE -> surveillance
        Tri.CONNEXIONS -> !surveillance
        Tri.ECHECS -> !reussi
    }

    val titre get() = when (Journal.Acces.entries.firstOrNull { it.code == acces }) {
        Journal.Acces.PHRASE -> "Phrase secrète correcte"
        Journal.Acces.QR -> "Téléphone relié par QR code"
        Journal.Acces.RECONNU -> "Ouverture par un téléphone reconnu"
        Journal.Acces.ACTIVE -> "Surveillance activée"
        Journal.Acces.DESACTIVE -> "Surveillance désactivée"
        Journal.Acces.PHRASE_REFUSEE -> "Refusé : phrase secrète incorrecte"
        Journal.Acces.BLOQUE -> "Refusé : essai pendant le blocage"
        Journal.Acces.QR_REFUSE -> "Refusé : QR code expiré ou déjà utilisé"
        Journal.Acces.INCONNU -> "Refusé : téléphone inconnu, retiré, ou session expirée"
        // Une camera plus recente peut noter autre chose.
        null -> if (reussi) "Autre activité" else "Refusé : autre raison"
    }

    /** Qui et par ou. [moi] : identifiant du telephone qui affiche, ou null. */
    fun detail(moi: String?): String = listOfNotNull(
        when {
            origine == "tor" -> "par Tor"
            origine == "local" -> "depuis le téléphone-caméra"
            origine.startsWith("vpn-") -> "par VPN, ${origine.drop(4)}"
            else -> "par le réseau local, $origine"
        },
        modele.ifEmpty { null },
        if (telephone.isEmpty()) null else if (telephone == moi) "ce téléphone" else "téléphone ${telephone.take(4)}",
    ).joinToString(" · ")
}
