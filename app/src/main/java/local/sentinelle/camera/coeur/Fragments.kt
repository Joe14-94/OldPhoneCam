package local.sentinelle.camera.coeur

import java.io.ByteArrayOutputStream

/**
 * MP4 en fragments d'environ une seconde : chacun se lit des qu'il est recu, et la video s'ecrit au fil de l'eau.
 * Video H.264 sans images B, son AAC mono ou stereo. Les temps sont en microsecondes depuis le debut de la video.
 */
class Fragments(private val video: Video, private val son: Son?) {
    /** [sps], [pps] : donnees de l'encodeur, avec ou sans marqueur de debut. [angle] : rotation a la lecture. */
    class Video(val l: Int, val h: Int, val angle: Int, val sps: ByteArray, val pps: ByteArray)
    /** [config] : AudioSpecificConfig de l'encodeur. */
    class Son(val frequence: Int, val canaux: Int, val config: ByteArray)
    class Image(val octets: ByteArray, val tempsUs: Long, val cle: Boolean)

    private var numero = 0

    /** Debut du fichier : description des pistes, sans aucune image. */
    fun entete(): ByteArray = boite("ftyp", "iso5".b, i32(512), "iso5iso6mp41".b) + boite("moov",
        pleine("mvhd", 0, 0, i32(0), i32(0), i32(1000), i32(0), i32(0x10000), i16(0x100), ByteArray(10), matrice(0), ByteArray(24), i32(3)),
        piste(1, HORLOGE, "vide", i32(video.l shl 16), i32(video.h shl 16), matrice(video.angle), 0, pleine("vmhd", 0, 1, ByteArray(8)), avc1()),
        son?.let { piste(2, it.frequence, "soun", i32(0), i32(0), matrice(0), 0x100, pleine("smhd", 0, 0, ByteArray(4)), mp4a(it)) } ?: VIDE,
        boite("mvex", trex(1), if (son != null) trex(2) else VIDE))

    /** Un fragment. [images] commence par une image complete ; [finUs] : instant de l'image suivante. */
    fun fragment(images: List<Image>, sons: List<Image>, finUs: Long): ByteArray {
        val v = images.map { avcc(it.octets) }
        val dv = durees(images, finUs, HORLOGE)
        val avecSon = son != null && sons.isNotEmpty()
        val ds = if (avecSon) durees(sons, sons.last().tempsUs + 1024 * 1_000_000L / son!!.frequence, son.frequence) else IntArray(0)
        fun moof(debut: Int) = boite("moof", pleine("mfhd", 0, 0, i32(numero + 1)),
            traf(1, temps(images[0].tempsUs, HORLOGE), dv, v.map { it.size }, images.map { it.cle }, debut),
            if (avecSon) traf(2, temps(sons[0].tempsUs, son!!.frequence), ds, sons.map { it.octets.size }, sons.map { true }, debut + v.sumOf { it.size }) else VIDE)
        // La taille de « moof » ne depend pas des positions qu'il contient.
        val tete = moof(moof(0).size + 8)
        numero++
        return joindre(listOf(tete, i32(8 + v.sumOf { it.size } + if (avecSon) sons.sumOf { it.octets.size } else 0), "mdat".b) + v + if (avecSon) sons.map { it.octets } else emptyList())
    }

    private fun temps(us: Long, horloge: Int) = us * horloge / 1_000_000

    /** Durees calculees sur les instants arrondis : aucune derive d'un fragment a l'autre. */
    private fun durees(l: List<Image>, finUs: Long, horloge: Int) = IntArray(l.size) { i ->
        (temps(if (i + 1 < l.size) l[i + 1].tempsUs else finUs, horloge) - temps(l[i].tempsUs, horloge)).toInt().coerceAtLeast(1)
    }

    private fun traf(id: Int, debut: Long, durees: IntArray, tailles: List<Int>, cles: List<Boolean>, place: Int): ByteArray {
        val e = ByteArrayOutputStream()
        for (i in durees.indices) { e.write(i32(durees[i])); e.write(i32(tailles[i])); e.write(i32(if (cles[i]) 0x02000000 else 0x01010000)) }
        return boite("traf", pleine("tfhd", 0, 0x020000, i32(id)), pleine("tfdt", 1, 0, i32((debut ushr 32).toInt()), i32(debut.toInt())),
            pleine("trun", 0, 0x000701, i32(durees.size), i32(place), e.toByteArray()))
    }

    private fun trex(id: Int) = pleine("trex", 0, 0, i32(id), i32(1), i32(0), i32(0), i32(0))

    private fun piste(id: Int, horloge: Int, genre: String, l: ByteArray, h: ByteArray, matrice: ByteArray, volume: Int, tete: ByteArray, description: ByteArray) = boite("trak",
        pleine("tkhd", 0, 3, i32(0), i32(0), i32(id), i32(0), i32(0), ByteArray(8), i16(0), i16(if (volume > 0) 1 else 0), i16(volume), i16(0), matrice, l, h),
        boite("mdia", pleine("mdhd", 0, 0, i32(0), i32(0), i32(horloge), i32(0), i16(0x55c4), i16(0)),
            pleine("hdlr", 0, 0, i32(0), genre.b, ByteArray(12), "OldPhoneCam\u0000".b),
            boite("minf", tete, boite("dinf", pleine("dref", 0, 0, i32(1), pleine("url ", 0, 1))),
                boite("stbl", pleine("stsd", 0, 0, i32(1), description), pleine("stts", 0, 0, i32(0)), pleine("stsc", 0, 0, i32(0)),
                    pleine("stsz", 0, 0, i32(0), i32(0)), pleine("stco", 0, 0, i32(0))))))

    private fun avc1(): ByteArray {
        val sps = nals(video.sps).first(); val pps = nals(video.pps).first()
        return boite("avc1", ByteArray(6), i16(1), ByteArray(16), i16(video.l), i16(video.h), i32(0x480000), i32(0x480000), i32(0), i16(1), ByteArray(32), i16(24), i16(-1),
            boite("avcC", byteArrayOf(1, sps[1], sps[2], sps[3], -1, 0xe1.toByte()), i16(sps.size), sps, byteArrayOf(1), i16(pps.size), pps))
    }

    private fun mp4a(s: Son): ByteArray {
        val decodeur = marque(4, byteArrayOf(0x40, 0x15, 0, 0, 0), i32(64_000), i32(64_000), marque(5, s.config))
        return boite("mp4a", ByteArray(6), i16(1), ByteArray(8), i16(s.canaux), i16(16), i32(0), i32(s.frequence shl 16),
            pleine("esds", 0, 0, marque(3, i16(2), byteArrayOf(0), decodeur, marque(6, byteArrayOf(2)))))
    }

    companion object {
        private const val HORLOGE = 90_000
        /** Trame AAC-LC mono sans aucun son. */
        private val SILENCE = byteArrayOf(0x00, 0xc8.toByte(), 0x00, 0x80.toByte(), 0x23, 0x80.toByte())

        /**
         * Remplit de silence les trous du son, qui figeraient la lecture jusqu'a la fin du chargement. Mono seulement.
         * [attenduUs] : instant de la prochaine trame. Un retard de moins d'une seconde est laisse au fragment suivant.
         */
        fun combler(sons: List<Image>, attenduUs: Long, finUs: Long, frequence: Int): List<Image> {
            val trame = 1024 * 1_000_000L / frequence
            val r = ArrayList<Image>(sons.size)
            var t = attenduUs
            for (s in sons) {
                while (s.tempsUs - t >= 3 * trame) { r.add(Image(SILENCE, t, true)); t += trame }
                r.add(s); t = s.tempsUs + trame
            }
            if (finUs - t > 1_000_000) while (finUs - t >= trame) { r.add(Image(SILENCE, t, true)); t += trame }
            return r
        }
        private val VIDE = ByteArray(0)
        private val String.b get() = toByteArray(Charsets.ISO_8859_1)
        private fun i32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
        private fun i16(v: Int) = byteArrayOf((v ushr 8).toByte(), v.toByte())
        private fun joindre(l: List<ByteArray>): ByteArray {
            val o = ByteArray(l.sumOf { it.size }); var p = 0
            for (x in l) { x.copyInto(o, p); p += x.size }
            return o
        }
        private fun boite(nom: String, vararg l: ByteArray) = joindre(listOf(i32(8 + l.sumOf { it.size }), nom.b) + l)
        private fun pleine(nom: String, version: Int, drapeaux: Int, vararg l: ByteArray) = boite(nom, i32(version shl 24 or drapeaux), *l)
        private fun marque(type: Int, vararg l: ByteArray) = joindre(listOf(byteArrayOf(type.toByte(), l.sumOf { it.size }.toByte())) + l)

        private fun matrice(angle: Int): ByteArray {
            val u = 0x10000
            val (a, b, c, d) = when (angle) { 90 -> listOf(0, u, -u, 0); 180 -> listOf(-u, 0, 0, -u); 270 -> listOf(0, -u, u, 0); else -> listOf(u, 0, 0, u) }
            return joindre(listOf(a, b, 0, c, d, 0, 0, 0, 0x40000000).map(::i32))
        }

        /** Unites separees par 00 00 01 ou 00 00 00 01. Sans marqueur, tout est une seule unite. */
        fun nals(o: ByteArray): List<ByteArray> {
            val r = ArrayList<ByteArray>()
            var debut = -1; var i = 0
            while (i + 2 < o.size) {
                if (o[i + 2] > 1) { i += 3; continue }
                if (o[i].toInt() == 0 && o[i + 1].toInt() == 0 && o[i + 2].toInt() == 1) {
                    if (debut >= 0) r.add(couper(o, debut, i))
                    debut = i + 3; i += 3
                } else i++
            }
            r.add(if (debut < 0) o else couper(o, debut, o.size))
            return r.filter { it.isNotEmpty() }
        }
        private fun couper(o: ByteArray, a: Int, b: Int): ByteArray { var f = b; while (f > a && o[f - 1].toInt() == 0) f--; return o.copyOfRange(a, f) }

        /** Chaque unite precedee de sa taille. Les reglages repetes par l'encodeur sont deja dans l'entete. */
        private fun avcc(o: ByteArray) = joindre(nals(o).filter { it[0].toInt() and 31 !in 7..9 }.flatMap { listOf(i32(it.size), it) })
    }
}
