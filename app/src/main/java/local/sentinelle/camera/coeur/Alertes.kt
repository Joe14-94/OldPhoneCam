package local.sentinelle.camera.coeur

/**
 * File d'evenements lue en attente longue par le telephone de l'utilisateur. Les miniatures restent en memoire vive
 * et ne sont servies qu'a une session ouverte : le jeton d'alertes n'y donne pas acces.
 */
class Alertes(private val maintenant: () -> Long = System::currentTimeMillis, private val monotone: () -> Long = maintenant) {
    /** [instant] : horloge jamais remise a l'heure, pour regrouper sans risque de tout bloquer. */
    class Evenement(val numero: Long, val type: String, val heure: Long, val instant: Long, val objet: String?, val sorte: String?, var image: ByteArray?)

    /** Change a chaque demarrage : le client sait ainsi que la numerotation est repartie de zero. */
    val instance = Coffre.aleatoire(8).hex()
    private val verrou = Object()
    private val liste = ArrayDeque<Evenement>()
    private var numero = 0L

    /** [sorte] : type de vehicule. [objet] : « personne » ou « vehicule », en plus du type pour qu'une ancienne application Alertes affiche encore l'alerte.
     * Rend le numero de l'evenement, ou 0 s'il est regroupe avec un precedent. [image] n'est preparee que si elle sert. */
    fun ajouter(type: String, objet: String? = null, sorte: String? = null, image: () -> ByteArray? = { null }): Long = synchronized(verrou) {
        // Un mouvement ou un bruit continu ne doit pas inonder le telephone.
        if ((type == MOUVEMENT || type == BRUIT) && liste.any { it.type == type && it.objet == objet && monotone() - it.instant < 60_000 }) return 0
        // Une miniature impossible ne doit jamais empecher l'alerte.
        val vue = try { image() } catch (_: Exception) { null }
        liste.addLast(Evenement(++numero, type, maintenant(), monotone(), objet, sorte, vue))
        for (e in liste.dropLast(IMAGES)) e.image = null
        while (liste.size > 100) liste.removeFirst()
        verrou.notifyAll()
        numero
    }

    /** Remplace la miniature par une meilleure, prise juste apres. */
    fun illustrer(numero: Long, image: ByteArray) = synchronized(verrou) {
        liste.firstOrNull { it.numero == numero && it.image != null }?.image = image
    }

    fun image(vue: String, numero: Long): ByteArray? = synchronized(verrou) {
        if (vue == instance) liste.firstOrNull { it.numero == numero }?.image else null
    }

    /** Rend la main des qu'un evenement plus recent existe, ou a la fin du delai. */
    fun attendre(vue: String, depuis: Long, delaiMs: Long): String = synchronized(verrou) {
        val apres = if (vue == instance) depuis else 0
        val fin = System.nanoTime() + delaiMs * 1_000_000
        while (vue == instance && numero <= apres) {
            val reste = (fin - System.nanoTime()) / 1_000_000
            if (reste <= 0) break
            verrou.wait(reste)
        }
        liste.filter { it.numero > apres }.joinToString(",",
            """{"instance":"$instance","numero":$numero,"evenements":[""", "]}") { """{"type":"${it.type}","heure":${it.heure},"numero":${it.numero},"image":${it.image != null}${if (it.objet != null) ",\"objet\":\"${it.objet}\"" else ""}${if (it.sorte != null) ",\"sorte\":\"${it.sorte}\"" else ""}}""" }
    }

    companion object {
        private const val IMAGES = 10
        const val MOUVEMENT = "mouvement"
        const val BRUIT = "bruit"
        const val PANNE = "panne"
        const val DEBRANCHE = "debranche"
        const val REBRANCHE = "rebranche"
        const val BATTERIE = "batterie"
        const val CHALEUR = "chaleur"
        const val ARME = "arme"
        const val DESARME = "desarme"
    }
}

/** Telephones autorises a recevoir les alertes. Leur jeton ne donne acces ni aux images ni aux clips. */
class Jumelages(initial: List<String>, private val enregistrer: (List<String>) -> Unit) {
    private val empreintes = ArrayList(initial)

    @Synchronized
    fun creer(telephone: String? = null): String {
        val jeton = Coffre.aleatoire(32).hex()
        // « empreinte:telephone » : revoquer le telephone coupe aussi ses alertes.
        empreintes.add(Coffre.sha256(jeton.toByteArray()).hex() + if (telephone != null) ":$telephone" else "")
        while (empreintes.size > Sessions.MAXIMUM) empreintes.removeAt(0)
        enregistrer(empreintes.toList())
        return jeton
    }

    @Synchronized
    fun valide(jeton: String?): Boolean {
        val e = Coffre.sha256((jeton ?: return false).toByteArray()).hex()
        return empreintes.any { it.substringBefore(':') == e }
    }

    /** Rattache un jumelage au telephone qui le presente, y compris ceux d'avant la version 0.7.0. */
    @Synchronized
    fun lier(jeton: String?, telephone: String) {
        val e = Coffre.sha256((jeton ?: return).toByteArray()).hex()
        val n = empreintes.indexOfFirst { it.substringBefore(':') == e }
        if (n < 0 || empreintes[n] == "$e:$telephone") return
        empreintes[n] = "$e:$telephone"
        enregistrer(empreintes.toList())
    }

    @Synchronized
    fun revoquer(telephone: String): Boolean {
        if (!empreintes.removeAll { it.endsWith(":$telephone") }) return false
        enregistrer(empreintes.toList())
        return true
    }

    /** Telephones qui recoivent les alertes. */
    @Synchronized
    fun telephones(): Set<String> = empreintes.mapNotNullTo(LinkedHashSet()) { it.substringAfter(':', "").ifEmpty { null } }
}

/** Decide quand le silence de la camera merite une alerte. */
class Vigie(private val delaiMs: Long = 180_000) {
    enum class Avis { RIEN, SILENCE, RETOUR }
    /** Debut de la serie d'echecs en cours. Le temps ecoule depuis le dernier contact ne prouve rien : ce telephone a pu dormir. */
    private var premierEchec = -1L
    private var echecs = 0
    private var signale = false

    fun contact(t: Long): Avis {
        premierEchec = -1; echecs = 0
        return if (signale) { signale = false; Avis.RETOUR } else Avis.RIEN
    }

    /** [enLigne] : le telephone de l'utilisateur a lui-meme du reseau. Sinon, on ne peut rien conclure. */
    fun echec(t: Long, enLigne: Boolean): Avis {
        if (!enLigne) { premierEchec = -1; echecs = 0; return Avis.RIEN }
        if (premierEchec < 0) premierEchec = t
        echecs++
        if (signale || echecs < ESSAIS || t - premierEchec < delaiMs) return Avis.RIEN
        signale = true
        return Avis.SILENCE
    }

    companion object { private const val ESSAIS = 3 }
}
