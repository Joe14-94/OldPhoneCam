package local.sentinelle.camera.coeur

import kotlin.math.abs

/** Quadrillage choisi par l'utilisateur, dans le repere du capteur (avant rotation de l'image). */
class Zones private constructor(val texte: String, cadrage: Cadrage = Cadrage.ENTIER, voile: Voile = Voile.AUCUN) {
    /** Cases du detecteur a surveiller dans la vue cadree. Sans cadrage, ce sont celles du quadrillage. */
    val cases = BooleanArray(Detecteur.COLONNES * Detecteur.LIGNES) {
        val k = cadrage.part
        val f = Fraction(cadrage.x / 1000f + it % Detecteur.COLONNES * k / Detecteur.COLONNES, cadrage.y / 1000f + it / Detecteur.COLONNES * k / Detecteur.LIGNES,
            k / Detecteur.COLONNES, k / Detecteur.LIGNES)
        val c = ((f.x + f.l / 2) * COLONNES).toInt().coerceIn(0, COLONNES - 1)
        val l = ((f.y + f.h / 2) * LIGNES).toInt().coerceIn(0, LIGNES - 1)
        texte[l * COLONNES + c] == '1' && !voile.touche(f)
    }

    /** Une case masquee n'est jamais surveillee : on ne detecte rien chez les voisins. */
    fun sans(v: Voile, cadrage: Cadrage = Cadrage.ENTIER): Zones = if (v.vide && cadrage.entier) this else Zones(texte, cadrage, v)

    companion object {
        const val COLONNES = 32
        const val LIGNES = 24
        val TOUT = Zones("1".repeat(COLONNES * LIGNES))

        /** Null si le texte est mal forme ou si aucune case n'est active. Avant la version 0.27.0, les cases etaient deux fois plus larges et plus hautes. */
        fun lire(t: String?): Zones? {
            if (t == null || t.any { it != '0' && it != '1' } || '1' !in t) return null
            return when (t.length) {
                COLONNES * LIGNES -> Zones(t)
                COLONNES * LIGNES / 4 -> Zones(String(CharArray(COLONNES * LIGNES) { t[it / COLONNES / 2 * (COLONNES / 2) + it % COLONNES / 2] }))
                else -> null
            }
        }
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

/** Reglage de l'utilisateur : ecart de luminosite et surface d'un mouvement, certitude exigee pour reconnaitre un objet. */
enum class Vision(val code: String, val seuil: Float, val cases: Int, val scoreMin: Float, val scoreNet: Float) {
    FAIBLE("faible", 20f, 9, 0.5f, 0.7f), NORMALE("normale", 14f, 6, 0.4f, 0.6f), ELEVEE("elevee", 10f, 4, 0.3f, 0.5f);
    companion object {
        val DEFAUT = NORMALE
        fun lire(t: String?) = entries.firstOrNull { it.code == t }
    }
}

/**
 * Dit si le decor d'une case est encore visible. L'ombre d'un nuage change sa lumiere, mais ses details restent en place ;
 * une personne ou une voiture les cache. Travaille sur des carres de 5 pixels, quatre par quatre dans chaque case.
 */
private class Decor {
    private var fond: FloatArray? = null
    private val a = FloatArray(N * N)
    private val b = FloatArray(N * N)

    fun apprendre(fin: FloatArray) { fond = fin.copyOf() }

    fun suivre(fin: FloatArray, case: Int, vitesse: Float) {
        val f = fond ?: return
        parcourir(case) { _, j -> f[j] += (fin[j] - f[j]) * vitesse }
    }

    private inline fun parcourir(case: Int, action: (Int, Int) -> Unit) {
        val x = case % Detecteur.COLONNES * N
        val y = case / Detecteur.COLONNES * N
        for (v in 0 until N) for (u in 0 until N) action(v * N + u, (y + v) * Detecteur.COLONNES * N + x + u)
    }

    /** Retire la moyenne et la pente : le bord d'une ombre ou d'un nuage est un degrade a cette echelle. */
    private fun aplanir(t: FloatArray) {
        var m = 0f; var px = 0f; var py = 0f
        for (i in t.indices) { m += t[i]; px += t[i] * (i % N - MILIEU); py += t[i] * (i / N - MILIEU) }
        m /= t.size; px /= PENTE; py /= PENTE
        for (i in t.indices) t[i] -= m + px * (i % N - MILIEU) + py * (i / N - MILIEU)
    }

    fun cache(fin: FloatArray, case: Int): Boolean {
        val f = fond ?: return true
        parcourir(case) { i, j -> a[i] = f[j]; b[i] = fin[j] }
        aplanir(a); aplanir(b)
        var ab = 0f; var aa = 0f
        for (i in a.indices) { ab += a[i] * b[i]; aa += a[i] * a[i] }
        // La lumiere multiplie le contraste du decor sans le deplacer.
        val gain = if (aa < 1f) 1f else (ab / aa).coerceIn(0.1f, 6f)
        var reste = 0f
        for (i in a.indices) { val d = b[i] - gain * a[i]; reste += d * d }
        return reste > RESTE * RESTE * a.size
    }

    companion object {
        const val N = 4
        private const val MILIEU = (N - 1) / 2f
        /** Somme des carres des ecarts au milieu, sur les seize carres. */
        private const val PENTE = 20f
        private const val RESTE = 6f
    }
}

/** Compare chaque image a un fond appris, sur une grille de luminosite moyenne. */
class Detecteur(
    private var seuil: Float = Vision.DEFAUT.seuil,
    private var casesMin: Int = Vision.DEFAUT.cases,
    private val imagesMin: Int = 2,
) {
    private var fond: FloatArray? = null
    private var precedente: FloatArray? = null
    private var ignorer = IMAGES_APPRENTISSAGE
    private var suite = 0
    private val decor = Decor()
    /** Images pendant lesquelles une case ou un vrai mouvement a ete vu reste retenue, si elle differe du fond : un objet uni sur un mur uni ne cache aucun detail. */
    private val sures = IntArray(COLONNES * LIGNES)

    fun regler(v: Vision) { seuil = v.seuil; casesMin = v.cases }

    /** Groupe de cases en mouvement le plus grand et le plus agite lors de la derniere detection ; null si toute l'image a change. */
    var cadre: Cadre? = null; private set
    /** Cases en mouvement dans les zones surveillees. Aucune si toute l'image a change : on ne sait pas ce qui bouge. */
    var mobiles = BooleanArray(COLONNES * LIGNES); private set
    /** Nombre de cases de ce groupe. */
    var taille = 0; private set

    /** Groupes de cases en mouvement, du plus agite au moins agite. */
    var groupes = emptyList<Cadre>(); private set
    /** Mouvement trop petit pour etre enregistre : peut-etre une voiture au loin, a faire reconnaitre. Null si [analyser] a rendu vrai. */
    var piste: Cadre? = null; private set
    private var suitePiste = 0

    /** [vives] : cases qui viennent de changer. Elles distinguent l'objet de la place vide qu'il a quittee, qui differe aussi du fond. */
    private fun cadrer(cases: BooleanArray, vives: BooleanArray): List<Triple<Int, Int, Cadre>> {
        val trouves = ArrayList<Triple<Int, Int, Cadre>>()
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
            if (n >= PISTE_MIN) trouves.add(Triple(poids, n, Cadre(x0, y0, x1 - x0 + 1, y1 - y0 + 1)))
        }
        trouves.sortByDescending { it.first }
        groupes = trouves.take(3).map { it.third }
        return trouves
    }

    /**
     * Ecarte les cases dont seule la lumiere change peu a peu, comme sous un nuage. Un changement brusque, ou un decor cache, reste un mouvement ;
     * leurs voisines aussi, pour garder l'objet entier.
     */
    private fun trier(bougent: BooleanArray, pas: FloatArray, commun: Float, fin: FloatArray) {
        val brusque = maxOf(seuil, BRUSQUE)
        for (i in bougent.indices) sures[i] = if (!bougent[i]) 0 else if (abs(pas[i] - commun) > brusque || decor.cache(fin, i)) MEMOIRE else maxOf(0, sures[i] - 1)
        for (i in bougent.indices) if (bougent[i] && sures[i] == 0) {
            val x = i % COLONNES
            val y = i / COLONNES
            var pres = false
            for (v in maxOf(0, y - 1)..minOf(LIGNES - 1, y + 1)) for (u in maxOf(0, x - 1)..minOf(COLONNES - 1, x + 1)) if (sures[v * COLONNES + u] > 0) pres = true
            bougent[i] = pres
        }
    }

    /** Vrai si un mouvement est confirme sur plusieurs images. [fin] : [detail] de la meme image ; sans lui, les ombres ne sont pas ecartees. */
    fun analyser(grille: FloatArray, zones: Zones = Zones.TOUT, fin: FloatArray? = null): Boolean {
        piste = null
        val avant = precedente?.takeIf { it.size == grille.size } ?: grille
        precedente = grille.copyOf()
        val f = fond
        if (f == null || f.size != grille.size) {
            fond = grille.copyOf()
            fin?.let(decor::apprendre)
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
        val pas = FloatArray(grille.size) { grille[it] - avant[it] }
        val commun = pas.sortedArray()[pas.size / 2]
        val bougent = BooleanArray(ecarts.size) { abs(ecarts[it] - global) > seuil }
        if (fin != null) { if (ignorer > 0) sures.fill(0) else trier(bougent, pas, commun, fin) }
        for (i in ecarts.indices) {
            val bouge = bougent[i]
            if (bouge) actives++
            if (zones.cases[i]) { tailleZones++; if (bouge) { dansZones++; mobiles[i] = true } }
            val vitesse = if (ignorer > 0) 0.5f else if (bouge) 0.02f else 0.1f
            f[i] += ecarts[i] * vitesse
            if (fin != null) decor.suivre(fin, i, vitesse)
        }
        if (ignorer > 0) { ignorer--; return false }
        // Presque tout a change : lampe allumee ou telephone deplace. Signale quelles que soient les zones.
        if (actives > grille.size * 7 / 10) {
            grille.copyInto(f)
            fin?.let(decor::apprendre)
            ignorer = 3
            suite = 0
            suitePiste = 0
            groupes = emptyList()
            cadre = null
            taille = 0
            this.mobiles = BooleanArray(grille.size)
            return true
        }
        // Une petite zone ne contient pas assez de cases pour le seuil normal.
        val minimum = minOf(casesMin, maxOf(tailleZones.coerceIn(1, 2), tailleZones * 3 / 10))
        suite = if (dansZones >= minimum) suite + 1 else 0
        suitePiste = if (dansZones >= PISTE_MIN) suitePiste + 1 else 0
        if (suite < imagesMin && suitePiste < imagesMin) return false
        this.mobiles = mobiles
        val vus = cadrer(mobiles.copyOf(), BooleanArray(pas.size) { abs(pas[it] - commun) > seuil / 2 })
        if (suite < imagesMin) { piste = vus.firstOrNull()?.third; return false }
        // Des cases toutes isolees restent un mouvement, sans endroit precis.
        cadre = vus.firstOrNull()?.third ?: Cadre(0, 0, COLONNES, LIGNES)
        taille = vus.firstOrNull()?.second ?: 1
        return true
    }

    companion object {
        const val COLONNES = 32
        const val LIGNES = 24
        private const val IMAGES_APPRENTISSAGE = 10
        private const val POIDS_VIF = 4
        private const val PISTE_MIN = 2
        /** Ecart entre deux images qu'un nuage ne produit pas : la penombre met plusieurs images a passer. */
        private const val BRUSQUE = 18f
        private const val MEMOIRE = 25

        /** Reduit le plan de luminosite (Y) d'une image a une grille, un pixel sur quatre. */
        fun grille(y: ByteArray, largeur: Int, hauteur: Int) = reduire(y, largeur, hauteur, COLONNES, LIGNES, 4)

        /** Grille quatre fois plus fine dans chaque sens, pour reconnaitre le decor. */
        fun detail(y: ByteArray, largeur: Int, hauteur: Int) = reduire(y, largeur, hauteur, COLONNES * Decor.N, LIGNES * Decor.N, 2)

        private fun reduire(y: ByteArray, largeur: Int, hauteur: Int, colonnes: Int, lignes: Int, pas: Int): FloatArray {
            val somme = IntArray(colonnes * lignes)
            val nombre = IntArray(colonnes * lignes)
            // Colonne de chaque point, calculee une fois : une division par point couterait plus que la lecture.
            val places = IntArray((largeur + pas - 1) / pas) { it * pas * colonnes / largeur }
            for (l in 0 until hauteur step pas) {
                val ligne = l * lignes / hauteur * colonnes
                var p = l * largeur
                for (c in places) {
                    val i = ligne + c
                    somme[i] += y[p].toInt() and 0xff
                    nombre[i]++
                    p += pas
                }
            }
            return FloatArray(somme.size) { somme[it].toFloat() / maxOf(1, nombre[it]) }
        }
    }
}
