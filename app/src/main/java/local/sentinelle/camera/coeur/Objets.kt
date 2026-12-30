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

/** Parties de l'image a analyser a tour de role : chaque endroit qui bouge, et l'image entiere une fois sur deux. */
class Tournee {
    private var tour = 0
    fun suivante(groupes: List<Cadre>, largeur: Int, hauteur: Int): Carre {
        val n = tour++
        return if (groupes.isEmpty() || n % 2 == 1) Carre.entier(largeur, hauteur) else Carre.autour(groupes[n / 2 % groupes.size], largeur, hauteur)
    }
    fun recommencer() { tour = 0 }
}

/**
 * Petits mouvements, comme une voiture au loin : le modele decide seul s'il faut enregistrer. Un vehicule doit en plus s'etre deplace,
 * sinon une branche devant une voiture garee suffirait. Un feuillage agite pendant des heures n'est plus analyse que de temps en temps.
 */
class Pisteur {
    private var debut = 0L
    private var dernier = -SILENCE - 1
    private val passes = ArrayDeque<Pair<Long, Objet>>()

    /** Rend la duree minimale entre deux analyses. [palier] : chaleur. */
    fun pas(t: Long, palier: Int): Long {
        if (t - dernier > SILENCE) debut = t
        dernier = t
        val age = t - debut
        return when { palier > 0 -> if (age < 4_000) 1_500 else 5_000; age < 4_000 -> 500; age < 30_000 -> 1_500; else -> 4_000 }
    }

    fun confirmer(o: Objet, t: Long): Boolean {
        while (passes.isNotEmpty() && t - passes.first().first > MEMOIRE) passes.removeFirst()
        fun centre(c: Cadre) = c.x + c.l / 2 to c.y + c.h / 2
        val (x, y) = centre(o.zone)
        val bouge = o.genre == Genre.PERSONNE || passes.any { (_, p) ->
            val (a, b) = centre(p.zone)
            p.genre == o.genre && maxOf(kotlin.math.abs(x - a), kotlin.math.abs(y - b)) >= maxOf(12, minOf(o.zone.l, p.zone.l) / 4) &&
                // Deux voitures garees cote a cote ne sont pas une voiture qui avance.
                passes.none { (_, q) -> q.genre == o.genre && q !== p && maxOf(kotlin.math.abs(x - centre(q.zone).first), kotlin.math.abs(y - centre(q.zone).second)) < 6 }
        }
        passes.addLast(t to o)
        return bouge
    }

    companion object { private const val SILENCE = 5_000L; private const val MEMOIRE = 8_000L }
}

/** Choisit, parmi les objets reconnus, celui qui bouge vraiment. Une voiture garee pres d'un arbre agite est ignoree. */
class Suivi(private val largeur: Int, private val hauteur: Int) {
    private class Gare(val zone: Cadre, val debut: Long) { var vues = 1; var absences = 0 }
    private val gares = ArrayList<Gare>()
    private val indices = HashMap<Genre, Long>()
    @Volatile var vision = Vision.DEFAUT
    /** Derniers vehicules vus par le modele et raison du choix, sans image ni date. */
    val bilans = java.util.concurrent.ConcurrentLinkedDeque<String>()

    /** Vrai si, a la derniere analyse, un objet pose hors des zones suffit a expliquer le mouvement vu dans les zones. */
    var explique = false; private set

    /**
     * [mobiles] : cases en mouvement dans les zones surveillees. [vue] : partie de l'image analysee.
     * [zones] : cases surveillees ; [angle] : rotation qui redresse l'image. Un objet compte si l'endroit ou il est pose est surveille.
     */
    fun retenir(objets: List<Objet>, mobiles: BooleanArray, vue: Carre, t: Long, zones: Zones = Zones.TOUT, angle: Int = 0): Objet? {
        val surs = objets.filter { it.score >= vision.scoreMin }
        val immobiles = garer(surs, vue, t)
        avancent = avancer(objets, immobiles, mobiles, t)
        val dehors = surs.filter { !pose(it.zone, zones, angle) }
        explique = dehors.any { it !in immobiles } && restent(mobiles, dehors) < RESTE_MIN
        val bougent = surs.filter { it !in immobiles && it !in dehors && (it in avancent || part(it, mobiles) >= if (it.genre == Genre.PERSONNE) PART_PERSONNE else PART_VEHICULE) }
        // Un score moyen doit etre confirme par une seconde image.
        val retenus = bougent.filter { o -> o.score >= vision.scoreNet || indices[o.genre].let { it != null && t - it <= CONFIRMATION } }
        for (o in bougent) indices[o.genre] = t
        objets.filter { it.genre == Genre.VEHICULE }.maxByOrNull { it.score }?.let {
            bilans.addLast("${(it.score * 100).toInt()} %, largeur ${it.zone.l}, place ${it.zone.x + it.zone.l / 2}, mobile ${(part(it, mobiles) * 100).toInt()} % : " + when {
                it in retenus -> if (it in avancent) "retenu, il avance" else "retenu"; it.score < vision.scoreMin -> "score faible"; it in immobiles -> "gare"; it in dehors -> "hors zone"; it !in bougent -> "trop peu mobile"; else -> "a confirmer" })
            while (bilans.size > 12) bilans.removeFirst()
        }
        return retenus.minWithOrNull(compareBy({ it.genre }, { -it.score }))
    }

    /** Vrai si le bas de l'objet, la ou il touche le sol, est surveille. Coupe par le bas de l'image, il est juge en entier. */
    private fun pose(c: Cadre, zones: Zones, angle: Int): Boolean {
        val bord = when (angle) { 90 -> c.x + c.l >= largeur - 2; 180 -> c.y <= 2; 270 -> c.x <= 2; else -> c.y + c.h >= hauteur - 2 }
        val q = if (bord) c else when (angle) {
            90 -> Cadre(c.x + c.l - c.l / BAS, c.y, c.l / BAS, c.h); 180 -> Cadre(c.x, c.y, c.l, c.h / BAS)
            270 -> Cadre(c.x, c.y, c.l / BAS, c.h); else -> Cadre(c.x, c.y + c.h - c.h / BAS, c.l, c.h / BAS)
        }
        var n = 0
        for (v in 0 until POINTS) for (u in 0 until POINTS) {
            val x = ((q.x + (u + 0.5f) * q.l / POINTS) * Detecteur.COLONNES / largeur).toInt().coerceIn(0, Detecteur.COLONNES - 1)
            val y = ((q.y + (v + 0.5f) * q.h / POINTS) * Detecteur.LIGNES / hauteur).toInt().coerceIn(0, Detecteur.LIGNES - 1)
            if (zones.cases[y * Detecteur.COLONNES + x]) n++
        }
        return 2 * n >= POINTS * POINTS
    }

    /** Cases en mouvement que ces objets n'expliquent pas. Une case de marge : l'ombre et le flou debordent. */
    private fun restent(mobiles: BooleanArray, objets: List<Objet>): Int {
        val l = objets.map { it.cases(largeur, hauteur) }
        return mobiles.indices.count { i ->
            val x = i % Detecteur.COLONNES; val y = i / Detecteur.COLONNES
            mobiles[i] && l.none { x in it.x - 1..it.x + it.l && y in it.y - 1..it.y + it.h }
        }
    }

    private fun part(o: Objet, mobiles: BooleanArray): Float {
        val c = o.cases(largeur, hauteur)
        var n = 0
        for (y in c.y until c.y + c.h) for (x in c.x until c.x + c.l) if (mobiles[y * Detecteur.COLONNES + x]) n++
        return n.toFloat() / (c.l * c.h)
    }

    private var avancent = emptySet<Objet>()
    private val vus = ArrayDeque<Pair<Long, List<Objet>>>()

    /** Vrai si ce vehicule, juge a la derniere analyse, a change de place depuis les precedentes. */
    fun avance(o: Objet) = o in avancent

    /**
     * Vehicules qui ont change de place d'une analyse a l'autre. Une carrosserie unie change peu de cases, meme en roulant :
     * la part en mouvement ne suffit pas. Sans mouvement net sur le vehicule, il faut trois places dans le meme sens.
     */
    private fun avancer(objets: List<Objet>, immobiles: Set<Objet>, mobiles: BooleanArray, t: Long): Set<Objet> {
        while (vus.isNotEmpty() && t - vus.first().first > TRAJET) vus.removeFirst()
        val autos = objets.filter { it.genre == Genre.VEHICULE }
        val r = HashSet<Objet>()
        for (o in autos) {
            // Deja vu ici, ou vu ailleurs et toujours la-bas : ce sont des voitures garees, reconnues tour a tour.
            if (o in immobiles || vus.any { (_, l) -> l.any { memePlace(it.zone, o.zone) || cache(o.zone, it.zone) } }) continue
            val avant = vus.flatMap { (q, l) -> l.map { q to it.zone } }.filter { (_, z) -> autos.none { it !== o && commun(it.zone, z) >= TOUJOURS_LA } }
            for ((q, z) in avant) {
                val s = sens(z, o.zone)
                if (s != 0 && part(o, mobiles) >= PART_TRAJET || avant.any { (p, y) -> p < q && (s != 0 && sens(y, z) == s || grandit(y, z) && grandit(z, o.zone)) }) { r.add(o); break }
            }
        }
        vus.addLast(t to autos)
        return r
    }

    /** Le cadre rendu par le modele tremble un peu : seul un ecart net compte. */
    private fun memePlace(a: Cadre, b: Cadre) = commun(a, b) >= TOUJOURS_LA && sens(a, b) == 0 && !grandit(a, b)

    /** Vrai si [a] n'est que la partie visible de [b], par exemple derriere un passant. */
    private fun cache(a: Cadre, b: Cadre): Boolean {
        val l = minOf(a.x + a.l, b.x + b.l) - maxOf(a.x, b.x)
        val h = minOf(a.y + a.h, b.y + b.h) - maxOf(a.y, b.y)
        return l > 0 && h > 0 && l * h >= 0.85f * a.l * a.h && a.l * a.h <= 0.85f * b.l * b.h
    }

    /** Sens du deplacement, 0 si aucun. Les deux bords doivent suivre : un vehicule en partie cache n'en deplace qu'un. */
    private fun sens(a: Cadre, b: Cadre): Int {
        if (maxOf(a.l, b.l) > 1.6f * minOf(a.l, b.l) || maxOf(a.h, b.h) > 1.6f * minOf(a.h, b.h)) return 0
        fun axe(debut: Int, fin: Int, taille: Int): Int {
            val pas = maxOf(12, taille / 8)
            return if (minOf(debut, fin) >= pas) 1 else if (maxOf(debut, fin) <= -pas) -1 else 0
        }
        val x = axe(b.x - a.x, b.x + b.l - a.x - a.l, minOf(a.l, b.l))
        return if (x != 0) x else 2 * axe(b.y - a.y, b.y + b.h - a.y - a.h, minOf(a.h, b.h))
    }

    /** Vient vers la camera : plus large et plus haut a la fois. */
    private fun grandit(a: Cadre, b: Cadre) = b.l > 1.15f * a.l && b.h > 1.15f * a.h && b.l - a.l >= 8 && commun(a, b) > 0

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
        /** En dessous, aucun reglage ne retient un objet. */
        val SCORE_MIN = Vision.entries.minOf { it.scoreMin }
        /** Le bas d'un objet : le quart de sa hauteur. */
        private const val BAS = 4
        private const val POINTS = 8
        private const val RESTE_MIN = 3
        private const val CONFIRMATION = 3_000L
        private const val PART_PERSONNE = 0.12f
        private const val PART_VEHICULE = 0.25f
        private const val MEME_PLACE = 0.6f
        /** Moins de mouvement suffit si le vehicule a change de place. */
        private const val PART_TRAJET = 0.08f
        private const val TRAJET = 6_000L
        private const val TOUJOURS_LA = 0.4f
        private const val IMMOBILE = 10_000L
    }
}
