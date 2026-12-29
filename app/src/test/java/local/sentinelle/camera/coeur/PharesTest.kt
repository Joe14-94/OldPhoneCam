package local.sentinelle.camera.coeur

import org.junit.Assert.*
import org.junit.Test
import java.util.Random
import kotlin.math.exp
import kotlin.math.sin

/** Nuits simulees en 640 x 480 : fond sombre et bruite, feux satures entoures d'un halo. */
class PharesTest {
    private val l = 640; private val h = 480
    private val hasard = Random(7)
    /** [rouge] : feu arriere, peu lumineux mais tres colore. */
    private class Lampe(val x: Float, val y: Float, val r: Float = 4f, val rouge: Boolean = false)

    private fun image(lampes: List<Lampe>, bruit: Float = 8f, fond: Float = 22f): ByteArray {
        val o = ByteArray(l * h * 3 / 2); o.fill(128.toByte(), l * h, o.size)
        for (i in 0 until l * h) o[i] = (fond + hasard.nextGaussian() * bruit).toInt().coerceIn(0, 255).toByte()
        for (a in lampes) {
            val p = (a.r * 8).toInt()
            for (y in maxOf(0, a.y.toInt() - p)..minOf(h - 1, a.y.toInt() + p)) for (x in maxOf(0, a.x.toInt() - p)..minOf(l - 1, a.x.toInt() + p)) {
                val d = Math.hypot((x - a.x).toDouble(), (y - a.y).toDouble()).toFloat()
                val v = if (a.rouge) (if (d <= a.r) 110f else 90 * exp(-(d - a.r) / a.r)) else if (d <= a.r) 255f else 200 * exp(-(d - a.r) / (a.r * 1.2f))
                val i = y * l + x; o[i] = maxOf(o[i].toInt() and 0xff, v.toInt().coerceAtMost(255)).toByte()
                if (a.rouge && d <= a.r) o[l * h + y / 2 * l + x / 2 * 2] = 215.toByte()
            }
        }
        return o
    }

    /** Rend le nombre d'images ou un vehicule est reconnu. [pas] : ms entre deux images. */
    private fun jouer(n: Int, pas: Long = 200, p: Phares = Phares(l, h), fixes: List<Lampe> = emptyList(), scene: (Float) -> List<Lampe>): Int {
        var t = 0L
        repeat(15) { assertNull(p.voir(image(fixes), Zones.TOUT, t)); t += 200 }
        val t0 = t
        return (0 until n).count { val r = p.voir(image(fixes + scene((t - t0) / 1000f)), Zones.TOUT, t); t += pas; r != null }
    }
    private val rue = listOf(Lampe(120f, 90f, 6f), Lampe(430f, 110f, 5f), Lampe(560f, 260f, 3f))

    @Test fun `une voiture qui traverse est reconnue, avec ou sans lampadaires`() {
        for (v in listOf(80f, 200f, 400f)) for (f in listOf(emptyList(), rue)) for (sens in listOf(1, -1)) {
            val n = jouer((560 / v * 10).toInt(), 100, fixes = f) { t -> val x = if (sens > 0) 40 + v * t else 600 - v * t; listOf(Lampe(x, 300 + 8 * sin(x / 150))) }
            assertTrue("$v px/s, sens $sens, ${f.size} lampadaires : $n", n >= 3)
        }
    }
    @Test fun `deux phares de trois quarts sont reconnus, meme a cinq images par seconde`() {
        for (v in listOf(120f, 300f)) assertTrue(jouer((520 / v * 5).toInt(), 200, fixes = rue) { t -> listOf(Lampe(40 + v * t, 300f), Lampe(40 + v * t + 38 + 8 * t, 302f)) } >= 2)
    }
    @Test fun `une voiture qui arrive de face ou s'eloigne est reconnue`() {
        assertTrue("arrive", jouer(30, 100) { t -> val e = 12 / (1 - t / 4); listOf(Lampe(320 - e / 2, 250 + e / 4, 1.8f + e / 14), Lampe(320 + e / 2, 250 + e / 4, 1.8f + e / 14)) } >= 3)
        assertTrue("feux rouges", jouer(30, 100) { t -> val e = 60 / (1 + t); listOf(Lampe(320 - e / 2, 250 + e / 4, 5f, true), Lampe(320 + e / 2, 250 + e / 4, 5f, true)) } >= 3)
    }
    @Test fun `une lumiere fixe, allumee ou clignotante, n'est pas un vehicule`() {
        assertEquals(0, jouer(60) { rue }); assertEquals(0, jouer(60) { t -> if ((t * 5).toInt() % 3 == 0) listOf(Lampe(300f, 200f, 8f)) else emptyList() })
        assertEquals("guirlande", 0, jouer(100) { t -> val k = (t * 5).toInt(); (0..7).filter { (it + k) % 4 == 0 }.map { Lampe(100f + it * 55, 150f + it % 2 * 20) } })
        assertEquals("eclair", 0, Phares(l, h).let { p -> (0 until 40).count { p.voir(image(emptyList(), fond = if (it % 9 == 0) 245f else 20f), Zones.TOUT, it * 200L) != null } })
    }
    @Test fun `une branche devant un lampadaire n'est pas un vehicule`() =
        assertEquals(0, jouer(150) { t -> listOf(Lampe(300 + 9 * sin(t * 4), 120 + 5 * sin(t * 6), 3 + 2 * sin(t * 5))) })
    @Test fun `une lampe tenue par un marcheur n'est pas un vehicule`() {
        for (a in listOf(8f, 14f)) assertEquals("balancement $a", 0, jouer(60, 100) { t -> listOf(Lampe(60 + 80 * t, 300 + a * sin(t * 12))) })
    }
    @Test fun `le bruit du capteur ne declenche rien`() = assertEquals(0, jouer(60) { emptyList() }.also { assertEquals(0, Phares(l, h).let { p -> (0 until 40).count { p.voir(image(emptyList(), 25f), Zones.TOUT, it * 200L) != null } }) })
    @Test fun `hors des zones surveillees, rien`() {
        val z = Zones.lire("1".repeat(16 * 4) + "0".repeat(16 * 8))!!; val p = Phares(l, h)
        assertEquals(0, (0 until 30).count { p.voir(image(listOf(Lampe(40f + it * 18, 300f))), z, it * 100L) != null })
    }
    @Test fun `la nuit est reconnue et ne s'arrete pas au passage des phares`() {
        val n = Nuit(); assertFalse(n.mesurer(120f, 0.1f, 0)); assertFalse(n.mesurer(90f, 15f, 1000)); assertTrue(n.mesurer(80f, 90f, 2000)); assertTrue(Nuit().mesurer(20f, null, 0))
        assertTrue(n.mesurer(150f, 5f, 3000)); assertTrue(n.mesurer(80f, 90f, 5000)); assertTrue(n.mesurer(130f, 1f, 6000)); assertFalse(n.mesurer(130f, 1f, 66_000))
    }
}
