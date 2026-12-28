package local.sentinelle.camera.coeur

import kotlin.math.sqrt

/**
 * Repere une camera couverte, eblouie ou deplacee. Compare la scene a une reference qui suit lentement le jour :
 * un changement brusque qui dure est signale une fois. Une lumiere qui s'eteint peut donner la meme image qu'un cache.
 */
class Regard(private val dureeMs: Long = 30_000) {
    private var reference: FloatArray? = null
    private var debut = 0L
    private var dernier = 0L
    private var suspect = -1L
    private var normal = 0L
    private var aveugle = false

    fun oublier() { reference = null; suspect = -1; aveugle = false }

    /** [grille] : luminosite moyenne par case. Vrai une seule fois, quand la vue est perdue depuis [dureeMs]. */
    fun analyser(grille: FloatArray, t: Long): Boolean {
        val r = reference
        if (r == null || r.size != grille.size) { reference = grille.copyOf(); debut = t; dernier = t; suspect = -1; aveugle = false; return false }
        val dt = (t - dernier).coerceIn(0, 5_000)
        dernier = t
        // Exposition et mise au point se stabilisent.
        if (t - debut < APPRENTISSAGE) { grille.copyInto(r); return false }
        val c = contraste(grille)
        val cr = contraste(r)
        if (aveugle) {
            // La vue est revenue : nouvelle reference, sans autre alerte avant.
            if (c < CONTRASTE_UTILE) return false
            aveugle = false; suspect = -1; grille.copyInto(r)
            return false
        }
        val perdue = cr >= CONTRASTE_UTILE && c <= PART_CONTRASTE * cr
        val autre = cr >= CONTRASTE_UTILE && !perdue && ressemblance(grille, r) < RESSEMBLANCE
        if (perdue || autre) {
            if (suspect < 0) suspect = t
            normal = t
            if (t - suspect < dureeMs) return false
            suspect = -1
            aveugle = c < CONTRASTE_UTILE
            grille.copyInto(r)
            return true
        }
        // Un instant normal ne suffit pas a lever le doute.
        if (suspect >= 0) { if (t - normal < REPIT) return false; suspect = -1 }
        // La nuit, une lumiere passagere ne devient pas la vue normale.
        val k = dt / if (cr < CONTRASTE_UTILE && c >= CONTRASTE_UTILE) REVEIL_MS else SUIVI_MS
        for (i in r.indices) r[i] += (grille[i] - r[i]) * k
        return false
    }

    companion object {
        private const val APPRENTISSAGE = 10_000L
        private const val REPIT = 2_000L
        /** Assez court pour suivre le crepuscule, assez long pour ignorer un passage bref. */
        private const val SUIVI_MS = 120_000f
        private const val REVEIL_MS = 600_000f
        /** Ecart type de luminosite, sur 255, sous lequel il n'y a rien a comparer. */
        private const val CONTRASTE_UTILE = 4.5f
        private const val PART_CONTRASTE = 0.4f
        private const val RESSEMBLANCE = 0.3f

        private fun contraste(g: FloatArray): Float {
            val m = g.average()
            return sqrt(g.sumOf { (it - m) * (it - m) } / g.size).toFloat()
        }

        /** Correlation des deux vues, de -1 a 1 : insensible a une lumiere generale plus forte ou plus faible. */
        private fun ressemblance(a: FloatArray, b: FloatArray): Float {
            val ma = a.average(); val mb = b.average()
            var ab = 0.0; var aa = 0.0; var bb = 0.0
            for (i in a.indices) { val x = a[i] - ma; val y = b[i] - mb; ab += x * y; aa += x * x; bb += y * y }
            return if (aa == 0.0 || bb == 0.0) 0f else (ab / sqrt(aa * bb)).toFloat()
        }
    }
}

/** Alertes de prise et de batterie, a chaque changement et non a chaque mesure. */
class Alimentation {
    private var branche: Boolean? = null
    private var sansPrise = -1L
    private var palier = 0

    fun mesurer(prise: Boolean, niveau: Int, t: Long): List<String> {
        val l = ArrayList<String>()
        val avant = branche
        if (avant != null) { if (prise != avant) { branche = prise; l += if (prise) Alertes.REBRANCHE else Alertes.DEBRANCHE } }
        else if (prise) branche = true
        else {
            // Au demarrage, l'etat de la prise peut mettre quelques instants a etre connu.
            if (sansPrise < 0) sansPrise = t
            if (t - sansPrise >= CONFIRMATION) { branche = false; l += Alertes.DEBRANCHE }
        }
        val p = SEUILS.count { niveau <= it }
        if (p > palier) { palier = p; l += if (p == 1) Alertes.BATTERIE else Alertes.CRITIQUE }
        else while (palier > 0 && niveau >= SEUILS[palier - 1] + MARGE) palier--
        return l
    }

    companion object {
        private val SEUILS = intArrayOf(30, 15, 5)
        private const val MARGE = 8
        private const val CONFIRMATION = 60_000L
    }
}
