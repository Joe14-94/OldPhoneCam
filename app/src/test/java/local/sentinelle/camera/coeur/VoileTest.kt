package local.sentinelle.camera.coeur

import org.junit.Assert.*
import org.junit.Test
import java.util.Random

class VoileTest {
    private val l = 640; private val h = 480
    private fun voile(vararg cases: Int) = Voile.lire(String(CharArray(192) { if (it in cases) '1' else '0' }))!!
    private fun image() = ByteArray(l * h * 3 / 2).also { Random(1).nextBytes(it) }

    @Test fun `une case masquee devient unie, le reste ne change pas`() {
        val avant = image(); val o = avant.copyOf(); voile(0, 100, 191).poser(o, l, h)
        for (y in 0 until h) for (x in 0 until l) {
            val c = y / 40 * 16 + x / 40; val i = y * l + x; val k = l * h + y / 2 * l + x
            if (c in setOf(0, 100, 191)) { assertEquals(o[y / 40 * 40 * l + x / 40 * 40], o[i]); assertEquals(o[l * h + y / 40 * 20 * l + x / 40 * 40 + x % 2], o[k]) }
            else { assertEquals(avant[i], o[i]); assertEquals(avant[k], o[k]) }
        }
    }
    @Test fun `rien n'est detecte derriere le masque`() {
        val z = Zones.TOUT.sans(voile(100)); assertEquals(188 * 4 + 12, z.cases.count { it }); assertFalse(z.cases[(100 / 16 * 2) * 32 + 100 % 16 * 2])
        val d = Detecteur(); val g = FloatArray(768) { 90f }; val tout = Zones.TOUT.sans(Voile.lire("1".repeat(192))!!)
        repeat(20) { d.analyser(g, tout) }; repeat(10) { assertFalse(d.analyser(FloatArray(768) { if (it < 100) 200f else 90f }, tout)) }
    }
    /** La video 16/9 est recadree dans un capteur 4/3 : chaque point masque du direct doit l'etre dans la video. */
    @Test fun `le masque couvre la meme scene dans la video`() {
        for (actif in listOf(Taille(4032, 3024), Taille(4000, 2250))) {
            val r = Repere(actif, Taille(640, 480), Taille(1280, 720), l, h)
            for (c in 0 until 192) {
                val m = voile(c).video(r, l, h); val x = c % 16 * 40; val y = c / 16 * 40
                for ((a, b) in listOf(x to y, x + 39 to y, x to y + 39, x + 39 to y + 39)) {
                    val p = r.brute(Cadre(a, b, 1, 1)); if (p.x < 0 || p.y < 0 || p.x + p.l > 1 || p.y + p.h > 1) continue
                    assertTrue("$actif $c $a $b", m.any { it.x <= p.x && it.y <= p.y && it.x + it.l >= p.x + p.l && it.y + it.h >= p.y + p.h })
                }
            }
            // Tout masquer ne laisse aucun bord visible.
            val t = Voile.lire("1".repeat(192))!!.video(r, l, h)
            assertEquals(0f, t.minOf { it.x }, 0f); assertEquals(1f, t.maxOf { it.x + it.l }, 0.0001f); assertEquals(0f, t.minOf { it.y }, 0f); assertEquals(1f, t.maxOf { it.y + it.h }, 0.0001f)
        }
    }
    @Test fun `un masque mal forme est refuse, un masque vide ne fait rien`() {
        for (t in listOf(null, "", "1".repeat(191), "x".repeat(192))) assertNull(Voile.lire(t))
        val o = image(); val c = o.copyOf(); Voile.AUCUN.poser(o, l, h); assertArrayEquals(c, o); assertEquals("1".repeat(192), Zones.TOUT.sans(Voile.AUCUN).texte)
    }
}
