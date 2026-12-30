package local.sentinelle.camera.coeur

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetteteTest {
    @Test fun `le reglage se relit, et l'autofocus reste le defaut`() {
        for (n in Nettete.entries) assertEquals(n, Nettete.lire(n.code))
        assertNull(Nettete.lire("3m")); assertNull(Nettete.lire(null))
        assertNull(Nettete.DEFAUT.dioptries)
        assertEquals(0f, Nettete.LOIN.dioptries)
    }

    @Test fun `un objectif fixe ou sans reglage manuel n'est pas bloque`() {
        assertEquals(Nettete.Etat.FIXE, Nettete.etat(0f, true)); assertEquals(Nettete.Etat.FIXE, Nettete.etat(null, false))
        assertEquals(Nettete.Etat.IMPOSSIBLE, Nettete.etat(10f, false)); assertEquals(Nettete.Etat.REGLABLE, Nettete.etat(10f, true))
    }

    @Test fun `un objectif reste sur la vitre est repere`() {
        assertTrue(Nettete.tenue(0f, 0.05f)); assertFalse(Nettete.tenue(0f, 5f)); assertFalse(Nettete.tenue(0.5f, 0f))
    }
}
