package local.sentinelle.camera.coeur

/** Phrases d'une barre d'avancement. */
object Avancement {
    /** Ce qui est fait, puis une estimation des que la vitesse est connue. */
    fun texte(fait: Long, total: Long, ecouleMs: Long): String {
        val quantite = "${mo(fait)} sur ${mo(total)} Mo"
        if (fait <= 0 || fait >= total || ecouleMs < 3_000) return quantite
        val reste = ecouleMs.toDouble() * (total - fait) / fait / 1000
        return quantite + if (reste < 60) ", moins d'une minute" else ", environ ${Math.round(reste / 60)} min"
    }

    fun pourcent(fait: Long, total: Long) = if (total <= 0) 0 else (fait * 100 / total).toInt().coerceIn(0, 100)

    private fun mo(o: Long) = "%.1f".format(java.util.Locale.FRANCE, o / 1e6)
}
