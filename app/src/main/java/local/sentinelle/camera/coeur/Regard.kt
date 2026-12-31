package local.sentinelle.camera.coeur

import kotlin.math.sqrt

/**
 * Repere une camera couverte, eblouie ou deplacee. Compare la scene a une reference qui suit lentement le jour :
 * un changement brusque qui dure est signale une fois. La tombee de la nuit, meme rapide, est bien plus lente qu'une main : elle n'est pas
 * signalee. Une lumiere qui s'eteint d'un coup donne la meme image qu'un cache : dans la penombre, rien n'est signale. Si la vue est encore
 * noire au milieu du jour suivant, l'alerte part alors.
 */
class Regard(private val dureeMs: Long = 30_000) {
    private var reference: FloatArray? = null
    private var debut = 0L
    private var dernier = 0L
    private var suspect = -1L
    private var normal = 0L
    private var aveugle = false
    private class Passe(val t: Long, val grille: FloatArray, val nuit: Boolean, val penombre: Boolean)
    /** Une vue par seconde, pendant [BRUSQUE]. */
    private val passe = ArrayDeque<Passe>()

    /** Peu de lumiere, ou depuis moins de [CLARTE] : un projecteur qui s'allume ne fait pas le jour. */
    private var penombre = false
    private var claire = -1L
    /** La vue a deja ete nette en plein jour. */
    private var vueDeJour = false
    /** Noire depuis la nuit, sans que rien n'ait ete signale. */
    private var noire = false
    private var noireAuJour = -1L

    /** La nuit en cours n'est pas oubliee : la camera peut etre relancee dans le noir. */
    fun oublier() { passe.clear(); reference = null; suspect = -1; aveugle = false }

    /** [grille] : luminosite moyenne par case. [nuit] : la camera filme deja dans le noir. [effort] : voir [Nuit.mesurer]. [heure] : heure locale. Vrai une seule fois, quand la vue est perdue depuis [dureeMs]. */
    fun analyser(grille: FloatArray, t: Long, nuit: Boolean = false, effort: Float? = null, heure: Int = 12): Boolean {
        val pleinJour = heure in PLEIN_JOUR
        if (nuit || effort != null && effort >= PENOMBRE) { penombre = true; claire = -1 }
        else if (penombre) { if (claire < 0) claire = t; if (t - claire >= CLARTE) { penombre = false; claire = -1 } }
        while (passe.isNotEmpty() && t - passe.first().t > BRUSQUE) passe.removeFirst()
        val avant = passe.toList()
        if (passe.isEmpty() || t - passe.last().t >= 1_000) passe.addLast(Passe(t, grille.copyOf(), nuit, penombre && !pleinJour))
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
        if (c >= CONTRASTE_UTILE) { noire = false; noireAuJour = -1; if (!penombre) vueDeJour = true }
        else if (!pleinJour) { if (penombre) noire = true; noireAuJour = -1 }
        else if (noire && vueDeJour) {
            if (noireAuJour < 0) noireAuJour = t
            if (t - noireAuJour >= dureeMs) {
                noire = false; vueDeJour = false; noireAuJour = -1; suspect = -1; aveugle = true
                grille.copyInto(r)
                return true
            }
        }
        val perdue = cr >= CONTRASTE_UTILE && c <= PART_CONTRASTE * cr
        val autre = cr >= CONTRASTE_UTILE && !perdue && ressemblance(grille, r) < RESSEMBLANCE
        // Deja commence, ou commence d'un coup. La nuit, un lampadaire qui s'allume change toute l'image : seul le noir y est suspect.
        val brusque = (perdue || autre) && (suspect >= 0 || avant.any { p ->
            if (p.penombre) false else if (perdue) contraste(p.grille).let { it >= CONTRASTE_UTILE && it >= PART_AVANT * cr && c <= PART_CONTRASTE * it } else !p.nuit && !nuit && ressemblance(grille, p.grille) < RESSEMBLANCE
        })
        if (brusque) {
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
        private const val BRUSQUE = 8_000L
        private const val REPIT = 2_000L
        /** Assez court pour suivre le crepuscule, assez long pour ignorer un passage bref. */
        private const val SUIVI_MS = 120_000f
        private const val REVEIL_MS = 600_000f
        /** Ecart type de luminosite, sur 255, sous lequel il n'y a rien a comparer. */
        private const val CONTRASTE_UTILE = 4.5f
        private const val PART_CONTRASTE = 0.4f
        /** Juste avant d'etre couverte, la vue etait encore nette. Au crepuscule, elle s'est deja eteinte peu a peu. */
        private const val PART_AVANT = 0.6f
        private const val RESSEMBLANCE = 0.3f
        /** Meme mesure que [Nuit] : une piece eclairee le soir est au-dessus, le plein jour tres en dessous. */
        private const val PENOMBRE = 8f
        private const val CLARTE = 600_000L
        /** Il fait jour a ces heures, meme en hiver : une vue noire y est toujours suspecte. */
        private val PLEIN_JOUR = 10..15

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
