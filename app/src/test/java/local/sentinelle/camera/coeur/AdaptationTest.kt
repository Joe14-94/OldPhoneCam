package local.sentinelle.camera.coeur

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class AdaptationTest {
    private val go = 1_000_000_000L

    @Test fun `un grand telephone garde les limites d'origine`() {
        val p = Adaptation.places(60 * go)
        assertEquals(listOf(10 * go, 15 * go, 3 * go), listOf(p.videos, p.archives, p.libre))
    }

    @Test fun `un petit telephone n'est jamais rempli`() {
        for (c in listOf(0L, go / 4, go, 4 * go, 8 * go, 16 * go, 25 * go)) {
            val p = Adaptation.places(c)
            assertTrue("$c", p.videos >= 0 && p.archives >= 0 && p.libre >= go / 2)
            if (c > go) {
                assertTrue("$c", p.videos + p.libre <= c)
                // Meme archives pleines, il reste de quoi filmer.
                assertTrue("$c", c - p.archives - p.libre >= (c - p.libre) * 4 / 10 - 1)
            }
        }
    }

    @Test fun `taille des videos`() {
        assertEquals(Taille(1280, 720), Adaptation.video(listOf(Taille(4000, 3000), Taille(1280, 720), Taille(640, 480))))
        assertEquals(Taille(960, 540), Adaptation.video(listOf(Taille(1920, 1080), Taille(1280, 960), Taille(960, 540), Taille(800, 600))))
        // Un 16/9 minuscule ne vaut pas une image plus grande.
        assertEquals(Taille(800, 600), Adaptation.video(listOf(Taille(320, 180), Taille(800, 600))))
        assertEquals(Taille(1920, 1080), Adaptation.video(listOf(Taille(4000, 3000), Taille(1920, 1080))))
        assertNull(Adaptation.video(emptyList()))
    }

    @Test fun `taille des images analysees`() {
        assertEquals(Taille(640, 480), Adaptation.vue(listOf(Taille(1920, 1080), Taille(640, 480))))
        assertEquals(Taille(800, 600), Adaptation.vue(listOf(Taille(1920, 1080), Taille(800, 600), Taille(320, 240))))
        assertEquals(Taille(352, 288), Adaptation.vue(listOf(Taille(352, 288), Taille(176, 144))))
    }

    @Test fun `debit selon la taille et la memoire`() {
        assertEquals(2_500_000, Adaptation.debit(Taille(1280, 720), 512))
        assertEquals(1_500_000, Adaptation.debit(Taille(1280, 720), 256))
        assertEquals(500_000, Adaptation.debit(Taille(320, 240), 128))
    }

    /** Image dont chaque point depend de sa position, avec des lignes plus longues que l'image. */
    private fun image(l: Int, h: Int, pasUv: Int): List<Adaptation.Plan> {
        val ligne = l + 16
        val y = ByteBuffer.allocateDirect(ligne * h)
        for (r in 0 until h) for (c in 0 until l) y.put(r * ligne + c, (r * 3 + c * 5).toByte())
        fun uv(k: Int): Adaptation.Plan {
            val lg = l / 2 * pasUv + 8
            val b = ByteBuffer.allocateDirect(lg * h / 2)
            for (r in 0 until h / 2) for (c in 0 until l / 2) b.put(r * lg + c * pasUv, (r * 7 + c * k).toByte())
            return Adaptation.Plan(b, lg, pasUv)
        }
        return listOf(Adaptation.Plan(y, ligne, 1), uv(3), uv(11))
    }

    @Test fun `image a la bonne taille recopiee telle quelle`() {
        for (pas in 1..2) {
            val (y, u, v) = image(64, 48, pas)
            val n = Adaptation.nv21(Taille(64, 48), y, u, v, 64, 48)
            assertEquals(64 * 48 * 3 / 2, n.size)
            assertEquals((10 * 3 + 20 * 5).toByte(), n[10 * 64 + 20])
            // Couleur : V puis U.
            val c = 64 * 48 + 5 * 64 + 2 * 9
            assertEquals((5 * 7 + 9 * 11).toByte(), n[c]); assertEquals((5 * 7 + 9 * 3).toByte(), n[c + 1])
        }
    }

    @Test fun `image large recadree au centre, sans deformation`() {
        assertEquals(Cadre(160, 0, 960, 720), Adaptation.centre(Taille(1280, 720), 640, 480))
        assertEquals(Cadre(0, 0, 800, 600), Adaptation.centre(Taille(800, 600), 640, 480))
        assertEquals(Cadre(0, 24, 320, 240), Adaptation.centre(Taille(320, 288), 640, 480))
        for (t in listOf(Taille(1280, 720), Taille(352, 288), Taille(176, 144), Taille(480, 640))) {
            val (y, u, v) = image(t.l, t.h, 2)
            val c = Adaptation.centre(t, 640, 480)
            val n = Adaptation.nv21(t, y, u, v, 640, 480)
            assertEquals("$t", (c.y * 3 + c.x * 5).toByte(), n[0])
            assertEquals("$t", ((c.y + 479 * c.h / 480) * 3 + (c.x + 639 * c.l / 640) * 5).toByte(), n[640 * 480 - 1])
        }
    }

    @Test fun `la chaleur reduit les efforts par paliers, sans aller-retour`() {
        val c = Chaleur(); val deux = listOf(Face.ARRIERE, Face.ZOOM)
        val vus = listOf(420, 429, 430, 425, 459, 460, 450, 431, 430, 420, 410, 429).map { c.mesurer(it); c.palier }
        assertEquals(listOf(0, 0, 1, 1, 1, 2, 2, 2, 1, 1, 0, 0), vus)
        assertEquals(400L, c.pas(true, 560)); assertEquals(1_500L, c.pas(false, 560)); assertEquals(2_800L, c.pas(false, 560, acquis = true)); assertEquals(400L, c.pas(true, 560, acquis = true)); assertEquals(deux, c.cameras(deux))
        assertTrue(c.mesurer(440)); assertFalse(c.mesurer(441))
        assertEquals(deux, c.cameras(deux)); assertTrue(c.pas(false, 560) in 2_000L until 3_000L)
        c.mesurer(470)
        assertEquals(listOf(Face.ARRIERE), c.cameras(deux)); assertEquals(listOf(Face.AVANT), c.cameras(listOf(Face.AVANT))); assertEquals(emptyList<Face>(), c.cameras(emptyList()))
        c.mesurer(300); assertEquals(0, c.palier)
    }

    @Test fun `seuls les mouvements analyses sans interet sont ecartes, et seulement sur demande`() {
        assertEquals(Tri.TOUT, Tri.DEFAUT)
        fun garde(tri: Tri, analyse: Boolean, vararg c: Cause) = Cause.aGarder(c.toSet(), analyse, tri)
        assertTrue(garde(Tri.TOUT, true, Cause.MOUVEMENT))
        assertFalse(garde(Tri.UTILES, true, Cause.MOUVEMENT))
        // Reconnaissance muette ou en panne : on ne sait pas, donc on garde.
        assertTrue(garde(Tri.UTILES, false, Cause.MOUVEMENT))
        for (x in listOf(Cause.PERSONNE, Cause.VEHICULE, Cause.BRUIT, Cause.DEMANDE)) assertTrue("$x", garde(Tri.UTILES, true, Cause.MOUVEMENT, x))
        assertTrue(garde(Tri.UTILES, true, Cause.DEMANDE))
    }

    private class Essais(val memoire: HashMap<String, String> = HashMap()) {
        val choix get() = ChoixMoteur({ memoire[it] }, { n, v -> memoire[n] = v })
    }

    @Test fun `le mode le plus rapide est retenu une fois pour toutes`() {
        val e = Essais()
        assertEquals("b", e.choix.choisir(listOf("a", "b")) { if (it == "a") 900 else 400 })
        assertEquals("b", e.choix.choisir(listOf("a", "b")) { fail("aucun nouvel essai"); 0 })
    }

    @Test fun `un mode qui echoue est ecarte`() {
        val e = Essais()
        assertEquals("a", e.choix.choisir(listOf("a", "b")) { if (it == "b") throw IllegalStateException() else 900 })
        assertNull(Essais().choix.choisir(listOf("a", "b")) { throw IllegalStateException() })
    }

    @Test fun `un mode qui fait planter l'application n'est pas retente sans fin`() {
        val e = Essais()
        // Une Error simule l'arret brutal : rien n'est ecrit apres le debut de l'essai.
        repeat(2) { try { e.choix.choisir(listOf("a", "b")) { throw Error() }; fail() } catch (_: Error) {} }
        assertEquals("b", e.choix.choisir(listOf("a", "b")) { if (it == "a") throw Error() else 700 })
    }
}
