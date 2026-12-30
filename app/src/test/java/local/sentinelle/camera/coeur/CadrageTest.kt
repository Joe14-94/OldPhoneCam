package local.sentinelle.camera.coeur

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class CadrageTest {
    private val l = 640; private val h = 480
    private val cadres = listOf(Cadrage.ENTIER, Cadrage(0, 0, 250), Cadrage(750, 750, 250), Cadrage(333, 121, 417), Cadrage(500, 0, 500), Cadrage(101, 99, 899))
    private val capteurs = listOf(Taille(4032, 3024), Taille(4000, 2250))
    private fun voile(vararg cases: Int) = Voile.lire(String(CharArray(192) { if (it in cases) '1' else '0' }))!!
    /** Case de la vue entiere sous un point de la vue cadree. */
    private fun case(c: Cadrage, x: Float, y: Float) = ((c.y / 1000f + y * c.part) * 12).toInt() * 16 + ((c.x / 1000f + x * c.part) * 16).toInt()

    @Test fun `un cadrage mal forme ou hors de la vue est refuse`() {
        for (t in listOf(null, "", "0,0", "0,0,249", "0,0,1001", "501,0,500", "0,501,500", "-1,0,500", "a,0,500", "0,0,500,1", "99999,0,500")) assertNull(t, Cadrage.lire(t))
        for (c in cadres) assertEquals(c, Cadrage.lire(c.texte))
    }
    @Test fun `le cadre reste dans le capteur et garde ses proportions`() {
        for (a in capteurs) for (c in cadres) {
            val r = Repere(a, Taille(640, 480), Taille(1280, 720), l, h); val f = c.capteur(r.vueL, r.vueH)
            assertTrue(f.x >= 0 && f.y >= 0 && f.x + f.l <= 1.0001f && f.y + f.h <= 1.0001f); assertEquals(f.l, f.h, 0f)
            val w = r.fenetre(c); assertTrue("$w", w.x >= -1e-4f && w.y >= -1e-4f && w.x + w.l <= 1.0001f && w.y + w.h <= 1.0001f)
        }
    }
    @Test fun `chaque point masque le reste dans la photo cadree`() {
        val v = voile(0, 37, 100, 101, 191, 88)
        for (c in cadres) {
            val o = ByteArray(l * h * 3 / 2) { (it * 7 % 251).toByte() }; val avant = o.copyOf(); v.poser(o, l, h, c)
            // Un point masque n'est plus different de ses voisins : la luminosite d'origine a disparu.
            var masques = 0; var change = 0
            for (y in 0 until h) for (x in 1 until l) {
                if (v.texte[case(c, (x + .5f) / l, (y + .5f) / h)] != '1' || v.texte[case(c, (x - .5f) / l, (y + .5f) / h)] != '1') { if (o[y * l + x] != avant[y * l + x]) change++; continue }
                masques++; if (case(c, (x + .5f) / l, (y + .5f) / h) == case(c, (x - .5f) / l, (y + .5f) / h)) assertEquals("$c $x $y", o[y * l + x], o[y * l + x - 1])
            }
            if (c == Cadrage.ENTIER) assertTrue("$change", change <= 6 * 40)
            assertTrue(masques > 0 || c != Cadrage.ENTIER)
        }
    }
    @Test fun `chaque point masque le reste dans la video cadree`() {
        for (a in capteurs) for (c in cadres) {
            val r = Repere(a, Taille(640, 480), Taille(1280, 720), l, h); val cap = c.capteur(r.vueL, r.vueH)
            val v = voile(0, 5, 37, 100, 101, 191, 88); val m = v.video(r, c)
            for (i in 0..127) for (j in 0..71) {
                val x = (i + .5f) / 128; val y = (j + .5f) / 72
                // Point de la video, puis du capteur, puis de la vue entiere, sans passer par le code essaye.
                val sx = cap.x + cap.l * (.5f + (x - .5f) * r.videoL); val sy = cap.y + cap.h * (.5f + (y - .5f) * r.videoH)
                val ex = .5f + (sx - .5f) / r.vueL; val ey = .5f + (sy - .5f) / r.vueH
                if (ex !in 0f..0.9999f || ey !in 0f..0.9999f || v.texte[(ey * 12).toInt() * 16 + (ex * 16).toInt()] != '1') continue
                assertTrue("$a $c $x $y", m.any { x >= it.x && x <= it.x + it.l && y >= it.y && y <= it.y + it.h })
            }
        }
    }
    @Test fun `la fenetre de l'application montre la meme scene que le capteur`() {
        for (c in cadres) {
            val a = Taille(4032, 3024); val r = Repere(a, Taille(640, 480), Taille(1280, 720), l, h); val f = r.fenetre(c); val k = c.capteur(r.vueL, r.vueH)
            assertEquals(k.x + k.l / 2, f.x + f.l / 2, 1e-4f); assertEquals(k.y + k.h / 2, f.y + f.h / 2, 1e-4f)
            assertEquals(16f / 9, f.l * a.l / (f.h * a.h), 0.01f)
        }
    }
    @Test fun `les zones suivent le cadrage et jamais une case touchee par un masque`() {
        val z = Zones.lire(String(CharArray(192) { if (it % 16 < 8) '1' else '0' }))!!
        assertEquals(768, z.sans(Voile.AUCUN, Cadrage(0, 0, 500)).cases.count { it }); assertEquals(0, z.sans(Voile.AUCUN, Cadrage(500, 0, 500)).cases.count { it })
        assertEquals(384, z.sans(Voile.AUCUN, Cadrage(250, 250, 500)).cases.count { it })
        val c = Cadrage(333, 121, 417); val v = voile(40, 41, 90); val cases = Zones.TOUT.sans(v, c).cases
        for (i in 0 until 768) for ((dx, dy) in listOf(.05f to .05f, .95f to .05f, .05f to .95f, .95f to .95f))
            if (v.texte[case(c, (i % 32 + dx) / 32, (i / 32 + dy) / 24)] == '1') assertFalse("$i", cases[i])
        assertTrue(cases.any { it })
    }
    @Test fun `un cadre arrondi est accepte, un cadre recentre est refuse`() {
        val v = Cadre(1000, 500, 1000, 750)
        assertTrue(Cadrage.conforme(v, v)); assertTrue(Cadrage.conforme(v, Cadre(1004, 496, 992, 752)))
        assertFalse(Cadrage.conforme(v, Cadre(1516, 1137, 1000, 750))); assertFalse(Cadrage.conforme(v, Cadre(0, 0, 4032, 3024)))
    }
    @Test fun `l'application decoupe la bonne partie de l'image`() {
        val t = Taille(1280, 960)
        val y = ByteBuffer.wrap(ByteArray(1280 * 960) { (it % 1280 / 10).toByte() }); val u = ByteBuffer.wrap(ByteArray(640 * 480) { (it / 640 / 5).toByte() })
        val p = Adaptation.Plan(u, 640, 1)
        val o = Adaptation.nv21(t, Adaptation.Plan(y, 1280, 1), p, p, l, h, Cadrage(500, 250, 500))
        assertEquals(64, o[0].toInt()); assertEquals(127, o[639].toInt()); assertEquals(24, o[l * h].toInt()); assertEquals(71, o[o.size - 1].toInt())
        assertEquals(Taille(1440, 1080), Cadrage.source(Taille(4032, 3024), listOf(Taille(4032, 3024), Taille(1920, 1080), Taille(1440, 1080), Taille(640, 480)), 1920))
        assertEquals(Taille(1280, 960), Cadrage.source(Taille(4032, 3024), listOf(Taille(1440, 1080), Taille(1280, 960), Taille(640, 480)), 1280))
        assertNull(Cadrage.source(Taille(4032, 3024), listOf(Taille(1920, 1080)), 640))
    }
}
