package local.sentinelle.camera.coeur

import org.junit.Assert.*
import org.junit.Test
import java.util.Random

/** Voitures lointaines : trop petites pour lancer un enregistrement, mais transmises a la reconnaissance. */
class PisteTest {
    private val hasard = Random(4)
    private fun image(x: Int? = null, l: Int = 60, h: Int = 30, lum: Float = 40f) = ByteArray(640 * 480) { i ->
        val u = i % 640; val v = i / 640
        val f = if (x != null && u in x until x + l && v in 325 until 325 + h) lum else 110f + (u / 6 * 31 + v / 6 * 17) % 20
        (f + hasard.nextGaussian() * 3).toInt().toByte()
    }
    private fun Detecteur.voir(o: ByteArray) = analyser(Detecteur.grille(o, 640, 480), Zones.TOUT, Detecteur.detail(o, 640, 480))
    private fun pret() = Detecteur().also { d -> repeat(20) { d.voir(image()) } }

    @Test fun `une petite voiture est toujours transmise a la reconnaissance`() {
        for ((l, h) in listOf(60 to 30, 45 to 22)) {
            val d = pret(); var pistes = 0; var parts = 0
            for (i in 0 until 25) {
                val x = 20 + i * 18
                // Tres contrastee, elle peut deja suffire a lancer un enregistrement.
                val p = (if (d.voir(image(x, l, h))) d.cadre else d.piste) ?: continue
                pistes++
                val o = Objet(Genre.VEHICULE, 0.8f, Cadre(x, 325, l, h))
                assertTrue("vue $p", Carre.autour(p, 640, 480).contient(o.zone))
                if (Suivi(640, 480).retenir(listOf(o), d.mobiles, Carre.autour(p, 640, 480), 0) != null) parts++
            }
            println("PISTE $l : $pistes sur 25, assez mobile $parts")
            assertTrue("$l : $pistes, $parts", pistes >= 15 && parts >= 12)
        }
    }

    @Test fun `une scene calme ne donne aucune piste`() { val d = pret(); repeat(200) { assertFalse(d.voir(image())); assertNull(d.piste) } }

    private fun auto(x: Int, l: Int = 60) = Objet(Genre.VEHICULE, 0.8f, Cadre(x, 325, l, 30))
    @Test fun `seul un vehicule qui avance est confirme`() {
        val p = Pisteur(); assertFalse(p.confirmer(auto(100), 0)); assertTrue(p.confirmer(auto(140), 500))
        val g = Pisteur(); for (i in 0..20) assertFalse(g.confirmer(auto(100 + i % 3), i * 500L))
        // Deux voitures garees, vues tour a tour.
        val d = Pisteur(); d.confirmer(auto(100), 0); d.confirmer(auto(100), 400); assertFalse(d.confirmer(auto(101), 900))
        // Trop vieux : une autre voiture, garee ailleurs.
        val v = Pisteur(); v.confirmer(auto(100), 0); assertFalse(v.confirmer(auto(300), 20_000))
        assertTrue(Pisteur().confirmer(Objet(Genre.PERSONNE, 0.8f, Cadre(10, 10, 20, 50)), 0))
    }
    @Test fun `un feuillage agite longtemps est de moins en moins analyse`() {
        val p = Pisteur(); assertEquals(500, p.pas(0, 0)); var t = 0L; while (t < 40_000) { t += 1000; p.pas(t, 0) }
        assertEquals(4_000, p.pas(t, 0)); assertEquals(500, p.pas(t + 10_000, 0)); assertEquals(5_000, Pisteur().let { q -> for (i in 0..5) q.pas(i * 1000L, 1); q.pas(6_000, 1) })
    }
    @Test fun `chaque endroit qui bouge est analyse a son tour`() {
        val a = Cadre(2, 2, 2, 2); val b = Cadre(28, 20, 2, 2); val t = Tournee()
        val v = List(4) { t.suivante(listOf(a, b), 640, 480) }
        assertEquals(listOf(Carre.autour(a, 640, 480), Carre.entier(640, 480), Carre.autour(b, 640, 480), Carre.entier(640, 480)), v)
        assertEquals(Carre.entier(640, 480), Tournee().suivante(emptyList(), 640, 480))
    }

    // Trajets : [voir] rend le nombre d'analyses ou un vehicule est retenu.
    private val calme = BooleanArray(768)
    private fun part(o: Cadre, n: Int) = BooleanArray(768).also { m -> val c = Objet(Genre.VEHICULE, 1f, o).cases(640, 480); var k = 0
        for (y in c.y until c.y + c.h) for (x in c.x until c.x + c.l) if (k++ < c.l * c.h * n / 100) m[y * 32 + x] = true }
    private fun suivre(cadres: List<List<Cadre>>, mobile: Int, pas: Long = 800): Int { val s = Suivi(640, 480)
        return cadres.withIndex().count { (i, l) -> s.retenir(l.map { Objet(Genre.VEHICULE, 0.8f, it) }, if (l.isEmpty() || mobile == 0) calme else part(l[0], mobile), Carre.entier(640, 480), i * pas) != null } }

    @Test fun `une voiture unie qui avance est retenue malgre peu de mouvement`() {
        for (sens in listOf(1, -1)) for (v in listOf(25, 60, 120)) {
            val trajet = List(5) { listOf(Cadre(300 + sens * (it - 2) * v, 300, 130, 60)) }
            assertTrue("$sens $v", suivre(trajet, 12) >= 3); assertTrue("$sens $v", suivre(trajet, 4) >= 2)
        }
        assertTrue(suivre(List(5) { val l = 60 + it * 20; listOf(Cadre(320 - l / 2, 250, l, l / 2)) }, 4) >= 1)
    }
    @Test fun `des voitures garees ne sont jamais retenues`() {
        val a = Cadre(100, 300, 130, 60); val b = Cadre(300, 300, 130, 60); val c = Cadre(480, 300, 130, 60)
        fun bruit(z: Cadre) = Cadre(z.x + hasard.nextInt(9) - 4, z.y + hasard.nextInt(9) - 4, z.l + hasard.nextInt(9) - 4, z.h + hasard.nextInt(7) - 3)
        repeat(50) {
            assertEquals(0, suivre(List(12) { listOf(bruit(a)) }, 20))
            assertEquals(0, suivre(List(12) { listOf(bruit(a), bruit(b), bruit(c)) }, 20))
            // Une voiture en partie cachee par un passant : un seul bord se deplace.
            assertEquals(0, suivre(List(12) { i -> listOf(bruit(if (i % 3 == 1) Cadre(100, 300, 90, 60) else if (i % 3 == 2) Cadre(140, 300, 90, 60) else a)) }, 20))
        }
        // Reconnues tour a tour, sans mouvement sur elles.
        assertEquals(0, suivre(List(12) { listOf(if (it % 2 == 0) a else b) }, 4))
    }
    @Test fun `simulation complete d'une grande voiture unie`() {
        for (lum in listOf(60f, 85f, 160f)) for (v in listOf(4, 8, 16)) {
            val d = pret(); val s = Suivi(640, 480); var nouveau = 0; var ancien = 0; var n = 0
            for (i in 0 until 100) {
                val x = 10 + i * v; if (x > 500) break
                d.voir(image(x, 130, 60, lum)); if (i % 4 != 3) continue
                val o = Objet(Genre.VEHICULE, 0.8f, Cadre(x, 325, 130, 60)); n++
                val c = o.cases(640, 480); var m = 0; for (y in c.y until c.y + c.h) for (z in c.x until c.x + c.l) if (d.mobiles[y * 32 + z]) m++
                if (m >= 0.25f * c.l * c.h) ancien++
                if (s.retenir(listOf(o), d.mobiles, Carre.entier(640, 480), i * 200L) != null) nouveau++
            }
            println("PISTE luminosite $lum, $v px par image : avant $ancien, maintenant $nouveau, sur $n")
            assertTrue("$lum $v : $nouveau", nouveau >= 1)
        }
    }
}
