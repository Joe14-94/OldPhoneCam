package local.sentinelle.camera.coeur

import java.nio.ByteBuffer

/** Ce qui merite une alerte. */
enum class Genre(val code: String, val cause: Cause) {
    PERSONNE("personne", Cause.PERSONNE), VEHICULE("vehicule", Cause.VEHICULE);

    companion object {
        /** Classes COCO du modele : personne ; velo, voiture, moto, bus, camion. Le reste est ignore. */
        fun lire(classe: Int) = when (classe) { 0 -> PERSONNE; 1, 2, 3, 5, 7 -> VEHICULE; else -> null }
    }
}

/** Type de vehicule. Le modele hesite parfois, surtout entre voiture et camion. */
enum class Sorte(val code: String, val lettre: Char) {
    VOITURE("voiture", 'o'), CAMION("camion", 'c'), BUS("bus", 's'), MOTO("moto", 't'), VELO("velo", 'l');

    companion object {
        /** Classes COCO du modele. */
        fun lire(classe: Int) = when (classe) { 1 -> VELO; 2 -> VOITURE; 3 -> MOTO; 5 -> BUS; 7 -> CAMION; else -> null }

        /** Ecarte une hesitation passagere : un type vu bien moins souvent que le principal n'est pas retenu. */
        fun retenues(votes: Map<Sorte, Int>): Set<Sorte> {
            val max = votes.values.maxOrNull() ?: return emptySet()
            return votes.filterValues { it * 3 > max }.keys
        }
    }
}

/** Objet reconnu. [zone] : pixels de l'image du capteur, avant rotation. */
class Objet(val genre: Genre, val score: Float, val zone: Cadre, val sorte: Sorte? = null) {
    /** Cases du detecteur touchees par l'objet. */
    fun cases(largeur: Int, hauteur: Int): Cadre {
        val x0 = (zone.x * Detecteur.COLONNES / largeur).coerceIn(0, Detecteur.COLONNES - 1)
        val y0 = (zone.y * Detecteur.LIGNES / hauteur).coerceIn(0, Detecteur.LIGNES - 1)
        val x1 = ((zone.x + zone.l - 1) * Detecteur.COLONNES / largeur).coerceIn(x0, Detecteur.COLONNES - 1)
        val y1 = ((zone.y + zone.h - 1) * Detecteur.LIGNES / hauteur).coerceIn(y0, Detecteur.LIGNES - 1)
        return Cadre(x0, y0, x1 - x0 + 1, y1 - y0 + 1)
    }
}

/** Partie carree de l'image montree au modele. Elle peut depasser de l'image : le reste est gris. */
data class Carre(val x: Int, val y: Int, val cote: Int) {
    fun contient(c: Cadre) = c.x >= x && c.y >= y && c.x + c.l <= x + cote && c.y + c.h <= y + cote

    /** Ecrit cette partie, remise droite, en RGB. [angle] : rotation horaire qui redresse l'image. */
    fun remplir(nv21: ByteArray, largeur: Int, hauteur: Int, angle: Int, taille: Int, sortie: ByteBuffer) {
        sortie.rewind()
        for (v in 0 until taille) for (u in 0 until taille) {
            // Au centre de chaque pixel de sortie, on cherche celui du capteur.
            val a = (2 * u + 1) * cote / (2 * taille)
            val b = (2 * v + 1) * cote / (2 * taille)
            val px = x + when (angle) { 90 -> b; 180 -> cote - 1 - a; 270 -> cote - 1 - b; else -> a }
            val py = y + when (angle) { 90 -> cote - 1 - a; 180 -> cote - 1 - b; 270 -> a; else -> b }
            if (px < 0 || py < 0 || px >= largeur || py >= hauteur) { repeat(3) { sortie.put(GRIS) }; continue }
            val lum = nv21[py * largeur + px].toInt() and 0xff
            val c = largeur * hauteur + py / 2 * largeur + px / 2 * 2
            val cr = (nv21[c].toInt() and 0xff) - 128
            val cb = (nv21[c + 1].toInt() and 0xff) - 128
            sortie.put((lum + 1.402f * cr).toInt().coerceIn(0, 255).toByte())
            sortie.put((lum - 0.344f * cb - 0.714f * cr).toInt().coerceIn(0, 255).toByte())
            sortie.put((lum + 1.772f * cb).toInt().coerceIn(0, 255).toByte())
        }
        sortie.rewind()
    }

    /** Remet dans l'image du capteur un cadre rendu par le modele (fractions de l'image droite). Null s'il en sort. */
    fun replacer(haut: Float, gauche: Float, bas: Float, droite: Float, angle: Int, largeur: Int, hauteur: Int): Cadre? {
        val (x0, y0) = when (angle) { 90 -> haut to 1 - droite; 180 -> 1 - droite to 1 - bas; 270 -> 1 - bas to gauche; else -> gauche to haut }
        val (x1, y1) = when (angle) { 90 -> bas to 1 - gauche; 180 -> 1 - gauche to 1 - haut; 270 -> 1 - haut to droite; else -> droite to bas }
        val a = (x + x0 * cote).toInt().coerceIn(0, largeur)
        val b = (y + y0 * cote).toInt().coerceIn(0, hauteur)
        val c = (x + x1 * cote).toInt().coerceIn(0, largeur)
        val d = (y + y1 * cote).toInt().coerceIn(0, hauteur)
        return if (c - a < 2 || d - b < 2) null else Cadre(a, b, c - a, d - b)
    }

    companion object {
        private const val GRIS: Byte = 127
        /** Plus petit carre : en dessous, agrandir n'apporte plus de detail. */
        private const val COTE_MIN = 224

        fun entier(largeur: Int, hauteur: Int) = maxOf(largeur, hauteur).let { Carre((largeur - it) / 2, (hauteur - it) / 2, it) }

        /** Gros plan sur le mouvement, pour reconnaitre un objet lointain. [mouvement] : cases du detecteur. */
        fun autour(mouvement: Cadre?, largeur: Int, hauteur: Int): Carre {
            if (mouvement == null) return entier(largeur, hauteur)
            val l = mouvement.l * largeur / Detecteur.COLONNES
            val h = mouvement.h * hauteur / Detecteur.LIGNES
            val cote = maxOf(COTE_MIN, maxOf(l, h) * 2)
            if (cote > hauteur) return entier(largeur, hauteur)
            val x = mouvement.x * largeur / Detecteur.COLONNES + l / 2 - cote / 2
            val y = mouvement.y * hauteur / Detecteur.LIGNES + h / 2 - cote / 2
            return Carre(x.coerceIn(0, largeur - cote), y.coerceIn(0, hauteur - cote), cote)
        }
    }
}

/** Choisit, parmi les objets reconnus, celui qui bouge vraiment. Une voiture garee pres d'un arbre agite est ignoree. */
class Suivi(private val largeur: Int, private val hauteur: Int) {
    private class Gare(val zone: Cadre, val debut: Long) { var vues = 1; var absences = 0 }
    private val gares = ArrayList<Gare>()
    private val indices = HashMap<Genre, Long>()

    /** [mobiles] : cases en mouvement dans les zones surveillees. [vue] : partie de l'image analysee. */
    fun retenir(objets: List<Objet>, mobiles: BooleanArray, vue: Carre, t: Long): Objet? {
        val surs = objets.filter { it.score >= SCORE_MIN }
        val immobiles = garer(surs, vue, t)
        val bougent = surs.filter { it !in immobiles && part(it, mobiles) >= if (it.genre == Genre.PERSONNE) PART_PERSONNE else PART_VEHICULE }
        // Un score moyen doit etre confirme par une seconde image.
        val retenus = bougent.filter { o -> o.score >= SCORE_NET || indices[o.genre].let { it != null && t - it <= CONFIRMATION } }
        for (o in bougent) indices[o.genre] = t
        return retenus.minWithOrNull(compareBy({ it.genre }, { -it.score }))
    }

    private fun part(o: Objet, mobiles: BooleanArray): Float {
        val c = o.cases(largeur, hauteur)
        var n = 0
        for (y in c.y until c.y + c.h) for (x in c.x until c.x + c.l) if (mobiles[y * Detecteur.COLONNES + x]) n++
        return n.toFloat() / (c.l * c.h)
    }

    /** Tient a jour les vehicules immobiles, et rend ceux de cette image. */
    private fun garer(objets: List<Objet>, vue: Carre, t: Long): Set<Objet> {
        val immobiles = HashSet<Objet>()
        val revus = HashSet<Gare>()
        for (o in objets) if (o.genre == Genre.VEHICULE) {
            val g = gares.filter { it !in revus }.maxByOrNull { commun(it.zone, o.zone) }?.takeIf { commun(it.zone, o.zone) >= MEME_PLACE }
            if (g == null) { gares.add(Gare(o.zone, t).also { revus.add(it) }); continue }
            revus.add(g); g.vues++; g.absences = 0
            if (g.vues >= 4 && t - g.debut >= IMMOBILE) immobiles.add(o)
        }
        // Plus rien a cette place sur plusieurs images : le vehicule est parti, ou ne faisait que passer.
        gares.removeAll { it !in revus && vue.contient(it.zone) && ++it.absences >= 3 }
        while (gares.size > 30) gares.removeAt(0)
        return immobiles
    }

    /** Surface commune divisee par la surface totale. */
    private fun commun(a: Cadre, b: Cadre): Float {
        val l = minOf(a.x + a.l, b.x + b.l) - maxOf(a.x, b.x)
        val h = minOf(a.y + a.h, b.y + b.h) - maxOf(a.y, b.y)
        if (l <= 0 || h <= 0) return 0f
        return (l * h).toFloat() / (a.l * a.h + b.l * b.h - l * h)
    }

    companion object {
        const val SCORE_MIN = 0.4f
        const val SCORE_NET = 0.6f
        private const val CONFIRMATION = 3_000L
        private const val PART_PERSONNE = 0.12f
        private const val PART_VEHICULE = 0.25f
        private const val MEME_PLACE = 0.6f
        private const val IMMOBILE = 10_000L
    }
}
