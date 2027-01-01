package local.sentinelle.camera.coeur

/** Regles communes aux cameras suivies par un meme telephone. */
object Parc {
    const val MAXIMUM = 8
    /** Camera reliee avant la version 0.20.0, seule a cette epoque. */
    const val PREMIERE = "0"
    private val ID = Regex("0|[0-9a-f]{8}")

    fun lire(t: String?): List<String> = t.orEmpty().split(',').filter(ID::matches).distinct().take(MAXIMUM)

    /**
     * Dernier nombre de l'adresse locale 127.0.0.x d'une camera. Les cookies ne sont pas separes par port :
     * deux cameras a la meme adresse recevraient chacune l'acces de l'autre.
     */
    fun hote(pris: Collection<Int>): Int = (1..254).first { it !in pris }

    fun nom(pris: Collection<String>): String = generateSequence(1) { it + 1 }.map { "Caméra $it" }.first { n -> pris.none { it.equals(n, true) } }

    /** Nom saisi, sur une ligne et assez court pour une notification. Null s'il est vide. */
    fun nettoyer(nom: String): String? = nom.replace(Regex("[\\p{C}\\s]+"), " ").trim().take(30).trim().ifEmpty { null }

    class Etat(val nom: String, val joignable: Boolean?, val arme: Boolean?, val parTor: Boolean, val refuse: Boolean = false, val batterie: Int? = null, val secteur: Boolean? = null,
        /** Notifications de cette camera coupees sur ce telephone. */ val muette: Boolean = false,
        /** Ce telephone regarde, mais ne peut rien changer sur la camera. */ val consultation: Boolean = false,
        /** Absence attendue apres une mise a jour : ce qu'il faut dire a la place d'une panne. */ val retour: String? = null)

    /** Etat court pour le tableau de bord. Second element : tout va bien, un probleme, ou null si on ne sait pas encore. */
    fun statut(e: Etat): Pair<String, Boolean?> {
        val voie = if (e.parTor) "par Tor" else "en Wi-Fi"
        return when {
            e.refuse -> "● Plus reliée à ce téléphone" to false
            e.joignable != true && e.retour != null -> "● ${e.retour}" to null
            e.joignable == false -> "● Injoignable" to false
            e.joignable == null -> "● Connexion…" to null
            e.arme == false -> "● Désactivée, $voie" to false
            e.arme == null -> "● Connectée $voie" to true
            else -> "● Surveillance active, $voie" to true
        }
    }

    /** Batterie de la camera : texte, puis vrai s'il faut s'en inquieter. Null si elle est injoignable, ou trop ancienne pour le dire. */
    fun batterie(e: Etat): Pair<String, Boolean>? {
        val n = e.batterie?.takeIf { it in 0..100 } ?: return null
        if (e.joignable != true || e.refuse || e.secteur == null) return null
        return "$n %, " + (if (e.secteur) "branchée" else "débranchée") to (!e.secteur && n <= 20)
    }

    /** Android 12 installe seul une mise a jour demandee par l'application elle-meme ; avant, il faut confirmer sur l'ecran. Null si on ne sait pas. */
    fun confirme(android: Int?): Boolean? = android?.takeIf { it > 0 }?.let { it < 31 }

    /** A dire avant de mettre a jour ces cameras : nom, puis niveau d'API. Vide si aucune n'a besoin de personne. */
    fun avantMiseAJour(l: List<Pair<String, Int?>>): String {
        val sures = l.filter { confirme(it.second) == true }.map { "« ${it.first} »" }
        val inconnues = l.filter { confirme(it.second) == null }.map { "« ${it.first} »" }
        return listOfNotNull(
            if (sures.isEmpty()) null else if (l.size == 1) "Cette caméra a Android 11 : il faudra confirmer sur son écran." else "Il faudra confirmer sur l'écran de ${sures.joinToString()} (Android 11).",
            if (inconnues.isEmpty()) null else if (l.size == 1) "Une confirmation peut être demandée sur son écran : cette caméra n'indique pas encore sa version d'Android."
            else "Une confirmation peut être demandée sur l'écran de ${inconnues.joinToString()}, dont la version d'Android n'est pas encore connue.").joinToString(" ")
    }

    /** Une ligne pour toutes les cameras. Ce qui ne va pas passe avant le reste. */
    fun resume(l: List<Etat>, enLigne: Boolean): String {
        val e = l.singleOrNull()
        if (e != null) return when {
            e.refuse -> "Ce téléphone n'est plus relié à la caméra"
            e.joignable == true -> (if (e.parTor) "Liaison active par Tor" else "Liaison active") + if (e.arme == false) ", surveillance désactivée" else ""
            e.joignable != true && e.retour != null && enLigne -> "${e.retour}…"
            e.joignable == false -> if (enLigne) "Caméra injoignable, nouvel essai…" else "Ce téléphone est hors ligne"
            else -> "Connexion à la caméra…"
        } + if (e.muette && !e.refuse) " · notifications coupées" else ""
        if (l.isEmpty()) return "Aucune caméra"
        val absentes = l.filter { it.joignable == false && !it.refuse }
        if (!enLigne && absentes.isNotEmpty()) return "Ce téléphone est hors ligne"
        val t = ArrayList<String>()
        fun dire(x: List<Etat>, quoi: String) { if (x.isNotEmpty()) t += x.joinToString { it.nom } + " : " + quoi }
        dire(absentes.filter { it.retour == null }, "injoignable")
        l.filter { it.joignable != true && !it.refuse && it.retour != null }.groupBy { it.retour!! }.forEach { (quoi, x) -> dire(x, quoi.replaceFirstChar { it.lowercase() }) }
        dire(l.filter { it.refuse }, "plus reliée")
        dire(l.filter { it.joignable == null && !it.refuse && it.retour == null }, "connexion…")
        dire(l.filter { it.joignable == true && it.arme == false }, "désactivée")
        dire(l.filter { it.muette && !it.refuse }, "notifications coupées")
        return if (t.isEmpty()) "${l.size} caméras reliées" else t.joinToString(". ")
    }
}
