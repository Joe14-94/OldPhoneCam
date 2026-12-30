package local.sentinelle.camera.coeur

/** Telephone reconnu durablement. La camera ne garde que l'empreinte de son jeton. [parrain] : telephone qui l'a invite, ou vide. [consultation] : il regarde, mais ne change rien. */
class Souvenir(val empreinte: String, val application: Boolean, val cree: Long, val vu: Long, val parrain: String = "", val consultation: Boolean = false) {
    val id get() = empreinte.take(16)
    val texte get() = "$empreinte:${if (application) 1 else 0}:$cree:$vu" + if (consultation) ":$parrain:consultation" else if (parrain.isEmpty()) "" else ":$parrain"
    fun copie(vu: Long = this.vu, consultation: Boolean = this.consultation) = Souvenir(empreinte, application, cree, vu, parrain, consultation)

    companion object {
        fun lire(t: String): Souvenir? {
            val m = t.split(':')
            if (m.size !in 4..6 || m.size == 6 && m[5] != "consultation" || m[0].length != 64) return null
            return Souvenir(m[0], m[1] == "1", m[2].toLongOrNull() ?: return null, m[3].toLongOrNull() ?: return null, m.getOrElse(4) { "" }, m.size == 6)
        }
    }
}

/** Sessions de consultation et blocage progressif apres plusieurs echecs. */
class Sessions(
    initiaux: List<Souvenir> = emptyList(),
    private val enregistrer: (List<Souvenir>) -> Unit = {},
    private val maintenant: () -> Long = System::currentTimeMillis,
) {
    private val souvenirs = ArrayList(initiaux)
    private val actives = LinkedHashMap<String, Long>()
    private class Essais(var echecs: Int = 0, var bloqueJusqua: Long = 0, var dernier: Long = 0)
    /** Par appareil d'origine : les erreurs de l'un ne bloquent pas les autres. */
    private val essais = HashMap<String, Essais>()

    /** Un appareil peut prendre autant d'adresses IPv6 qu'il veut dans son reseau : elles comptent pour une. */
    private fun source(origine: String): String {
        val s = if (':' in origine) "ipv6" else origine
        if (s in essais || essais.size < ORIGINES) return s
        essais.values.removeAll { maintenant() - it.dernier > OUBLI }
        return if (essais.size < ORIGINES) s else "autres"
    }

    @Synchronized
    fun attente(origine: String = ""): Long = maxOf(0, (essais[source(origine)]?.bloqueJusqua ?: 0) - maintenant())

    /** Renvoie un jeton, ou null si l'acces est refuse ou bloque. [souvenir] : reste valable jusqu'a sa revocation. */
    @Synchronized
    fun ouvrir(souvenir: Boolean = false, application: Boolean = false, origine: String = "", valide: () -> Boolean): String? {
        if (attente(origine) > 0) return null
        val s = source(origine)
        if (!valide()) {
            val e = essais.getOrPut(s) { Essais() }
            e.echecs++
            e.dernier = maintenant()
            if (e.echecs >= 5) e.bloqueJusqua = maintenant() + minOf(900_000L, 30_000L shl minOf(5, e.echecs - 5))
            return null
        }
        essais.remove(s)
        return creer(souvenir, application)
    }

    /** Acces donne par une invitation deja verifiee. */
    @Synchronized
    fun accorder(application: Boolean, parrain: String = ""): String = creer(true, application, parrain)

    private fun creer(souvenir: Boolean, application: Boolean, parrain: String = ""): String {
        val jeton = Coffre.aleatoire(32).hex()
        val cle = Coffre.sha256(jeton.toByteArray()).hex()
        if (souvenir) {
            souvenirs.add(Souvenir(cle, application, maintenant(), maintenant(), parrain))
            while (souvenirs.size > MAXIMUM) souvenirs.remove(souvenirs.minBy { it.vu })
            enregistrer(souvenirs.toList())
            return jeton
        }
        actives[cle] = maintenant() + DUREE
        while (actives.size > 10) actives.remove(actives.keys.first())
        return jeton
    }

    @Synchronized
    fun valide(jeton: String?): Boolean {
        val cle = Coffre.sha256((jeton ?: return false).toByteArray()).hex()
        val n = souvenirs.indexOfFirst { it.empreinte == cle }
        if (n >= 0) {
            val s = souvenirs[n]
            // Date de derniere visite, ecrite au plus une fois par heure.
            if (maintenant() - s.vu !in 0..3_600_000L) {
                souvenirs[n] = s.copie(vu = maintenant())
                enregistrer(souvenirs.toList())
            }
            return true
        }
        val fin = actives[cle] ?: return false
        if (fin < maintenant()) { actives.remove(cle); return false }
        return true
    }

    @Synchronized
    fun fermer(jeton: String?) {
        val cle = Coffre.sha256((jeton ?: return).toByteArray()).hex()
        actives.remove(cle)
        if (souvenirs.removeAll { it.empreinte == cle }) enregistrer(souvenirs.toList())
    }

    @Synchronized
    fun liste(): List<Souvenir> = souvenirs.toList()

    /** Identifiant du telephone reconnu, ou null pour une session ordinaire. */
    @Synchronized
    fun identifiant(jeton: String?): String? {
        val cle = Coffre.sha256((jeton ?: return null).toByteArray()).hex()
        return souvenirs.firstOrNull { it.empreinte == cle }?.id
    }

    /** Vrai si ce telephone peut seulement regarder. Une session ouverte par la phrase secrete a toujours un acces complet. */
    @Synchronized
    fun consultation(id: String?): Boolean = id != null && souvenirs.any { it.id == id && it.consultation }

    /** Faux si le telephone est inconnu. */
    @Synchronized
    fun limiter(id: String, consultation: Boolean): Boolean {
        val n = souvenirs.indexOfFirst { it.id == id }
        if (n < 0) return false
        if (souvenirs[n].consultation != consultation) { souvenirs[n] = souvenirs[n].copie(consultation = consultation); enregistrer(souvenirs.toList()) }
        return true
    }

    @Synchronized
    fun revoquer(id: String): Boolean {
        if (!souvenirs.removeAll { it.id == id }) return false
        enregistrer(souvenirs.toList())
        return true
    }

    companion object {
        const val DUREE = 12L * 3600 * 1000
        const val MAXIMUM = 20
        private const val ORIGINES = 200
        private const val OUBLI = 3_600_000L
    }
}
