package local.sentinelle.camera.coeur

import java.nio.ByteBuffer

/** Dimensions d'une image. */
data class Taille(val l: Int, val h: Int) {
    val surface get() = l * h
    override fun toString() = "$l x $h"
}

/** Choix qui dependent du telephone. Sur un appareil courant, ils redonnent les valeurs d'origine. */
object Adaptation {
    private const val GO = 1_000_000_000L
    private val VIDEO = Taille(1280, 720)
    private val VUE = Taille(640, 480)

    class Places(val videos: Long, val archives: Long, val libre: Long)

    /** [capacite] : octets libres plus ceux deja pris par les videos. Un petit telephone ne doit jamais etre rempli. */
    fun places(capacite: Long): Places {
        val libre = minOf(3 * GO, maxOf(GO / 2, capacite / 8))
        val reste = maxOf(0, capacite - libre)
        // Les archives ne partent jamais seules : il doit toujours rester de quoi filmer.
        return Places(minOf(10 * GO, reste), minOf(15 * GO, reste * 6 / 10), libre)
    }

    /** Taille des videos : 1280 x 720, sinon la plus proche en dessous, de preference en 16/9. */
    fun video(tailles: List<Taille>): Taille? {
        if (VIDEO in tailles) return VIDEO
        val permises = tailles.filter { it.l >= it.h && it.surface <= VIDEO.surface && it.l % 2 == 0 && it.h % 2 == 0 }
        return permises.filter { it.l * 9 == it.h * 16 && it.surface >= VIDEO.surface / 4 }.maxByOrNull { it.surface }
            ?: permises.maxByOrNull { it.surface } ?: tailles.minByOrNull { it.surface }
    }

    /** Taille des images analysees : 640 x 480, sinon la plus petite qui la contient. */
    fun vue(tailles: List<Taille>): Taille? =
        if (VUE in tailles) VUE
        else tailles.filter { it.l >= VUE.l && it.h >= VUE.h }.minByOrNull { it.surface } ?: tailles.maxByOrNull { it.surface }

    /** Bits par seconde. Les videos sont assemblees en memoire vive : un telephone qui en a peu filme plus leger. */
    fun debit(t: Taille, memoireMo: Int): Int {
        val plein = 2_500_000L * t.surface / VIDEO.surface
        return maxOf(500_000L, if (memoireMo < 384) plein * 6 / 10 else plein).toInt()
    }

    /** Partie centrale de [t], au format de l'image analysee. */
    fun centre(t: Taille, l: Int, h: Int): Cadre {
        val large = t.l.toLong() * h > t.h.toLong() * l
        val cl = if (large) (t.h.toLong() * l / h).toInt() and -2 else t.l
        val ch = if (large) t.h else (t.l.toLong() * h / l).toInt() and -2
        return Cadre((t.l - cl) / 2 and -2, (t.h - ch) / 2 and -2, cl, ch)
    }

    /** Plan d'une image Android. [ligne] : octets d'une ligne a la suivante ; [pas] : d'un point au suivant. */
    class Plan(val octets: ByteBuffer, val ligne: Int, val pas: Int)

    /** Image Android vers NV21, a la taille [l] x [h]. Une autre taille est recadree au centre puis reduite, sans deformation. */
    fun nv21(t: Taille, y: Plan, u: Plan, v: Plan, l: Int, h: Int, cadrage: Cadrage = Cadrage.ENTIER): ByteArray {
        val s = ByteArray(l * h * 3 / 2)
        val e = centre(t, l, h)
        val c = if (cadrage.entier) e else Cadre(e.x + e.l * cadrage.x / 1000 and -2, e.y + e.h * cadrage.y / 1000 and -2, e.l * cadrage.cote / 1000 and -2, e.h * cadrage.cote / 1000 and -2)
        val direct = cadrage.entier && t.l == l && t.h == h && y.pas == 1
        for (r in 0 until h) {
            if (direct) { y.octets.position(r * y.ligne); y.octets.get(s, r * l, l); continue }
            val ligne = (c.y + r * c.h / h) * y.ligne
            for (x in 0 until l) s[r * l + x] = y.octets.get(ligne + (c.x + x * c.l / l) * y.pas)
        }
        var o = l * h
        // Une ligne entiere d'un coup : lire le tampon d'Android point par point est lent.
        val lu = ByteArray((t.l / 2 - 1) * u.pas + 1); val lv = ByteArray((t.l / 2 - 1) * v.pas + 1)
        val places = IntArray(l / 2) { c.x / 2 + it * (c.l / 2) / (l / 2) }
        for (r in 0 until h / 2) {
            val sr = c.y / 2 + r * (c.h / 2) / (h / 2)
            ligne(u, sr, lu); ligne(v, sr, lv)
            for (sx in places) { s[o++] = lv[sx * v.pas]; s[o++] = lu[sx * u.pas] }
        }
        return s
    }

    private fun ligne(p: Plan, n: Int, sortie: ByteArray) { p.octets.position(n * p.ligne); p.octets.get(sortie, 0, minOf(sortie.size, p.octets.remaining())) }
}

/**
 * Choisit la facon de calculer la plus rapide sur ce telephone, une fois pour toutes.
 * Chaque essai est note avant d'etre lance : s'il fait planter l'application deux fois, il n'est plus tente.
 */
class ChoixMoteur(private val lire: (String) -> String?, private val ecrire: (String, String) -> Unit) {
    /** [essayer] rend la duree en millisecondes, ou leve une erreur si ce mode ne marche pas. */
    fun choisir(modes: List<String>, essayer: (String) -> Long): String? {
        lire("choix")?.takeIf { it in modes }?.let { return it }
        val durees = HashMap<String, Long>()
        for (m in modes) {
            val echecs = lire("essais-$m")?.toIntOrNull() ?: 0
            if (echecs >= 2) continue
            ecrire("essais-$m", "${echecs + 1}")
            try { durees[m] = essayer(m) } catch (_: Exception) { ecrire("essais-$m", "2"); continue }
            ecrire("essais-$m", "0")
        }
        return durees.minByOrNull { it.value }?.key?.also { ecrire("choix", it) }
    }
}

/** Efforts reduits quand le telephone chauffe. La premiere camera n'est jamais coupee : une surveillance muette serait pire. */
class Chaleur {
    /** 0 : normal ; 1 : analyses espacees ; 2 : une seule camera en plus. */
    @Volatile var palier = 0; private set

    /** [dixiemes] : temperature de la batterie. Rend vrai si le palier change. L'ecart entre montee et descente evite les allers-retours. */
    fun mesurer(dixiemes: Int): Boolean {
        val avant = palier
        palier = when {
            dixiemes >= 460 -> 2
            dixiemes > 430 -> maxOf(1, palier)
            dixiemes == 430 -> 1
            dixiemes > 410 -> minOf(1, palier)
            else -> 0
        }
        return palier != avant
    }

    fun cameras(choisies: List<Face>) = if (palier == 2) choisies.take(1) else choisies

    /** Millisecondes entre deux recherches ; sous 3 s, un passage peu net peut encore etre confirme par une seconde image. */
    /** [acquis] : une personne est deja reconnue dans ce clip, il ne reste qu'a suivre sa place. */
    fun pas(debut: Boolean, dureeMs: Long, acquis: Boolean = false): Long = if (palier == 0) (if (debut) 400L else maxOf(if (acquis) 2_800L else 1_500L, 2 * dureeMs))
        else maxOf(if (debut) 1_000L else if (acquis) 4_000L else 2_800L, 3 * dureeMs)
}
