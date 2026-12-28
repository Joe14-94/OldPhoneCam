package local.sentinelle.camera.coeur

/** Coin de l'image, telle qu'elle est vue, ou s'inscrivent la date et l'heure. */
enum class Coin(val code: String) {
    HAUT_GAUCHE("haut-gauche"), HAUT_DROITE("haut-droite"), BAS_GAUCHE("bas-gauche"), BAS_DROITE("bas-droite");

    companion object {
        val DEFAUT = BAS_GAUCHE
        fun lire(t: String?) = entries.firstOrNull { it.code == t }
    }
}

object Horodatage {
    /**
     * Sommets du texte dans l'image filmee, qui sera tournee de [angle] degres (sens horaire) a la lecture.
     * Ordre : haut-gauche, haut-droite, bas-gauche, bas-droite du texte lu. Coordonnees OpenGL, de -1 a 1, y vers le haut.
     */
    fun sommets(coin: Coin, angle: Int, l: Int, h: Int, lTexte: Int, hTexte: Int, marge: Int): FloatArray {
        val couche = angle % 180 != 0
        val lv = if (couche) h else l
        val hv = if (couche) l else h
        val x = if (coin == Coin.HAUT_GAUCHE || coin == Coin.BAS_GAUCHE) marge else lv - marge - lTexte
        val y = if (coin == Coin.HAUT_GAUCHE || coin == Coin.HAUT_DROITE) marge else hv - marge - hTexte
        val s = FloatArray(8)
        for (n in 0..3) {
            val xv = x + if (n % 2 == 1) lTexte else 0
            val yv = y + if (n >= 2) hTexte else 0
            val (xf, yf) = when (angle) {
                90 -> yv to h - xv
                180 -> l - xv to h - yv
                270 -> l - yv to xv
                else -> xv to yv
            }
            s[2 * n] = 2f * xf / l - 1
            s[2 * n + 1] = 1 - 2f * yf / h
        }
        return s
    }
}

/**
 * Presence reelle du cable, publiee par le service batterie : « 1:secondes ».
 * Quand la charge est coupee pour menager la batterie, Android annonce a tort un telephone debranche.
 */
object Secteur {
    /** Null si l'information manque ou date de plus de quinze minutes. */
    fun lire(t: String?, maintenantS: Long): Boolean? {
        val m = t?.split(':') ?: return null
        val date = m.getOrNull(1)?.toLongOrNull() ?: return null
        if (m.size != 2 || m[0] !in setOf("0", "1") || maintenantS - date !in -60..900) return null
        return m[0] == "1"
    }
}
