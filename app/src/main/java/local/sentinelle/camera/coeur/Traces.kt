package local.sentinelle.camera.coeur

import kotlin.math.roundToInt

/** Rectangle en fractions de l'image : 0 a gauche et en haut, 1 a droite et en bas. */
data class Fraction(val x: Float, val y: Float, val l: Float, val h: Float) {
    /** Suit la rotation horaire [angle] qui redresse l'image. */
    fun tourner(angle: Int) = when (Math.floorMod(angle, 360)) {
        90 -> Fraction(1 - y - h, x, h, l)
        180 -> Fraction(1 - x - l, 1 - y - h, l, h)
        270 -> Fraction(y, 1 - x - l, h, l)
        else -> this
    }
}

/**
 * Passe de l'image analysee ([l] x [h], tiree de [source]) a la video. Android recadre chaque sortie au centre du capteur [actif] :
 * une image 4/3 et une video 16/9 ne montrent donc pas exactement la meme scene.
 */
class Repere(actif: Taille, source: Taille, video: Taille, private val l: Int, private val h: Int) {
    private val kx: Float
    private val ky: Float
    /** Part du capteur visible dans l'image analysee, puis dans la video. */
    val vueL: Float
    val vueH: Float
    val videoL: Float
    val videoH: Float

    init {
        val c = Adaptation.centre(source, l, h)
        val (sl, sh) = champ(actif, source)
        val (vl, vh) = champ(actif, video)
        vueL = sl * c.l / source.l; vueH = sh * c.h / source.h
        videoL = vl; videoH = vh
        kx = vueL / vl; ky = vueH / vh
    }

    /** Place dans la video, sans la limiter a ses bords. */
    fun brute(c: Cadre): Fraction {
        fun place(p: Int, total: Int, k: Float) = 0.5f + (p.toFloat() / total - 0.5f) * k
        val x = place(c.x, l, kx); val y = place(c.y, h, ky)
        return Fraction(x, y, place(c.x + c.l, l, kx) - x, place(c.y + c.h, h, ky) - y)
    }

    /** Meme calcul, en fractions de l'image analysee. */
    fun placer(f: Fraction): Fraction = Fraction(0.5f + (f.x - 0.5f) * kx, 0.5f + (f.y - 0.5f) * ky, f.l * kx, f.h * ky)

    /** Partie de l'image analysee que la video montre, au plus. */
    val visible get() = minOf(1f, 1 / kx) to minOf(1f, 1 / ky)

    /** Partie d'une image du capteur entier, aux proportions du capteur, a garder pour obtenir la video de [cadrage]. */
    fun fenetre(cadrage: Cadrage): Fraction {
        val c = cadrage.capteur(vueL, vueH)
        val l = c.l * videoL; val h = c.h * videoH
        return Fraction(c.x + (c.l - l) / 2, c.y + (c.h - h) / 2, l, h)
    }

    /** Null si l'objet est hors du champ de la video. */
    fun fraction(c: Cadre): Fraction? {
        fun place(p: Int, total: Int, k: Float) = (0.5f + (p.toFloat() / total - 0.5f) * k).coerceIn(0f, 1f)
        val x0 = place(c.x, l, kx); val x1 = place(c.x + c.l, l, kx)
        val y0 = place(c.y, h, ky); val y1 = place(c.y + c.h, h, ky)
        return if (x1 - x0 < 0.002f || y1 - y0 < 0.002f) null else Fraction(x0, y0, x1 - x0, y1 - y0)
    }

    /** Part du capteur, en largeur et en hauteur, visible dans une sortie de taille [t]. */
    private fun champ(actif: Taille, t: Taille): Pair<Float, Float> {
        val r = (t.l.toFloat() * actif.h) / (t.h.toFloat() * actif.l)
        return minOf(1f, r) to minOf(1f, 1 / r)
    }
}

/** Ou et quand quelque chose a ete detecte pendant un clip. Range a cote de la video, chiffre comme elle. */
class Traces {
    private class Trace(val instantUs: Long, val cause: Cause, val zone: Cadre?, val score: Int, val sorte: Sorte?)
    private val liste = ArrayList<Trace>()

    /** [zone] : pixels de l'image analysee, ou null si rien n'est localise (bruit, toute l'image a change). */
    fun noter(instantUs: Long, cause: Cause, zone: Cadre? = null, score: Float = 0f, sorte: Sorte? = null) {
        if (liste.size < MAXIMUM) liste.add(Trace(instantUs, cause, zone, (score * 100).roundToInt(), sorte))
    }

    /**
     * « [millisecondes depuis le debut, cause, score, x, y, largeur, hauteur, type de vehicule] », en milliemes de l'image redressee.
     * [date] : heure de la premiere image. Null si le clip ne contient aucune detection.
     */
    fun json(debutUs: Long, finUs: Long, date: Long, repere: Repere?, angle: Int): String? {
        val lignes = liste.filter { it.instantUs in debutUs - 500_000..finUs }.sortedBy { it.instantUs }.mapNotNull { t ->
            val zone = t.zone?.let { (repere?.fraction(it) ?: return@mapNotNull null).tourner(angle) }
            val fin = zone?.run { listOf(x, y, l, h).joinToString("") { "," + (it * 1000).roundToInt() } } ?: ""
            val sorte = if (zone != null && t.sorte != null) ",\"${t.sorte.lettre}\"" else ""
            """[${maxOf(0, t.instantUs - debutUs) / 1000},"${t.cause.lettre}",${t.score}$fin$sorte]"""
        }
        return if (lignes.isEmpty()) null else """{"date":$date,"traces":${lignes.joinToString(",", "[", "]")}}"""
    }

    companion object { private const val MAXIMUM = 3000 }
}
