package local.sentinelle.camera.coeur

import kotlin.math.ceil
import kotlin.math.floor

/**
 * Cases a masquer, comme les maisons voisines, sur le quadrillage des zones et dans le repere du capteur. Le masque est pose avant
 * tout affichage, toute analyse et tout enregistrement : chaque case devient une couleur unie, impossible a retablir.
 */
class Voile private constructor(val texte: String) {
    val vide = '1' !in texte

    /** [nv21] : image de [l] x [h], modifiee sur place. [cadrage] : partie de la vue entiere qu'elle montre. */
    fun poser(nv21: ByteArray, l: Int, h: Int, cadrage: Cadrage = Cadrage.ENTIER) {
        if (vide) return
        val m = if (cadrage.entier) 0f else MARGE_CADREE
        for (c in cases()) {
            val f = cadrage.dedans(fraction(c))
            // Toujours un nombre pair de points, arrondi vers l'exterieur.
            fun avant(v: Float, t: Int) = (floor((v - m) * t + 0.01f).toInt() and -2).coerceIn(0, t)
            fun apres(v: Float, t: Int) = (ceil((v + m) * t - 0.01f).toInt() + 1 and -2).coerceIn(0, t)
            val x0 = avant(f.x, l); val y0 = avant(f.y, h)
            val cl = apres(f.x + f.l, l) - x0; val ch = apres(f.y + f.h, h) - y0
            if (cl <= 0 || ch <= 0) continue
            var s = 0
            for (y in y0 until y0 + ch) for (x in x0 until x0 + cl) s += nv21[y * l + x].toInt() and 0xff
            val lum = (s / (cl * ch)).toByte()
            for (y in y0 until y0 + ch) nv21.fill(lum, y * l + x0, y * l + x0 + cl)
            val lignes = l * h + y0 / 2 * l until l * h + (y0 + ch) / 2 * l step l
            var a = 0; var b = 0
            for (y in lignes) for (x in x0 until x0 + cl step 2) { a += nv21[y + x].toInt() and 0xff; b += nv21[y + x + 1].toInt() and 0xff }
            val n = cl * ch / 4
            for (y in lignes) for (x in x0 until x0 + cl step 2) { nv21[y + x] = (a / n).toByte(); nv21[y + x + 1] = (b / n).toByte() }
        }
    }

    private fun fraction(c: Cadre) = Fraction(c.x.toFloat() / Zones.COLONNES, c.y.toFloat() / Zones.LIGNES, 1f / Zones.COLONNES, 1f / Zones.LIGNES)

    /** [f] : partie de la vue entiere. Vrai si une case masquee la touche. */
    fun touche(f: Fraction) = !vide && cases().any { val m = fraction(it)
        m.x < f.x + f.l - 1e-4f && f.x < m.x + m.l - 1e-4f && m.y < f.y + f.h - 1e-4f && f.y < m.y + m.h - 1e-4f }

    private fun cases() = texte.indices.filter { texte[it] == '1' }.map { Cadre(it % Zones.COLONNES, it / Zones.COLONNES, 1, 1) }

    /**
     * Memes cases dans la video, un peu elargies. Celles du bord vont jusqu'au bord de la video, qui peut montrer plus que l'image du direct.
     */
    fun video(r: Repere, cadrage: Cadrage = Cadrage.ENTIER): List<Fraction> = cases().mapNotNull { c ->
        val f = r.placer(cadrage.dedans(fraction(c)))
        val marge = if (cadrage.entier) MARGE else MARGE_CADREE
        val x0 = if (c.x == 0) 0f else (f.x - marge).coerceIn(0f, 1f)
        val y0 = if (c.y == 0) 0f else (f.y - marge).coerceIn(0f, 1f)
        val x1 = if (c.x == Zones.COLONNES - 1) 1f else (f.x + f.l + marge).coerceIn(0f, 1f)
        val y1 = if (c.y == Zones.LIGNES - 1) 1f else (f.y + f.h + marge).coerceIn(0f, 1f)
        if (x1 <= x0 || y1 <= y0) null else Fraction(x0, y0, x1 - x0, y1 - y0)
    }

    companion object {
        private const val MARGE = 0.006f
        /** Couvre l'arrondi du cadre par le telephone, voir [Cadrage.conforme]. */
        private const val MARGE_CADREE = 0.02f
        val AUCUN = Voile("0".repeat(Zones.COLONNES * Zones.LIGNES))
        fun lire(t: String?): Voile? = if (t != null && t.length == Zones.COLONNES * Zones.LIGNES && t.all { it == '0' || it == '1' }) Voile(t) else null
    }
}
