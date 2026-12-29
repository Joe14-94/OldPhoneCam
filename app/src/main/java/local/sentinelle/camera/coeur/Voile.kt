package local.sentinelle.camera.coeur

/**
 * Cases a masquer, comme les maisons voisines, sur le quadrillage des zones et dans le repere du capteur. Le masque est pose avant
 * tout affichage, toute analyse et tout enregistrement : chaque case devient une couleur unie, impossible a retablir.
 */
class Voile private constructor(val texte: String) {
    val vide = '1' !in texte

    /** [nv21] : image de [l] x [h], modifiee sur place. */
    fun poser(nv21: ByteArray, l: Int, h: Int) {
        if (vide) return
        val cl = l / Zones.COLONNES
        val ch = h / Zones.LIGNES
        for (c in cases()) {
            val x0 = c.x * cl; val y0 = c.y * ch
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

    private fun cases() = texte.indices.filter { texte[it] == '1' }.map { Cadre(it % Zones.COLONNES, it / Zones.COLONNES, 1, 1) }

    /**
     * Memes cases dans la video, un peu elargies. Celles du bord vont jusqu'au bord de la video, qui peut montrer plus que l'image du direct.
     */
    fun video(r: Repere, l: Int, h: Int): List<Fraction> = cases().mapNotNull { c ->
        val f = r.brute(Cadre(c.x * l / Zones.COLONNES, c.y * h / Zones.LIGNES, l / Zones.COLONNES, h / Zones.LIGNES))
        val x0 = if (c.x == 0) 0f else (f.x - MARGE).coerceIn(0f, 1f)
        val y0 = if (c.y == 0) 0f else (f.y - MARGE).coerceIn(0f, 1f)
        val x1 = if (c.x == Zones.COLONNES - 1) 1f else (f.x + f.l + MARGE).coerceIn(0f, 1f)
        val y1 = if (c.y == Zones.LIGNES - 1) 1f else (f.y + f.h + MARGE).coerceIn(0f, 1f)
        if (x1 <= x0 || y1 <= y0) null else Fraction(x0, y0, x1 - x0, y1 - y0)
    }

    companion object {
        private const val MARGE = 0.006f
        val AUCUN = Voile("0".repeat(Zones.COLONNES * Zones.LIGNES))
        fun lire(t: String?): Voile? = if (t != null && t.length == Zones.COLONNES * Zones.LIGNES && t.all { it == '0' || it == '1' }) Voile(t) else null
    }
}
