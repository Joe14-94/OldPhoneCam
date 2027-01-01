package local.sentinelle.camera.coeur

/**
 * Coupure attendue apres une mise a jour : celle de la camera, qui redemarre, ou celle d'Alertes, qui relance sa liaison.
 * [debut] : heure de ce telephone, car l'attente survit au redemarrage d'Alertes.
 */
data class Retour(val cause: String, val debut: Long) {
    fun ecrire() = "$cause $debut"

    /** Null si l'horloge a change ou si l'attente est trop ancienne : la mesure ne voudrait plus rien dire. */
    fun ecoule(maintenant: Long): Long? = (maintenant - debut).takeIf { it in 0..OUBLI }

    /** Vrai tant qu'une absence est normale. Ensuite, la camera est annoncee injoignable comme d'habitude. */
    fun normal(maintenant: Long) = (ecoule(maintenant) ?: Long.MAX_VALUE) < PATIENCE

    val statut get() = if (cause == ALERTES) "Reconnexion après la mise à jour d'Alertes" else "Redémarre après sa mise à jour"

    fun message(maintenant: Long): String {
        val e = ecoule(maintenant) ?: return ""
        if (e >= PATIENCE) return "Toujours pas de réponse, ${duree(e)} après la mise à jour. Vérifiez son alimentation et son réseau."
        return (if (cause == ALERTES) "Alertes rétablit la liaison après sa propre mise à jour." else "La caméra redémarre après sa mise à jour.") +
            " À distance, par Tor, l'accès peut prendre plusieurs minutes. Depuis ${duree(e)}."
    }

    /** Ce que garde l'historique, sous la forme « camera-tor-385 » : cause, chemin et secondes. */
    fun mesure(maintenant: Long, parTor: Boolean): String? = ecoule(maintenant)?.let { "$cause-${if (parTor) "tor" else "direct"}-${it / 1000}" }

    companion object {
        const val CAMERA = "camera"
        const val ALERTES = "alertes"
        const val PATIENCE = 1_800_000L
        private const val OUBLI = 86_400_000L
        private val MESURE = Regex("($CAMERA|$ALERTES)-(tor|direct)-([0-9]{1,6})")

        fun lire(t: String?): Retour? {
            val m = t.orEmpty().split(' ')
            if (m.size != 2 || m[0] != CAMERA && m[0] != ALERTES) return null
            return Retour(m[0], m[1].toLongOrNull() ?: return null)
        }

        fun duree(ms: Long): String {
            val s = ms / 1000
            return if (s < 60) "$s s" else if (s < 3600) "${s / 60} min" + (if (s % 60 == 0L) "" else " ${s % 60} s") else "${s / 3600} h ${s % 3600 / 60} min"
        }

        fun titre(mesure: String): String? = MESURE.matchEntire(mesure)?.destructured?.let { (cause, voie, s) ->
            "Liaison rétablie ${if (voie == "tor") "par Tor" else "en direct"}, ${duree(s.toLong() * 1000)} après la mise à jour " + if (cause == ALERTES) "d'Alertes" else "de la caméra"
        }
    }
}
