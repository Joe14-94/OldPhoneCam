package local.sentinelle.camera.coeur

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class FragmentsTest {
    private val sps = byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0, 0x1f, 5, 6); private val pps = byteArrayOf(0, 0, 0, 1, 0x68, 7)
    private fun nal(type: Int, n: Int) = byteArrayOf(0, 0, 0, 1, type.toByte()) + ByteArray(n) { 9 }
    /** Nom, debut et fin du contenu de chaque boite. */
    private fun boites(o: ByteArray, a: Int = 0, b: Int = o.size): List<Triple<String, Int, Int>> {
        val r = ArrayList<Triple<String, Int, Int>>(); var p = a
        while (p < b) { val t = ByteBuffer.wrap(o).getInt(p); assertTrue("$p : $t", t >= 8 && p + t <= b); r.add(Triple(String(o, p + 4, 4), p + 8, p + t)); p += t }
        return r
    }
    private fun trouver(o: ByteArray, vararg chemin: String): Triple<String, Int, Int> { var x = Triple("", 0, o.size); for (n in chemin) x = boites(o, x.second, x.third).first { it.first == n }; return x }

    @Test fun `les unites sont separees, sans leurs zeros de fin`() {
        assertEquals(listOf(listOf<Byte>(1, 2), listOf<Byte>(3)), Fragments.nals(byteArrayOf(0, 0, 0, 1, 1, 2, 0, 0, 1, 3)).map { it.toList() })
        assertEquals(listOf(listOf<Byte>(5, 0, 2)), Fragments.nals(byteArrayOf(5, 0, 2)).map { it.toList() })
        // Une unite dont le contenu contient des zeros isoles et le marqueur a toutes les positions.
        for (n in 0..6) { val u = ByteArray(n + 1) { 7 }; assertEquals("$n", listOf(n + 1, 1), Fragments.nals(byteArrayOf(0, 0, 1) + u + byteArrayOf(0, 0, 1, 4)).map { it.size }) }
    }

    @Test fun `chaque position designe la bonne image et le bon son`() {
        val f = Fragments(Fragments.Video(1280, 720, 90, sps, pps), Fragments.Son(16_000, 1, byteArrayOf(0x14, 0x08)))
        assertEquals(listOf("ftyp", "moov"), boites(f.entete()).map { it.first })
        assertEquals(listOf("mvhd", "trak", "trak", "mvex"), trouver(f.entete(), "moov").let { boites(f.entete(), it.second, it.third) }.map { it.first })
        var attendu = 0L
        for (n in 0 until 100) {
            val t = n * 1_000_333L
            // Les reglages repetes devant l'image complete sont retires.
            val images = (0 until 15).map { i -> Fragments.Image(if (i == 0) sps + pps + nal(0x65, 50) else nal(0x41, 10 + i), t + i * 66_689L, i == 0) }
            val o = f.fragment(images, listOf(Fragments.Image(ByteArray(20) { 3 }, t, true), Fragments.Image(ByteArray(21) { 4 }, t + 64_000, true)), t + 1_000_333L)
            assertEquals(listOf("moof", "mdat"), boites(o).map { it.first })
            val b = ByteBuffer.wrap(o); val trafs = boites(o, 8, trouver(o, "moof").third).filter { it.first == "traf" }; assertEquals(2, trafs.size)
            for ((piste, x) in trafs.withIndex()) {
                val e = boites(o, x.second, x.third).associateBy { it.first }
                val trun = e.getValue("trun").second; val debut = b.getLong(e.getValue("tfdt").second + 4)
                var place = b.getInt(trun + 8); var duree = 0L
                for (i in 0 until b.getInt(trun + 4)) {
                    val taille = b.getInt(trun + 16 + 12 * i); duree += b.getInt(trun + 12 + 12 * i)
                    if (piste == 0) { assertEquals(taille - 4, b.getInt(place)); assertEquals(if (i == 0) 0x65 else 0x41, o[place + 4].toInt()) } else assertEquals(3 + i, o[place].toInt())
                    place += taille
                }
                if (piste == 0) { assertEquals("sans derive ni trou", attendu, debut); attendu = debut + duree } else assertEquals(o.size, place)
            }
        }
    }

    @Test fun `les trous du son sont remplis de silence`() {
        val tr = 1024 * 1_000_000L / 48_000
        fun son(n: Int, debut: Long) = List(n) { Fragments.Image(ByteArray(9) { 1 }, debut + it * tr, true) }
        fun verifier(l: List<Fragments.Image>, debut: Long) { var t = debut; for (x in l) { assertTrue("${x.tempsUs - t}", x.tempsUs - t in 0 until 3 * tr); t = x.tempsUs + tr } }
        val plein = son(47, 0); assertEquals("rien a combler", plein, Fragments.combler(plein, 0, 1_000_000, 48_000))
        // Son en retard de moins d'une seconde : il viendra avec le fragment suivant.
        assertTrue(Fragments.combler(emptyList(), 0, 900_000, 48_000).isEmpty())
        val muet = Fragments.combler(emptyList(), 5_000_000, 7_000_000, 48_000); verifier(muet, 5_000_000); assertTrue(7_000_000 - muet.last().tempsUs < 2 * tr)
        verifier(Fragments.combler(son(10, 0) + son(10, 600_000), 0, 1_000_000, 48_000), 0)
        verifier(Fragments.combler(son(10, 400_000), 0, 1_000_000, 48_000), 0)
    }

    @Test fun `sans son, une seule piste`() {
        val f = Fragments(Fragments.Video(640, 480, 0, sps, pps), null); val e = f.entete()
        assertEquals(1, trouver(e, "moov").let { boites(e, it.second, it.third) }.count { it.first == "trak" })
        val o = f.fragment(listOf(Fragments.Image(nal(0x65, 5), 0, true)), emptyList(), 66_000); assertEquals(o.size, trouver(o, "mdat").third)
    }
}
