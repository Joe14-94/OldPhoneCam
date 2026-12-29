package local.sentinelle.camera.coeur

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/** Dit s'il fait nuit. Des phares eclairent toute la scene un instant : le jour ne revient qu'apres une minute claire. */
class Nuit {
    var active = false; private set
    private var claire = -1L

    /** [mediane] : luminosite mediane, sur 255. [effort] : sensibilite ISO multipliee par la pose en secondes, ou null si le capteur ne le dit pas. */
    fun mesurer(mediane: Float, effort: Float?, t: Long): Boolean {
        // Un capteur sensible eclaircit la nuit : la luminosite seule ne suffit pas.
        val sombre = mediane < SOMBRE || effort != null && effort >= EFFORT && mediane < CLAIR
        if (sombre) { active = true; claire = -1 }
        else if (active) { if (claire < 0) claire = t; if (t - claire >= RETOUR) { active = false; claire = -1 } }
        return active
    }

    companion object {
        private const val SOMBRE = 45f
        private const val CLAIR = 120f
        /** Plein jour : environ 0,1. Piece eclairee : 10 a 20. Rue la nuit : plus de 50. */
        private const val EFFORT = 40f
        private const val RETOUR = 60_000L
    }
}

/**
 * Reconnait un vehicule a ses feux, la nuit : le modele d'objets ne voit alors que des taches. Une lumiere qui avance droit, a vitesse reguliere,
 * est un vehicule ; deux feux cote a cote qui s'ecartent ou se resserrent aussi. Une lampe fixe, un eclair ou une lampe balancee ne le sont pas.
 */
class Phares(private val l: Int, private val h: Int) {
    /** Feu, en pixels de l'image. */
    private class Feu(val x: Float, val y: Float, val zone: Cadre)
    /** Un ou plusieurs feux proches. [ecart] : distance entre les feux extremes s'il y en a deux a la meme hauteur, sinon 0. */
    private class Source(val x: Float, val y: Float, val zone: Cadre, val ecart: Float)
    private class Point(val t: Long, val s: Source)
    private class Piste { val points = ArrayList<Point>(); var retenue = false; var notee = false }

    private val pistes = ArrayList<Piste>()
    private val fixes = ArrayList<Fixe>()
    private class Fixe(var x: Float, var y: Float, val debut: Long) { var vu = debut }
    private val pile = IntArray(l / 2 * (h / 2))
    private val clairs = BooleanArray(l / 2 * (h / 2))
    private var mouvement = -10_000L

    /** Dernieres decisions, en chiffres seulement, pour le diagnostic. */
    val bilans = java.util.concurrent.ConcurrentLinkedDeque<String>()

    /** Une lumiere se deplace : analyser plus souvent. */
    fun presse(t: Long) = t - mouvement in 0..1_000

    fun oublier() { pistes.clear(); fixes.clear() }

    /** [t] : instant de l'image, en millisecondes. Rend le vehicule reconnu sur cette image, ou null. */
    fun voir(nv21: ByteArray, zones: Zones, t: Long): Objet? {
        val sources = regrouper(mobiles(feux(nv21, zones), t))
        associer(sources, t)
        var choix: Objet? = null
        for (p in pistes) {
            if (p.points.last().t != t) continue
            val score = juger(p)
            if (score == null) continue
            p.retenue = true
            if (choix == null || score > choix.score) choix = Objet(Genre.VEHICULE, score, elargir(p.points.last().s.zone))
        }
        val finies = pistes.filter { t - it.points.last().t > PERDUE }
        for (p in finies) if (p.points.size >= 3) noter(p)
        pistes.removeAll(finies)
        return choix
    }

    /** Taches tres claires, ou rouges et lumineuses, un point sur deux. */
    private fun feux(o: ByteArray, zones: Zones): List<Feu> {
        val lc = l / 2; val hc = h / 2
        var n = 0
        for (y in 0 until hc) {
            val lum = 2 * y * l; val coul = l * h + y * l
            for (x in 0 until lc) {
                val v = o[lum + 2 * x].toInt() and 0xff
                val clair = v >= BLANC || v >= ROUGE_LUM && (o[coul + 2 * x].toInt() and 0xff) >= ROUGE
                clairs[y * lc + x] = clair
                if (clair) n++
            }
        }
        // Image eblouie : aucune tache n'y a de sens.
        if (n == 0 || n > lc * hc / 5) return emptyList()
        val r = ArrayList<Feu>()
        for (d in clairs.indices) {
            if (!clairs[d]) continue
            var reste = 1; var m = 0; var sx = 0L; var sy = 0L
            var x0 = lc; var x1 = 0; var y0 = hc; var y1 = 0
            pile[0] = d; clairs[d] = false
            while (reste > 0) {
                val i = pile[--reste]; val x = i % lc; val y = i / lc
                m++; sx += x; sy += y
                x0 = minOf(x0, x); x1 = maxOf(x1, x); y0 = minOf(y0, y); y1 = maxOf(y1, y)
                for (v in maxOf(0, y - 1)..minOf(hc - 1, y + 1)) for (u in maxOf(0, x - 1)..minOf(lc - 1, x + 1)) {
                    val j = v * lc + u
                    if (clairs[j]) { clairs[j] = false; pile[reste++] = j }
                }
            }
            if (m < POINTS_MIN || m > lc * hc / 16) continue
            val x = 2f * sx / m; val y = 2f * sy / m
            val c = (y.toInt() * Detecteur.LIGNES / h) * Detecteur.COLONNES + x.toInt() * Detecteur.COLONNES / l
            if (zones.cases[c]) r.add(Feu(x, y, Cadre(2 * x0, 2 * y0, 2 * (x1 - x0 + 1), 2 * (y1 - y0 + 1))))
        }
        return r.sortedByDescending { it.zone.l * it.zone.h }.take(FEUX_MAX)
    }

    /** Retire les lampadaires et les fenetres : une lumiere restee en place plus d'une seconde. */
    private fun mobiles(feux: List<Feu>, t: Long): List<Feu> {
        val r = feux.filter { f ->
            val x = fixes.filter { hypot(it.x - f.x, it.y - f.y) <= SUR_PLACE }.minByOrNull { hypot(it.x - f.x, it.y - f.y) }
            if (x == null) { fixes.add(Fixe(f.x, f.y, t)); return@filter true }
            x.vu = t
            t - x.debut < IMMOBILE
        }
        // Une place traversee est vite oubliee ; une lampe connue est gardee, meme cachee un moment.
        fixes.removeAll { t - it.vu > if (it.vu - it.debut >= IMMOBILE) 60_000 else 700 }
        while (fixes.size > 200) fixes.removeAt(0)
        return r
    }

    /** Les feux d'un meme vehicule sont proches et a peu pres a la meme hauteur. */
    private fun regrouper(feux: List<Feu>): List<Source> {
        val reste = feux.toMutableList()
        val r = ArrayList<Source>()
        while (reste.isNotEmpty()) {
            val a = reste.removeAt(0)
            val b = reste.filter { abs(it.x - a.x) <= ECART_MAX && abs(it.y - a.y) <= maxOf(8f, abs(it.x - a.x) * 0.3f) }.minByOrNull { abs(it.x - a.x) }
            if (b == null) { r.add(Source(a.x, a.y, a.zone, 0f)); continue }
            reste.remove(b)
            val x0 = minOf(a.zone.x, b.zone.x); val y0 = minOf(a.zone.y, b.zone.y)
            r.add(Source((a.x + b.x) / 2, (a.y + b.y) / 2, Cadre(x0, y0, maxOf(a.zone.x + a.zone.l, b.zone.x + b.zone.l) - x0, maxOf(a.zone.y + a.zone.h, b.zone.y + b.zone.h) - y0), abs(a.x - b.x)))
        }
        return r
    }

    private fun associer(sources: List<Source>, t: Long) {
        class Lien(val p: Piste, val s: Source, val d: Float)
        val liens = ArrayList<Lien>()
        for (p in pistes) {
            val b = p.points.last(); val dt = (t - b.t) / 1000f
            if (dt <= 0) continue
            val a = p.points.getOrNull(p.points.size - 2)
            val ta = if (a == null) 0f else (b.t - a.t) / 1000f
            val vx = if (a == null) 0f else (b.s.x - a.s.x) / ta; val vy = if (a == null) 0f else (b.s.y - a.s.y) / ta
            val porte = if (a == null) maxOf(20f, VITESSE_MAX * dt) else 20f + 0.6f * hypot(vx, vy) * dt
            for (s in sources) { val d = hypot(s.x - b.s.x - vx * dt, s.y - b.s.y - vy * dt); if (d <= porte) liens.add(Lien(p, s, d)) }
        }
        liens.sortBy { it.d }
        val prises = HashSet<Any>()
        for (k in liens) {
            if (k.p in prises || k.s in prises) continue
            prises.add(k.p); prises.add(k.s)
            val b = k.p.points.last()
            if (hypot(k.s.x - b.s.x, k.s.y - b.s.y) > 3) mouvement = t
            k.p.points.add(Point(t, k.s))
            while (t - k.p.points.first().t > MEMOIRE) k.p.points.removeAt(0)
        }
        for (s in sources) if (s !in prises && pistes.size < 30) { pistes.add(Piste().also { it.points.add(Point(t, s)) }); mouvement = t }
    }

    /** Certitude, ou null si cette lumiere n'est pas celle d'un vehicule. */
    private fun juger(p: Piste): Float? {
        val q = p.points
        if (q.size < 4) return null
        val a = q.first(); val b = q.last()
        val duree = (b.t - a.t) / 1000f
        if (duree < 0.3f) return null
        val paires = q.count { it.s.ecart > 0 } * 2 >= q.size
        if (paires && approche(q)) return 0.8f
        val dx = b.s.x - a.s.x; val dy = b.s.y - a.s.y
        val trajet = hypot(dx, dy)
        if (trajet < if (paires) l * 0.10f else l * 0.16f) return null
        if (!paires && q.size < 5) return null
        if (trajet / duree < VITESSE_MIN) return null
        var chemin = 0f; var reculs = 0
        val vitesses = ArrayList<Float>()
        for (i in 1 until q.size) {
            val x = q[i].s.x - q[i - 1].s.x; val y = q[i].s.y - q[i - 1].s.y
            chemin += hypot(x, y)
            if ((x * dx + y * dy) / trajet < -2) reculs++
            vitesses.add(hypot(x, y) / ((q[i].t - q[i - 1].t) / 1000f))
        }
        if (reculs > 0 || trajet < DROIT * chemin) return null
        val mediane = vitesses.sorted()[vitesses.size / 2]
        if (vitesses.count { it in 0.45f * mediane..2.2f * mediane } < 0.75f * vitesses.size) return null
        // Une lampe tenue a la main monte et descend a chaque pas ; une route, meme en virage, dessine une courbe douce.
        if (secousses(q) > maxOf(2.5f, 0.012f * trajet)) return null
        return if (paires) 0.8f else 0.6f
    }

    /** Ecart moyen de chaque point au milieu de ses voisins, en travers du trajet. */
    private fun secousses(q: List<Point>): Float {
        var s = 0f; var n = 0
        for (i in 1 until q.size - 1) {
            val a = q[i - 1]; val b = q[i + 1]; val c = q[i]
            val x = b.s.x - a.s.x; val y = b.s.y - a.s.y; val d = hypot(x, y)
            if (d < 1) continue
            val e = ((c.s.x - a.s.x) * y - (c.s.y - a.s.y) * x) / d
            s += e * e; n++
        }
        return if (n == 0) 0f else sqrt(s / n)
    }

    /** Deux feux qui s'ecartent ou se resserrent regulierement : un vehicule qui vient ou s'en va. */
    private fun approche(q: List<Point>): Boolean {
        val e = q.filter { it.s.ecart > 0 }.map { it.s.ecart }
        if (e.size < 5) return false
        val a = e.first(); val b = e.last()
        if (maxOf(a, b) < 1.5f * minOf(a, b) || abs(a - b) < 10) return false
        val sens = if (b > a) 1 else -1
        return (1 until e.size).count { (e[it] - e[it - 1]) * sens < -2 } == 0
    }

    /** Le cadre des feux, agrandi pour entourer a peu pres le vehicule. */
    private fun elargir(c: Cadre): Cadre {
        val m = maxOf(16, c.l / 2, c.h)
        val x0 = maxOf(0, c.x - m); val y0 = maxOf(0, c.y - m)
        return Cadre(x0, y0, minOf(l, c.x + c.l + m) - x0, minOf(h, c.y + c.h + m / 2) - y0)
    }

    private fun noter(p: Piste) {
        val a = p.points.first(); val b = p.points.last()
        val trajet = hypot(b.s.x - a.s.x, b.s.y - a.s.y); val ms = b.t - a.t
        if (trajet < 10 && !p.retenue) return
        bilans.addLast("trajet ${trajet.toInt()}, duree $ms ms, points ${p.points.size}, doubles ${p.points.count { it.s.ecart > 0 }}, " +
            "ecart ${a.s.ecart.toInt()} a ${b.s.ecart.toInt()}, secousses ${"%.1f".format(java.util.Locale.ROOT, secousses(p.points))} : ${if (p.retenue) "vehicule" else "ecarte"}")
        while (bilans.size > 20) bilans.removeFirst()
    }

    companion object {
        /** Coeur d'un phare : le capteur sature. */
        private const val BLANC = 230
        private const val ROUGE_LUM = 70
        /** Composante rouge (Cr), 128 au neutre. */
        private const val ROUGE = 178
        private const val POINTS_MIN = 3
        private const val FEUX_MAX = 16
        private const val ECART_MAX = 110f
        private const val SUR_PLACE = 5f
        private const val IMMOBILE = 1_200L
        private const val PERDUE = 700L
        private const val MEMOIRE = 6_000L
        /** Pixels par seconde : une voiture a 50 km/h, a une dizaine de metres. */
        private const val VITESSE_MAX = 900f
        private const val VITESSE_MIN = 25f
        private const val DROIT = 0.9f
    }
}
