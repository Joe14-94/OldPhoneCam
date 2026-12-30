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

    /** Route sur les lignes 6 a 11, propriete en dessous ; au-dessus, le ciel et les facades sont restes surveilles. */
    private val route = Zones.lire(String(CharArray(768) { if (it / 32 in 6..11) '0' else '1' }))!!
    private fun voiture(x: Int, y: Int) = Objet(Genre.VEHICULE, 0.8f, Cadre(x, y, 120, 70))
    private fun passer(z: Zones, y: Int, bouge: Cadre, sol: Zones = z): Pair<Int, Int> {
        val s = Suivi(640, 480); val m = BooleanArray(768) { it % 32 in bouge.x until bouge.x + bouge.l && it / 32 in bouge.y until bouge.y + bouge.h && z.cases[it] }
        var r = 0; var e = 0
        for (i in 0..4) { if (s.retenir(listOf(voiture(i * 100, y)), m, Carre.entier(640, 480), i * 1000L, sol) != null) r++; if (s.explique) e++ }
        return r to e
    }
    @Test fun `un vehicule sur une route exclue ne compte pas, meme s'il deborde`() {
        // Toit au-dessus de la route, roues dessus : 160 a 230 points de haut.
        assertTrue(passer(Zones.TOUT, 160, Cadre(0, 0, 32, 24)).first > 0)
        assertEquals(0, passer(route, 160, Cadre(0, 0, 32, 24)).first); assertEquals(0, passer(route, 90, Cadre(0, 4, 32, 2)).first)
        // Une branche bouge dans la propriete pendant le passage : le vehicule ne doit pas etre pris a sa place.
        assertTrue(passer(route, 160, Cadre(20, 18, 4, 4), Zones.TOUT).first > 0)
        assertEquals(0 to 0, passer(route, 160, Cadre(20, 18, 4, 4)))
        // Dans la propriete, le meme vehicule compte.
        assertTrue(passer(route, 300, Cadre(0, 12, 32, 12)).first >= 3)
    }
    @Test fun `le mouvement d'un vehicule hors zone est explique`() {
        val s = Suivi(640, 480); val m = BooleanArray(768) { it / 32 == 12 && it % 32 in 5..11 }
        assertNull(s.retenir(listOf(voiture(100, 165)), m, Carre.entier(640, 480), 0, route)); assertTrue(s.explique)
        assertFalse(Cause.aGarder(setOf(Cause.MOUVEMENT), true, Tri.TOUT, true)); assertTrue(Cause.aGarder(setOf(Cause.MOUVEMENT), true, Tri.TOUT))
        assertTrue(Cause.aGarder(setOf(Cause.MOUVEMENT, Cause.PERSONNE), true, Tri.TOUT, true)); assertTrue(Cause.aGarder(setOf(Cause.MOUVEMENT), false, Tri.UTILES, true))
    }
    @Test fun `le bas de l'objet suit la rotation de l'image`() {
        // Seule une bande est surveillee, contre le cote qui est en bas une fois l'image redressee.
        fun vu(angle: Int, garde: (Int, Int) -> Boolean): Boolean {
            val z = Zones.lire(String(CharArray(768) { if (garde(it % 32, it / 32)) '1' else '0' }))!!
            return Suivi(640, 480).retenir(listOf(Objet(Genre.PERSONNE, 0.9f, Cadre(200, 160, 160, 160))), BooleanArray(768) { true }, Carre.entier(640, 480), 0, z, angle) != null
        }
        val cotes = mapOf<Int, (Int, Int) -> Boolean>(0 to { _, y -> y in 14..15 }, 90 to { x, _ -> x in 16..17 }, 180 to { _, y -> y in 8..9 }, 270 to { x, _ -> x in 10..11 })
        for ((a, z) in cotes) for (b in cotes.keys) assertEquals("$a $b", a == b, vu(b, z))
    }
    @Test fun `les anciennes zones gardent leur place`() {
        val z = Zones.lire(String(CharArray(192) { if (it == 5 * 16 + 3) '1' else '0' }))!!
        assertEquals(listOf(10 * 32 + 6, 10 * 32 + 7, 11 * 32 + 6, 11 * 32 + 7), z.cases.indices.filter { z.cases[it] })
    }
}
