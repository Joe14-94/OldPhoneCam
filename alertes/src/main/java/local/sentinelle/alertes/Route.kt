package local.sentinelle.alertes

import android.content.Context
import android.net.ConnectivityManager
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.net.Network
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import local.sentinelle.camera.coeur.Parc
import local.sentinelle.commun.ServiceTor
import local.sentinelle.commun.Tor
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Chemin vers la camera : liaison directe si elle repond avec le bon certificat, sinon Tor.
 * Un relais sur 127.0.0.1 offre la meme adresse a la page et aux alertes. Il ne voit passer que du HTTPS,
 * dont le certificat est verifie de bout en bout. Chaque camera a son relais, son Tor et sa cle : une panne ou une camera malveillante n'atteint pas les autres. Ce n'est pas un VPN : il cohabite avec celui du telephone.
 */
class Route private constructor(private val contexte: Context, private val id: String) {
    private enum class Voie { INCONNUE, DIRECTE, TOR }

    private class Lien(val entree: InputStream, val sortie: OutputStream, val parTor: Boolean, val fermer: () -> Unit)

    private var relais: ServerSocket? = null
    private val choix = Any()
    private var voie = Voie.INCONNUE
    private var verifie = 0L
    private val verrouTor = Any()
    private var tor: Tor? = null
    private var echecs = 0
    /** Tor ayant deja joint la camera : son premier echec suffit pour en changer. */
    private var aServi: Tor? = null
    private var reseau: Network? = null
    private var suivi: ConnectivityManager.NetworkCallback? = null
    @Volatile private var fini = false
    @Volatile private var usageTor = 0L
    @Volatile private var sondage = false
    private val ouvertesTor = AtomicInteger()
    private val liens = ConcurrentHashMap.newKeySet<Lien>()

    /** Ne pas couper une liaison que l'utilisateur regarde pour revenir au Wi-Fi. */
    @Volatile var occupe = false
    /** Appele quand un nouvel essai immediat a un sens. */
    @Volatile var reveil: (() -> Unit)? = null

    val parTor get() = voie == Voie.TOR

    /** Adresse locale du relais, lance si besoin. */
    @Synchronized
    fun adresse(): String {
        relais?.let { return "${it.inetAddress.hostAddress}:${it.localPort}" }
        val r = Reglages(contexte, id)
        val ici = InetAddress.getByAddress(byteArrayOf(127, 0, 0, r.hote.toByte()))
        // Port garde d'une fois a l'autre : la page garde ainsi la meme origine.
        val s = try { ServerSocket(r.port, 50, ici) } catch (_: IOException) { ServerSocket(0, 50, ici) }
        r.port = s.localPort
        relais = s
        thread(name = "relais", isDaemon = true) {
            while (!fini) {
                val client = try { s.accept() } catch (_: IOException) { Thread.sleep(200); continue }
                thread(name = "relais-liaison", isDaemon = true) { servir(client) }
            }
        }
        thread(name = "repos-tor", isDaemon = true) { while (!fini) { Thread.sleep(60_000); reposer() } }
        try {
            contexte.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(n: Network) { val autre = reseau != null && reseau != n; reseau = n; if (autre) recommencer() else synchronized(choix) { voie = Voie.INCONNUE } }
            }.also { suivi = it })
        } catch (e: RuntimeException) { Log.w(TAG, "Reseau non suivi", e) }
        return "${ici.hostAddress}:${s.localPort}"
    }

    /** Reseau ou adresse change : les liaisons ouvertes sont perdues, on choisit de nouveau. */
    fun recommencer() {
        synchronized(choix) { voie = Voie.INCONNUE }
        liens.forEach { it.fermer() }
        reveil?.invoke()
    }

    /** Camera oubliee : tout s'arrete, et la cle Tor de ce telephone pour elle est effacee. */
    @Synchronized
    private fun fermer() {
        fini = true; reveil = null
        try { relais?.close() } catch (_: IOException) {}
        suivi?.let { try { contexte.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } catch (_: RuntimeException) {} }
        suivi = null
        recommencer()
        synchronized(verrouTor) { tor?.arreter(); tor = null; dossier(contexte, id).deleteRecursively() }
    }

    private fun dossier() = dossier(contexte, id)

    private fun servir(client: Socket) {
        val l = try { ouvrir() } catch (e: Exception) { Log.w(TAG, "Camera injoignable : ${e.message}"); client.close(); return }
        val lien = Lien(l.entree, l.sortie, l.parTor) { try { client.close() } catch (_: Exception) {}; l.fermer() }
        // Une autre application de ce telephone pourrait ouvrir des liaisons sans fin.
        if (liens.size >= LIENS_MAX) { lien.fermer(); return }
        liens.add(lien)
        if (l.parTor) ouvertesTor.incrementAndGet()
        try {
            client.tcpNoDelay = true
            val retour = thread(name = "relais-retour", isDaemon = true) { copier(l.entree, client.getOutputStream()); lien.fermer() }
            copier(client.getInputStream(), l.sortie)
            lien.fermer()
            retour.join()
        } catch (_: IOException) { lien.fermer() } finally {
            liens.remove(lien)
            if (l.parTor) { usageTor = SystemClock.elapsedRealtime(); ouvertesTor.decrementAndGet() }
        }
    }

    private fun copier(e: InputStream, s: OutputStream) {
        val b = ByteArray(32768)
        try { while (true) { val n = e.read(b); if (n < 0) return; s.write(b, 0, n); s.flush() } } catch (_: IOException) {}
    }

    private fun ouvrir(): Lien {
        val r = Reglages(contexte, id)
        if (!choisirTor(r)) try { return direct(r) } catch (e: IOException) {
            synchronized(choix) { voie = Voie.INCONNUE }
            if (r.torAdresse.isEmpty() || sonder(r)) throw e
            synchronized(choix) { voie = Voie.TOR; verifie = SystemClock.elapsedRealtime() }
        }
        return parTor(r)
    }

    private fun choisirTor(r: Reglages): Boolean = synchronized(choix) {
        if (r.torAdresse.isEmpty()) return false
        val age = SystemClock.elapsedRealtime() - verifie
        when {
            voie == Voie.DIRECTE && age < VALIDE_DIRECT -> {}
            voie == Voie.TOR && age < ESSAI_DIRECT -> {}
            // Tor marche deja : la liaison directe est essayee a cote, sans faire attendre.
            voie == Voie.TOR -> { verifie = SystemClock.elapsedRealtime(); essayerRetour(r) }
            else -> { voie = if (sonder(r)) Voie.DIRECTE else Voie.TOR; verifie = SystemClock.elapsedRealtime() }
        }
        voie == Voie.TOR
    }

    private fun essayerRetour(r: Reglages) {
        if (sondage) return
        sondage = true
        thread(name = "retour-direct", isDaemon = true) {
            try {
                if (!occupe && sonder(r) && !occupe) {
                    synchronized(choix) { voie = Voie.DIRECTE; verifie = SystemClock.elapsedRealtime() }
                    liens.filter { it.parTor }.forEach { it.fermer() }
                }
            } finally { sondage = false }
        }
    }

    /** Vrai seulement si l'adresse directe repond avec le certificat de la camera : une autre maison peut avoir la meme adresse. */
    private fun sonder(r: Reglages): Boolean = try { Liaison(r.adresse, r.empreinte).verifier(3_000); true } catch (_: Exception) { false }

    private fun direct(r: Reglages): Lien {
        val s = Socket()
        try { s.connect(InetSocketAddress(r.adresse.substringBeforeLast(':'), r.adresse.substringAfterLast(':').toInt()), 5_000); s.tcpNoDelay = true }
        catch (e: Exception) { s.close(); throw e as? IOException ?: IOException(e) }
        return Lien(s.getInputStream(), s.getOutputStream(), false) { try { s.close() } catch (_: IOException) {} }
    }

    private fun parTor(r: Reglages): Lien {
        // Le telephone ne doit pas s'endormir au milieu de l'etablissement de la liaison.
        val eveil = contexte.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sentinelle:tor")
        eveil.acquire(120_000)
        usageTor = SystemClock.elapsedRealtime()
        var s: LocalSocket? = null
        var t: Tor? = null
        try {
            t = lancer(r)
            // Pendant que Tor demarre, la camera peut revenir sur le Wi-Fi, par exemple apres sa mise a jour.
            val limite = SystemClock.elapsedRealtime() + 45_000
            while (!t.attendre(5_000)) {
                if (sonder(r)) return direct(r).also { synchronized(choix) { voie = Voie.DIRECTE; verifie = SystemClock.elapsedRealtime() } }
                if (!t.vivant || SystemClock.elapsedRealtime() > limite) throw IOException("Tor en cours de connexion (${t.avancement} %)")
            }
            s = LocalSocket()
            s.connect(LocalSocketAddress(File(dossier(), "prise").path, LocalSocketAddress.Namespace.FILESYSTEM))
            s.soTimeout = 30_000
            Tor.relier(s.inputStream, s.outputStream, r.torAdresse, PORT_CAMERA)
            s.soTimeout = 0
            synchronized(verrouTor) { echecs = 0; aServi = t }
            val prise = s
            return Lien(prise.inputStream, prise.outputStream, true) {
                // close seul ne debloque pas une lecture en cours.
                try { prise.shutdownInput(); prise.shutdownOutput() } catch (_: IOException) {}
                try { prise.close() } catch (_: IOException) {}
            }
        } catch (e: IOException) {
            try { s?.close() } catch (_: IOException) {}
            // Ni l'un ni l'autre ne marche : le prochain essai recommence par la liaison directe, au lieu d'attendre cinq minutes.
            synchronized(choix) { voie = Voie.INCONNUE }
            synchronized(verrouTor) {
                echecs++
                // Apres un redemarrage de la camera, Tor garde l'ancien chemin : on repart d'un Tor neuf.
                if (t != null && t === tor && (echecs >= (if (t === aServi) 1 else 2) && t.avancement >= 100 && t.ageMs > 60_000 || t.ageMs > 180_000 && t.avancement < 100)) {
                    t.arreter(); tor = null; echecs = 0
                }
            }
            throw e
        } finally { if (eveil.isHeld) eveil.release() }
    }

    private fun lancer(r: Reglages): Tor = synchronized(verrouTor) {
        if (fini) throw IOException("caméra oubliée")
        tor?.takeIf { it.vivant }?.let { return it }
        val d = dossier()
        val cles = File(d, "cles")
        ServiceTor.prive(d); ServiceTor.prive(cles)
        val prise = File(d, "prise").apply { delete() }
        File(cles, "camera.auth_private").writeText("${r.torAdresse.removeSuffix(".onion")}:descriptor:x25519:${r.torPriveBase32()}\n")
        Tor(File(contexte.applicationInfo.nativeLibraryDir, "libTor.so"), listOf("--ignore-missing-torrc", "-f", File(d, "absent").path,
            "--DataDirectory", File(d, "donnees").path, "--ClientOnly", "1",
            // Prise limitee a cette application et aux adresses .onion.
            "--SocksPort", "unix:${prise.path} OnionTrafficOnly", "--ClientOnionAuthDir", cles.path,
            "--ReducedConnectionPadding", "1"), Process.myPid()).also { tor = it }
    }

    /** A la maison, Tor ne sert a rien : il est arrete pour menager la batterie. */
    private fun reposer() {
        if (ouvertesTor.get() > 0 || SystemClock.elapsedRealtime() - usageTor < REPOS_TOR) return
        synchronized(verrouTor) { tor?.arreter(); tor = null }
    }

    companion object {
        private const val TAG = "SentinelleAlertes"
        private const val PORT_CAMERA = 8443
        private const val VALIDE_DIRECT = 60_000L
        private const val ESSAI_DIRECT = 300_000L
        private const val LIENS_MAX = 40
        private const val REPOS_TOR = 600_000L
        private val routes = HashMap<String, Route>()

        fun de(c: Context, id: String): Route = synchronized(routes) { routes.getOrPut(id) { Route(c.applicationContext, id) } }
        fun oublier(c: Context, id: String) { synchronized(routes) { routes.remove(id) ?: Route(c.applicationContext, id) }.fermer() }
        private fun dossier(c: Context, id: String) = File(c.noBackupFilesDir, if (id == Parc.PREMIERE) "tor" else "tor-$id")
    }
}
