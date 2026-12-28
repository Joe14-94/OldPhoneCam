package local.sentinelle.camera.coeur

import kotlin.math.abs

/** Quadrillage choisi par l'utilisateur, dans le repere du capteur (avant rotation de l'image). */
class Zones private constructor(val texte: String) {
    /** Chaque case du quadrillage couvre 2 x 2 cases du detecteur. */
    val cases = BooleanArray(Detecteur.COLONNES * Detecteur.LIGNES) {
        val c = it % Detecteur.COLONNES * COLONNES / Detecteur.COLONNES
        val l = it / Detecteur.COLONNES * LIGNES / Detecteur.LIGNES
        texte[l * COLONNES + c] == '1'
    }

    companion object {
        const val COLONNES = 16
        const val LIGNES = 12
        val TOUT = Zones("1".repeat(COLONNES * LIGNES))

        /** Null si le texte est mal forme ou si aucune case n'est active. */
        fun lire(t: String?): Zones? =
            if (t != null && t.length == COLONNES * LIGNES && t.all { it == '0' || it == '1' } && '1' in t) Zones(t) else null
    }
}

/** Rectangle : coin haut gauche, largeur, hauteur. */
data class Cadre(val x: Int, val y: Int, val l: Int, val h: Int) {
    /** Passe des cases du detecteur aux pixels, avec une marge et sans jamais couper l'objet. Garde les proportions de l'image. */
    fun autour(largeur: Int, hauteur: Int): Cadre {
        val k = maxOf(l * MARGE / Detecteur.COLONNES, h * MARGE / Detecteur.LIGNES).coerceIn(PART_MIN, 1f)
        val lp = (largeur * k).toInt() / 2 * 2
        val hp = (hauteur * k).toInt() / 2 * 2
        val cx = (2 * x + l) * largeur / (2 * Detecteur.COLONNES)
        val cy = (2 * y + h) * hauteur / (2 * Detecteur.LIGNES)
        return Cadre((cx - lp / 2).coerceIn(0, largeur - lp) / 2 * 2, (cy - hp / 2).coerceIn(0, hauteur - hp) / 2 * 2, lp, hp)
    }

    /** Passe des cases du detecteur aux pixels. */
    fun pixels(largeur: Int, hauteur: Int) =
        Cadre(x * largeur / Detecteur.COLONNES, y * hauteur / Detecteur.LIGNES, l * largeur / Detecteur.COLONNES, h * hauteur / Detecteur.LIGNES)

    companion object {
        private const val MARGE = 1.4f
        private const val PART_MIN = 0.4f
    }
}

/** Compare chaque image a un fond appris, sur une grille de luminosite moyenne. */
class Detecteur(
    private val seuil: Float = 14f,
    private val casesMin: Int = 6,
    private val imagesMin: Int = 2,
) {
    private var fond: FloatArray? = null
    private var precedente: FloatArray? = null
    private var ignorer = IMAGES_APPRENTISSAGE
    private var suite = 0

    /** Groupe de cases en mouvement le plus grand et le plus agite lors de la derniere detection ; null si toute l'image a change. */
    var cadre: Cadre? = null; private set
    /** Cases en mouvement dans les zones surveillees. Aucune si toute l'image a change : on ne sait pas ce qui bouge. */
    var mobiles = BooleanArray(COLONNES * LIGNES); private set
    /** Nombre de cases de ce groupe. */
    var taille = 0; private set

    /** [vives] : cases qui viennent de changer. Elles distinguent l'objet de la place vide qu'il a quittee, qui differe aussi du fond. */
    private fun cadrer(cases: BooleanArray, vives: BooleanArray) {
        cadre = null
        taille = 0
        var mieux = 0
        val pile = IntArray(cases.size)
        for (d in cases.indices) {
            if (!cases[d]) continue
            var n = 0
            var poids = 0
            var reste = 1
            pile[0] = d
            cases[d] = false
            var x0 = COLONNES; var x1 = 0; var y0 = LIGNES; var y1 = 0
            while (reste > 0) {
                val i = pile[--reste]
                val x = i % COLONNES
                val y = i / COLONNES
                n++
                poids += if (vives[i]) POIDS_VIF else 1
                x0 = minOf(x0, x); x1 = maxOf(x1, x); y0 = minOf(y0, y); y1 = maxOf(y1, y)
                for (v in maxOf(0, y - 1)..minOf(LIGNES - 1, y + 1)) for (u in maxOf(0, x - 1)..minOf(COLONNES - 1, x + 1)) {
                    val j = v * COLONNES + u
                    if (cases[j]) { cases[j] = false; pile[reste++] = j }
                }
            }
            if (poids > mieux) { mieux = poids; taille = n; cadre = Cadre(x0, y0, x1 - x0 + 1, y1 - y0 + 1) }
        }
    }

    /** Vrai si un mouvement est confirme sur plusieurs images. */
    fun analyser(grille: FloatArray, zones: Zones = Zones.TOUT): Boolean {
        val avant = precedente?.takeIf { it.size == grille.size } ?: grille
        precedente = grille.copyOf()
        val f = fond
        if (f == null || f.size != grille.size) {
            fond = grille.copyOf()
            ignorer = IMAGES_APPRENTISSAGE
            suite = 0
            return false
        }
        // Mediane des ecarts : une variation d'eclairage generale n'est pas un mouvement.
        val ecarts = FloatArray(grille.size) { grille[it] - f[it] }
        val global = ecarts.sortedArray()[ecarts.size / 2]
        var actives = 0
        var dansZones = 0
        var tailleZones = 0
        val mobiles = BooleanArray(ecarts.size)
        for (i in ecarts.indices) {
            val bouge = abs(ecarts[i] - global) > seuil
            if (bouge) actives++
            if (zones.cases[i]) { tailleZones++; if (bouge) { dansZones++; mobiles[i] = true } }
            val vitesse = if (ignorer > 0) 0.5f else if (bouge) 0.02f else 0.1f
            f[i] += ecarts[i] * vitesse
        }
        if (ignorer > 0) { ignorer--; return false }
        // Presque tout a change : lampe allumee ou telephone deplace. Signale quelles que soient les zones.
        if (actives > grille.size * 7 / 10) {
            grille.copyInto(f)
            ignorer = 3
            suite = 0
            cadre = null
            taille = 0
            this.mobiles = BooleanArray(grille.size)
            return true
        }
        // Une petite zone ne contient pas assez de cases pour le seuil normal.
        val minimum = minOf(casesMin, maxOf(2, tailleZones * 3 / 10))
        suite = if (dansZones >= minimum) suite + 1 else 0
        if (suite < imagesMin) return false
        this.mobiles = mobiles
        val pas = FloatArray(grille.size) { grille[it] - avant[it] }
        val commun = pas.sortedArray()[pas.size / 2]
        cadrer(mobiles.copyOf(), BooleanArray(pas.size) { abs(pas[it] - commun) > seuil / 2 })
        return true
    }

    companion object {
        const val COLONNES = 32
        const val LIGNES = 24
        private const val IMAGES_APPRENTISSAGE = 10
        private const val POIDS_VIF = 4

        /** Reduit le plan de luminosite (Y) d'une image a une grille, un pixel sur quatre. */
        fun grille(y: ByteArray, largeur: Int, hauteur: Int): FloatArray {
            val somme = IntArray(COLONNES * LIGNES)
            val nombre = IntArray(COLONNES * LIGNES)
            for (l in 0 until hauteur step 4) {
                val ligne = l * LIGNES / hauteur * COLONNES
                for (c in 0 until largeur step 4) {
                    val i = ligne + c * COLONNES / largeur
                    somme[i] += y[l * largeur + c].toInt() and 0xff
                    nombre[i]++
                }
            }
            return FloatArray(somme.size) { somme[it].toFloat() / maxOf(1, nombre[it]) }
        }
    }
}
