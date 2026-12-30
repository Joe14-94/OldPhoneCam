package local.sentinelle.camera.coeur

import org.junit.Assert.*
import org.junit.Test

class ActiviteTest {
    private fun a(acces: String, reussi: Boolean = true, origine: String = "tor", telephone: String = "ab12cd34", modele: String = "Pixel 6") = Activite(acces, reussi, origine, telephone, modele, 1, 2, 1)

    @Test fun `chaque evenement du journal a son texte, et un refus se lit`() {
        val t = Journal.Acces.entries.map { a(it.code, it.reussi).titre }
        assertEquals(t.size, t.toSet().size); assertFalse(t.any { "utre " in it })
        for (x in Journal.Acces.entries) assertEquals(x.name, !x.reussi, a(x.code, x.reussi).titre.startsWith("Refusé"))
        assertEquals("Autre activité", a("nouveau").titre)
    }

    @Test fun `le detail dit par ou, avec quoi et qui`() {
        assertEquals("par Tor · Pixel 6 · téléphone ab12", a("active").detail(null))
        assertEquals("par Tor · Pixel 6 · ce téléphone", a("active").detail("ab12cd34"))
        assertEquals("par le réseau local, 192.168.1.5", a("inconnu", false, "192.168.1.5", "", "").detail(""))
        assertEquals("par VPN, 100.64.0.2", a("reconnu", true, "vpn-100.64.0.2", "", "").detail(null))
        assertEquals("depuis le téléphone-caméra", a("active", true, "local", "", "").detail(null))
    }

    @Test fun `le tri separe activations, connexions et echecs`() {
        val l = Journal.Acces.entries.map { a(it.code, it.reussi) }
        fun codes(t: Activite.Tri) = l.filter { it.garde(t) }.map { it.acces }
        assertEquals(l.size, codes(Activite.Tri.TOUT).size)
        assertEquals(listOf("active", "desactive"), codes(Activite.Tri.SURVEILLANCE))
        assertEquals(l.size - 2, codes(Activite.Tri.CONNEXIONS).size)
        assertEquals(listOf("phrase-refusee", "bloque", "qr-refuse", "inconnu"), codes(Activite.Tri.ECHECS))
    }
}
