package local.sentinelle.camera.coeur

import kotlin.math.abs

/**
 * Partie de la vue entiere que la camera filme, en milliemes : coin haut gauche et cote. Garde les proportions de l'image et reste dans
 * le repere du capteur, avant rotation. Tout ce qui est hors cadre n'est ni filme, ni surveille.
 */
data class Cadrage(val x: Int, val y: Int, val cote: Int) {
    val entier get() = cote == 1000
    val texte get() = "$x,$y,$cote"
    val part get() = cote / 1000f

    /** Passe de la vue entiere a la vue cadree. Les valeurs peuvent sortir de 0 a 1. */
    fun dedans(f: Fraction) = Fraction((f.x - x / 1000f) / part, (f.y - y / 1000f) / part, f.l / part, f.h / part)

    /** Meme cadre sur le capteur. [vueL] et [vueH] : part du capteur visible dans la vue entiere. */
    fun capteur(vueL: Float, vueH: Float): Fraction {
        fun debut(p: Int, k: Float) = 0.5f + ((p + cote / 2f) / 1000f - 0.5f) * k - part / 2
        return Fraction(debut(x, vueL).coerceIn(0f, 1 - part), debut(y, vueH).coerceIn(0f, 1 - part), part, part)
    }

    companion object {
        /** Au-dela de 4 fois, l'image n'est plus que des points agrandis. */
        const val COTE_MIN = 250
        val ENTIER = Cadrage(0, 0, 1000)
        fun lire(t: String?): Cadrage? {
            if (t == null || !Regex("\\d{1,4},\\d{1,4},\\d{3,4}").matches(t)) return null
            val (x, y, c) = t.split(',').map { it.toInt() }
            return if (c in COTE_MIN..1000 && x + c <= 1000 && y + c <= 1000) Cadrage(x, y, c) else null
        }

        /** Le capteur a-t-il applique le cadre demande ? L'ecart admis reste sous la marge des masques. */
        fun conforme(voulu: Cadre, obtenu: Cadre): Boolean {
            val dx = voulu.l / 100; val dy = voulu.h / 100
            return abs(voulu.x - obtenu.x) <= dx && abs(voulu.y - obtenu.y) <= dy &&
                abs(voulu.x + voulu.l - obtenu.x - obtenu.l) <= dx && abs(voulu.y + voulu.h - obtenu.y - obtenu.h) <= dy
        }

        /** Image a demander quand le telephone ne sait pas cadrer lui-meme : tout le capteur, en au moins [largeur] points si possible. */
        fun source(actif: Taille, tailles: List<Taille>, largeur: Int): Taille? {
            val r = actif.l.toFloat() / actif.h
            val bonnes = tailles.filter { it.l <= 1920 && it.h <= 1080 && it.l % 2 == 0 && it.h % 2 == 0 && abs(it.l.toFloat() / it.h / r - 1) < 0.01f }
            return bonnes.filter { it.l >= largeur }.minByOrNull { it.surface } ?: bonnes.maxByOrNull { it.surface }
        }
    }
}
