package local.sentinelle.camera.coeur

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AppairageTest {
    @get:Rule val dossier = TemporaryFolder()
    private val empreinte = ByteArray(32) { it.toByte() }
    private val cle = ByteArray(32) { (it * 7).toByte() }
    private val onion = "a".repeat(56) + ".onion"
    private fun invitation(tor: Boolean) = Invitation("192.168.1.20:8443", empreinte, torAdresse = if (tor) onion else "", torPrive = if (tor) ByteArray(32) { 9 } else null)

    @Test fun `le QR code transmet tout, avec ou sans Tor`() {
        for (tor in listOf(false, true)) {
            val i = invitation(tor); val l = Invitation.lire(i.texte())!!
            assertEquals(i.adresse, l.adresse); assertArrayEquals(empreinte, l.empreinte); assertEquals(i.id, l.id)
            assertEquals(i.torAdresse, l.torAdresse); assertArrayEquals(i.torPrive, l.torPrive)
            assertArrayEquals(cle, l.ouvrir(i.sceller(cle)))
            assertTrue(i.texte().length < 400)
        }
    }

    @Test fun `un autre secret n'ouvre rien`() {
        val a = invitation(false); val b = invitation(false)
        assertNotEquals(a.id, b.id)
        assertThrows(Exception::class.java) { b.ouvrir(a.sceller(cle)) }
        // Ce que recoit la camera ne contient ni le secret, ni la cle.
        val recu = a.id + a.sceller(cle)
        assertFalse(a.secret.hex() in recu); assertFalse(cle.hex() in recu)
    }

    @Test fun `les QR codes etrangers ou abimes sont refuses`() {
        val t = invitation(true).texte()
        for (x in listOf("", "https://exemple.fr", "SENTINELLE1:", "SENTINELLE1:!!!", "SENTINELLE1:AAAA", t.dropLast(5), t + "AAAA", "SENTINELLE2:" + t.substringAfter(':'), "SENTINELLE1:" + "A".repeat(5000)))
            assertNull(x.take(30), Invitation.lire(x))
    }

    @Test fun `le QR code de la camera passe aussi par Tor, avec une cle retiree s'il ne sert pas`() {
        val tor = AccesTor(); var t = 1_000L
        val v = Invitations({ t }) { tor.retirer(Invitations.provisoire(it)) }
        val a = v.creer("192.168.1.20:8443", empreinte, cle, tor) { onion }
        val lu = Invitation.lire(a.texte())!!
        // La cle privee du QR code correspond a la cle publique admise par Tor et rendue a l'acceptation.
        val publique = X25519.publique(lu.torPrive!!).base32()
        assertEquals(onion, lu.torAdresse); assertEquals(listOf(publique), tor.cles())
        val p = v.prendre(lu.id)!!
        assertEquals(publique, p.tor); assertNull(p.auteur); assertArrayEquals(cle, lu.ouvrir(p.scelle))
        // Prise : le telephone garde son acces. Annulee ou expiree : la cle disparait.
        v.retirer(lu.id); assertEquals(1, tor.cles().size)
        tor.inscrire("telephone", p.tor!!); assertEquals(listOf("telephone"), tor.telephones())
        v.retirer(v.creer("192.168.1.20:8443", empreinte, cle, tor) { onion }.id)
        v.creer("192.168.1.20:8443", empreinte, cle, tor) { onion }; assertEquals(2, tor.cles().size)
        t += Invitations.DUREE; v.purger(); assertEquals(listOf(publique), tor.cles())
        // Adresse cachee pas encore prete : le code reste utilisable sur le Wi-Fi.
        val d = v.creer("192.168.1.20:8443", empreinte, cle, tor) { null }
        assertNull(d.torPrive); assertNotNull(v.prendre(d.id))
    }

    @Test fun `une invitation sert une fois et expire`() {
        var t = 1_000L; val oubliees = ArrayList<String>()
        val v = Invitations({ t }) { oubliees.add(it) }
        fun deposer() = invitation(false).let { assertTrue(v.deposer(it.id, it.sceller(cle))); it }
        val a = deposer()
        assertFalse(v.prise(a.id)); assertNotNull(v.prendre(a.id)); assertTrue(v.prise(a.id))
        assertNull(v.prendre(a.id)); assertFalse("rejouee", v.deposer(a.id, a.sceller(cle)))
        val b = deposer(); t += Invitations.DUREE
        assertNull(v.prendre(b.id)); assertEquals(listOf(b.id), oubliees)
        val c = deposer(); v.retirer(c.id); assertNull(v.prendre(c.id))
        // Horloge reculee : une invitation ne doit pas vivre plus longtemps.
        val d = deposer(); t -= 1; assertNull(v.prendre(d.id))
        assertFalse(v.deposer("x", a.sceller(cle))); assertFalse(v.deposer(invitation(false).id, "00")); assertFalse(v.deposer(invitation(false).id, a.sceller(cle), "cle,fausse"))
        val quatre = List(4) { deposer() }; assertNull(v.prendre(quatre[0].id)); assertNotNull(v.prendre(quatre[3].id))
    }

    @Test fun `le journal regroupe les rafales et survit a un redemarrage`() {
        var t = 1_000_000L; val f = File(dossier.root, "j.txt")
        val j = Journal(f) { t }
        j.noter(Journal.Acces.PHRASE, "192.168.1.5", "abcd")
        repeat(500) { t += 100; j.noter(Journal.Acces.INCONNU, "tor") }
        t += Journal.REGROUPER + 1; j.noter(Journal.Acces.INCONNU, "tor")
        val texte = Journal(f) { t }.json()
        assertEquals(3, Regex("\"acces\"").findAll(texte).count())
        assertTrue("\"fois\":500" in j.json()); assertTrue("\"reussi\":true,\"origine\":\"192.168.1.5\",\"telephone\":\"abcd\"" in texte)
        assertTrue(texte.indexOf("\"fois\":1") < texte.indexOf("192.168.1.5"))
    }

    @Test fun `le journal reste borne, et une origine piegee est nettoyee`() {
        var t = 0L; val j = Journal { t }
        j.noter(Journal.Acces.PHRASE_REFUSEE, "10.0.0.1\"}\n<script>")
        repeat(1000) { t += Journal.REGROUPER + 1; j.noter(Journal.Acces.RECONNU, "10.0.0.2") }
        assertEquals(Journal.MAXIMUM, Regex("\"acces\"").findAll(j.json()).count())
        assertTrue("phrase-refusee" in j.json()); assertFalse('<' in j.json())
    }

    @Test fun `les droits d'un telephone survivent a une visite et a un redemarrage`() {
        var t = 1_000L; var garde = emptyList<String>()
        fun lancer() = Sessions(garde.mapNotNull(Souvenir::lire), { l -> garde = l.map { it.texte } }) { t }
        val s = lancer(); val k = s.ouvrir(true, true) { true }!!; val id = s.identifiant(k)!!
        assertFalse(s.consultation(id)); assertFalse(s.consultation(null)); assertFalse(s.limiter("inconnu", true))
        assertTrue(s.limiter(id, true)); assertTrue(s.consultation(id))
        t += 7_200_000; assertTrue(s.valide(k)); assertTrue(s.consultation(id))
        val r = lancer(); assertTrue(r.valide(k)); assertTrue(r.consultation(id))
        r.limiter(id, false); assertFalse(lancer().consultation(id))
        val e = "ab".repeat(32); assertNull(Souvenir.lire("$e:1:5:6::autre")); assertEquals("0123", Souvenir.lire("$e:1:5:6:0123:consultation")!!.parrain)
    }

    @Test fun `le journal garde la reference et chaque activation`() {
        val f = java.io.File.createTempFile("journal", null); var t = 1L
        f.writeText("reconnu\t10.0.0.9\tabcd\t1\t1\t1")
        val j = Journal(f) { t }
        for (a in listOf(Journal.Acces.ACTIVE, Journal.Acces.DESACTIVE, Journal.Acces.ACTIVE)) { t += 1000; j.noter(a, "tor", "ab12", "Pixel 10 Pro\t\"<b>") }
        val r = Journal(f) { t }.json()
        assertEquals(2, Regex("\"active\"").findAll(r).count()); assertEquals(3, Regex("\"modele\":\"Pixel 10 Prob\"").findAll(r).count()); assertTrue("10.0.0.9" in r)
        assertEquals("Pixel 10 Pro", Journal.modele("Dalvik/2.1.0 (Linux; U; Android 16; Pixel 10 Pro Build/BP1A.1)"))
        assertEquals("Nexus 5X", Journal.modele("Mozilla/5.0 (Linux; Android 11; Nexus 5X Build/RQ3A; wv) AppleWebKit/537.36"))
        assertEquals("Android", Journal.modele("Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36")); assertEquals("iPhone", Journal.modele("Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X)"))
        assertEquals("PC Windows", Journal.modele("Mozilla/5.0 (Windows NT 10.0; Win64; x64)")); assertEquals("", Journal.modele(null))
        f.delete()
    }
}
