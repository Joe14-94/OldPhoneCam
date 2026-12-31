package local.sentinelle.camera.coeur

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HistoriqueTest {
    @get:Rule val racine = TemporaryFolder()
    private var heure = 1_800_000_000_000L
    private fun masque(o: ByteArray) = ByteArray(o.size) { (o[it].toInt() xor 0x5a).toByte() }
    private val dossier get() = File(racine.root, "h")
    private fun ouvrir() = Historique(dossier, ::masque, ::masque) { heure }
    private fun recu(n: Long, t: Long = heure, type: String = "mouvement", objet: String = "", sorte: String = "") = Recu.creer(t, type, objet, sorte, "ab12", n, "20261229-160942-68ff")!!

    @Test fun `les alertes et leurs photos sont relues apres un redemarrage`() {
        val h = ouvrir(); val a = recu(1, heure - 5000, objet = "personne"); val b = recu(2, objet = "vehicule", sorte = "voiture")
        h.ajouter(listOf(a, b)); h.illustrer(b, byteArrayOf(1, 2, 3))
        val r = ouvrir(); assertEquals(listOf(b, a), r.liste()); assertArrayEquals(byteArrayOf(1, 2, 3), r.photo(b)); assertNull(r.photo(a)); assertTrue(r.illustree(b))
    }
    @Test fun `rien n'est ecrit en clair`() {
        val h = ouvrir(); val a = recu(1, objet = "personne"); h.ajouter(listOf(a)); h.illustrer(a, "contenu de la photo".toByteArray())
        dossier.listFiles()!!.also { assertEquals(2, it.size) }.forEach { val t = String(it.readBytes(), Charsets.ISO_8859_1); assertFalse("personne" in t || "contenu" in t) }
    }
    @Test fun `une alerte renvoyee par la camera n'est pas doublee`() {
        val h = ouvrir(); h.ajouter(listOf(recu(1))); h.ajouter(listOf(recu(1).copy(instance = "cd34"), recu(2))); assertEquals(listOf(2L, 1L), h.liste().map { it.numero })
    }
    @Test fun `la duree et le nombre sont limites, photos comprises`() {
        val h = ouvrir(); val vieux = recu(1); h.ajouter(listOf(vieux)); h.illustrer(vieux, byteArrayOf(1)); heure += 31 * 86_400_000L
        h.purger(); assertTrue(h.liste().isEmpty()); assertFalse(h.illustree(vieux))
        val l = (1..600L).map { recu(it, heure + it) }; heure += 1000; h.ajouter(l.take(100)); h.illustrer(l[0], byteArrayOf(1)); h.ajouter(l.drop(100))
        assertEquals(Historique.NOMBRE, h.liste().size); assertEquals(600L, h.liste()[0].numero); assertEquals(listOf("index"), dossier.list()!!.toList())
    }
    @Test fun `effacer ne laisse rien, un index abime ne bloque pas`() {
        val h = ouvrir(); h.ajouter(listOf(recu(1))); h.effacer(); assertFalse(dossier.exists()); h.ajouter(listOf(recu(2))); assertEquals(1, ouvrir().liste().size)
        File(dossier, "index").writeBytes(byteArrayOf(9, 9, 9)); val r = ouvrir(); assertTrue(r.liste().isEmpty()); r.ajouter(listOf(recu(3))); assertEquals(1, ouvrir().liste().size)
        assertTrue(Historique(dossier, ::masque, { null }) { heure }.liste().isEmpty())
    }
    @Test fun `une camera ne peut pas ecrire hors du dossier ni falsifier une ligne`() {
        assertNull(Recu.creer(heure, "mouvement", "../x", "", "ab", 1, "")); assertNull(Recu.creer(heure, "a b", "", "", "ab", 1, "")); assertNull(Recu.creer(heure, "bruit", "", "", "ab", 1, "x\ny")); assertNull(Recu.creer(-1, "bruit", "", "", "ab", 1, ""))
        val h = ouvrir(); val a = recu(1); h.ajouter(listOf(a)); h.illustrer(a, ByteArray(1_000_001)); assertFalse(h.illustree(a)); h.illustrer(recu(9), byteArrayOf(1)); assertFalse(h.illustree(recu(9)))
    }
    @Test fun `les notifications creees par le telephone sont gardees, camera injoignable ou non`() {
        val h = ouvrir(); val l = listOf(Avis.SILENCE, Avis.RETOUR, Avis.REFUS, Avis.RESTE, Avis.PRETE, Avis.REFUSEE).mapIndexed { n, t -> Avis.creer(t, heure + n)!! } + Avis.creer(Avis.NOUVELLE, heure + 9, "0.30.0")!! + Avis.creer(Avis.FAITE, heure + 10, "0.30.0")!!
        heure += 100; h.ajouter(l); val r = ouvrir().liste()
        assertEquals(8, r.size); assertEquals("Alertes est à jour, version 0.30.0", r[0].titre); assertEquals("OldPhoneCam 0.30.0 est disponible", r[1].titre); assertEquals("La caméra ne répond plus", r.last().titre)
        assertTrue(r.none { it.titre == "Alerte" }); assertEquals(listOf(3, 5), listOf(Famille.ETAT, Famille.VERSIONS).map { f -> r.count(f::garde) })
        assertEquals("3 messages sur la caméra, 5 messages sur les mises à jour", Famille.bilan(r)); assertEquals("direct", r[1].ouverture)
    }
    @Test fun `le tri et le bilan`() {
        val l = listOf(recu(1, objet = "personne"), recu(2, objet = "personne"), recu(3, objet = "vehicule", sorte = "moto"), recu(4), recu(5, type = "bruit"), recu(6, type = "panne"))
        assertEquals("2 personnes, 1 véhicule, 1 autre mouvement, 1 bruit, 1 message sur la caméra", Famille.bilan(l)); assertEquals("", Famille.bilan(emptyList()))
        assertEquals(listOf(6, 2, 1, 1, 1, 1, 0), Famille.entries.map { f -> l.count(f::garde) })
        assertEquals("Moto détectée", l[2].titre); assertEquals("Alerte", recu(7, type = "nouveau").titre)
        assertEquals("alerte/ab12/3/$heure/moto/20261229-160942-68ff", l[2].ouverture); assertEquals("direct", l[5].ouverture)
    }
}
