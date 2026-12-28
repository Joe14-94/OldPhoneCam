package local.sentinelle.commun

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.concurrent.thread

/** Un processus Tor, enfant de l'application : il s'arrete avec elle. */
class Tor(binaire: File, arguments: List<String>, pid: Int?) {
    val debut = System.nanoTime()
    val ageMs get() = (System.nanoTime() - debut) / 1_000_000
    /** Pourcentage de mise en route annonce par Tor. */
    @Volatile var avancement = 0; private set
    @Volatile var dernier = ""; private set
    private val verrou = Object()
    private val processus: Process = ProcessBuilder(listOf(binaire.path) + arguments +
        listOf("--Log", "notice stdout", "--AvoidDiskWrites", "1",
            // Plusieurs relais d'entree : un seul relais defaillant couperait l'acces.
            "--NumEntryGuards", "3", "--NumPrimaryGuards", "5", "--PathBiasDropGuards", "1") +
        (if (pid != null) listOf("--__OwningControllerProcess", "$pid") else emptyList()))
        .redirectErrorStream(true).start()

    init {
        processus.outputStream.close()
        thread(name = "journal-tor", isDaemon = true) {
            try {
                processus.inputStream.bufferedReader().forEachLine { l ->
                    PROGRES.find(l)?.let { synchronized(verrou) { avancement = it.groupValues[1].toInt(); verrou.notifyAll() } }
                    if ("[warn]" in l || "[err]" in l) dernier = l.take(300)
                }
            } catch (_: IOException) {}
            synchronized(verrou) { verrou.notifyAll() }
        }
    }

    val vivant get() = processus.isAlive

    /** Attend que Tor soit relie au reseau. */
    fun attendre(delaiMs: Long): Boolean = synchronized(verrou) {
        val fin = System.nanoTime() + delaiMs * 1_000_000
        while (avancement < 100 && vivant) {
            val reste = (fin - System.nanoTime()) / 1_000_000
            if (reste <= 0) break
            verrou.wait(minOf(reste, 1000))
        }
        avancement >= 100 && vivant
    }

    fun arreter() {
        processus.destroy()
        if (!processus.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) { processus.destroyForcibly(); processus.waitFor() }
    }

    companion object {
        private val PROGRES = Regex("Bootstrapped (\\d+)%")

        /** Demande SOCKS5 : Tor resout lui-meme l'adresse, rien ne passe par le DNS du telephone. */
        fun relier(e: InputStream, s: OutputStream, hote: String, port: Int) {
            fun lire(n: Int) = ByteArray(n).also { b ->
                var lu = 0
                while (lu < n) { val k = e.read(b, lu, n - lu); if (k < 0) throw IOException("Tor a fermé la liaison"); lu += k }
            }
            s.write(byteArrayOf(5, 1, 0)); s.flush()
            if (!lire(2).contentEquals(byteArrayOf(5, 0))) throw IOException("SOCKS refusé")
            val h = hote.toByteArray()
            s.write(byteArrayOf(5, 1, 0, 3, h.size.toByte()) + h + byteArrayOf((port shr 8).toByte(), port.toByte())); s.flush()
            val r = lire(4)
            if (r[1].toInt() != 0) throw IOException("Tor : échec ${r[1].toInt() and 255}")
            lire(when (r[3].toInt()) { 1 -> 4; 4 -> 16; else -> lire(1)[0].toInt() and 255 } + 2)
        }
    }
}
