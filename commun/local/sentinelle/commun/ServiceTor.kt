package local.sentinelle.commun

import java.io.File
import kotlin.concurrent.thread

/** Service cache qui ne mene qu'a la page d'OldPhoneCam, et seulement pour les cles inscrites. Sans cle, il est ferme. */
class ServiceTor(private val binaire: File, private val dossier: File, private val pid: Int?, private val port: Int, private val cles: () -> List<String>) {
    private val verrou = Object()
    private var change = false
    @Volatile private var fini = false
    @Volatile private var tor: Tor? = null
    private val service = File(dossier, "service")

    val etat get() = tor.let { if (it == null) "arret" else if (it.vivant) "${it.avancement}%" else "relance" } + (tor?.dernier?.let { " $it" } ?: "")

    init { thread(name = "service-tor") { try { boucle() } catch (_: InterruptedException) {} finally { tor?.arreter() } } }

    fun changer() = synchronized(verrou) { change = true; verrou.notifyAll() }
    fun arreter() = synchronized(verrou) { fini = true; verrou.notifyAll() }

    /** Adresse du service, creee par Tor a son premier lancement. */
    fun adresse(delaiMs: Long): String? {
        val fin = System.nanoTime() + delaiMs * 1_000_000
        while (true) {
            val a = try { File(service, "hostname").readText().trim() } catch (_: Exception) { "" }
            if (ADRESSE.matches(a)) return a
            if (System.nanoTime() > fin) return null
            Thread.sleep(200)
        }
    }

    private fun boucle() {
        while (!fini) {
            synchronized(verrou) { change = false }
            val liste = cles()
            if (liste.isNotEmpty()) try {
                preparer(liste)
                tor = Tor(binaire, listOf("--ignore-missing-torrc", "-f", File(dossier, "absent").path,
                    "--DataDirectory", File(dossier, "donnees").path, "--SocksPort", "0",
                    "--HiddenServiceDir", service.path, "--HiddenServiceVersion", "3",
                    "--HiddenServicePort", "8443 ${local.sentinelle.camera.coeur.Serveur.PORTE_TOR}:$port"), pid)
            } catch (_: java.io.IOException) { tor = null }
            val pret = System.nanoTime()
            var ecourte = false
            while (!fini) {
                synchronized(verrou) { if (!change && !fini) verrou.wait(5_000); ecourte = change }
                if (ecourte) break
                val t = tor
                if (liste.isEmpty()) continue
                if (t == null || !t.vivant) { synchronized(verrou) { if (!fini && !change) verrou.wait(15_000) }; break }
                // Reseau revenu sans que Tor s'en remette : on repart de zero.
                if (t.avancement < 100 && System.nanoTime() - pret > 600_000_000_000) break
            }
            // Laisse partir la reponse a la demande qui a provoque ce changement, parfois recue par Tor.
            if (ecourte && !fini) Thread.sleep(2_000)
            tor?.arreter(); tor = null
        }
    }

    private fun preparer(liste: List<String>) {
        val autorises = File(service, "authorized_clients")
        autorises.mkdirs()
        for (d in listOf(dossier, service, autorises)) prive(d)
        val voulus = liste.associateBy { "$it.auth" }
        autorises.listFiles()?.forEach { if (it.name !in voulus && !it.delete()) throw java.io.IOException("clé non retirée") }
        voulus.forEach { (nom, cle) -> File(autorises, nom).writeText("descriptor:x25519:$cle\n") }
    }

    companion object {
        val ADRESSE = Regex("[a-z2-7]{56}\\.onion")

        /** Tor refuse un dossier lisible par d'autres. */
        fun prive(d: File) {
            d.mkdirs()
            d.setReadable(false, false); d.setWritable(false, false); d.setExecutable(false, false)
            d.setReadable(true, true); d.setWritable(true, true); d.setExecutable(true, true)
        }
    }
}
