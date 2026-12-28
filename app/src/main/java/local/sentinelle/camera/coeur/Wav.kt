package local.sentinelle.camera.coeur

/** Convertit un fichier WAV 16 bits en son brut 16 kHz mono, le format du haut-parleur. */
object Wav {
    const val FREQUENCE = 16_000

    fun brut(w: ByteArray): ByteArray? {
        fun n(i: Int, k: Int) = (0 until k).sumOf { (w[i + it].toInt() and 255) shl (8 * it) }
        if (w.size < 12 || String(w, 0, 4) != "RIFF" || String(w, 8, 4) != "WAVE") return null
        var voies = 0; var hz = 0
        var i = 12
        while (i + 8 <= w.size) {
            val type = String(w, i, 4)
            val taille = n(i + 4, 4)
            val d = i + 8
            if (type == "fmt ") {
                if (taille < 16 || d + 16 > w.size || n(d + 14, 2) != 16) return null
                voies = n(d + 2, 2); hz = n(d + 4, 4)
                if (voies !in 1..2 || hz !in 8_000..48_000) return null
            } else if (type == "data") {
                if (voies == 0) return null
                // Certains moteurs laissent une taille fausse : le fichier fait foi.
                val fin = if (taille <= 0 || taille > w.size - d) w.size else d + taille
                val images = (fin - d) / (2 * voies)
                if (images < 2) return null
                fun son(k: Int) = (0 until voies).sumOf { n(d + 2 * (k * voies + it), 2).toShort().toInt() } / voies
                val sortie = ByteArray((images.toLong() * FREQUENCE / hz).toInt() * 2)
                for (k in 0 until sortie.size / 2) {
                    val p = k.toLong() * hz
                    val a = (p / FREQUENCE).toInt()
                    val r = (p % FREQUENCE).toInt()
                    val x = son(a)
                    val v = x + ((son(minOf(a + 1, images - 1)) - x).toLong() * r / FREQUENCE).toInt()
                    sortie[2 * k] = v.toByte(); sortie[2 * k + 1] = (v shr 8).toByte()
                }
                return sortie
            }
            if (taille < 0) return null
            i = d + taille + (taille and 1)
        }
        return null
    }
}
