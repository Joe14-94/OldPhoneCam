package local.sentinelle.camera.coeur

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TracesTest {
    @get:Rule val dossier = TemporaryFolder()

    private fun egal(a: Fraction, b: Fraction) { for ((u, v) in listOf(a.x to b.x, a.y to b.y, a.l to b.l, a.h to b.h)) assertEquals("$a", u, v, 0.003f) }

    @Test fun `le cadre suit la rotation de la video`() {
        val f = Fraction(0.1f, 0.2f, 0.3f, 0.4f)
        egal(Fraction(0.4f, 0.1f, 0.4f, 0.3f), f.tourner(90))
        egal(Fraction(0.6f, 0.4f, 0.3f, 0.4f), f.tourner(180))
        egal(Fraction(0.2f, 0.6f, 0.4f, 0.3f), f.tourner(270))
        egal(f, f.tourner(360)); egal(f, f.tourner(90).tourner(270)); egal(f.tourner(270), f.tourner(-90))
    }

    @Test fun `la rotation est l'inverse de celle de la reconnaissance`() {
        // Meme objet place par le modele dans l'image droite, puis ramene au capteur, puis redresse.
        for (angle in listOf(0, 90, 180, 270)) {
            val c = Carre(0, 0, 400).replacer(0.1f, 0.2f, 0.5f, 0.4f, angle, 400, 400)!!
            egal(Fraction(0.2f, 0.1f, 0.2f, 0.4f), Repere(Taille(400, 400), Taille(400, 400), Taille(400, 400), 400, 400).fraction(c)!!.tourner(angle))
        }
    }

    @Test fun `image analysee en 4 tiers et video en 16 neuviemes`() {
        // Capteur 4/3 : la video perd le haut et le bas.
        val r = Repere(Taille(4000, 3000), Taille(640, 480), Taille(1280, 720), 640, 480)
        egal(Fraction(0f, 0f, 1f, 1f), r.fraction(Cadre(0, 0, 640, 480))!!)
        egal(Fraction(0.25f, 0f, 0.5f, 1f), r.fraction(Cadre(160, 60, 320, 360))!!)
        assertNull("hors du champ", r.fraction(Cadre(0, 0, 640, 50)))
        // Capteur 16/9 : l'image analysee perd les cotes, la video montre tout.
        val s = Repere(Taille(4000, 2250), Taille(640, 480), Taille(1280, 720), 640, 480)
        egal(Fraction(0.125f, 0f, 0.75f, 1f), s.fraction(Cadre(0, 0, 640, 480))!!)
        // Image de travail 16/9 recadree en 4/3 avant l'analyse.
        val u = Repere(Taille(4000, 2250), Taille(1280, 720), Taille(1280, 720), 640, 480)
        egal(Fraction(0.125f, 0f, 0.75f, 1f), u.fraction(Cadre(0, 0, 640, 480))!!)
    }

    @Test fun `les detections sont datees, triees et bornees au clip`() {
        val r = Repere(Taille(400, 300), Taille(400, 300), Taille(400, 300), 400, 300)
        val t = Traces()
        assertNull(t.json(0, 10_000_000, 0, r, 0))
        t.noter(7_000_000, Cause.PERSONNE, Cadre(100, 75, 200, 150), 0.876f)
        t.noter(6_000_000, Cause.MOUVEMENT)
        t.noter(1_000_000, Cause.MOUVEMENT); t.noter(99_000_000, Cause.BRUIT)
        assertEquals("""{"date":1234,"traces":[[1000,"m",0],[2000,"p",88,250,250,500,500]]}""", t.json(5_000_000, 20_000_000, 1234, r, 0))
        repeat(5_000) { t.noter(6_000_000, Cause.MOUVEMENT) }
        assertTrue(t.json(5_000_000, 20_000_000, 1234, r, 0)!!.length < 60_000)
    }

    @Test fun `les positions suivent la vie de la video`() {
        val id = "20261228-120000-abcd-arriere-p"; val c = Clips(dossier.root)
        c.ajouter(id, ByteArray(9), ByteArray(3), ByteArray(4))
        assertTrue(c.liste().single().traces); assertEquals(4L, c.traces(id)!!.length()); assertNull(c.traces("../$id"))
        assertEquals(9L, c.liste().single().octets)
        assertTrue(c.supprimer(id)); assertTrue(dossier.root.list()!!.isEmpty())
        File(dossier.root, "$id.traces").writeBytes(ByteArray(2)); Clips(dossier.root)
        assertTrue("orphelin", dossier.root.list()!!.isEmpty())
    }

    private val jour = 24L * 3600 * 1000

    @Test fun `une horloge avancee par erreur n'efface aucune video`() {
        var date = System.currentTimeMillis(); var m = 0L
        val f = File(dossier.root, "h.txt"); val h = Horloge(f, { date }, { m })
        fun avancer(ms: Long) { date += ms; m += ms }
        assertFalse(h.fiable()); repeat(7 * 24) { avancer(3_600_000); h.fiable() }; assertTrue(h.fiable())
        val d = dossier.newFolder(); val c = Clips(d, maintenant = { date }, dateFiable = h::fiable)
        c.ajouter("20261228-120000-abcd", ByteArray(9))
        date += 40 * jour; c.purger(); assertEquals(1, c.liste().size)
        date -= 40 * jour; c.purger(); assertEquals(1, c.liste().size)
        // Trente jours reels, eux, comptent.
        repeat(32 * 24) { avancer(3_600_000); c.purger() }
        assertEquals(0, c.liste().size)
    }

    @Test fun `l'horloge reste sure apres un redemarrage court, pas apres un long arret`() {
        var date = System.currentTimeMillis(); var m = 0L
        val f = File(dossier.root, "h.txt")
        fun vieillir(h: Horloge, jours: Int) = repeat(jours * 24) { date += 3_600_000; m += 3_600_000; h.fiable() }
        vieillir(Horloge(f, { date }, { m }), 8)
        m = 0; date += 600_000; assertTrue(Horloge(f, { date }, { m }).fiable())
        m = 0; date += 3 * jour; assertFalse(Horloge(f, { date }, { m }).fiable())
        // L'attente continue apres un nouveau redemarrage, sans repartir de zero.
        val h = Horloge(f, { date }, { m }); h.fiable(); vieillir(h, 6)
        m = 0; val g = Horloge(f, { date }, { m }); assertFalse(g.fiable()); vieillir(g, 2); assertTrue(g.fiable())
        f.writeText("abime"); assertFalse(Horloge(f, { date }, { m }).fiable())
    }

    @Test fun `une horloge reculee ne bloque pas les alertes`() {
        var date = 1_000_000_000L; var m = 0L; val a = Alertes({ date }, { m })
        assertTrue(a.ajouter(Alertes.MOUVEMENT, "personne") > 0)
        date -= 6 * 3_600_000; m += 30_000; assertEquals(0L, a.ajouter(Alertes.MOUVEMENT, "personne"))
        m += 40_000; assertTrue(a.ajouter(Alertes.MOUVEMENT, "personne") > 0)
    }

    @Test fun `les anciens telephones reconnus sont relus, et le parrain est garde`() {
        val e = "a".repeat(64)
        assertEquals("", Souvenir.lire("$e:1:5:6")!!.parrain); assertEquals("$e:1:5:6", Souvenir.lire("$e:1:5:6")!!.texte)
        assertEquals("0123", Souvenir.lire(Souvenir.lire("$e:1:5:6:0123")!!.texte)!!.parrain)
    }
}
