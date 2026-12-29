package local.sentinelle.camera.coeur

import org.junit.Assert.assertEquals
import org.junit.Test

class AvancementTest {
    @Test fun `le temps restant n'est annonce que s'il est connu`() {
        assertEquals("0,0 sur 19,9 Mo", Avancement.texte(0, 19_859_467, 10_000))
        assertEquals("5,0 sur 20,0 Mo", Avancement.texte(5_000_000, 20_000_000, 2_000))
        assertEquals("5,0 sur 20,0 Mo, moins d'une minute", Avancement.texte(5_000_000, 20_000_000, 10_000))
        assertEquals("5,0 sur 20,0 Mo, environ 3 min", Avancement.texte(5_000_000, 20_000_000, 60_000))
        assertEquals("20,0 sur 20,0 Mo", Avancement.texte(20_000_000, 20_000_000, 60_000))
    }

    @Test fun `le pourcentage reste entre 0 et 100`() {
        assertEquals(listOf(0, 0, 50, 100, 100), listOf(Avancement.pourcent(5, 0), Avancement.pourcent(0, 9), Avancement.pourcent(5, 10), Avancement.pourcent(10, 10), Avancement.pourcent(11, 10)))
    }
}
