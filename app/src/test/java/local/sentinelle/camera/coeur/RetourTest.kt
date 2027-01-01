package local.sentinelle.camera.coeur

import org.junit.Assert.*
import org.junit.Test

class RetourTest {
    private val r = Retour(Retour.CAMERA, 1_000_000)

    @Test fun `l'attente survit a un redemarrage, et un texte abime est ignore`() {
        assertEquals(r, Retour.lire(r.ecrire()))
        for (t in listOf(null, "", "camera", "camera x", "autre 12", "camera 1 2")) assertNull(t, Retour.lire(t))
    }

    @Test fun `une absence n'est normale que pendant trente minutes`() {
        assertTrue(r.normal(1_000_000)); assertTrue(r.normal(1_000_000 + Retour.PATIENCE - 1))
        assertFalse(r.normal(1_000_000 + Retour.PATIENCE)); assertTrue(r.message(1_000_000 + Retour.PATIENCE).startsWith("Toujours pas de réponse, 30 min"))
        assertTrue(r.message(1_125_000).endsWith("Depuis 2 min 5 s."))
        assertTrue(Retour(Retour.ALERTES, 0).message(5_000).startsWith("Alertes rétablit"))
    }

    @Test fun `une horloge reculee ou une attente d'un jour ne donne pas de mesure`() {
        for (t in listOf(999_999L, 1_000_000L + 86_400_001L)) { assertNull(r.mesure(t, true)); assertFalse(r.normal(t)); assertEquals("", r.message(t)) }
    }

    @Test fun `la mesure passe par l'historique`() {
        val m = r.mesure(1_385_400, true)!!
        assertEquals("camera-tor-385", m)
        val x = Avis.creer(Avis.REVENUE, 5, m)!!
        assertEquals("Liaison rétablie par Tor, 6 min 25 s après la mise à jour de la caméra", Recu.lire(x.ligne())!!.titre)
        assertEquals(Famille.VERSIONS, Famille.de(x))
        assertEquals("Liaison rétablie en direct, 9 s après la mise à jour d'Alertes", Retour.titre("alertes-direct-9"))
        assertNull(Retour.titre("camera-tor-")); assertEquals("1 h 1 min", Retour.duree(3_700_000))
    }

    @Test fun `le tableau distingue un redemarrage d'une panne`() {
        fun e(joignable: Boolean?, refuse: Boolean = false) = Parc.Etat("a", joignable, true, true, refuse, retour = r.statut)
        assertEquals("● Redémarre après sa mise à jour" to null, Parc.statut(e(false))); assertEquals("● Redémarre après sa mise à jour" to null, Parc.statut(e(null)))
        assertEquals("● Surveillance active, par Tor" to true, Parc.statut(e(true))); assertEquals(false, Parc.statut(e(false, true)).second)
        assertEquals("Redémarre après sa mise à jour…", Parc.resume(listOf(e(false)), true)); assertEquals("Ce téléphone est hors ligne", Parc.resume(listOf(e(false)), false))
        assertEquals("a : redémarre après sa mise à jour", Parc.resume(listOf(e(false), Parc.Etat("b", true, true, false)), true))
    }
}
