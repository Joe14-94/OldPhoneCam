package local.sentinelle.camera.coeur

import kotlin.math.log10
import kotlin.math.sqrt

/** [marge] : ecart en decibels au bruit de fond qui declenche une alerte, ou null sans detection. */
enum class Sensibilite(val code: String, val marge: Float?) {
    COUPE("coupe", null), TRES_FAIBLE("tres-faible", 36f), FAIBLE("faible", 28f), MOYENNE("moyenne", 20f), FORTE("forte", 12f)
}

/** Deux usages independants du micro : reperer un bruit, et sonoriser les videos. Aucun des deux : micro coupe. */
data class Ecoute(val detection: Sensibilite, val son: Boolean) {
    val active get() = son || detection != Sensibilite.COUPE
    val texte get() = "${detection.code},${if (son) 1 else 0}"

    companion object {
        val DEFAUT = Ecoute(Sensibilite.MOYENNE, true)
        /** « moyenne,1 » ; null si le texte est mal forme. */
        fun lire(t: String?): Ecoute? {
            val v = t?.split(',') ?: return null
            val d = Sensibilite.entries.firstOrNull { it.code == v[0] }
            return if (v.size == 2 && d != null && v[1] in listOf("0", "1")) Ecoute(d, v[1] == "1") else null
        }
    }
}

/** Repere un bruit inhabituel par rapport au bruit de fond appris. Traite des tranches d'environ 100 ms. */
class DetecteurSon {
    var fond = Float.NaN; private set
    private var apprentissage = 0
    private var fortes = 0
    private var precedent = 0f
    private var filtre = 0f

    /** Niveau de la partie la plus forte (10 ms) de la derniere tranche : un claquement y ressort, pas dans la moyenne. */
    var pointe = -99f; private set

    private fun decibels(somme: Double, n: Int) = (20 * log10(maxOf(1.0, sqrt(somme / maxOf(1, n))) / 32768)).toFloat()

    /** Niveau moyen en decibels (0 = maximum), sans les grondements sous 100 Hz environ. */
    fun niveau(s: ShortArray, n: Int): Float {
        var somme = 0.0
        var courte = 0.0
        pointe = -99f
        for (i in 0 until n) {
            val x = s[i].toFloat()
            filtre = 0.987f * (filtre + x - precedent)
            precedent = x
            val e = (filtre * filtre).toDouble()
            somme += e
            courte += e
            if ((i + 1) % COURT == 0) { pointe = maxOf(pointe, decibels(courte, COURT)); courte = 0.0 }
        }
        val moyen = decibels(somme, n)
        pointe = maxOf(pointe, moyen)
        return moyen
    }

    /** Vrai pour un choc net, ou un bruit plus faible qui dure environ 0,6 seconde. Sans [marge], le fond est suivi mais rien n'est signale. */
    fun analyser(niveau: Float, marge: Float?, pointe: Float = niveau): Boolean {
        val n = maxOf(PLANCHER, niveau)
        if (apprentissage < TRANCHES_APPRENTISSAGE) {
            fond = if (fond.isNaN()) n else fond + (n - fond) * 0.15f
            apprentissage++
            return false
        }
        val ecart = n - fond
        val choc = marge != null && pointe > seuil(fond, marge)
        // Un bruit durable (pluie, ventilation) devient le nouveau fond en une minute environ.
        fond += ecart * if (ecart > 0) 0.004f else 0.05f
        if (marge == null) { fortes = 0; return false }
        // Compteur de tranches : monte de 2 quand c'est fort, descend de 1 sinon.
        fortes = if (n - reference(fond) > marge) minOf(DUREE, fortes + 2) else maxOf(0, fortes - 1)
        if (choc || fortes >= DUREE) { fortes = 0; return true }
        return false
    }

    companion object {
        /** Sous ce niveau, on n'entend que le souffle du micro. */
        const val PLANCHER = -70f
        /** Dans une piece tres silencieuse, le moindre bruit ressort : le fond compte pour ce niveau au moins (mesure sur le Mi 8 le 28/12/2026). */
        const val FOND_MIN = -60f
        /** Six tranches fortes de suite. */
        private const val DUREE = 12
        private fun reference(fond: Float) = maxOf(FOND_MIN, fond)
        /** Pointe qui suffit seule a declencher. */
        fun seuil(fond: Float, marge: Float) = minOf(MAXIMUM, reference(fond) + marge + CHOC)
        /** Dans un lieu bruyant, un choc qui sature presque le micro doit encore compter. */
        private const val MAXIMUM = -4f
        /** 10 ms a 48 kHz. */
        private const val COURT = 480
        /** Un choc doit depasser la marge de quelques decibels, faute de pouvoir se repeter. */
        private const val CHOC = 6f
        const val TRANCHES_APPRENTISSAGE = 40
    }
}
