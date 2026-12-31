package local.sentinelle.camera.coeur

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Random
import kotlin.math.exp

private const val CASES = Detecteur.COLONNES * Detecteur.LIGNES

class RegardTest {
    private val a = Random(1)
    private fun scene(bas: Int, haut: Int) = FloatArray(CASES) { bas + a.nextInt(haut - bas).toFloat() }
    private val jour = scene(40, 200)
    private val noir = FloatArray(CASES) { 2f }

    /** Joue [secondes] de la vue donnee, cinq images par seconde. Rend le nombre d'alertes. */
    private class Jeu(val r: Regard = Regard()) {
        var t = 0L
        val alea = Random(2)
        fun voir(secondes: Int, nuit: Boolean = false, effort: Float? = null, heure: Int = 12, vue: (Int) -> FloatArray): Int = (0 until secondes * 5).count { i ->
            t += 200
            val g = vue(i)
            r.analyser(FloatArray(CASES) { (g[it] + alea.nextGaussian().toFloat()).coerceIn(0f, 255f) }, t, nuit, effort, heure)
        }
    }

    @Test fun `couverte, eblouie ou deplacee - une seule alerte apres trente secondes`() {
        for (apres in listOf(noir, FloatArray(CASES) { 250f }, scene(40, 200))) {
            val j = Jeu()
            assertEquals(0, j.voir(60) { jour })
            assertEquals(0, j.voir(28) { apres }); assertEquals(1, j.voir(6) { apres }); assertEquals(0, j.voir(1200) { apres })
        }
    }
    @Test fun `une nuit peu contrastee est aussi surveillee`() {
        val nuit = scene(20, 40); val j = Jeu()
        assertEquals(0, j.voir(300) { nuit }); assertEquals(1, j.voir(40) { noir })
    }
    @Test fun `apres le retour de la vue, une nouvelle occultation est signalee`() {
        val j = Jeu(); j.voir(60) { jour }; assertEquals(1, j.voir(60) { noir })
        assertEquals(0, j.voir(60) { jour }); assertEquals(1, j.voir(60) { noir })
    }
    @Test fun `le crepuscule, l'aube et les nuages ne donnent pas d'alerte`() {
        val j = Jeu(); j.voir(60) { jour }
        val duree = 1800
        assertEquals("crepuscule", 0, j.voir(duree) { i -> val k = exp(-i / 5f / 360f); FloatArray(CASES) { jour[it] * k } })
        assertEquals("nuit", 0, j.voir(600) { noir })
        assertEquals("aube", 0, j.voir(duree) { i -> val k = exp(-(duree - i / 5f) / 360f); FloatArray(CASES) { jour[it] * k } })
        assertEquals("nuages", 0, j.voir(600) { i -> val k = if (i / 100 % 2 == 0) 0.5f else 1f; FloatArray(CASES) { jour[it] * k } })
    }
    @Test fun `une nuit qui tombe vite ne donne pas d'alerte, une main posee en donne une`() {
        // Le capteur ne compense plus : l'image perd en deux a cinq minutes tout son contraste, et les ombres deviennent noires.
        for (duree in listOf(120, 180, 300)) for (seuil in listOf(0, 15)) {
            val j = Jeu(); j.voir(60) { jour }
            assertEquals("$duree s, $seuil", 0, j.voir(duree) { i -> val k = 1 - i / 5f / duree; FloatArray(CASES) { (jour[it] * k - seuil).coerceAtLeast(0f) } })
            assertEquals(0, j.voir(600, true) { noir })
        }
        // Pendant le crepuscule, un cache reste signale.
        val j = Jeu(); j.voir(60) { jour }; j.voir(60) { i -> FloatArray(CASES) { jour[it] * (1 - i / 1200f) } }
        assertEquals(1, j.voir(40, true) { noir })
    }
    @Test fun `la nuit, un lampadaire qui s'allume ne donne pas d'alerte`() {
        val j = Jeu(); val a = scene(5, 40); val b = scene(5, 90)
        assertEquals(0, j.voir(120, true) { a }); assertEquals(0, j.voir(600, true) { b })
    }
    @Test fun `le soir ou la nuit, une lampe qui s'allume ou s'eteint ne donne pas d'alerte`() {
        val eclairee = scene(20, 160)
        // Piece eclairee le soir, puis lampe eteinte.
        val soir = Jeu(); assertEquals(0, soir.voir(600, false, 15f, 22) { eclairee }); assertEquals(0, soir.voir(600, true, 90f, 23) { noir })
        // Projecteur puissant, allume cinq minutes en pleine nuit.
        val n = Jeu(); n.voir(300, true, 90f, 2) { noir }
        repeat(3) { assertEquals(0, n.voir(300, false, 3f, 2) { eclairee }); assertEquals(0, n.voir(300, true, 90f, 2) { noir }) }
        // Eclairage public qui s'allume au crepuscule, avant que la nuit soit reconnue.
        val c = Jeu(); c.voir(300, false, 20f, 18) { jour }; assertEquals(0, c.voir(300, false, 12f, 18) { eclairee })
    }
    @Test fun `en plein jour, un cache est signale a toute heure`() {
        for (h in listOf(8, 12, 19)) { val j = Jeu(); j.voir(60, false, 0.1f, h) { jour }; assertEquals("$h h", 1, j.voir(60, true, 90f, h) { noir }) }
        val sombre = Jeu(); sombre.voir(60, false, 15f, 12) { jour }; assertEquals("piece sombre, a midi", 1, sombre.voir(60, true, 90f, 12) { noir })
    }
    @Test fun `un cache pose la nuit est signale une fois, au milieu du jour suivant`() {
        val j = Jeu(); j.voir(60, false, 0.1f, 17) { jour }; j.voir(1200, true, 90f, 22) { i -> FloatArray(CASES) { k -> jour[k] * maxOf(0.2f, 1 - i / 3000f) } }
        assertEquals(0, j.voir(600, true, 90f, 23) { noir }); j.r.oublier()
        assertEquals(0, j.voir(600, true, 90f, 9) { noir }); assertEquals(1, j.voir(1200, true, 90f, 10) { noir })
        // La vue revient avec le jour : rien.
        val n = Jeu(); n.voir(60, false, 0.1f, 17) { jour }; n.voir(1800, true, 60f, 18) { i -> FloatArray(CASES) { k -> jour[k] * (1 - i / 9000f) } }
        n.voir(600, true, 90f, 23) { noir }
        assertEquals(0, n.voir(1800, false, 5f, 8) { i -> FloatArray(CASES) { k -> jour[k] * (i / 9000f) } }); assertEquals(0, n.voir(600, false, 0.1f, 10) { jour })
        // Piece aux volets fermes, jamais vue de jour : rien.
        val v = Jeu(); v.voir(600, false, 15f, 21) { jour }; v.voir(600, true, 90f, 23) { noir }; assertEquals(0, v.voir(600, true, 90f, 11) { noir })
    }
    @Test fun `un passage bref ou des phares ne donnent pas d'alerte`() {
        val j = Jeu(); j.voir(60) { jour }
        repeat(5) { assertEquals(0, j.voir(15) { noir }); assertEquals(0, j.voir(10) { jour }) }
        val n = Jeu(); n.voir(60) { noir }
        repeat(5) { assertEquals(0, n.voir(8) { jour }); assertEquals(0, n.voir(120) { noir }) }
    }
}

class VersionsTest {
    @Test fun `les versions se comparent nombre par nombre`() {
        assertTrue(Versions.plusRecente("v0.18.1", "0.18.0")); assertTrue(Versions.plusRecente("0.100.0", "0.18.0")); assertTrue(Versions.plusRecente("1", "0.99.9"))
        for ((a, b) in listOf("0.18.0" to "0.18.0", "0.18" to "0.18.0", "0.9.0" to "0.18.0", "0.19.0-essai" to "0.18.0", "" to "0.18.0", "9".repeat(20) to "0.18.0", "0.19.0" to "?")) assertFalse(a, Versions.plusRecente(a, b))
    }
}

class PlaceTest {
    @get:org.junit.Rule val dossier = org.junit.rules.TemporaryFolder()
    private fun id(n: Int, e: String) = "20260101-0000%02d-abcd-arriere-$e".format(n)

    @Test fun `reduire la place efface les videos les moins utiles et garde les archives`() {
        val c = Clips(dossier.root, octetsMax = 1_000, libreMin = 0)
        c.ajouter(id(1, "p"), ByteArray(100)); c.ajouter(id(2, "a"), ByteArray(100)); c.ajouter(id(3, "p"), ByteArray(100)); c.ajouter(id(4, "a"), ByteArray(100))
        c.archiver(id(2, "a"))
        val avant = c.resume()
        c.limiter(150)
        assertEquals(150, c.octetsMax)
        // La plus recente reste toujours : ici, elle occupe seule la place permise.
        assertEquals(listOf(id(4, "a"), id(2, "a")), c.liste().map { it.id })
        assertTrue("\"octetsMax\":150" in c.resume()); assertNotEquals(avant, c.resume())
        c.limiter(1_000); c.ajouter(id(5, "p"), ByteArray(100)); assertEquals(3, c.liste().size)
    }
    @Test fun `la place possible compte les videos mais ni les archives ni la reserve`() {
        val c = Clips(dossier.root, octetsMax = 1_000, libreMin = 300, libre = { 1_000 })
        c.ajouter(id(1, "p"), ByteArray(100)); c.ajouter(id(2, "p"), ByteArray(50)); c.archiver(id(2, "p"))
        assertEquals(800, c.possibles())
    }
    @Test fun `une alerte indique sa video, meme apres un redemarrage`() {
        val f = java.io.File(dossier.root, "alertes.txt"); val a = Alertes(garde = f)
        a.ajouter(Alertes.MOUVEMENT, "personne", null, "20260101-000001-abcd-arriere"); a.ajouter(Alertes.BRUIT); a.ajouter(Alertes.PANNE)
        for (j in listOf(a.attendre(a.instance, 0, 0), Alertes(garde = f).attendre(a.instance, 0, 0))) {
            assertTrue(j, "\"clip\":\"20260101-000001-abcd-arriere\",\"objet\":\"personne\"}" in j)
            assertEquals("la panne n'a pas de video", 2, Regex("\"clip\"").findAll(j).count())
        }
        // Fichier ecrit par la version 0.18.0, sans video.
        f.writeText("1\nabc\n1 mouvement 5 personne "); assertTrue("\"clip\":\"\"" in Alertes(garde = f).attendre("abc", 0, 0))
    }
}

class WavTest {
    private fun simple(hz: Int, voies: Int, sons: ShortArray, taille: Int = sons.size * 2, bits: Int = 16): ByteArray {
        val b = java.nio.ByteBuffer.allocate(54 + sons.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(0).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(voies.toShort()).putInt(hz)
            .putInt(hz * voies * 2).putShort((voies * 2).toShort()).putShort(bits.toShort()).put("LIST".toByteArray()).putInt(1).putShort(0)
            .put("data".toByteArray()).putInt(taille)
        sons.forEach { b.putShort(it) }
        return b.array()
    }
    private fun sons(b: ByteArray) = java.nio.ShortBuffer.allocate(b.size / 2).put(java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()).array().map { it.toInt() }

    @Test fun `un son est ramene a 16 kHz mono`() {
        assertEquals(listOf(1, -2, 3), sons(Wav.brut(simple(16_000, 1, shortArrayOf(1, -2, 3)))!!))
        assertEquals("deux voies", listOf(15, -15), sons(Wav.brut(simple(16_000, 2, shortArrayOf(10, 20, -10, -20)))!!))
        val rampe = ShortArray(24_000) { (it - 12_000).toShort() }
        val r = sons(Wav.brut(simple(24_000, 1, rampe))!!)
        assertEquals(16_000, r.size); assertEquals(-12_000, r[0]); assertEquals(-10_500, r[1000]); assertTrue(r.zipWithNext().all { (a, b) -> b - a in 1..2 })
        assertEquals("taille laissee a zero", listOf(1, 2), sons(Wav.brut(simple(16_000, 1, shortArrayOf(1, 2), 0))!!))
    }
    @Test fun `un fichier inattendu est refuse`() {
        val bon = simple(16_000, 1, ShortArray(10))
        assertNull(Wav.brut(ByteArray(0))); assertNull(Wav.brut(ByteArray(100))); assertNull(Wav.brut(simple(16_000, 1, ShortArray(10), bits = 8)))
        for (n in 0 until 54) assertNull("$n", Wav.brut(bon.copyOf(n)))
    }
}

class AlimentationTest {
    @Test fun `un demarrage sans prise est signale apres une minute`() {
        val a = Alimentation()
        assertEquals(emptyList<String>(), a.mesurer(false, 80, 0)); assertEquals(emptyList<String>(), a.mesurer(false, 80, 50_000))
        assertEquals(listOf(Alertes.DEBRANCHE), a.mesurer(false, 80, 60_000)); assertEquals(emptyList<String>(), a.mesurer(false, 80, 90_000))
        assertEquals(listOf(Alertes.REBRANCHE), a.mesurer(true, 80, 100_000))
        val b = Alimentation(); b.mesurer(false, 80, 0)
        assertEquals("prise vue juste apres", emptyList<String>(), b.mesurer(true, 80, 10_000) + b.mesurer(true, 80, 90_000))
        assertEquals(listOf(Alertes.DEBRANCHE), b.mesurer(false, 80, 100_000))
    }
    @Test fun `la batterie previent a 30, 15 et 5 pour cent, une fois chacun`() {
        val a = Alimentation(); val l = ArrayList<String>()
        for (n in 40 downTo 1) repeat(2) { l += a.mesurer(true, n, 0) }
        assertEquals(listOf(Alertes.BATTERIE, Alertes.CRITIQUE, Alertes.CRITIQUE), l)
        for (n in 1..60) l += a.mesurer(true, n, 0)
        assertEquals(3, l.size)
        assertEquals(listOf(Alertes.BATTERIE), a.mesurer(true, 30, 0))
        assertEquals("demarrage presque vide : une seule alerte", listOf(Alertes.CRITIQUE), Alimentation().mesurer(true, 4, 0))
    }
}

class ReprisesTest {
    @get:Rule val dossier = TemporaryFolder()

    @Test fun `une alerte non lue survit au redemarrage, une alerte lue ne revient pas`() {
        val f = File(dossier.root, "alertes.txt")
        val a = Alertes(garde = f)
        a.ajouter(Alertes.PANNE); val lu = a.ajouter(Alertes.BATTERIE); a.ajouter(Alertes.MOUVEMENT, "vehicule", "moto") { byteArrayOf(1) }
        val b = Alertes(garde = f)
        assertNotEquals(a.instance, b.instance)
        val r = b.attendre(a.instance, lu, 0)
        assertFalse(Alertes.PANNE in r); assertFalse(Alertes.BATTERIE in r)
        assertTrue(r, "\"objet\":\"vehicule\",\"sorte\":\"moto\"" in r && "\"image\":false" in r && b.instance in r)
        assertEquals("numerotation continue, sans regroupement avec l'ancienne", 4L, b.ajouter(Alertes.MOUVEMENT, "vehicule"))
        // Deux redemarrages sans lecture.
        val c = Alertes(garde = f); assertTrue("\"numero\":4" in c.attendre(a.instance, 3, 0))
        f.writeText("abime\nx\n1 2"); assertEquals(1L, Alertes(garde = f).ajouter(Alertes.PANNE))
    }
    @Test fun `les erreurs d'un appareil ne bloquent pas les autres`() {
        var t = 0L; val s = Sessions { t }
        repeat(5) { s.ouvrir(origine = "192.168.1.9") { false } }
        assertTrue(s.attente("192.168.1.9") > 0); assertNull(s.ouvrir(origine = "192.168.1.9") { true })
        assertNotNull(s.ouvrir(origine = "192.168.1.2") { true })
        repeat(5) { s.ouvrir(origine = "fe80::$it") { false } }; assertTrue("adresses IPv6 regroupees", s.attente("fe80::99") > 0)
        repeat(1000) { s.ouvrir(origine = "10.0.${it / 250}.${it % 250}") { false } }
        assertTrue("trop d'adresses : regroupees", s.attente("10.9.9.9") > 0)
        t += 7_200_000; assertEquals(0L, s.attente("10.9.9.9")); assertNotNull(s.ouvrir(origine = "10.9.9.9") { true })
    }
    @Test fun `un telephone rempli garde vingt videos et previent`() {
        var avis = 0
        val c = Clips(dossier.newFolder(), libre = { 1L }, aCourt = { avis++ })
        for (k in 10..40) c.ajouter("20261228-1000$k-0000-arriere-p", ByteArray(100))
        assertEquals(Clips.GARDEES, c.liste().size); assertTrue(avis > 0); assertTrue("100040" in c.liste().first().id)
    }
    @Test fun `des liaisons lentes n'empechent pas un autre appareil d'entrer`() {
        val prise = ServerSocket(0, 100, InetAddress.getByName("0.0.0.0"))
        val appareil = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf<Class<*>>(Appareil::class.java)) { _, _, _ -> null } as Appareil
        val s = Serveur(prise, Coffre.creer("cinq mots au hasard ici", 1000), Clips(dossier.newFolder()), appareil, demandeMax = 3_000) { "ok".toByteArray() }
        s.demarrer()
        fun lier(de: String) = Socket().apply { soTimeout = 3_000; bind(InetSocketAddress(de, 0)); connect(InetSocketAddress("127.0.0.1", prise.localPort), 2_000) }
        val lentes = ArrayList<Socket>()
        try {
            for (de in listOf("127.0.0.5", "127.0.0.6", "127.0.0.7")) repeat(24) { lentes += lier(de).apply { getOutputStream().write("GET / HTTP/1.1\r\nX: ".toByteArray()) } }
            Thread.sleep(300)
            repeat(3) { lier("127.0.0.9").use { x -> x.getOutputStream().write("GET / HTTP/1.1\r\n\r\n".toByteArray()); assertEquals("HTTP/1.1 200 OK", x.getInputStream().bufferedReader().readLine()) } }
            // Un octet de temps en temps ne prolonge pas la demande.
            val x = lier("127.0.0.8"); lentes += x
            val debut = System.nanoTime(); var coupee = false
            while (!coupee && System.nanoTime() - debut < 8_000_000_000) { try { x.getOutputStream().write("GET /".toByteArray()); Thread.sleep(300) } catch (_: java.io.IOException) { coupee = true } }
            assertTrue("liaison lente toujours ouverte", coupee)
        } finally { lentes.forEach { it.close() }; s.arreter() }
    }
}
