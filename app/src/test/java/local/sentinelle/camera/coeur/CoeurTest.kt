package local.sentinelle.camera.coeur

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.spec.PKCS8EncodedKeySpec
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random

private const val PHRASE = "cheval été batterie agrafe"
private const val ID = "20261227-210000-ab12"

/** Fait en Java ce que le navigateur fait en JavaScript. */
private fun dechiffrer(c: Coffre, phrase: String, id: String, clip: ByteArray): ByteArray {
    val d = Coffre.deriver(phrase, c.sel, c.iterations)
    fun aes(cle: ByteArray, iv: ByteArray, aad: String?, donnees: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.DECRYPT_MODE, SecretKeySpec(cle, "AES"), GCMParameterSpec(128, iv))
        if (aad != null) updateAAD(aad.toByteArray())
        doFinal(donnees)
    }
    val p = c.clePriveeChiffree
    val privee = aes(d.copyOf(32), p.copyOf(12), null, p.copyOfRange(12, p.size))
    val b = ByteBuffer.wrap(clip).apply { position(4) }
    val cle = ByteArray(b.short.toInt()).also { b.get(it) }
    val iv = ByteArray(12).also { b.get(it) }
    val reste = ByteArray(b.remaining()).also { b.get(it) }
    val rsa = Cipher.getInstance("RSA/ECB/OAEPPadding")
    rsa.init(Cipher.DECRYPT_MODE, KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(privee)), Coffre.OAEP)
    return aes(rsa.doFinal(cle), iv, "VSC1$id", reste)
}

/** Relit une video VSC2 comme le fait la page : ses morceaux, et son index si elle est complete. */
fun flux(c: Coffre, id: String, o: ByteArray, exigerFin: Boolean = false): Pair<List<ByteArray>, String?> {
    val b = ByteBuffer.wrap(o).apply { position(4) }
    val cle = rsa(c, PHRASE, ByteArray(b.short.toInt()).also { b.get(it) })
    val souche = Clips.souche(id); val r = ArrayList<ByteArray>()
    while (b.remaining() >= 4) {
        val m = ByteArray(b.int).also { b.get(it) }
        val dernier = b.remaining() == 4 && b.getInt(b.position()) == m.size
        val clair = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(cle, "AES"), GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(8, r.size).array()))
            updateAAD((if (dernier) "VSC2$id/fin/${r.size}" else "VSC2$souche/${r.size}").toByteArray()); doFinal(m)
        }
        if (dernier) return r to String(clair)
        r.add(clair)
    }
    if (exigerFin) throw AEADBadTagException("fin absente")
    return r to null
}

private fun rsa(c: Coffre, phrase: String, chiffre: ByteArray): ByteArray {
    val d = Coffre.deriver(phrase, c.sel, c.iterations); val p = c.clePriveeChiffree
    val privee = Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.DECRYPT_MODE, SecretKeySpec(d.copyOf(32), "AES"), GCMParameterSpec(128, p.copyOf(12))); doFinal(p, 12, p.size - 12) }
    return Cipher.getInstance("RSA/ECB/OAEPPadding").run { init(Cipher.DECRYPT_MODE, KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(privee)), Coffre.OAEP); doFinal(chiffre) }
}

class CoffreTest {
    private val c = Coffre.creer(PHRASE, 1000)
    private val video = Random(1).nextBytes(200_000)

    @Test fun `un clip se relit avec la phrase`() =
        assertArrayEquals(video, dechiffrer(c, PHRASE, ID, c.chiffrerClip(ID, video)))

    @Test(expected = AEADBadTagException::class) fun `une miniature ne passe pas pour une video`() {
        val c = Coffre.creer(PHRASE, 1000); val m = c.chiffrerMini(ID, ByteArray(9))
        assertEquals(9, dechiffrer(c, PHRASE, "$ID-mini", m).size); dechiffrer(c, PHRASE, ID, m)
    }
    @Test(expected = AEADBadTagException::class) fun `une autre phrase est refusee`() {
        dechiffrer(c, PHRASE + "x", ID, c.chiffrerClip(ID, video))
    }

    @Test(expected = AEADBadTagException::class) fun `un clip modifie est refuse`() {
        dechiffrer(c, PHRASE, ID, c.chiffrerClip(ID, video).also { it[it.size - 50] = (it[it.size - 50] + 1).toByte() })
    }

    @Test(expected = AEADBadTagException::class) fun `un clip renomme est refuse`() {
        dechiffrer(c, PHRASE, "20270101-000000-ab12", c.chiffrerClip(ID, video))
    }

    @Test fun `la preuve d'acces distingue les phrases`() {
        assertTrue(c.accesValide(Coffre.deriver(PHRASE, c.sel, c.iterations).copyOfRange(32, 64)))
        assertFalse(c.accesValide(Coffre.deriver("autre phrase secrete", c.sel, c.iterations).copyOfRange(32, 64)))
    }

    @Test(expected = IllegalArgumentException::class) fun `une phrase courte est refusee`() { Coffre.creer("trop court", 1000) }
}

class DetecteurTest {
    private val alea = Random(7)
    private fun scene(lumiere: Float = 90f, objet: IntRange? = null) = FloatArray(Detecteur.COLONNES * Detecteur.LIGNES) {
        lumiere + alea.nextFloat() * 4 - 2 + if (objet != null && it / 32 in 8..14 && it % 32 in objet) 60f else 0f
    }
    private fun pret() = Detecteur().also { d -> repeat(30) { assertFalse(d.analyser(scene())) } }

    @Test fun `le cadre suit l'objet et non la place vide qu'il quitte`() {
        fun avec(x: Int) = scene().also { g -> for (l in 8..13) for (c in x..x + 3) g[l * Detecteur.COLONNES + c] = 200f }
        val d = Detecteur()
        // Present depuis longtemps, l'objet fait partie du fond : son depart laisse une trace aussi grande que lui.
        repeat(60) { d.analyser(avec(2)) }
        for (x in 8..24 step 2) if (d.analyser(avec(x)) && x >= 12) {
            val c = d.cadre!!
            assertTrue("objet en $x, cadre $c", c.x <= x && c.x + c.l >= x + 4 && c.x > 5)
        }
        assertNotNull(d.cadre)
    }

    @Test fun `une zone d'une ou deux cases est surveillee, une zone vide ne declenche rien`() {
        fun avec(cases: List<Int>) = scene().also { g -> cases.forEach { g[it] = 200f } }
        for (choix in listOf(listOf(400), listOf(400, 401))) {
            val z = Zones.lire(String(CharArray(Detecteur.COLONNES * Detecteur.LIGNES) { if (it in choix) '1' else '0' }))!!
            val d = Detecteur(); repeat(300) { assertFalse(d.analyser(scene(), z)) }
            assertTrue("$choix", (1..4).any { d.analyser(avec(choix), z) })
            val e = Detecteur(); repeat(30) { e.analyser(scene(), z) }; assertFalse("ailleurs", (1..4).any { e.analyser(avec(listOf(100, 101, 102)), z) })
        }
    }
    @Test fun `une scene fixe ne declenche rien`() { val d = pret(); repeat(2000) { assertFalse(d.analyser(scene())) } }
    @Test fun `un objet declenche a la deuxieme image`() {
        val d = pret()
        assertFalse(d.analyser(scene(objet = 5..9)))
        assertTrue(d.analyser(scene(objet = 7..11)))
    }
    @Test fun `le jour qui baisse ne declenche rien`() {
        val d = pret()
        for (i in 0..600) assertFalse(d.analyser(scene(lumiere = 90f - i * 0.1f)))
    }
    @Test fun `un parasite sur une seule image est ignore`() {
        val d = pret(); d.analyser(scene(objet = 5..9)); repeat(20) { assertFalse(d.analyser(scene())) }
    }
    /** Zone limitee a la moitie gauche de l'image. */
    private val gauche = Zones.lire("1111111100000000".repeat(12))!!
    @Test fun `un mouvement hors zone est ignore`() {
        val d = pret(); repeat(20) { assertFalse(d.analyser(scene(objet = 20..26), gauche)) }
    }
    @Test fun `un mouvement dans la zone declenche`() {
        val d = pret(); d.analyser(scene(objet = 5..9), gauche); assertTrue(d.analyser(scene(objet = 7..11), gauche))
    }
    @Test fun `une seule case suffit comme zone`() {
        val z = Zones.lire("0".repeat(5 * 16 + 3) + "1" + "0".repeat(192 - 84))!!
        assertEquals(4, z.cases.count { it })
        val d = pret(); d.analyser(scene(objet = 5..9), z); assertTrue(d.analyser(scene(objet = 5..9), z))
    }
    @Test fun `le cadre entoure le plus grand groupe en mouvement`() {
        val d = pret()
        fun image() = scene().also { g ->
            for (l in 10..15) for (c in 20..23) g[l * Detecteur.COLONNES + c] = 200f
            g[0] = 200f
        }
        d.analyser(image()); assertTrue(d.analyser(image()))
        assertEquals(Cadre(20, 10, 4, 6), d.cadre); assertEquals(24, d.taille)
    }
    @Test fun `la miniature contient l'objet et reste dans l'image`() {
        for (x in 0 until 32) for (y in 0 until 24) for (l in 1..32 - x) for (h in 1..24 - y) {
            val r = Cadre(x, y, l, h).autour(640, 480)
            assertTrue(r.x >= 0 && r.y >= 0 && r.x + r.l <= 640 && r.y + r.h <= 480 && r.x % 2 == 0 && r.y % 2 == 0)
            assertTrue("$x $y $l $h $r", r.x <= x * 20 && r.y <= y * 20 && r.x + r.l >= (x + l) * 20 && r.y + r.h >= (y + h) * 20)
        }
    }
    @Test fun `un quadrillage vide ou mal forme est refuse`() {
        for (t in listOf(null, "", "0".repeat(192), "1".repeat(191), "2".repeat(192))) assertNull(Zones.lire(t))
    }
    @Test fun `la grille fait la moyenne`() {
        val g = Detecteur.grille(ByteArray(640 * 480) { if (it % 640 < 320) 0 else 200.toByte() }, 640, 480)
        assertEquals(0f, g[0], 0f); assertEquals(200f, g[31], 0f)
    }
}

class SonTest {
    private val hasard = java.util.Random(1)
    private fun DetecteurSon.entendre(db: Float, marge: Float = 12f) = analyser(db + hasard.nextFloat() * 2 - 1, marge)
    private fun calme(db: Float = -60f) = DetecteurSon().apply { repeat(100) { assertFalse(entendre(db)) } }

    @Test fun `une maison calme ne declenche rien`() { val d = calme(); repeat(36_000) { assertFalse(d.entendre(-60f, 8f)) } }
    @Test fun `un choc bref declenche`() { assertTrue(calme().entendre(-28f)) }
    @Test fun `un bruit modere doit durer`() {
        val d = calme()
        assertFalse(d.entendre(-45f)); repeat(10) { assertFalse(d.entendre(-60f)) }
        repeat(5) { assertFalse(d.entendre(-45f)) }
        assertTrue((1..3).any { d.entendre(-45f) })
    }
    /** Episode releve sur le Mi 8 le 28/12/2026 : 24 declenchements en 5 secondes avec l'ancien reglage « moyenne ». */
    @Test fun `un bruit de fond de piece ne declenche plus en moyenne`() {
        val releve = listOf(-52, -52, -52, -49, -48, -45, -45, -48, -50, -49, -47, -46, -46, -46, -47, -48, -48, -47, -47, -46, -46, -48, -48, -51)
        fun essai(s: Sensibilite) = calme(-65f).let { d -> (releve + releve).any { d.analyser(it.toFloat(), s.marge!!, it + 2f) } }
        assertFalse(essai(Sensibilite.FAIBLE)); assertFalse(essai(Sensibilite.MOYENNE)); assertTrue(essai(Sensibilite.FORTE))
        // Une vitre ou une porte claquee, et des cris, restent reperes.
        assertFalse(essai(Sensibilite.TRES_FAIBLE))
        assertFalse(calme(-65f).entendre(-25f, Sensibilite.TRES_FAIBLE.marge!!)); assertTrue(calme(-65f).entendre(-15f, Sensibilite.TRES_FAIBLE.marge!!))
        // Lieu bruyant : le seuil ne depasse jamais ce que le micro peut mesurer.
        assertEquals(-4f, DetecteurSon.seuil(-30f, Sensibilite.TRES_FAIBLE.marge!!)); assertEquals(Ecoute(Sensibilite.TRES_FAIBLE, true), Ecoute.lire("tres-faible,1"))
        assertTrue(calme(-65f).entendre(-25f, Sensibilite.MOYENNE.marge!!))
        val d = calme(-65f); assertTrue((1..8).any { d.entendre(-37f, Sensibilite.MOYENNE.marge!!) })
    }
    @Test fun `la sensibilite change le resultat`() {
        fun essai(marge: Float) = calme().let { d -> (1..10).any { d.entendre(-49f, marge) } }
        assertTrue(essai(8f)); assertFalse(essai(12f))
    }
    /** Souffle a -50 dB comme sur le Mi 8, avec un claquement amorti de quelques millisecondes. */
    private fun tranche(claquement: Double) = ShortArray(4800) { i ->
        val c = if (i in 2000..2700) claquement * Math.exp(-(i - 2000) / 150.0) * Math.sin(i * 0.26) else 0.0
        (hasard.nextGaussian() * 104 + c).toInt().coerceIn(-32768, 32767).toShort()
    }
    private fun DetecteurSon.ecouter(s: ShortArray, marge: Float) = analyser(niveau(s, s.size), marge, pointe)
    @Test fun `un claquement de mains lointain declenche`() {
        val d = DetecteurSon(); repeat(100) { assertFalse(d.ecouter(tranche(0.0), 12f)) }
        val s = tranche(5000.0)
        // Noye dans la moyenne de la tranche : c'est la pointe qui le revele.
        assertTrue(DetecteurSon().niveau(s, s.size) < -32f)
        assertTrue(d.ecouter(s, Sensibilite.FORTE.marge!!))
    }
    @Test fun `le souffle seul ne declenche pas pendant une heure`() {
        val d = DetecteurSon(); val s = List(200) { tranche(0.0) }
        repeat(36_000) { assertFalse(d.ecouter(s[hasard.nextInt(200)], 8f)) }
    }
    @Test fun `un bruit durable devient le fond`() {
        val d = calme(); repeat(1200) { d.entendre(-35f) }
        repeat(600) { assertFalse(d.entendre(-35f)) }
    }
    @Test fun `le niveau suit le signal et ignore le grave`() {
        fun db(hz: Double) = DetecteurSon().let { d ->
            val s = ShortArray(4800) { (8000 * Math.sin(2 * Math.PI * hz * it / 48000)).toInt().toShort() }
            d.niveau(s, 4800); d.niveau(s, 4800)
        }
        assertEquals(-15.3f, db(1000.0), 0.5f)
        assertTrue(db(20.0) < db(1000.0) - 10)
        assertTrue(DetecteurSon().niveau(ShortArray(4800), 4800) <= -90f)
    }
}

class CapteurTest {
    @Test fun `le teleobjectif est reconnu parmi les doublons`() {
        val l = listOf(Capteur("0", 0.76f, false), Capteur("2", 1.47f, false), Capteur("3", 0.76f, false), Capteur("4", 1.6f, true))
        assertEquals("2", Capteur.zoom(l)?.id)
    }
    @Test fun `sans teleobjectif rien n'est propose`() {
        assertNull(Capteur.zoom(listOf(Capteur("0", 0.76f, false), Capteur("3", 0.77f, false))))
        assertNull(Capteur.zoom(emptyList()))
    }
}

class ObjetsTest {
    private fun mobiles(c: Cadre?) = BooleanArray(Detecteur.COLONNES * Detecteur.LIGNES) { i ->
        c != null && i % Detecteur.COLONNES in c.x until c.x + c.l && i / Detecteur.COLONNES in c.y until c.y + c.h }
    private val tout = Carre.entier(640, 480)
    private fun voiture(x: Int, score: Float = 0.8f) = Objet(Genre.VEHICULE, score, Cadre(x, 200, 160, 100))
    private fun personne(score: Float = 0.8f) = Objet(Genre.PERSONNE, score, Cadre(300, 100, 40, 120))

    @Test fun `un objet se retrouve a sa place quelle que soit la rotation`() {
        val n = ByteArray(640 * 480 * 3 / 2) { if (it < 640 * 480) 0 else 128.toByte() }
        val vrai = Cadre(100, 300, 120, 60)
        for (y in vrai.y until vrai.y + vrai.h) for (x in vrai.x until vrai.x + vrai.l) n[y * 640 + x] = 250.toByte()
        for (vue in listOf(tout, Carre(40, 100, 300))) for (angle in listOf(0, 90, 180, 270)) {
            val b = ByteBuffer.allocate(448 * 448 * 3); vue.remplir(n, 640, 480, angle, 448, b)
            val clairs = (0 until 448 * 448).filter { b.get(it * 3).toInt() and 0xff > 200 }
            val u = clairs.map { it % 448 }; val v = clairs.map { it / 448 }
            // Redressee d'un quart de tour, une forme large devient haute.
            assertEquals(angle % 180 == 0, u.max() - u.min() > v.max() - v.min())
            val c = vue.replacer(v.min() / 448f, u.min() / 448f, (v.max() + 1) / 448f, (u.max() + 1) / 448f, angle, 640, 480)!!
            for ((a, z) in listOf(c.x to vrai.x, c.y to vrai.y, c.l to vrai.l, c.h to vrai.h)) assertEquals("$vue $angle $c", z.toFloat(), a.toFloat(), 4f)
        }
        // Rotation horaire de 90 degres : le bas a gauche du capteur passe en haut a gauche.
        val b = ByteBuffer.allocate(448 * 448 * 3); tout.remplir(n, 640, 480, 90, 448, b)
        assertTrue((0 until 448 * 448).filter { b.get(it * 3).toInt() and 0xff > 200 }.all { it / 448 < 224 && it % 448 < 224 })
    }
    @Test fun `le gros plan contient le mouvement`() {
        for (x in 0 until 32) for (y in 0 until 24) for (l in 1..32 - x) for (h in 1..24 - y)
            assertTrue(Carre.autour(Cadre(x, y, l, h), 640, 480).contient(Cadre(x * 20, y * 20, l * 20, h * 20)))
    }
    @Test fun `une personne qui bouge est retenue, pas le feuillage a cote`() {
        assertNotNull(Suivi(640, 480).retenir(listOf(personne()), mobiles(Cadre(15, 5, 2, 6)), tout, 0))
        assertNull(Suivi(640, 480).retenir(listOf(personne()), mobiles(Cadre(0, 0, 8, 8)), tout, 0))
        assertNull(Suivi(640, 480).retenir(emptyList(), mobiles(Cadre(0, 0, 32, 24)), tout, 0))
    }
    @Test fun `un score moyen demande une confirmation`() {
        val s = Suivi(640, 480); val m = mobiles(Cadre(15, 5, 2, 6))
        assertNull(s.retenir(listOf(personne(0.45f)), m, tout, 0)); assertNotNull(s.retenir(listOf(personne(0.45f)), m, tout, 500))
        assertNull(s.retenir(listOf(personne(0.45f)), m, tout, 60_000)); assertNull(s.retenir(listOf(personne(0.3f)), m, tout, 60_400))
    }
    @Test fun `une voiture garee est ignoree, meme sous une ombre, et son depart est vu`() {
        val s = Suivi(640, 480); val ombre = mobiles(Cadre(0, 0, 32, 24)); val rien = mobiles(null)
        for (i in 0..10) assertNull(s.retenir(listOf(voiture(100)), rien, tout, i * 1500L))
        assertNull(s.retenir(listOf(voiture(103)), ombre, tout, 20_000))
        assertNotNull(s.retenir(listOf(voiture(180)), ombre, tout, 21_000))
    }
    @Test fun `des voitures qui passent au meme endroit sont toutes vues`() {
        val s = Suivi(640, 480); val m = mobiles(Cadre(0, 0, 32, 24)); var t = 0L
        repeat(10) { for (x in 0..450 step 150) { assertNotNull(s.retenir(listOf(voiture(x)), m, tout, t)); t += 1500 } }
    }
}

class ClipsTest {
    @get:Rule val dossier = TemporaryFolder()

    @Test fun `la place et l'age sont limites`() {
        var t = System.currentTimeMillis()
        val c = Clips(dossier.root, ageMaxMs = 1000, octetsMax = 250, maintenant = { t })
        for (i in 1..4) c.ajouter("2026122$i-000000-0000", ByteArray(100))
        assertEquals(listOf("20261224-000000-0000", "20261223-000000-0000"), c.liste().map { it.id })
        t += 60_000; c.purger()
        assertTrue(c.liste().isEmpty())
    }
    @Test fun `une archive resiste a la rotation et a la suppression`() {
        var t = System.currentTimeMillis()
        val ids = (1..4).map { "2026122$it-000000-0000" }
        val c = Clips(dossier.root, ageMaxMs = 1000, octetsMax = 250, archivesMax = 150, maintenant = { t })
        c.ajouter(ids[0], ByteArray(100))
        assertEquals(Clips.Archivage.FAIT, c.archiver(ids[0]))
        ids.drop(1).forEach { c.ajouter(it, ByteArray(100)) }
        // L'archive ne prend pas la place des autres clips.
        assertEquals(listOf(ids[3], ids[2], ids[0]), c.liste().map { it.id })
        assertEquals(Clips.Archivage.PLEIN, c.archiver(ids[3]))
        assertEquals(Clips.Archivage.ABSENT, c.archiver(ids[1]))
        t += 60_000; c.purger()
        assertFalse(c.supprimer(ids[0]))
        // Le statut survit a un redemarrage.
        val d = Clips(dossier.root, ageMaxMs = 1000, maintenant = { t }); d.purger()
        assertEquals(listOf(true), d.liste().map { it.archive })
        assertTrue(d.desarchiver(ids[0])); d.purger()
        assertTrue(d.liste().isEmpty() && dossier.root.list()!!.isEmpty())
    }
    @Test fun `quand l'horloge recule, la video la plus recente reste et les plus anciennes partent d'abord`() {
        val c = Clips(dossier.root, octetsMax = 300)
        c.ajouter("20261221-110000-0000", ByteArray(100)); c.ajouter("20261221-120000-0000", ByteArray(100))
        // Horloge revenue de deux heures en arriere.
        c.ajouter("20261221-100000-aaaa", ByteArray(100)); c.ajouter("20261221-100100-bbbb", ByteArray(100))
        assertEquals(setOf("20261221-120000-0000", "20261221-100000-aaaa", "20261221-100100-bbbb"), c.liste().map { it.id }.toSet())
        // Le rang survit a un redemarrage.
        val d = Clips(dossier.root, octetsMax = 200); d.purger()
        assertEquals(setOf("20261221-100000-aaaa", "20261221-100100-bbbb"), d.liste().map { it.id }.toSet())
        // Horloge remise a l'heure.
        d.ajouter("20261221-121000-cccc", ByteArray(100)); assertEquals(setOf("20261221-100100-bbbb", "20261221-121000-cccc"), d.liste().map { it.id }.toSet())
        d.liste().forEach { d.supprimer(it.id) }; assertEquals(emptyList<String>(), dossier.root.list()!!.toList())
    }
    @Test fun `deux cameras qui finissent dans le desordre ne changent rien`() {
        val c = Clips(dossier.root, octetsMax = 200)
        c.ajouter("20261221-110030-0000", ByteArray(100)); c.ajouter("20261221-110000-0000", ByteArray(100)); assertEquals(2, dossier.root.list()!!.size)
    }
    @Test fun `un telephone rempli par autre chose garde ses videos, et une horloge fausse n'efface rien`() {
        var libre = 100L
        val c = Clips(dossier.root, libreMin = 10, libre = { libre })
        for (i in 1..4) c.ajouter("2026122$i-000000-0000", ByteArray(10))
        File(dossier.root, "20261222-000000-0000.vsc").setLastModified(86_400_000)
        val v = c.resume(); c.purger(); assertEquals(4, c.liste().size); assertEquals(v, c.resume())
        libre = 0; c.purger()
        assertEquals("rempli par autre chose : rien n'est efface", 4, c.liste().size); assertEquals(v, c.resume())
    }
    @Test fun `l'etiquette du declencheur est acceptee et les anciens noms aussi`() {
        assertEquals("mb", Cause.etiquette(setOf(Cause.BRUIT, Cause.MOUVEMENT), false))
        assertEquals("ab", Cause.etiquette(setOf(Cause.BRUIT, Cause.MOUVEMENT), true))
        assertEquals("pvb", Cause.etiquette(setOf(Cause.BRUIT, Cause.MOUVEMENT, Cause.VEHICULE, Cause.PERSONNE), true))
        assertEquals("d", Cause.etiquette(setOf(Cause.DEMANDE), false))
        assertEquals("b", Cause.etiquette(setOf(Cause.BRUIT, Cause.DEMANDE), false))
        for (e in listOf("mouvement", "bruit", "mixte", "demande", "a", "pvb")) assertTrue(Clips.ID.matches("$ID-arriere-$e"))
        assertTrue(Clips.ID.matches(ID)); assertTrue(Clips.ID.matches("$ID-zoom"))
        assertFalse(Clips.ID.matches("$ID-bruit")); assertFalse(Clips.ID.matches("$ID-arriere-autre"))
    }
    @Test fun `quand la place manque, les videos de personnes partent en dernier`() {
        val ids = listOf("p", "a", "bruit", "vb", "a", "mouvement", "a").mapIndexed { i, e -> "2026122${i + 1}-000000-0000-arriere-$e" }
        fun restent(max: Long): List<String> {
            val d = dossier.newFolder(); val c = Clips(d, octetsMax = 10_000)
            ids.forEach { c.ajouter(it, ByteArray(100)) }
            Clips(d, octetsMax = max).purger()
            return Clips(d).liste().map { it.id.substring(7, 8) }
        }
        assertEquals(listOf("7", "6", "5", "4", "3", "1"), restent(600))
        assertEquals(listOf("7", "6", "4", "3", "1"), restent(500))
        assertEquals(listOf("7", "4", "1"), restent(300))
        assertEquals(listOf("7", "4"), restent(200))
        assertEquals(listOf("7"), restent(50))
        assertEquals(1, Clips.interet(ID)); assertEquals(1, Clips.interet("$ID-zoom")); assertEquals(1, Clips.interet("$ID-zoom-ab")); assertEquals(1, Clips.interet("$ID-zoom-d"))
    }
    @Test fun `la miniature suit sa video, y compris a la rotation`() {
        val a = "20261221-000000-0000"; val b = "20261222-000000-0000"
        fun mini(id: String) = File(dossier.root, "$id.mini")
        val c = Clips(dossier.root, octetsMax = 150)
        c.ajouter(a, ByteArray(100), ByteArray(5)); assertTrue(c.liste()[0].mini); assertEquals(5L, c.miniature(a)!!.length())
        c.ajouter(b, ByteArray(100)); assertFalse(mini(a).exists()); assertFalse(c.liste()[0].mini); assertNull(c.miniature(b))
        c.supprimer(b); c.ajouter(a, ByteArray(100), ByteArray(5)); assertTrue(c.supprimer(a)); assertFalse(mini(a).exists())
        mini(b).writeBytes(ByteArray(5)); Clips(dossier.root); assertFalse(mini(b).exists())
        assertNull(c.miniature("../reglages"))
    }
    @Test fun `un nom de fichier detourne est refuse`() {
        val c = Clips(dossier.root)
        for (id in listOf("../secret", "..%2fsecret", "", "20261227-210000-ab12/../x")) assertNull(c.fichier(id))
        c.ajouter("$ID-avant", ByteArray(1)); assertNotNull(c.fichier("$ID-avant"))
    }
}

class HorodatageTest {
    /** Retrouve la position vue apres rotation, et verifie que le texte se lit de gauche a droite et de haut en bas. */
    @Test fun `le texte est droit et dans le bon coin, quelle que soit la rotation`() {
        val l = 1280; val h = 720
        for (angle in listOf(0, 90, 180, 270)) for (coin in Coin.entries) {
            val s = Horodatage.sommets(coin, angle, l, h, 400, 40, 10)
            val vus = (0..3).map { n ->
                val x = (s[2 * n] + 1) / 2 * l; val y = (1 - s[2 * n + 1]) / 2 * h
                when (angle) { 90 -> h - y to x; 180 -> l - x to h - y; 270 -> y to l - x; else -> x to y }
            }
            val lv = if (angle % 180 == 0) l else h; val hv = if (angle % 180 == 0) h else l
            val gauche = if ("gauche" in coin.code) 10f else lv - 410f; val haut = if ("haut" in coin.code) 10f else hv - 50f
            val attendu = listOf(gauche to haut, gauche + 400 to haut, gauche to haut + 40, gauche + 400 to haut + 40)
            vus.zip(attendu).forEach { (v, a) -> assertEquals(a.first, v.first, .01f); assertEquals(a.second, v.second, .01f) }
        }
    }
    @Test fun `le secteur n'est cru que s'il est recent`() {
        assertEquals(true, Secteur.lire("1:1000", 1500)); assertEquals(false, Secteur.lire("0:1000", 1000))
        for (t in listOf(null, "", "1", "1:x", "2:1000", "1:1000:3")) assertNull(Secteur.lire(t, 1000))
        assertNull(Secteur.lire("1:1000", 1901)); assertNull(Secteur.lire("1:1000", 900))
    }
}

class SessionsTest {
    @Test fun `cinq echecs bloquent meme la bonne phrase`() {
        var t = 0L
        val s = Sessions { t }
        repeat(5) { assertNull(s.ouvrir { false }) }
        assertNull(s.ouvrir { true })
        t += 30_001
        assertNotNull(s.ouvrir { true })
    }
    @Test fun `un telephone reconnu survit au temps et au redemarrage jusqu'a sa revocation`() {
        var t = 0L
        var garde = emptyList<String>()
        fun lancer() = Sessions(garde.mapNotNull(Souvenir::lire), { l -> garde = l.map { it.texte } }) { t }
        var s = lancer()
        val a = s.ouvrir(true, true) { true }!!; val b = s.ouvrir(true) { true }!!; val c = s.ouvrir { true }
        assertEquals(2, garde.size)
        assertFalse(garde.any { a in it || b in it })
        assertNull(s.ouvrir(true) { false }); assertEquals(2, garde.size)
        t += 1000L * 24 * 3600 * 1000
        s = lancer()
        assertTrue(s.valide(a)); assertTrue(s.valide(b)); assertFalse(s.valide(c))
        assertEquals(t, s.liste().first { it.id == s.identifiant(a) }.vu)
        assertTrue(s.liste().first { it.id == s.identifiant(a) }.application)
        assertFalse(s.revoquer("")); assertFalse(s.revoquer("0".repeat(16)))
        assertTrue(s.revoquer(s.identifiant(a)!!))
        assertFalse(s.valide(a)); assertTrue(s.valide(b))
        s = lancer(); assertFalse(s.valide(a)); assertTrue(s.valide(b))
        s.fermer(b); assertFalse(lancer().valide(b))
        repeat(Sessions.MAXIMUM + 3) { s.ouvrir(true) { true } }
        assertEquals(Sessions.MAXIMUM, s.liste().size)
        assertNull(Souvenir.lire("")); assertNull(Souvenir.lire("ab:1:2:3"))
    }
    @Test fun `une session expire et se ferme`() {
        var t = 0L
        val s = Sessions { t }
        val a = s.ouvrir { true }; val b = s.ouvrir { true }
        s.fermer(b); assertFalse(s.valide(b)); assertTrue(s.valide(a))
        t += Sessions.DUREE + 1; assertFalse(s.valide(a)); assertFalse(s.valide(null))
    }
}

class AlertesTest {
    @Test fun `une alerte reveille l'attente`() {
        val a = Alertes()
        Thread { Thread.sleep(200); a.ajouter(Alertes.PANNE) }.start()
        val t = System.nanoTime()
        assertTrue("panne" in a.attendre(a.instance, 0, 5000))
        assertTrue((System.nanoTime() - t) / 1_000_000 < 3000)
        assertFalse("panne" in a.attendre(a.instance, 1, 50))
    }
    @Test fun `apres un redemarrage la numerotation repart`() {
        val a = Alertes().apply { ajouter(Alertes.PANNE) }
        assertTrue("panne" in a.attendre("autre", 999, 50))
    }
    @Test fun `deux redemarrages sans alerte ne renvoient pas les anciennes`() {
        val f = java.io.File.createTempFile("alertes", ".txt").apply { delete(); deleteOnExit() }
        val a = Alertes(garde = f).apply { ajouter(Alertes.PANNE) }
        val b = Alertes(garde = f); assertFalse("panne" in b.attendre(a.instance, 1, 0))
        val c = Alertes(garde = f); assertFalse("panne" in c.attendre(b.instance, 1, 0)); assertTrue("panne" in c.attendre("-", 0, 0))
    }
    @Test fun `les mouvements rapproches sont regroupes`() {
        var t = 0L
        val a = Alertes(monotone = { t })
        repeat(5) { a.ajouter(Alertes.MOUVEMENT); t += 10_000 }
        t += 60_000; a.ajouter(Alertes.MOUVEMENT)
        assertTrue("\"numero\":2" in a.attendre("", 0, 0))
    }
    @Test fun `une miniature suit son alerte et les anciennes sont oubliees`() {
        val a = Alertes()
        val n = a.ajouter(Alertes.MOUVEMENT) { byteArrayOf(1) }
        assertEquals(0L, a.ajouter(Alertes.MOUVEMENT) { fail("image inutile"); null })
        assertTrue("\"image\":true" in a.attendre("", 0, 0))
        a.illustrer(n, byteArrayOf(2)); assertArrayEquals(byteArrayOf(2), a.image(a.instance, n))
        assertNull(a.image("autre", n))
        val m = a.ajouter(Alertes.BRUIT) { error("camera coupee") }
        assertTrue(m > 0); assertNull(a.image(a.instance, m))
        repeat(10) { a.ajouter(Alertes.PANNE) }; assertNull(a.image(a.instance, n))
    }
    @Test fun `une personne est signalee meme juste apres un vehicule`() {
        val a = Alertes()
        assertTrue(a.ajouter(Alertes.MOUVEMENT, "vehicule") > 0); assertTrue(a.ajouter(Alertes.MOUVEMENT, "personne") > 0)
        assertEquals(0L, a.ajouter(Alertes.MOUVEMENT, "personne"))
        assertTrue("\"type\":\"mouvement\"" in a.attendre("", 0, 0)); assertTrue("\"objet\":\"personne\"}" in a.attendre("", 0, 0))
    }
    @Test fun `le silence est signale une fois puis le retour`() {
        val v = Vigie(1000)
        assertEquals(Vigie.Avis.RIEN, v.contact(0))
        assertEquals(Vigie.Avis.RIEN, v.echec(500, true))
        assertEquals(Vigie.Avis.RIEN, v.echec(1000, true))
        assertEquals(Vigie.Avis.SILENCE, v.echec(1500, true))
        assertEquals(Vigie.Avis.RIEN, v.echec(9000, true))
        assertEquals(Vigie.Avis.RETOUR, v.contact(9500))
    }
    @Test fun `sans reseau sur le telephone rien n'est conclu`() {
        val v = Vigie(1000); v.contact(0)
        assertEquals(Vigie.Avis.RIEN, v.echec(5000, false))
        assertEquals(Vigie.Avis.RIEN, v.echec(5500, true))
        assertEquals(Vigie.Avis.RIEN, v.echec(6100, true))
        assertEquals(Vigie.Avis.SILENCE, v.echec(6600, true))
    }
    @Test fun `un telephone qui a dormi n'accuse pas la camera au premier echec`() {
        val v = Vigie(1000); v.contact(0)
        // Dix minutes de veille, puis une liaison perdue, retablie aussitot.
        assertEquals(Vigie.Avis.RIEN, v.echec(600_000, true))
        assertEquals(Vigie.Avis.RIEN, v.contact(600_200))
        // Deux echecs separes par une longue veille ne suffisent pas non plus.
        assertEquals(Vigie.Avis.RIEN, v.echec(900_000, true)); assertEquals(Vigie.Avis.RIEN, v.echec(1_500_000, true))
        assertEquals(Vigie.Avis.SILENCE, v.echec(1_500_100, true))
    }
}

class VideoInterrompueTest {
    @get:Rule val dossier = TemporaryFolder()
    private val s = "20270203-040506-ab12-arriere"
    private val b = ByteArray(10)
    private fun noms() = dossier.root.list()!!.sorted()

    private val coffre = Coffre.creer(PHRASE, 1000)
    private val annexes = Clips.Annexes(b, b, "[]")
    private fun Clips.Enregistrement.remplir(n: Int) = apply { for (i in 0 until n) ajouter(ByteArray(1000 + i) { i.toByte() }, maxOf(0, i - 1) * 1000L) }

    @Test fun `une video ecrite au fil de l'eau n'apparait qu'une fois finie`() {
        val c = Clips(dossier.root); val e = c.Enregistrement("$s-m", coffre).remplir(3)
        assertTrue(c.liste().isEmpty()); e.decrire("$s-p", annexes); assertTrue(c.liste().isEmpty())
        assertEquals(listOf("$s-p.mini", "$s-p.part", "$s-p.photo", "$s-p.traces"), noms())
        e.finir("$s-pv", 2000, Clips.Annexes(b, null, null))
        assertEquals(listOf("$s-pv.mini", "$s-pv.vsc"), noms())
        val (m, index) = flux(coffre, "$s-pv", c.fichier("$s-pv")!!.readBytes())
        assertEquals(listOf(1000, 1001, 1002), m.map { it.size }); assertTrue(index!!.startsWith("""{"duree":2000,"""))
    }

    @Test fun `une video coupee par une extinction revient sans son morceau incomplet`() {
        val c = Clips(dossier.root); c.Enregistrement("$s-m", coffre).remplir(4).apply { decrire("$s-p", annexes); fermer() }
        val f = java.io.File(dossier.root, "$s-p.part")
        java.io.RandomAccessFile(f, "rw").use { it.setLength(f.length() - 7) }
        val l = Clips(dossier.root).liste().single()
        assertEquals("$s-p", l.id); assertTrue(l.mini && l.traces && l.photo)
        val (m, index) = flux(coffre, "$s-p", c.fichier("$s-p")!!.readBytes())
        assertEquals(3, m.size); assertNull(index)
    }

    @Test fun `une copie de l'ancien format revient aussi`() {
        java.io.File(dossier.root, "$s-m.part").writeBytes(coffre.chiffrerClip("$s-m", ByteArray(50)))
        assertEquals("$s-m", Clips(dossier.root).liste().single().id)
    }

    @Test fun `une video abandonnee, vide ou en double disparait`() {
        val c = Clips(dossier.root)
        c.Enregistrement("$s-m", coffre).remplir(3).apply { decrire("$s-m", annexes); abandonner() }; assertTrue(noms().isEmpty())
        c.Enregistrement("$s-m", coffre).remplir(1).fermer()
        assertTrue(Clips(dossier.root).liste().isEmpty()); assertTrue(noms().isEmpty())
        c.ajouter("$s-p", b); c.Enregistrement("$s-m", coffre).remplir(3).fermer(); java.io.File(dossier.root, "faux.part").writeBytes(b)
        assertEquals(listOf("$s-p"), Clips(dossier.root).liste().map { it.id })
        assertEquals(listOf("$s-p.vsc"), noms())
    }

    @Test fun `une ecriture ratee laisse une video lisible mais incomplete`() {
        val c = Clips(dossier.root); c.Enregistrement("$s-m", coffre).remplir(3).finir("$s-m", 2000, annexes, entier = false)
        val (m, index) = flux(coffre, "$s-m", c.fichier("$s-m")!!.readBytes()); assertEquals(3, m.size); assertNull(index)
    }

    @Test fun `un morceau retire, deplace, modifie ou d'une autre video est refuse`() {
        val x = coffre.Flux(s); val y = coffre.Flux(s)
        val m = (0..3).map { x.morceau(ByteArray(100) { i -> i.toByte() }, it * 1000L) }; val fin = x.fin("$s-m", 4000)
        fun colle(vararg l: ByteArray) = x.entete + l.fold(ByteArray(0)) { a, b -> a + b }
        assertEquals(4, flux(coffre, "$s-m", colle(m[0], m[1], m[2], m[3], fin)).first.size)
        fun refuse(o: ByteArray, id: String = "$s-m") = assertThrows(AEADBadTagException::class.java) { flux(coffre, id, o, exigerFin = true) }
        refuse(colle(m[0], m[2], m[3], fin)); refuse(colle(m[0], m[2], m[1], m[3], fin)); refuse(colle(m[0], m[1], m[2], fin)); refuse(colle(m[0], m[1], m[2], m[3]))
        refuse(colle(m[0], m[1], m[2].clone().also { it[40] = (it[40] + 1).toByte() }, m[3], fin))
        refuse(y.entete + m[0] + m[1] + m[2] + m[3] + fin)
        refuse(colle(m[0], m[1], m[2], m[3], fin), "$s-p"); refuse(colle(m[0], m[1], m[2], m[3], fin), "20270203-040506-ab13-arriere-m")
    }

    @Test fun `la photo part avec la video`() {
        val c = Clips(dossier.root)
        c.ajouter("$s-p", b, photo = b)
        assertNotNull(c.photo("$s-p")); assertTrue(c.supprimer("$s-p")); assertTrue(noms().isEmpty())
    }
}

class SorteTest {
    @Test fun `le type de vehicule termine l'etiquette`() {
        assertEquals("vo", Cause.etiquette(setOf(Cause.MOUVEMENT, Cause.VEHICULE), true, setOf(Sorte.VOITURE)))
        assertEquals("pvct", Cause.etiquette(setOf(Cause.PERSONNE, Cause.VEHICULE), true, setOf(Sorte.MOTO, Sorte.CAMION)))
        assertEquals("a", Cause.etiquette(setOf(Cause.MOUVEMENT), true, setOf(Sorte.MOTO)))
        for (e in listOf("vo", "pvct", "pvbocstl", "v")) assertTrue(e, Clips.ID.matches("20270203-040506-ab12-arriere-$e"))
        for (e in listOf("o", "vz", "ov")) assertFalse(e, Clips.ID.matches("20270203-040506-ab12-arriere-$e"))
        assertEquals(2, Clips.interet("20270203-040506-ab12-arriere-vo"))
    }
    @Test fun `une hesitation passagere est ecartee`() {
        assertEquals(setOf(Sorte.VOITURE), Sorte.retenues(mapOf(Sorte.VOITURE to 9, Sorte.CAMION to 2)))
        assertEquals(setOf(Sorte.VOITURE, Sorte.MOTO), Sorte.retenues(mapOf(Sorte.VOITURE to 4, Sorte.MOTO to 3)))
        assertTrue(Sorte.retenues(emptyMap()).isEmpty())
    }
    @Test fun `chaque classe de vehicule a un type`() {
        for (k in 0..90) assertEquals("$k", Genre.lire(k) == Genre.VEHICULE, Sorte.lire(k) != null)
    }
}

class AccesTorTest {
    @Test fun `X25519 conforme a la RFC 7748 et a OpenSSL`() {
        fun h(t: String) = t.depuisHex()!!
        assertEquals("c3da55379de9c6908e94ea4df28d084f32eccf03491c71f754b4075577a28552", X25519.multiplier(
            h("a546e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449ac4"),
            h("e6db6867583030db3594c1a424b15f7c726624ec26b3353b10a903a6d0ab1c4c")).hex())
        assertEquals("8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a", X25519.publique(
            h("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")).hex())
        assertEquals("1c9fd88f45606d932a80c71824ae151d15d73e77de38e8e000852e614fae7019", X25519.publique(
            h("a546e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449ac4")).hex())
    }

    @Test fun `base32 comme Tor`() {
        assertEquals("MZXW6YTBOI", "foobar".toByteArray().base32())
        assertEquals(52, ByteArray(32).base32().length)
    }

    @Test fun `Tor n'est relance que si les cles changent`() {
        var n = 0; var garde = listOf<String>()
        val a = AccesTor(listOf("x:mauvaise"), { garde = it }) { n++ }
        assertTrue(a.cles().isEmpty())
        val k = "A".repeat(52); val k2 = "B".repeat(52)
        assertFalse(a.inscrire("t1", "court"))
        assertTrue(a.inscrire("t1", k)); assertEquals(1, n)
        // Meme telephone, nouvelle session : l'ancien identifiant disparait sans relance.
        assertTrue(a.inscrire("t2", k)); assertEquals(1, n); assertEquals(listOf("t2:$k"), garde)
        a.inscrire("t3", k2); assertEquals(2, n)
        assertFalse(a.retirer("t1"))
        assertTrue(a.retirer("t2")); assertEquals(3, n); assertEquals(listOf(k2), a.cles())
    }

    @Test fun `la reponse SOCKS est lue en entier, et un refus est signale`() {
        fun essai(vararg r: Int) = java.io.ByteArrayInputStream(ByteArray(r.size) { r[it].toByte() }).also {
            local.sentinelle.commun.Tor.relier(it, java.io.ByteArrayOutputStream(), "x.onion", 8443)
        }.available()
        assertEquals(1, essai(5, 0, 5, 0, 0, 1, 0, 0, 0, 0, 0, 0, 99))
        assertThrows(java.io.IOException::class.java) { essai(5, 0, 5, 4, 0, 1, 0, 0, 0, 0, 0, 0) }
        assertThrows(java.io.IOException::class.java) { essai(5, 0, 5) }
    }
}

class ServeurTest {
    @get:Rule val dossier = TemporaryFolder()

    class Faux(private val photo: ByteArray? = null, private val alertes: Alertes? = null) : Appareil {
        override val surveille get() = arme
        override val alimentation get() = 55 to true
        override val apiAndroid get() = 35
        @Volatile var arme = true; @Volatile var angle = 0; @Volatile var faces = listOf(Face.ARRIERE)
        val zones = java.util.concurrent.ConcurrentHashMap<Face, Zones>()
        @Volatile var paquet: Paquet? = null
        @Volatile var recu = 0
        override fun alertesEmbarquee() = paquet
        override fun adresseTor() = "a".repeat(56) + ".onion"
        override fun mettreAJour(apk: ByteArray): String? { recu = apk.size; return if (apk[0] == 'P'.code.toByte()) null else "fichier refuse" }
        @Volatile var voix = 0; @Volatile var dit = ""
        override fun parler(pcm: ByteArray) { voix += pcm.size }
        override fun message(nom: String): Boolean { dit = nom; return true }
        @Volatile var ecoute = Ecoute.DEFAUT
        override fun ecouter(ecoute: Ecoute) { this.ecoute = ecoute }
        @Volatile var durees = Durees.DEFAUT
        @Volatile var place = 0
        override fun reserver(go: Int) { place = go }
        override fun prolonger(durees: Durees) { this.durees = durees }
        @Volatile var coin = Coin.DEFAUT
        override fun horodater(coin: Coin) { this.coin = coin }
        @Volatile var tri = Tri.DEFAUT
        var vision = Vision.DEFAUT
        override fun voir(v: Vision) { vision = v }
        override fun trier(tri: Tri) { this.tri = tri }
        val voiles = java.util.concurrent.ConcurrentHashMap<Face, Voile>()
        override fun masquer(face: Face, v: Voile) { voiles[face] = v }
        val cadres = java.util.concurrent.ConcurrentHashMap<Face, Cadrage>()
        override fun cadrer(face: Face, c: Cadrage) { cadres[face] = c }
        @Volatile var visee: Pair<Face, Boolean>? = null
        override fun viser(face: Face, actif: Boolean) { visee = face to actif }
        val nettetes = java.util.concurrent.ConcurrentHashMap<Face, Nettete>()
        override fun focaliser(face: Face, n: Nettete) { nettetes[face] = n }
        override fun delimiter(face: Face, zones: Zones) { this.zones[face] = zones }
        override fun etatJson() = """{"version":"demo","arme":$arme,"disponibles":["arriere","zoom","avant"],"choisis":[${faces.joinToString(",") { "\"${it.code}\"" }}],"detectionSon":"${ecoute.detection.code}","sonVideo":${ecoute.son},"etatMicro":"actif","fond":-50,"pointe":-44,"seuil":-32,"dernierBruit":0,"avant":${durees.avant},"apres":${durees.apres},"coin":"${coin.code}","tri":"${tri.code}","vision":"${vision.code}","secteur":true,"cameras":[${faces.joinToString(",") { """{"face":"${it.code}","etat":"simulation","rotation":$angle,"zones":"${(zones[it] ?: Zones.TOUT).texte}","voile":"${(voiles[it] ?: Voile.AUCUN).texte}"}""" }}],"batterie":55,"temperature":29,"libre_go":48}"""
        override fun choisir(faces: List<Face>) { this.faces = faces }
        override fun image(face: Face) = if (arme && face in faces) photo else null
        override fun armer(actif: Boolean) { arme = actif }
        @Volatile var directs = java.util.concurrent.CopyOnWriteArrayList<Direct>(); @Volatile var avecSon = false
        override fun direct(face: Face, son: Boolean) = if (arme && face in faces) Direct(1000).also { avecSon = son; directs.add(it) } else null
        @Volatile var demandes = 0
        override fun enregistrer() { demandes++; alertes?.ajouter(Alertes.MOUVEMENT) }
        override fun tourner(face: Face) { angle = (angle + 90) % 360 }
    }

    private val journal = Alertes()
    private fun avecServeur(action: (Int, Coffre, Faux) -> Unit) {
        val c = Coffre.creer(PHRASE, 1000)
        val clips = Clips(dossier.root).apply { ajouter(ID, c.chiffrerClip(ID, ByteArray(100_000))) }
        val prise = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val a = Faux()
        val s = Serveur(prise, c, clips, a, alertes = journal) { if (it == "index.html") "accueil".toByteArray() else null }
        s.demarrer()
        try { action(prise.localPort, c, a) } finally { s.arreter() }
    }

    private fun brut(port: Int, requete: String) = Socket(InetAddress.getLoopbackAddress(), port).use {
        it.soTimeout = 5000
        it.getOutputStream().write(requete.toByteArray()); it.shutdownOutput()
        String(it.getInputStream().readBytes(), Charsets.ISO_8859_1)
    }
    private fun get(port: Int, chemin: String, cookie: String = "") = brut(port, "GET $chemin HTTP/1.1\r\nCookie: $cookie\r\n\r\n")
    private fun post(port: Int, chemin: String, corps: String = "", entete: String = "X-Sentinelle: 1") =
        brut(port, "POST $chemin HTTP/1.1\r\n$entete\r\nContent-Length: ${corps.length}\r\n\r\n$corps")

    @Test fun `la page est compressee si le navigateur l'accepte`() = avecServeur { p, _, _ ->
        fun corps(e: String) = brut(p, "GET / HTTP/1.1\r\n$e\r\n").let { it.substringBefore("\r\n\r\n") to it.substringAfter("\r\n\r\n").toByteArray(Charsets.ISO_8859_1) }
        val (t, o) = corps("Accept-Encoding: gzip, deflate, br\r\n")
        assertTrue("Content-Encoding: gzip" in t); assertEquals("accueil", String(java.util.zip.GZIPInputStream(o.inputStream()).readBytes()))
        val (u, q) = corps(""); assertFalse("Content-Encoding" in u); assertEquals("accueil", String(q))
    }
    @Test fun `rien de sensible sans session`() = avecServeur { p, _, a ->
        assertTrue(get(p, "/").startsWith("HTTP/1.1 200"))
        for (u in listOf("/api/etat", "/api/cle", "/api/image/avant", "/api/clips", "/api/clip/$ID", "/api/mini/$ID", "/api/miniature/x/1", "/api/direct/arriere", "/inconnu"))
            assertTrue(u, get(p, u, "sentinelle=${"0".repeat(64)}").startsWith("HTTP/1.1 401"))
        assertTrue(post(p, "/api/desarmer").startsWith("HTTP/1.1 401"))
        assertTrue(a.arme)
    }

    /** Lit un direct ouvert : entete HTTP, puis paquets precedes de leur taille. */
    private fun regarder(p: Int, cookie: String, chemin: String = "arriere", action: (java.io.DataInputStream) -> Unit) = Socket(InetAddress.getLoopbackAddress(), p).use { s ->
        s.soTimeout = 5000
        s.getOutputStream().write("GET /api/direct/$chemin HTTP/1.1\r\nCookie: $cookie\r\n\r\n".toByteArray())
        val e = java.io.DataInputStream(s.getInputStream().buffered())
        val t = StringBuilder(); while (!t.endsWith("\r\n\r\n")) t.append(e.read().toChar())
        assertTrue(t.toString(), t.startsWith("HTTP/1.1 200")); assertFalse("Content-Length" in t); assertTrue("Connection: close" in t)
        action(e)
    }
    private fun paquet(e: java.io.DataInputStream) = String(ByteArray(e.readInt()).also(e::readFully))

    @Test fun `le direct est envoye au fil de l'eau, et s'arrete si la liaison traine ou si le telephone est retire`() = avecServeur { p, c, a ->
        val cookie = post(p, "/api/connexion", Coffre.deriver(PHRASE, c.sel, c.iterations).copyOfRange(32, 64).hex()).lines().first { it.startsWith("Set-Cookie") }.substringAfter(": ").substringBefore(';')
        fun dernier(): Direct { val n = System.nanoTime(); while (a.directs.isEmpty()) { check(System.nanoTime() - n < 5e9); Thread.sleep(5) }; return a.directs.removeAt(0) }
        for (x in listOf("inconnu", "arriere/x", "arriere/son/x")) assertTrue(x, get(p, "/api/direct/$x", cookie).startsWith("HTTP/1.1 404"))
        assertTrue(get(p, "/api/direct/avant", cookie).startsWith("HTTP/1.1 503"))
        regarder(p, cookie, "arriere/son") { e ->
            val d = dernier(); assertTrue(a.avecSon)
            d.donner("entete".toByteArray()); assertEquals("entete", paquet(e))
            d.donner("image".toByteArray()); assertEquals("image", paquet(e))
            // La camera s'arrete : simple fin, sans accuser la liaison.
            d.fermer(); assertEquals(-1, e.read())
        }
        regarder(p, cookie) { e ->
            val d = dernier(); assertFalse(a.avecSon)
            assertFalse(d.donner(ByteArray(2000))); assertTrue(d.lent)
            assertEquals(0, e.readInt()); assertEquals(-1, e.read())
        }
        // Plus de quatre spectateurs : refus, puis une place se libere.
        val l = List(Direct.MAXIMUM) { Socket(InetAddress.getLoopbackAddress(), p).also { it.getOutputStream().write("GET /api/direct/arriere HTTP/1.1\r\nCookie: $cookie\r\n\r\n".toByteArray()) } }
        val d = List(l.size) { dernier() }
        assertTrue(get(p, "/api/direct/arriere", cookie).startsWith("HTTP/1.1 503"))
        d.forEach { it.fermer() }; l.forEach { it.getInputStream().readBytes(); it.close() }
        regarder(p, cookie) { e ->
            val x = dernier()
            post(p, "/api/deconnexion", "", "X-Sentinelle: 1\r\nCookie: $cookie")
            x.donner("a".toByteArray()); x.donner("b".toByteArray())
            // Au plus un paquet deja en route au moment du retrait.
            assertTrue(e.readBytes().size <= 5); assertTrue(x.ferme)
        }
    }

    @Test fun `un direct sans image rend la main`() {
        val d = Direct(10)
        assertEquals(null, d.prendre(30))
        assertTrue(d.donner(ByteArray(6))); assertTrue(d.donner(ByteArray(4)))
        assertEquals(6, d.prendre(0)!!.size); assertTrue(d.donner(ByteArray(6)))
        assertFalse(d.donner(ByteArray(1))); assertTrue(d.lent); assertEquals(null, d.prendre(1000)); assertFalse(d.donner(ByteArray(1)))
    }

    @Test fun `archiver protege un clip, et les reglages inconnus sont refuses`() = avecServeur { p, c, a ->
        val acces = Coffre.deriver(PHRASE, c.sel, c.iterations).copyOfRange(32, 64).hex()
        val cookie = post(p, "/api/connexion", acces).lines().first { it.startsWith("Set-Cookie") }.substringAfter(": ").substringBefore(';')
        fun demande(chemin: String, corps: String) = post(p, chemin, corps, "X-Sentinelle: 1\r\nCookie: $cookie")
        for (u in listOf("/api/archiver", "/api/desarchiver", "/api/coin", "/api/tri", "/api/vision", "/api/nettete/arriere")) {
            assertTrue(post(p, u, ID).startsWith("HTTP/1.1 401")); assertTrue(demande(u, "../x").startsWith("HTTP/1.1 400"))
        }
        assertTrue("\"archive\":false" in get(p, "/api/clips", cookie))
        assertTrue("\"faits\":1" in demande("/api/archiver", ID))
        assertTrue("\"supprimes\":0" in demande("/api/supprimer", ID))
        assertTrue("\"archive\":true" in get(p, "/api/clips", cookie))
        assertTrue("\"archives\":1" in get(p, "/api/etat", cookie))
        assertTrue("\"faits\":1" in demande("/api/desarchiver", ID))
        assertTrue("\"supprimes\":1" in demande("/api/supprimer", ID))
        demande("/api/nettete/zoom", "loin"); assertEquals(mapOf(Face.ZOOM to Nettete.LOIN), a.nettetes)
        demande("/api/vision", "faible"); assertEquals(Vision.FAIBLE, a.vision)
        demande("/api/tri", "utiles"); assertEquals(Tri.UTILES, a.tri)
        for (t in listOf("", "0", "-5", "3", "abc")) assertTrue(t, demande("/api/place", t).startsWith("HTTP/1.1 400"))
        assertTrue(demande("/api/place", "5").startsWith("HTTP/1.1 200")); assertEquals(5, a.place)
        demande("/api/coin", "haut-droite"); assertEquals(Coin.HAUT_DROITE, a.coin)
    }

    @Test fun `un telephone relie en invite un autre, et le journal garde tout`() = avecServeur { p, c, _ ->
        val acces = Coffre.deriver(PHRASE, c.sel, c.iterations).copyOfRange(32, 64).hex()
        fun cookie(r: String) = r.lines().first { it.startsWith("Set-Cookie") }.substringAfter(": ").substringBefore(';')
        assertTrue(post(p, "/api/connexion", "00".repeat(32)).startsWith("HTTP/1.1 401"))
        val premier = cookie(post(p, "/api/connexion", acces, "X-Sentinelle: 1\r\nX-Souvenir: application"))
        val passager = cookie(post(p, "/api/connexion", acces))
        val cle = ByteArray(32) { 5 }
        val i = Invitation("192.168.1.2:8443", ByteArray(32)); val corps = "${i.id},${i.sceller(cle)}"
        assertTrue(post(p, "/api/invitation", corps).startsWith("HTTP/1.1 401"))
        // Une session de navigateur non reconnue ne peut pas donner un acces durable.
        assertTrue(post(p, "/api/invitation", corps, "X-Sentinelle: 1\r\nCookie: $passager").startsWith("HTTP/1.1 403"))
        assertTrue(post(p, "/api/invitation", "x,y", "X-Sentinelle: 1\r\nCookie: $premier").startsWith("HTTP/1.1 400"))
        assertTrue(post(p, "/api/invitation", corps, "X-Sentinelle: 1\r\nCookie: $premier").startsWith("HTTP/1.1 200"))
        assertTrue(post(p, "/api/invite", "0".repeat(64)).startsWith("HTTP/1.1 404"))
        val r = post(p, "/api/invite", i.id)
        assertArrayEquals(cle, i.ouvrir(r.substringAfter("\"scelle\":\"").substringBefore('"')))
        val second = cookie(r); assertNotEquals(premier, second)
        assertTrue(get(p, "/api/etat", second).startsWith("HTTP/1.1 200"))
        assertTrue(post(p, "/api/invite", i.id).startsWith("HTTP/1.1 404"))
        assertTrue("\"prise\":true" in post(p, "/api/invitation/etat", i.id, "X-Sentinelle: 1\r\nCookie: $premier"))
        assertTrue(get(p, "/api/connexions").startsWith("HTTP/1.1 401"))
        get(p, "/api/etat", "sentinelle=${"0".repeat(64)}")
        val j = get(p, "/api/connexions", second)
        for (x in listOf("phrase", "phrase-refusee", "qr", "qr-refuse", "inconnu")) assertTrue(x, "\"acces\":\"$x\"" in j)
        for (c in listOf("desarmer", "desarmer", "armer")) post(p, "/api/$c", "", "X-Sentinelle: 1\r\nCookie: $second\r\nUser-Agent: Dalvik/2.1.0 (Linux; U; Android 16; Pixel 10 Pro Build/X)")
        val k = get(p, "/api/connexions", second); val qui = "\"telephone\":\"${Coffre.sha256(second.substringAfter('=').toByteArray()).hex().take(16)}\",\"modele\":\"Pixel 10 Pro\""
        assertEquals(1, Regex("\"desactive\"").findAll(k).count()); assertTrue(k, Regex(Regex.escape(qui)).findAll(k).count() >= 1)
        for (secret in listOf(acces, i.id, premier.substringAfter('='), "0".repeat(64))) assertFalse(secret in j)
        // Retirer le premier telephone ne coupe pas le second.
        val id = Coffre.sha256(premier.substringAfter('=').toByteArray()).hex().take(16)
        assertTrue(post(p, "/api/revoquer", id, "X-Sentinelle: 1\r\nCookie: $second").startsWith("HTTP/1.1 200"))
        assertTrue(get(p, "/api/etat", premier).startsWith("HTTP/1.1 401")); assertTrue(get(p, "/api/etat", second).startsWith("HTTP/1.1 200"))
    }

    @Test fun `un telephone retire ne revient pas par sa propre invitation`() = avecServeur { p, c, _ ->
        val acces = Coffre.deriver(PHRASE, c.sel, c.iterations).copyOfRange(32, 64).hex()
        fun cookie(r: String) = r.lines().first { it.startsWith("Set-Cookie") }.substringAfter(": ").substringBefore(';')
        fun id(k: String) = Coffre.sha256(k.substringAfter('=').toByteArray()).hex().take(16)
        fun avec(k: String) = "X-Sentinelle: 1\r\nCookie: $k"
        fun entrer() = cookie(post(p, "/api/connexion", acces, "X-Sentinelle: 1\r\nX-Souvenir: application"))
        fun inviter(k: String) = Invitation("192.168.1.2:8443", ByteArray(32)).also {
            assertTrue(post(p, "/api/invitation", "${it.id},${it.sceller(ByteArray(32))}", avec(k)).startsWith("HTTP/1.1 200")) }
        val maitre = entrer(); val invite = entrer()
        // Un premier complice entre avant le retrait : il reste visible, avec le nom de celui qui l'a invite.
        val complice = cookie(post(p, "/api/invite", inviter(invite).id))
        assertTrue("\"parrain\":\"${id(invite)}\"" in get(p, "/api/appareils", maitre))
        val attente = inviter(invite); val autre = inviter(maitre)
        assertTrue(post(p, "/api/revoquer", id(invite), avec(maitre)).startsWith("HTTP/1.1 200"))
        assertTrue(post(p, "/api/invite", attente.id).startsWith("HTTP/1.1 404"))
        // L'invitation du proprietaire reste valable.
        assertTrue(post(p, "/api/invite", autre.id).startsWith("HTTP/1.1 200"))
        // Deconnecte, le complice garde ses alertes : il doit rester visible et pouvoir etre retire.
        val dernier = inviter(complice)
        assertTrue(post(p, "/api/deconnexion", "", avec(complice)).startsWith("HTTP/1.1 200"))
        assertTrue(post(p, "/api/invite", dernier.id).startsWith("HTTP/1.1 404"))
        assertTrue("{\"id\":\"${id(complice)}\",\"deconnecte\":true}" in get(p, "/api/appareils", maitre))
        assertTrue(post(p, "/api/revoquer", id(complice), avec(maitre)).startsWith("HTTP/1.1 200"))
        assertFalse(id(complice) in get(p, "/api/appareils", maitre))
        assertTrue(get(p, "/api/traces/$ID").startsWith("HTTP/1.1 401")); assertTrue(get(p, "/api/traces/$ID", maitre).startsWith("HTTP/1.1 404"))
    }

    @Test fun `un telephone en consultation regarde sans rien changer`() = avecServeur { p, c, a ->
        val acces = Coffre.deriver(PHRASE, c.sel, c.iterations).copyOfRange(32, 64).hex()
        fun cookie(r: String) = r.lines().first { it.startsWith("Set-Cookie") }.substringAfter(": ").substringBefore(';')
        fun id(k: String) = Coffre.sha256(k.substringAfter('=').toByteArray()).hex().take(16)
        fun demande(k: String, u: String, corps: String = "", plus: String = "") = post(p, u, corps, "X-Sentinelle: 1\r\nCookie: $k$plus")
        fun code(r: String) = r.substringAfter(' ').take(3)
        fun entrer() = cookie(post(p, "/api/connexion", acces, "X-Sentinelle: 1\r\nX-Souvenir: application"))
        val maitre = entrer(); val invite = entrer()
        val alertes = demande(invite, "/api/jumeler").substringAfter("jeton\":\"").substringBefore('"')
        fun ecoute() = brut(p, "GET /api/alertes/x/0 HTTP/1.1\r\nX-Alertes: $alertes\r\n\r\n")
        assertTrue("\"consultation\":false" in ecoute())
        // Invitation deposee avant la limitation : elle donnerait un acces complet.
        val attente = Invitation("192.168.1.2:8443", ByteArray(32)).also { assertEquals("200", code(demande(invite, "/api/invitation", "${it.id},${it.sceller(ByteArray(32))}"))) }
        for (x in listOf("", id(invite), "${id(invite)},autre", "0123456789abcdef,consultation", "${id(maitre)},consultation")) assertEquals(x, "400", code(demande(maitre, "/api/droits", x)))
        assertEquals("200", code(demande(maitre, "/api/droits", "${id(invite)},consultation")))
        assertEquals("404", code(post(p, "/api/invite", attente.id)))

        a.arme = true
        // Toutes les commandes du serveur, sauf celles qui sont permises.
        val permises = setOf("/api/reprise", "/api/tor", "/api/deconnexion")
        val source = java.io.File("src/main/java/local/sentinelle/camera/coeur/Serveur.kt").readText().substringAfter("if (r.methode == \"POST\") {\n            // Liste").substringBefore("return json(etat(r))")
        val commandes = Regex("\"(/api/[a-z/]+)\"(?=[^\\n]*->)").findAll(source).map { it.groupValues[1] }.toSet()
        assertTrue("$commandes", commandes.size > 25 && "/api/desarmer" in commandes && "/api/maj" in commandes)
        for (u in commandes - permises) assertEquals(u, "403", code(demande(invite, u, "x")))
        assertTrue(a.arme); assertTrue(ID in get(p, "/api/clips", invite))
        assertEquals("403", code(demande(invite, "/api/droits", "${id(invite)},complet"))); assertEquals("403", code(demande(invite, "/api/revoquer", id(maitre))))
        assertEquals("200", code(demande(invite, "/api/reprise")))
        for (u in listOf("/api/etat", "/api/appareils", "/api/clip/$ID", "/api/cle")) assertEquals(u, "200", code(get(p, u, invite)))
        assertTrue("\"consultation\":true" in get(p, "/api/etat", invite)); assertTrue("\"consultation\":false" in get(p, "/api/etat", maitre)); assertTrue("\"consultation\":true" in ecoute())
        // Un gros envoi est refuse avant d'etre recu.
        assertFalse(demande(invite, "/api/maj", "x".repeat(5000)).startsWith("HTTP/1.1 200"))

        assertEquals("200", code(demande(maitre, "/api/droits", "${id(invite)},complet"))); assertEquals("200", code(demande(invite, "/api/desarmer"))); assertFalse(a.arme)
        demande(maitre, "/api/droits", "${id(invite)},consultation")
        // Il peut toujours se retirer lui-meme.
        assertEquals("200", code(demande(invite, "/api/revoquer", id(invite)))); assertEquals("401", code(get(p, "/api/etat", invite)))
    }

    @Test fun `un appareil ne peut pas occuper tout le serveur, et la place se libere`() = avecServeur { p, _, _ ->
        val prises = List(Serveur.PAR_ADRESSE) { Socket(InetAddress.getLoopbackAddress(), p) }
        Thread.sleep(300)
        Socket(InetAddress.getLoopbackAddress(), p).use { it.soTimeout = 2000; assertEquals(-1, it.getInputStream().read()) }
        prises.forEach { it.close() }
        Thread.sleep(300)
        assertTrue(get(p, "/").startsWith("HTTP/1.1 200"))
    }

    @Test fun `une cle Tor exige un telephone reconnu et se revoque avec lui`() = avecServeur { p, c, _ ->
        val k = "C".repeat(52)
        val acces = Coffre.deriver(PHRASE, c.sel, c.iterations).copyOfRange(32, 64).hex()
        fun session(e: String) = post(p, "/api/connexion", acces, "X-Sentinelle: 1$e").lines().first { it.startsWith("Set-Cookie") }.substringAfter(": ").substringBefore(';')
        fun demande(chemin: String, corps: String, cookie: String, plus: String = "") = post(p, chemin, corps, "X-Sentinelle: 1\r\nCookie: $cookie$plus")
        assertTrue(post(p, "/api/tor", k).startsWith("HTTP/1.1 401"))
        assertTrue(demande("/api/tor", k, session("")).startsWith("HTTP/1.1 403"))
        val tel = session("\r\nX-Souvenir: application"); val autre = session("\r\nX-Souvenir: navigateur")
        assertTrue(demande("/api/tor", "$k\n", tel).startsWith("HTTP/1.1 400"))
        // Jumelage fait depuis une autre session : il suit desormais ce telephone.
        val alertes = demande("/api/jumeler", "", autre).substringAfter("jeton\":\"").substringBefore('"')
        assertTrue(".onion" in demande("/api/tor", k, tel, "\r\nX-Alertes: $alertes"))
        fun ecoute() = brut(p, "GET /api/alertes/x/0 HTTP/1.1\r\nX-Alertes: $alertes\r\n\r\n")
        assertTrue(ecoute().startsWith("HTTP/1.1 200"))
        // Deconnecte de la page, il reste dans la liste et reste revocable.
        demande("/api/deconnexion", "", tel)
        assertTrue("\"deconnecte\":true" in get(p, "/api/appareils", autre))
        val id = Coffre.sha256(tel.substringAfter('=').toByteArray()).hex().take(16)
        assertTrue(demande("/api/revoquer", id, autre).startsWith("HTTP/1.1 200"))
        assertTrue(ecoute().startsWith("HTTP/1.1 401"))
        assertFalse("deconnecte" in get(p, "/api/appareils", autre))
        assertTrue(demande("/api/revoquer", id, autre).startsWith("HTTP/1.1 400"))
    }

    @Test fun `la connexion donne acces et protege le cookie`() = avecServeur { p, c, a ->
        val acces = Coffre.deriver(PHRASE, c.sel, c.iterations).copyOfRange(32, 64).hex()
        assertTrue(post(p, "/api/connexion", acces, "X-Autre: 1").startsWith("HTTP/1.1 403"))
        val r = post(p, "/api/connexion", acces)
        assertTrue(r.startsWith("HTTP/1.1 200"))
        val ligne = r.lines().first { it.startsWith("Set-Cookie") }
        for (o in listOf("HttpOnly", "Secure", "SameSite=Strict")) assertTrue(o in ligne)
        val cookie = ligne.substringAfter(": ").substringBefore(';')
        assertTrue(ID in get(p, "/api/clips", cookie))
        assertTrue(get(p, "/api/clip/$ID", cookie).length > 100_000)
        // Reprise d'un envoi coupe : la fin du fichier, a l'octet pres.
        fun corps(plage: String) = brut(p, "GET /api/clip/$ID HTTP/1.1\r\nCookie: $cookie\r\n$plage\r\n").let { it.substringBefore("\r\n\r\n") to it.substringAfter("\r\n\r\n") }
        val (_, entier) = corps(""); val (tete, fin) = corps("Range: bytes=1000-\r\n")
        assertTrue(tete, tete.startsWith("HTTP/1.1 206") && "Content-Range: bytes 1000-" in tete); assertEquals(entier.drop(1000), fin)
        val (t2, bout) = corps("Range: bytes=-500\r\n"); assertTrue(t2, t2.startsWith("HTTP/1.1 206")); assertEquals(entier.takeLast(500), bout)
        assertEquals(entier, corps("Range: bytes=-9999999\r\n").second)
        for (x in listOf("bytes=0-", "bytes=999999999-", "bytes=5-9", "x")) assertTrue(x, corps("Range: $x\r\n").first.startsWith("HTTP/1.1 200"))
        assertTrue(get(p, "/api/clip/../reglages", cookie).startsWith("HTTP/1.1 404"))
        assertTrue(get(p, "/api/alertes/x/0", cookie).startsWith("HTTP/1.1 401"))
        assertTrue(post(p, "/api/jumeler").startsWith("HTTP/1.1 401"))
        val jeton = post(p, "/api/jumeler", entete = "X-Sentinelle: 1\r\nCookie: $cookie").substringAfter("jeton\":\"").substringBefore('"')
        assertEquals(64, jeton.length)
        assertTrue(brut(p, "GET /api/alertes/x/0 HTTP/1.1\r\nX-Alertes: $jeton\r\n\r\n").let { it.startsWith("HTTP/1.1 200") && "\"android\":35" in it })
        assertTrue(brut(p, "GET /api/miniature/x/1 HTTP/1.1\r\nX-Alertes: $jeton\r\n\r\n").startsWith("HTTP/1.1 401"))
        val n = journal.ajouter(Alertes.MOUVEMENT) { "photo".toByteArray() }
        assertTrue(get(p, "/api/miniature/${journal.instance}/$n", cookie).endsWith("photo"))
        for (u in listOf("x/$n", "${journal.instance}/99", "${journal.instance}")) assertTrue(get(p, "/api/miniature/$u", cookie).startsWith("HTTP/1.1 404"))
        assertTrue(brut(p, "GET /api/image/avant HTTP/1.1\r\nX-Alertes: $jeton\r\n\r\n").startsWith("HTTP/1.1 401"))
        assertTrue(post(p, "/api/enregistrer").startsWith("HTTP/1.1 401"))
        assertEquals(0, a.demandes)
        assertTrue(post(p, "/api/enregistrer", entete = "X-Sentinelle: 1\r\nCookie: $cookie").startsWith("HTTP/1.1 200"))
        assertEquals(1, a.demandes)
        val auth = "X-Sentinelle: 1\r\nCookie: $cookie"
        assertTrue(post(p, "/api/supprimer", ID).startsWith("HTTP/1.1 401"))
        assertTrue(post(p, "/api/supprimer", "../reglages", auth).startsWith("HTTP/1.1 400"))
        assertTrue(ID in get(p, "/api/clips", cookie))
        assertTrue("\"supprimes\":1" in post(p, "/api/supprimer", ID, auth))
        assertFalse(ID in get(p, "/api/clips", cookie))
        assertTrue(post(p, "/api/zones/avant", "0".repeat(192), auth).startsWith("HTTP/1.1 400"))
        assertTrue(post(p, "/api/voile/avant", "2".repeat(192), auth).startsWith("HTTP/1.1 400")); assertTrue(post(p, "/api/voile/avant", "0".repeat(192)).startsWith("HTTP/1.1 401"))
        assertTrue(post(p, "/api/voile/avant", "1" + "0".repeat(191), auth).startsWith("HTTP/1.1 200")); assertEquals('1', a.voiles[Face.AVANT]!!.texte[0])
        assertTrue(post(p, "/api/cadrage/avant", "100,200,500").startsWith("HTTP/1.1 401")); assertTrue(post(p, "/api/cadrage/avant", "600,0,500", auth).startsWith("HTTP/1.1 400"))
        assertTrue(post(p, "/api/cadrage/avant", "100,200,500", auth).startsWith("HTTP/1.1 200")); assertEquals(Cadrage(100, 200, 500), a.cadres[Face.AVANT])
        assertTrue(post(p, "/api/viser/zoom", "1").startsWith("HTTP/1.1 401")); assertTrue(post(p, "/api/viser/zoom", "2", auth).startsWith("HTTP/1.1 400")); assertNull(a.visee)
        assertTrue(post(p, "/api/viser/zoom", "1", auth).startsWith("HTTP/1.1 200")); assertEquals(Face.ZOOM to true, a.visee)
        assertTrue(post(p, "/api/zones/avant", "01".repeat(96), auth).startsWith("HTTP/1.1 200"))
        assertEquals(Zones.lire("01".repeat(96))!!.texte, a.zones[Face.AVANT]!!.texte)
        for (t in listOf("", "4", "0,5", "5,7", "61,5", "-5,5", "5,5,5", "a,b"))
            assertTrue(t, post(p, "/api/durees", t, auth).startsWith("HTTP/1.1 400"))
        assertTrue(post(p, "/api/durees", "10,30", auth).startsWith("HTTP/1.1 200"))
        assertEquals(Durees(10, 30), a.durees)
        assertTrue(get(p, "/alertes.apk").startsWith("HTTP/1.1 404"))
        val f = java.io.File.createTempFile("alertes", ".apk").apply { deleteOnExit(); writeText("contenu-apk") }
        a.paquet = Paquet(f, 4, "0.4.0", "ab")
        assertTrue(get(p, "/alertes.apk").endsWith("contenu-apk"))
        assertTrue("\"code\":4" in get(p, "/api/version"))
        for (t in listOf("", "fort,1", "moyenne", "moyenne,2", "moyenne,1,1"))
            assertTrue(t, post(p, "/api/micro", t, auth).startsWith("HTTP/1.1 400"))
        for (t in listOf("coupe,0", "coupe,1", "forte,0", "faible,1")) {
            assertTrue(post(p, "/api/micro", t, auth).startsWith("HTTP/1.1 200"))
            assertEquals(t, a.ecoute.texte)
            assertEquals(t != "coupe,0", a.ecoute.active)
        }
        assertTrue(post(p, "/api/parler", "x").startsWith("HTTP/1.1 401"))
        assertTrue(post(p, "/api/parler", "x".repeat(8000), auth).startsWith("HTTP/1.1 200"))
        assertEquals(8000, a.voix)
        assertTrue(post(p, "/api/message", "../web/app", auth).startsWith("HTTP/1.1 400"))
        assertTrue(post(p, "/api/message", "police", auth).startsWith("HTTP/1.1 200"))
        assertEquals("police", a.dit)
        assertTrue(post(p, "/api/maj", "P").startsWith("HTTP/1.1 401"))
        assertTrue(post(p, "/api/maj", "P".repeat(500_000), auth).startsWith("HTTP/1.1 200"))
        assertEquals(500_000, a.recu)
        assertTrue(post(p, "/api/maj", "non", auth).startsWith("HTTP/1.1 400"))
        // Un envoi lent occupe la seule place ; elle se libere quand il s'arrete.
        val lent = Socket("127.0.0.1", p).apply { soTimeout = 5_000 }; lent.getOutputStream().write("POST /api/maj HTTP/1.1\r\nHost: x\r\n$auth\r\nContent-Length: 500000\r\n\r\nP".toByteArray()); lent.getOutputStream().flush(); Thread.sleep(500)
        val autre = Socket("127.0.0.1", p).apply { soTimeout = 5_000 }; autre.getOutputStream().write("POST /api/maj HTTP/1.1\r\nHost: x\r\n$auth\r\nContent-Length: 500000\r\n\r\n".toByteArray()); autre.getOutputStream().flush()
        assertTrue(autre.getInputStream().bufferedReader().readLine().startsWith("HTTP/1.1 503")); autre.close(); lent.close(); Thread.sleep(500)
        assertTrue(post(p, "/api/maj", "P".repeat(500_000), auth).startsWith("HTTP/1.1 200"))
        for (t in listOf("", "autre", "arriere,arriere", "arriere,", "arriere,zoom,avant"))
            assertTrue(t, post(p, "/api/capteurs", t, auth).startsWith("HTTP/1.1 400"))
        assertTrue(post(p, "/api/capteurs", "zoom,arriere", auth).startsWith("HTTP/1.1 200"))
        assertEquals(listOf(Face.ARRIERE, Face.ZOOM), a.faces)
        assertTrue(post(p, "/api/desarmer", entete = "X-Sentinelle: 1\r\nCookie: $cookie").startsWith("HTTP/1.1 200"))
        assertFalse(a.arme)
    }

    @Test fun `un telephone reconnu se revoque avec ses alertes`() = avecServeur { p, c, _ ->
        val acces = Coffre.deriver(PHRASE, c.sel, c.iterations).copyOfRange(32, 64).hex()
        fun cookie(r: String) = r.lines().first { it.startsWith("Set-Cookie") }.substringAfter(": ").substringBefore(';')
        assertFalse("Set-Cookie" in post(p, "/api/connexion", "00".repeat(32), "X-Sentinelle: 1\r\nX-Souvenir: application"))
        val rep = post(p, "/api/connexion", acces, "X-Sentinelle: 1\r\nX-Souvenir: application")
        assertTrue("Max-Age=34560000" in rep)
        val perdu = cookie(rep)
        val court = cookie(post(p, "/api/connexion", acces))
        fun avec(k: String) = "X-Sentinelle: 1\r\nCookie: $k"
        assertTrue("Max-Age=34560000" in post(p, "/api/reprise", entete = avec(perdu)))
        assertFalse("Set-Cookie" in post(p, "/api/reprise", entete = avec(court)))
        assertTrue(post(p, "/api/reprise").startsWith("HTTP/1.1 401"))
        assertTrue(get(p, "/api/appareils").startsWith("HTTP/1.1 401"))
        assertTrue(post(p, "/api/revoquer", "x").startsWith("HTTP/1.1 401"))
        val jeton = post(p, "/api/jumeler", entete = avec(perdu)).substringAfter("jeton\":\"").substringBefore('"')
        val alerte = "GET /api/alertes/x/0 HTTP/1.1\r\nX-Alertes: $jeton\r\n\r\n"
        assertTrue(brut(p, alerte).startsWith("HTTP/1.1 200"))
        assertTrue("\"actuel\":true" in get(p, "/api/appareils", perdu))
        val liste = get(p, "/api/appareils", court)
        assertTrue("\"actuel\":false" in liste)
        assertFalse(perdu.substringAfter('=') in liste)
        assertTrue(post(p, "/api/revoquer", "autre", avec(court)).startsWith("HTTP/1.1 400"))
        assertTrue(post(p, "/api/revoquer", liste.substringAfter("\"id\":\"").substringBefore('"'), avec(court)).startsWith("HTTP/1.1 200"))
        assertTrue(get(p, "/api/etat", perdu).startsWith("HTTP/1.1 401"))
        assertTrue(get(p, "/api/cle", perdu).startsWith("HTTP/1.1 401"))
        assertTrue(brut(p, alerte).startsWith("HTTP/1.1 401"))
        assertTrue(get(p, "/api/etat", court).startsWith("HTTP/1.1 200"))
    }

    @Test fun `les essais repetes sont bloques`() = avecServeur { p, _, _ ->
        repeat(4) { assertTrue(post(p, "/api/connexion", "00".repeat(32)).startsWith("HTTP/1.1 401")) }
        assertTrue(post(p, "/api/connexion", "00".repeat(32)).startsWith("HTTP/1.1 429"))
    }

    @Test fun `les requetes malformees sont refusees`() = avecServeur { p, _, _ ->
        for (r in listOf("n'importe quoi\r\n\r\n", "GET /${"a".repeat(9000)} HTTP/1.1\r\n\r\n",
            "POST / HTTP/1.1\r\nContent-Length: 999999999\r\n\r\n", "POST / HTTP/1.1\r\nContent-Length: -1\r\n\r\n",
            "POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n", "GET / HTTP/1.1\r\n" + "A: b\r\n".repeat(1) + "sansdeuxpoints\r\n\r\n")) {
            val rep = try { brut(p, r) } catch (_: java.io.IOException) { "coupe" }
            assertTrue(r.take(40), rep == "coupe" || rep.startsWith("HTTP/1.1 400"))
        }
        assertTrue(get(p, "/").startsWith("HTTP/1.1 200"))
    }

    @Test fun `seules les adresses privees passent`() {
        for (a in listOf("127.0.0.1", "192.168.1.5", "10.0.0.2", "172.20.0.1", "100.64.0.1", "100.127.9.9", "fe80::1", "fd00::1")) assertTrue(a, Serveur.adressePrivee(InetAddress.getByName(a)))
        for (a in listOf("8.8.8.8", "172.32.0.1", "100.63.0.1", "100.128.0.1", "2001:db8::1")) assertFalse(a, Serveur.adressePrivee(InetAddress.getByName(a)))
    }

    /** Essai manuel de la page sur le PC : actif seulement si SENTINELLE_DEV donne la duree en secondes. */
    @Test fun `demonstration locale`() {
        val duree = System.getenv("SENTINELLE_DEV")?.toLongOrNull() ?: return
        val c = Coffre.creer("demonstration-locale")
        val video = File("build/demo.mp4").takeIf { it.isFile }?.readBytes() ?: ByteArray(1000)
        val photo = File("build/demo.jpg").takeIf { it.isFile }?.readBytes()
        val clips = Clips(dossier.root)
        val jour = java.text.SimpleDateFormat("yyyyMMdd").format(java.util.Date())
        for (id in listOf(ID, "20261227-220000-cd34-avant", "20261227-230000-ef56-arriere-bruit", "$jour-081502-aa01-arriere-p", "$jour-093011-aa02-zoom-vbo", "$jour-093512-aa06-arriere-pvct", "$jour-094500-aa04-avant-a", "$jour-095000-aa05-avant-mixte", "$jour-101244-aa03-arriere-demande"))
            clips.ajouter(id, c.chiffrerClip(id, video), photo?.takeIf { id.count { x -> x == '-' } == 4 }?.let { c.chiffrerMini(id, it) },
                photo = photo?.takeIf { "aa0" in id }?.let { c.chiffrerPhoto(id, it) })
        clips.archiver(ID)
        val magasin = File("build/demo.p12")
        val prise = if (!magasin.isFile) ServerSocket(8099, 50, InetAddress.getLoopbackAddress()) else {
            val m = java.security.KeyStore.getInstance("PKCS12").apply { magasin.inputStream().use { load(it, "demonstration".toCharArray()) } }
            val k = javax.net.ssl.KeyManagerFactory.getInstance("PKIX").apply { init(m, "demonstration".toCharArray()) }
            javax.net.ssl.SSLContext.getInstance("TLS").apply { init(k.keyManagers, null, null) }
                .serverSocketFactory.createServerSocket(8099, 50, InetAddress.getLoopbackAddress())
        }
        val alertes = Alertes()
        val faux = Faux(photo, alertes)
        val s = Serveur(prise, c, clips, faux, Sessions(), alertes) {
            File("src/main/assets/web/$it").takeIf(File::isFile)?.readBytes()
        }
        s.demarrer()
        // Une alerte, dont la video n'arrive que quelques secondes plus tard.
        val souche = java.text.SimpleDateFormat("yyyyMMdd-HHmmss").format(java.util.Date()) + "-abcd-arriere"
        val n = alertes.ajouter(Alertes.MOUVEMENT, "personne", null, souche) { photo }
        File("build/demo-alerte.txt").writeText("#alerte/${alertes.instance}/$n/${System.currentTimeMillis()}/personne/$souche")
        val fin = System.nanoTime() + duree * 1_000_000_000
        while (!File("build/demo-video").delete() && System.nanoTime() < fin) Thread.sleep(200)
        "$souche-p".let { clips.ajouter(it, c.chiffrerClip(it, video), null, photo = photo?.let { p -> c.chiffrerPhoto(it, p) }) }
        Thread.sleep(maxOf(0, (fin - System.nanoTime()) / 1_000_000)); s.arreter()
    }
}

class ReglagesHonnetesTest {
    @Test fun `le son coupe ne signale rien, meme sature, et le fond reste suivi`() {
        val d = DetecteurSon(); repeat(60) { assertFalse(d.analyser(-50f, null)) }
        repeat(30) { assertFalse(d.analyser(-1f, null, 0f)) }; assertTrue(d.fond > -50f)
        repeat(400) { d.analyser(-50f, null) }; assertFalse(d.analyser(-50f, 20f)); assertTrue(d.analyser(-10f, 20f, 0f))
    }
    @Test fun `la limite de charge n'est dite active que si la commande est acceptee`() {
        assertEquals(Charge.ACTIVE, Charge.lire("1:1000", "1:1000", 1100)); assertEquals(Charge.ECHEC, Charge.lire("1:1000", "0:1000", 1100))
        assertEquals(Charge.NON_CONFIRMEE, Charge.lire("1:1000", null, 1100)); assertEquals(Charge.NON_CONFIRMEE, Charge.lire("1:5000", "1:1000", 5000))
        assertEquals(Charge.ABSENTE, Charge.lire(null, "1:1000", 1100)); assertEquals(Charge.ABSENTE, Charge.lire("1:1000", "1:1000", 5000))
    }
}
