package local.sentinelle.camera.coeur

import org.junit.Assert.*
import org.junit.Test
import java.util.Random
import kotlin.math.exp
import kotlin.math.sin

/** Images simulees de 640 x 480 a cinq par seconde : ciel, facade unie, sol a gros grain, moitie droite au soleil. */
class NuagesTest {
    private val l = 640; private val h = 480
    private val decor = Random(3).let { a ->
        val grain = FloatArray(l / 6 * (h / 6) + l) { a.nextFloat() }
        FloatArray(l * h) { i -> val x = i % l; val y = i / l
            when { y < 120 -> 150f; y < 240 -> 95f + if (x % 80 < 3 || y % 60 < 3) -35f else 0f; else -> 60f + 50 * grain[y / 6 * (l / 6) + x / 6] } }
    }
    private val hasard = Random(5)
    /** [soleil] : lumiere directe, de 0 (nuage) a 1. [ciel] : luminosite ajoutee au ciel. [objet] : luminosite d'un objet, ou null. */
    private fun image(soleil: (Int, Int) -> Float = { _, _ -> 1f }, ciel: (Int, Int) -> Float = { _, _ -> 0f }, bruit: Float = 3f, objet: (Int, Int) -> Float? = { _, _ -> null }) = ByteArray(l * h) { i ->
        val x = i % l; val y = i / l
        val direct = if (y >= 120 && x > 300) 0.9f * soleil(x, y) else 0f
        val v = objet(x, y) ?: (decor[i] * (1 + direct) + if (y < 120) ciel(x, y) else 0f)
        (v + (hasard.nextGaussian() * bruit).toFloat()).toInt().coerceIn(0, 255).toByte()
    }
    private fun Detecteur.voir(o: ByteArray) = analyser(Detecteur.grille(o, l, h), Zones.TOUT, Detecteur.detail(o, l, h))
    private fun pret(v: Vision = Vision.NORMALE, bruit: Float = 3f) = Detecteur().also { d -> d.regler(v); repeat(20) { assertFalse(d.voir(image(bruit = bruit))) } }
    private fun rampe(x: Float) = x.coerceIn(0f, 1f)

    @Test fun `le soleil qui se cache et revient ne declenche rien`() {
        for (duree in listOf(2f, 4f, 8f, 20f)) for (v in Vision.entries) {
            val d = pret(v); var vus = 0
            for (i in 0 until ((duree * 2 + 6) * 5).toInt()) { val t = i / 5f; val s = 1 - rampe(t / duree) + rampe((t - duree - 3) / duree); if (d.voir(image({ _, _ -> s }))) vus++ }
            assertEquals("$duree s, $v", 0, vus)
        }
    }

    @Test fun `le bord d'une ombre qui traverse le sol ne declenche rien`() {
        // Bord flou de 200 pixels, a 80 pixels par seconde.
        val d = pret(); var vus = 0
        for (i in 0 until 60) if (d.voir(image({ x, _ -> rampe((x - 300 - i * 16 + 200) / 200f) }))) vus++
        assertEquals(0, vus)
    }

    @Test fun `des nuages qui defilent dans le ciel ne declenchent rien`() {
        val d = pret(); var vus = 0
        for (i in 0 until 150) { val force = rampe(i / 40f); if (d.voir(image(ciel = { x, y -> force * 35 * sin((x - i * 3) / 45f) * sin(y / 30f + 1) }))) vus++ }
        assertEquals(0, vus)
    }

    /** Silhouette : tete et vetements de deux tons. */
    private fun personne(cx: Float, pied: Int, haut: Int, haut1: Float, bas: Float): (Int, Int) -> Float? = { x, y ->
        val larg = haut * 0.14f
        if (y in pied - haut..pied && x > cx - larg && x < cx + larg) { if (y < pied - haut * 0.55f) haut1 else bas } else null }

    private fun compter(d: Detecteur, n: Int, suite: (Int) -> ByteArray) = (0 until n).count { d.voir(suite(it)) }

    /** Le tri des ombres ne doit pas faire perdre de personne par rapport a la simple comparaison de luminosite. */
    @Test fun `une personne qui passe est vue, meme pendant un nuage`() {
        for (v in Vision.entries) for (nuage in listOf(false, true)) for (taille in listOf(60, 80, 120, 250)) {
            // 1,4 metre par seconde, pour une taille de 1,70 metre.
            val pas = taille / 1.7f * 1.4f / 5
            val d = pret(v); val simple = Detecteur().also { s -> s.regler(v); repeat(20) { s.analyser(Detecteur.grille(image(), l, h)) } }
            var vus = 0; var avant = 0
            for (i in 0 until 25) {
                val o = image({ _, _ -> if (nuage) 1 - rampe(i / 20f) else 1f }, objet = personne(330 + i * pas, 440, taille, 40f, 25f))
                if (d.voir(o)) vus++; if (simple.analyser(Detecteur.grille(o, l, h))) avant++
            }
            println("PERSONNE $v taille $taille nuage $nuage : $vus, sans tri $avant")
            if (!nuage) assertTrue("$v, taille $taille : $vus, sans tri $avant", vus >= avant * 0.8)
            if (taille >= 120) assertTrue("$v, taille $taille, nuage $nuage : $vus", vus >= if (taille == 250) 6 else 10) // la plus grande sort du champ apres huit images
        }
    }

    @Test fun `sans le tri, un nuage declenchait bien`() {
        val d = Detecteur(); repeat(20) { d.analyser(Detecteur.grille(image(), l, h)) }
        assertTrue((0 until 50).count { i -> d.analyser(Detecteur.grille(image({ _, _ -> 1 - rampe(i / 20f) }), l, h)) } > 10)
    }

    @Test fun `l'ombre ne prolonge pas l'alerte apres le depart d'une personne`() {
        val d = pret(); var dernier = 0
        for (i in 0 until 100) if (d.voir(image({ _, _ -> 1 - rampe(i / 20f) }, objet = personne(330 + i * 41f, 440, 250, 40f, 25f)))) dernier = i
        println("DUREE derniere image signalee $dernier, personne partie a 8")
        assertTrue("$dernier", dernier in 6..8 + 35)
    }

    @Test fun `le tri reste rapide`() {
        val o = image(); val d = pret(); repeat(50) { d.voir(o) }
        val t = System.nanoTime(); repeat(100) { d.voir(o) }
        println("DUREE ${(System.nanoTime() - t) / 100_000} us par image")
    }

    @Test fun `une personne lente, ou qui approche de face, est vue`() {
        assertTrue(compter(pret(), 50) { i -> image(objet = personne(200 + i * 2f, 440, 200, 30f, 25f)) } >= 25)
        assertTrue(compter(pret(), 50) { i -> image(objet = personne(400f, 440, (60 * exp(i * 0.02)).toInt(), 40f, 25f)) } >= 25)
    }

    @Test fun `une voiture unie est vue`() {
        assertTrue(compter(pret(), 15) { i -> image(objet = { x, y -> if (y in 300..400 && x > i * 40 - 180 && x < i * 40) 130f else null }) } >= 8)
    }

    @Test fun `une personne vue la nuit, avec un capteur bruyant, reste vue`() {
        val nuit = { _: Int, _: Int -> 0f }
        val d = Detecteur().also { d -> repeat(20) { d.voir(image(nuit, bruit = 9f)) } }
        assertEquals("scene calme", 0, compter(d, 50) { image(nuit, bruit = 9f) })
        assertTrue(compter(d, 25) { i -> image(nuit, bruit = 9f, objet = personne(100 + i * 16f, 440, 150, 25f, 20f)) } >= 10)
    }

    @Test fun `une personne qui s'arrete reste signalee quelques secondes`() {
        val d = pret(); compter(d, 10) { i -> image(objet = personne(330 + i * 20f, 440, 200, 40f, 25f)) }
        assertTrue(compter(d, 25) { image(objet = personne(510f, 440, 200, 40f, 25f)) } >= 20)
    }

    @Test fun `une lampe qui s'allume est signalee`() {
        val d = pret(); assertTrue(compter(d, 5) { image(objet = { x, y -> (decor[y * l + x] * (1.3f + x / 400f) + 40).coerceAtMost(255f) }) } >= 1)
    }

    @Test fun `la sensibilite change la reconnaissance exigee`() {
        val m = BooleanArray(Detecteur.COLONNES * Detecteur.LIGNES) { true }
        fun retenu(v: Vision, score: Float) = Suivi(l, h).also { it.vision = v }.retenir(listOf(Objet(Genre.PERSONNE, score, Cadre(100, 100, 60, 160))), m, Carre.entier(l, h), 0) != null
        assertTrue(retenu(Vision.ELEVEE, 0.55f)); assertFalse(retenu(Vision.NORMALE, 0.55f)); assertTrue(retenu(Vision.NORMALE, 0.65f)); assertFalse(retenu(Vision.FAIBLE, 0.65f))
        assertNull(Vision.lire("autre")); assertEquals(Vision.ELEVEE, Vision.lire("elevee"))
    }
}
