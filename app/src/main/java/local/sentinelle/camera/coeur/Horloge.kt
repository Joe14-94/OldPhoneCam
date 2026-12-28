package local.sentinelle.camera.coeur

import java.io.File
import kotlin.math.abs

/**
 * Dit si la date du telephone est assez sure pour effacer des videos selon leur age. Apres un saut de l'horloge, ou un arret
 * de plus d'un jour, il faut sept jours de marche sans nouveau saut. La limite de place, elle, s'applique toujours.
 */
class Horloge(private val fichier: File? = null, private val maintenant: () -> Long = System::currentTimeMillis, private val monotone: () -> Long) {
    private var date = 0L
    private var instant = -1L
    private var attente = DELAI
    private var ecrit = -1L

    @Synchronized
    fun fiable(): Boolean {
        val w = maintenant()
        val m = monotone()
        val avant = attente
        if (instant < 0) {
            val lu = try { fichier?.readText()?.trim()?.split(' ')?.map { it.toLong() }?.takeIf { it.size == 2 } } catch (_: Exception) { null }
            attente = if (lu == null || abs(w - lu[0]) > ARRET) DELAI else lu[1].coerceIn(0, DELAI)
        } else {
            val ecoule = m - instant
            attente = if (abs(w - date - ecoule) > SAUT) DELAI else maxOf(0, attente - ecoule)
        }
        date = w
        instant = m
        if (ecrit < 0 || m - ecrit > 600_000 || attente > avant || attente == 0L && avant > 0) { ecrit = m; enregistrer() }
        return attente == 0L
    }

    private fun enregistrer() {
        val f = fichier ?: return
        try {
            val tmp = File(f.path + ".tmp")
            tmp.writeText("$date $attente")
            java.nio.file.Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Exception) { /* au pire, sept jours d'attente de plus */ }
    }

    companion object {
        const val DELAI = 7L * 24 * 3600 * 1000
        private const val SAUT = 3_600_000L
        private const val ARRET = 24L * 3600 * 1000
    }
}
