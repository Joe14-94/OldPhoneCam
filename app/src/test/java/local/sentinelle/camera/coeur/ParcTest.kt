package local.sentinelle.camera.coeur

import org.junit.Assert.*
import org.junit.Test

class ParcTest {
    private fun e(nom: String, joignable: Boolean? = true, arme: Boolean? = true, tor: Boolean = false, refuse: Boolean = false) = Parc.Etat(nom, joignable, arme, tor, refuse)

    @Test fun `la liste ignore les identifiants abimes et les doublons`() {
        assertEquals(emptyList<String>(), Parc.lire(null)); assertEquals(emptyList<String>(), Parc.lire(""))
        assertEquals(listOf("0", "0a1b2c3d"), Parc.lire("0,0a1b2c3d,../x,0,0A1B2C3D,"))
        assertEquals(Parc.MAXIMUM, Parc.lire((1..20).joinToString(",") { "%08x".format(it) }).size)
    }

    @Test fun `chaque camera a sa propre adresse locale, et une adresse liberee resert`() {
        assertEquals(1, Parc.hote(emptyList())); assertEquals(3, Parc.hote(listOf(1, 2))); assertEquals(2, Parc.hote(listOf(1, 3)))
    }

    @Test fun `noms proposes et noms saisis`() {
        assertEquals("Caméra 1", Parc.nom(emptyList())); assertEquals("Caméra 2", Parc.nom(listOf("caméra 1", "Jardin")))
        assertEquals("Porte du garage", Parc.nettoyer("  Porte\ndu\u0000  garage ")); assertNull(Parc.nettoyer(" \n "))
        assertEquals(30, Parc.nettoyer("a".repeat(500))!!.length)
    }

    @Test fun `la synthese ne garde que les ameliorations et les corrections`() {
        val t = "**Essai**\r\n\r\n## Améliorations\r\n\r\n- **Rapide :** voir [le guide](https://exemple.fr/a)\r\n- `deux`\r\n\r\n## Installer\n- autre\n### Corrections\n- trois\ntexte"
        assertEquals("Améliorations\n• Rapide : voir le guide\n• deux\n\nCorrections\n• trois", Versions.synthese(t))
        assertEquals("", Versions.synthese("## Améliorations\n\n## Nouveautés\n- x")); assertEquals("", Versions.synthese(""))
        assertTrue(Versions.synthese("## Corrections\n" + "- ${"a".repeat(900)}\n".repeat(900)).length < 6_000)
        assertTrue(Versions.synthese("## Corrections\n" + "- a\n".repeat(15)).endsWith("• a\n… et 3 de plus"))
    }

    @Test fun `les nouveautes ne montrent que ce qui change depuis la version installee`() {
        val j = "# Nouveautés\n\n## 0.31.0\n\n### Améliorations\n\n- futur\n\n## 0.30.0\n\n### Corrections\n\n- nuit\n\n## 0.29.0\n\n### Améliorations\n\n- journal\n\n## 0.28.0\n\n### Améliorations\n\n- vitre\n"
        assertEquals("Corrections\n• nuit", Versions.nouveautes(j, "0.29.0", "0.30.0"))
        assertEquals("Corrections\n• nuit\n\nAméliorations\n• journal", Versions.nouveautes(j, "0.28.0", "0.30.0"))
        assertEquals("", Versions.nouveautes(j, "0.30.0", "0.30.0")); assertEquals("", Versions.nouveautes(j, "essai", "0.30.0"))
        // Texte de la publication, si le journal est illisible.
        assertEquals("Corrections\n• nuit", Versions.nouveautes("## 0.30.0\n**Essai**\n\n## Corrections\n\n- nuit\n\n## Installer\n- x", "0.29.0", "0.30.0"))
    }

    @Test fun `le resume d'une seule camera garde les anciens textes`() {
        assertEquals("Liaison active", Parc.resume(listOf(e("A")), true))
        assertEquals("Liaison active par Tor, surveillance désactivée", Parc.resume(listOf(e("A", arme = false, tor = true)), true))
        assertEquals("Caméra injoignable, nouvel essai…", Parc.resume(listOf(e("A", false)), true))
        assertEquals("Ce téléphone est hors ligne", Parc.resume(listOf(e("A", false)), false))
    }

    @Test fun `le resume de plusieurs cameras nomme celles qui ont un probleme`() {
        assertEquals("2 caméras reliées", Parc.resume(listOf(e("A"), e("B")), true))
        assertEquals("B : injoignable. A : désactivée", Parc.resume(listOf(e("A", arme = false), e("B", false)), true))
        assertEquals("C : plus reliée. B : connexion…", Parc.resume(listOf(e("A"), e("B", null), e("C", refuse = true)), true))
        assertEquals("Ce téléphone est hors ligne", Parc.resume(listOf(e("A", false), e("B", false)), false))
    }

    @Test fun `le tableau de bord ne montre jamais active une camera absente ou desarmee`() {
        assertEquals("● Surveillance active, en Wi-Fi" to true, Parc.statut(e("A")))
        assertEquals("● Surveillance active, par Tor" to true, Parc.statut(e("A", tor = true)))
        assertEquals("● Désactivée, en Wi-Fi" to false, Parc.statut(e("A", arme = false)))
        assertEquals("● Injoignable" to false, Parc.statut(e("A", joignable = false)))
        assertEquals("● Connexion…" to null, Parc.statut(e("A", joignable = null)))
        assertEquals(false, Parc.statut(e("A", refuse = true)).second)
    }

    @Test fun `la batterie n'est montree que si elle est connue et actuelle`() {
        fun b(n: Int?, s: Boolean?, joignable: Boolean? = true) = Parc.batterie(Parc.Etat("a", joignable, true, false, false, n, s))
        assertEquals("55 %, branchée" to false, b(55, true)); assertEquals("60 %, débranchée" to false, b(60, false))
        assertEquals("20 %, débranchée" to true, b(20, false)); assertEquals("5 %, branchée" to false, b(5, true))
        for (x in listOf(b(null, null), b(-1, true), b(55, null), b(55, true, false), b(55, true, null))) assertEquals(null, x)
    }

    @Test fun `la confirmation n'est annoncee que pour les cameras concernees`() {
        assertEquals("", Parc.avantMiseAJour(listOf("Mi 8" to 35))); assertEquals("", Parc.avantMiseAJour(listOf("Mi 8" to 35, "Nexus" to 31)))
        assertEquals("Cette caméra a Android 11 : il faudra confirmer sur son écran.", Parc.avantMiseAJour(listOf("A" to 30)))
        assertEquals("Il faudra confirmer sur l'écran de « B » (Android 11).", Parc.avantMiseAJour(listOf("A" to 35, "B" to 30)))
        val t = Parc.avantMiseAJour(listOf("A" to null, "B" to 34)); assertTrue(t, "« A »" in t && "« B »" !in t && "Android 11" !in t)
        assertEquals(listOf(true, false, null, null), listOf(30, 31, null, 0).map(Parc::confirme))
    }

    @Test fun `des notifications coupees restent annoncees`() {
        fun e(nom: String, joignable: Boolean?, muette: Boolean, refuse: Boolean = false) = Parc.Etat(nom, joignable, true, false, refuse, muette = muette)
        assertEquals("Liaison active · notifications coupées", Parc.resume(listOf(e("A", true, true)), true))
        assertEquals("Caméra injoignable, nouvel essai… · notifications coupées", Parc.resume(listOf(e("A", false, true)), true))
        assertEquals("Ce téléphone n'est plus relié à la caméra", Parc.resume(listOf(e("A", null, true, true)), true))
        assertEquals("B : notifications coupées", Parc.resume(listOf(e("A", true, false), e("B", true, true)), true))
        assertEquals("2 caméras reliées", Parc.resume(listOf(e("A", true, false), e("B", true, false)), true))
    }
}
