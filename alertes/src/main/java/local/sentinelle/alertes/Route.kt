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
 * dont le certificat est verifie de bout en bout. Ce n'est pas un VPN : il cohabite avec celui du telephone.
 */
object Route {
    private const val TAG = "SentinelleAlertes"
    private const val PORT_CAMERA = 8443
    private const val VALIDE_DIRECT = 60_000L
    private const val ESSAI_DIRECT = 300_000L
    private const val REPOS_TOR = 600_000L

    private enum class Voie { INCONNUE, DIRECTE, TOR }

    private class Lien(val entree: InputStream, val sortie: OutputStream, val parTor: Boolean, val fermer: () -> Unit)

    private lateinit var contexte: Context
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
    fun adresse(c: Context): String {
        relais?.let { return "127.0.0.1:${it.localPort}" }
        contexte = c.applicationContext
        val r = Reglages(contexte)
        val ici = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        // Port garde d'une fois a l'autre : la page garde ainsi la meme origine.
        val s = try { ServerSocket(r.port, 50, ici) } catch (_: IOException) { ServerSocket(0, 50, ici) }
        r.port = s.localPort
        relais = s
        thread(name = "relais", isDaemon = true) {
            while (true) {
                val client = try { s.accept() } catch (_: IOException) { Thread.sleep(200); continue }
                thread(name = "relais-liaison", isDaemon = true) { servir(client) }
            }
        }
        thread(name = "repos-tor", isDaemon = true) { while (true) { Thread.sleep(60_000); reposer() } }
        try {
            contexte.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(n: Network) { val autre = reseau != null && reseau != n; reseau = n; if (autre) recommencer() else synchronized(choix) { voie = Voie.INCONNUE } }
            })
        } catch (e: RuntimeException) { Log.w(TAG, "Reseau non suivi", e) }
        return "127.0.0.1:${s.localPort}"
    }

    /** Reseau ou adresse change : les liaisons ouvertes sont perdues, on choisit de nouveau. */
    fun recommencer() {
        synchronized(choix) { voie = Voie.INCONNUE }
        liens.forEach { it.fermer() }
        reveil?.invoke()
    }

    /** Efface la cle Tor de ce telephone. */
    fun oublier() {
        recommencer()
        synchronized(verrouTor) { tor?.arreter(); tor = null; if (::contexte.isInitialized) dossier().deleteRecursively() }
    }

    private fun dossier() = File(contexte.noBackupFilesDir, "tor")

    private fun servir(client: Socket) {
        val l = try { ouvrir() } catch (e: Exception) { Log.w(TAG, "Camera injoignable : ${e.message}"); client.close(); return }
        val lien = Lien(l.entree, l.sortie, l.parTor) { try { client.close() } catch (_: Exception) {}; l.fermer() }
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
        val r = Reglages(contexte)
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
            if (!t.attendre(45_000)) throw IOException("Tor en cours de connexion (${t.avancement} %)")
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
}
