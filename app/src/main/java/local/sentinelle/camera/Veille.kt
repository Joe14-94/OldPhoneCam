package local.sentinelle.camera

import android.Manifest
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.camera2.CameraManager
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import local.sentinelle.camera.coeur.AccesTor
import local.sentinelle.camera.coeur.Adaptation
import local.sentinelle.camera.coeur.Alertes
import local.sentinelle.camera.coeur.Alimentation
import local.sentinelle.camera.coeur.Appareil
import local.sentinelle.camera.coeur.Chaleur
import local.sentinelle.camera.coeur.Charge
import local.sentinelle.camera.coeur.Clips
import local.sentinelle.camera.coeur.Coffre
import local.sentinelle.camera.coeur.Coin
import local.sentinelle.camera.coeur.DetecteurSon
import local.sentinelle.camera.coeur.Durees
import local.sentinelle.camera.coeur.Ecoute
import local.sentinelle.camera.coeur.Face
import local.sentinelle.camera.coeur.Invitation
import local.sentinelle.camera.coeur.Horloge
import local.sentinelle.camera.coeur.Invitations
import local.sentinelle.camera.coeur.Journal
import local.sentinelle.camera.coeur.Jumelages
import local.sentinelle.camera.coeur.Paquet
import local.sentinelle.camera.coeur.Secteur
import local.sentinelle.camera.coeur.Serveur
import local.sentinelle.camera.coeur.Sessions
import local.sentinelle.camera.coeur.Tri
import local.sentinelle.camera.coeur.Vision
import local.sentinelle.camera.coeur.Nettete
import local.sentinelle.camera.coeur.Cadrage
import local.sentinelle.camera.coeur.Voile
import local.sentinelle.camera.coeur.Zones
import local.sentinelle.camera.coeur.depuisHex
import local.sentinelle.camera.coeur.hex
import local.sentinelle.commun.Installation
import local.sentinelle.commun.ServiceTor
import java.io.File
import java.io.FileDescriptor
import java.io.PrintWriter
import kotlin.concurrent.thread

/** Service permanent : serveur local toujours actif, camera ouverte seulement si la surveillance est armee. */
class Veille : Service(), Appareil {
    private lateinit var reglages: Reglages
    private lateinit var clips: Clips
    private var cameras: Map<Face, Camera> = emptyMap()
    private val alertes by lazy { Alertes(monotone = SystemClock::elapsedRealtime, garde = File(filesDir, "alertes.txt")) }
    private val chaleur = Chaleur()
    private val reconnaissance by lazy { Reconnaissance(this) }
    private val hautParleur by lazy { HautParleur(this) }
    private val micro by lazy {
        Micro(this, { hautParleur.parle }) {
            // Un bruit n'a pas de place dans l'image : vue entiere de la premiere camera active.
            alertes.ajouter(Alertes.BRUIT) { cameras.values.firstNotNullOfOrNull { it.miniature() } }
            cameras.values.forEach { it.bruit() }
        }
    }
    @Volatile private var serveur: Serveur? = null
    private val accesTor by lazy { AccesTor(reglages.clesTor, { reglages.clesTor = it }) { tor?.changer() } }
    @Volatile private var tor: ServiceTor? = null
    private val invitations = Invitations { accesTor.retirer(Invitations.provisoire(it)) }

    /** Prepare un QR code. [cle] : cle des videos, que la camera ne garde pas. */
    /** Peut attendre l'adresse cachee : a appeler hors du fil d'affichage. */
    fun inviter(adresse: String, cle: ByteArray): Invitation =
        invitations.creer(adresse, Certificat.empreinte().replace(":", "").lowercase().depuisHex()!!, cle, accesTor, ::adresseTor)
    fun invitationPrise(id: String) = invitations.prise(id)
    fun annulerInvitation(id: String) = invitations.retirer(id)
    @Volatile private var detruit = false
    private var verrou: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    /** Extinction ou redemarrage demande, batterie vide : Android laisse quelques secondes. */
    private val extinction = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { Log.i(TAG, "Extinction : videos en cours rangees"); Camera.conclure(cameras.values, 8_000) }
    }

    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, d: Int, id: Int): Int {
        // Le micro a pu etre autorise depuis la creation du service.
        if (cameras.isNotEmpty()) try { passerAuPremierPlan(); appliquer() } catch (e: Exception) { Log.w(TAG, "Micro non pris en compte", e) }
        return START_STICKY
    }

    private fun passerAuPremierPlan() {
        val son = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or
            if (son) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
    }

    override fun onCreate() {
        super.onCreate()
        reglages = Reglages(this)
        val coffre = reglages.coffre()
        try {
            passerAuPremierPlan()
        } catch (e: Exception) {
            Log.e(TAG, "Service refuse par Android", e)
            Reprise.lancer(this)
            stopSelf(); return
        }
        if (coffre == null) { stopSelf(); return }
        val dossier = File(filesDir, "clips")
        val places = Adaptation.places(filesDir.usableSpace + (dossier.listFiles()?.sumOf { it.length() } ?: 0L))
        clips = Clips(dossier, octetsMax = if (reglages.place > 0) reglages.place * Clips.GO else places.videos, archivesMax = places.archives, libreMin = places.libre,
            dateFiable = Horloge(File(filesDir, "horloge.txt"), monotone = SystemClock::elapsedRealtime)::fiable, aCourt = { alertes.ajouter(Alertes.PLACE) })
        verrou = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sentinelle:veille").apply { acquire() }
        @Suppress("DEPRECATION")
        wifi = getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "sentinelle:wifi").apply { acquire() }
        cameras = Face.entries.associateWith { face ->
            Camera(this, face, { angle(face) }, micro, alertes, reconnaissance, chaleur) { id -> clips.Enregistrement(id, coffre) }.also { it.zones = reglages.zones(face); it.voile = reglages.voile(face); it.cadrage = reglages.cadrage(face); it.nettete = reglages.nettete(face); it.durees = reglages.durees; it.coin = reglages.coin; it.tri = reglages.tri; it.vision = reglages.vision }
        }
        Log.i(TAG, "Capteurs disponibles : ${disponibles.joinToString { it.code }}")
        appliquer()
        registerReceiver(extinction, IntentFilter(Intent.ACTION_SHUTDOWN))
        enCours = this
        // Invitations perdues avec le service precedent.
        accesTor.telephones().filter(Invitations::estProvisoire).forEach { accesTor.retirer(it) }
        tor = ServiceTor(File(applicationInfo.nativeLibraryDir, "libTor.so"), File(noBackupFilesDir, "tor"),
            android.os.Process.myPid(), Certificat.PORT) { accesTor.cles() }
        thread(name = "ouverture-serveur") {
            while (!detruit && serveur == null) {
                try {
                    val s = Serveur(Certificat.ecouter(), coffre, clips, this, Sessions(reglages.souvenirs, { reglages.souvenirs = it }), alertes,
                        Jumelages(reglages.jumelages) { reglages.jumelages = it }, accesTor,
                        invitations, journal) { nom ->
                        try { assets.open("web/$nom").use { it.readBytes() } } catch (_: Exception) { null }
                    }
                    serveur = s
                    if (detruit) s.arreter() else { s.demarrer(); Log.i(TAG, "Serveur actif") }
                } catch (e: Exception) { Log.e(TAG, "Serveur indisponible", e); Thread.sleep(5000) }
            }
        }
        hautParleur.preparer()
        thread(name = "sante") { surveillerSante() }
        thread(name = "purge") { while (!detruit) { clips.purger(); try { Thread.sleep(3_600_000) } catch (_: Exception) {} } }
    }

    /**
     * Diagnostic : « adb shell dumpsys activity service local.sentinelle.camera/.Veille ». Android le reserve a ADB.
     * Avec « clip », enregistre un clip chiffre d'essai. Aucune image ni aucun son n'est rendu.
     */
    override fun dump(fd: FileDescriptor?, w: PrintWriter, args: Array<out String>?) {
        if (args?.contains("clip") == true) cameras.values.forEach { it.essayer() }
        w.println("version=${Installation.nom(this)} arme=${reglages.arme} micro=${micro.etat} niveau=${micro.niveau.toInt()} pointe=${micro.pointe.toInt()} dernierBruit=${micro.dernierBruit} fond=${micro.fond.toInt()}")
        cameras.filterKeys { it in reglages.faces }.keys.forEach { f -> w.println("${f.code}=${etatDe(f)}") }
        w.println("secteur=${secteur(registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)))} coin=${reglages.coin.code} stockage=${clips.resume()}")
        w.println("clips=${clips.liste().size} serveur=${serveur != null}")
        w.println("reconnaissance=${reconnaissance.etat} duree=${reconnaissance.dureeMs}ms")
        cameras.forEach { (f, c) -> w.println("lumiere ${f.code} : ${c.lumiere()}") }
        cameras.forEach { (f, c) -> c.bilans().forEach { w.println("vehicule ${f.code} : $it") } }
        if (args?.contains("modele") == true) essayerModele(args.last(), w)
        if (args?.contains("diagnostic") == true) diagnostic().forEach { (n, v) -> w.println("$n : $v") }
        w.println("tor=${tor?.etat} telephonesTor=${accesTor.cles().size}")
    }

    /** Ce qu'OldPhoneCam a trouve sur ce telephone. Aucune image, aucune adresse, aucune cle. A appeler hors du fil d'affichage. */
    fun diagnostic(): List<Pair<String, String>> {
        val gestion = getSystemService(CameraManager::class.java)
        val memoire = ActivityManager.MemoryInfo().also { getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        val b = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val l = ArrayList<Pair<String, String>>()
        l += "Téléphone" to "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}"
        l += "Puissance" to "${Runtime.getRuntime().availableProcessors()} cœurs, ${"%.1f".format(memoire.totalMem / 1e9)} Go de mémoire vive"
        for (f in Face.entries) {
            val nom = when (f) { Face.ARRIERE -> "Caméra arrière"; Face.ZOOM -> "Caméra arrière zoom"; Face.AVANT -> "Caméra avant" }
            val id = Camera.identifiant(this, f)
            l += nom to if (id == null) "absente ou réservée par le fabricant" else {
                val t = try { "vidéo ${Camera.tailleVideo(gestion.getCameraCharacteristics(id))}" } catch (e: Exception) { "taille inconnue (${e.javaClass.simpleName})" }
                t + if (reglages.arme && f in reglages.faces) ", " + etatDe(f)?.replace("camera active", "active")?.replace("coupee", "coupée") else ", non utilisée"
            }
        }
        // Le Mi 8 filme avec deux capteurs arriere sans l'annoncer : l'absence d'annonce n'est pas un refus.
        l += "Deux caméras à la fois" to if (try { gestion.concurrentCameraIds.isNotEmpty() } catch (_: Exception) { false }) "annoncé par Android pour certaines caméras" else "non annoncé par Android : faites l'essai"
        l += "Micro" to when (micro.etat) { "coupe" -> "coupé"; "non autorise" -> "non autorisé"; "micro coupe par Android" -> "coupé par Android"; else -> micro.etat }
        l += "Reconnaissance" to when {
            reconnaissance.enPanne -> "en panne : chaque mouvement donnera une alerte"
            reconnaissance.dureeMs == 0L -> reconnaissance.etat
            else -> "${"%.1f".format(reconnaissance.dureeMs / 1000.0)} s par image" + if (reconnaissance.dureeMs > 2_500) " : lente, des passages rapides peuvent être manqués" else ""
        }
        val k = Adaptation.places(filesDir.usableSpace + clips.liste().sumOf { it.octets })
        l += "Place réservée" to "${"%.1f".format(k.videos / 1e9)} Go de vidéos, ${"%.1f".format(k.archives / 1e9)} Go d'archives"
        l += "Batterie" to "${b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)} %, ${(b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10} °C, " + if (secteur(b)) "sur secteur" else "débranchée"
        l += "Chaleur" to when (chaleur.palier) { 0 -> "normale"; 1 -> "élevée : analyses espacées"; else -> "forte : analyses espacées, une seule caméra" }
        l += "Limite de charge" to charge(this).texte
        l += "Clé de la caméra" to when (Certificat.materiel()) { true -> "dans un composant protégé du téléphone"; false -> "gardée par Android, sans composant protégé"; null -> "gardée par Android" }
        l += "Accès par Tor" to if (accesTor.cles().isEmpty()) "fermé : aucun téléphone relié" else tor?.etat?.substringBefore(' ').let { if (it == "100%") "prêt" else "en préparation ($it)" }
        l += "Reprise automatique" to if (Settings.canDrawOverlays(this)) "autorisée" else "non autorisée"
        l += "Autorisations" to if (packageManager.isAutoRevokeWhitelisted) "conservées même sans ouvrir l'application" else "Android peut les retirer après quelques mois"
        l += "Mise en veille" to if (getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) "OldPhoneCam en est dispensée" else "Android peut endormir OldPhoneCam"
        return l
    }

    /** « modele <image JPEG en base64> » : essaie la reconnaissance sur une image fournie, jamais sur celles des cameras. */
    private fun essayerModele(base64: String, w: PrintWriter) = try {
        val o = android.util.Base64.decode(base64, android.util.Base64.DEFAULT)
        val b = android.graphics.Bitmap.createScaledBitmap(android.graphics.BitmapFactory.decodeByteArray(o, 0, o.size), 640, 480, true)
        val n = ByteArray(640 * 480 * 3 / 2)
        for (y in 0 until 480) for (x in 0 until 640) {
            val p = b.getPixel(x, y)
            val r = p shr 16 and 255; val v = p shr 8 and 255; val u = p and 255
            n[y * 640 + x] = (0.299 * r + 0.587 * v + 0.114 * u).toInt().toByte()
            if (x % 2 == 0 && y % 2 == 0) {
                val c = 640 * 480 + y / 2 * 640 + x
                n[c] = (128 + 0.5 * r - 0.4187 * v - 0.0813 * u).toInt().coerceIn(0, 255).toByte()
                n[c + 1] = (128 - 0.1687 * r - 0.3313 * v + 0.5 * u).toInt().coerceIn(0, 255).toByte()
            }
        }
        // Android limite la duree d'un diagnostic : le resultat se lit dans le journal.
        w.println("essai lance, resultat dans le journal")
        repeat(3) {
            reconnaissance.chercher(n, 640, 480, local.sentinelle.camera.coeur.Carre.entier(640, 480), 0) { l ->
                Log.i(TAG, "Essai du modele, ${reconnaissance.dureeMs}ms : " + (l?.joinToString { "${it.genre.code} ${(it.score * 100).toInt()}% ${it.zone}" } ?: "echec"))
            }
        }
    } catch (e: Exception) { w.println("essai impossible : $e") }

    override fun onDestroy() {
        detruit = true
        if (enCours === this) enCours = null
        serveur?.arreter()
        tor?.arreter()
        try { unregisterReceiver(extinction) } catch (_: IllegalArgumentException) {}
        cameras.values.forEach { it.detruire() }
        if (cameras.isNotEmpty()) reconnaissance.arreter()
        micro.arreter()
        verrou?.let { if (it.isHeld) it.release() }
        wifi?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    /** Prise debranchee, batterie basse, chaleur : une alerte a chaque changement, pas a chaque mesure. */
    private fun surveillerSante() {
        val alimentation = Alimentation()
        var chaud = false
        while (!detruit) {
            invitations.purger()
            val b = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (b != null) {
                alimentation.mesurer(secteur(b), b.getIntExtra(BatteryManager.EXTRA_LEVEL, 100), SystemClock.elapsedRealtime()).forEach { alertes.ajouter(it) }
                val temp = b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
                if (chaleur.mesurer(temp)) { Log.i(TAG, "Chaleur : palier ${chaleur.palier}, ${temp / 10} degres"); appliquer() }
                if (temp >= 450 && !chaud) { chaud = true; alertes.ajouter(Alertes.CHALEUR) } else if (temp <= 400) chaud = false
            }
            try { Thread.sleep(10_000) } catch (_: InterruptedException) { return }
        }
    }

    private fun secteur(b: Intent?) = Secteur.lire(Settings.Global.getString(contentResolver, "sentinelle_secteur"), System.currentTimeMillis() / 1000)
        ?: ((b?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0)

    private val disponibles by lazy { Face.entries.filter { Camera.identifiant(this, it) != null } }

    private fun etatDe(face: Face) = if (face in chaleur.cameras(reglages.faces)) cameras[face]?.etat else "coupée, le téléphone est trop chaud"

    private fun angle(face: Face) = reglages.rotation(face).let { if (it < 0) cameras[face]?.capteur ?: 90 else it }

    /** Ferme d'abord les cameras inutiles, pour liberer le materiel avant d'ouvrir les autres. */
    @Synchronized
    private fun appliquer() {
        val voulues = if (reglages.arme) chaleur.cameras(reglages.faces) else emptyList()
        cameras.filterKeys { it !in voulues }.values.forEach { it.arreter() }
        cameras.filterKeys { it in voulues }.values.forEach { it.demarrer() }
        micro.ecoute = reglages.ecoute
        if (reglages.arme && reglages.ecoute.active) micro.demarrer() else micro.arreter()
        getSystemService(NotificationManager::class.java).notify(1, notification())
    }

    override val surveille get() = reglages.arme
    override val apiAndroid get() = Build.VERSION.SDK_INT
    override val alimentation get() = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)).let { (it?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1) to secteur(it) }

    private val journal by lazy { Journal(File(filesDir, "connexions.txt")) }

    /** Bouton de l'ecran de ce telephone. */
    fun activerIci() {
        if (!reglages.arme) journal.noter(Journal.Acces.ACTIVE, "local", modele = Build.MODEL)
        armer(true)
    }

    override fun armer(actif: Boolean) {
        val change = reglages.arme != actif
        // D'abord l'etat : l'alerte reveille aussitot les telephones, qui le lisent.
        reglages.arme = actif
        if (change) alertes.ajouter(if (actif) Alertes.ARME else Alertes.DESARME)
        appliquer()
    }

    override fun choisir(faces: List<Face>) { reglages.faces = faces; appliquer() }
    override fun tourner(face: Face) = reglages.tourner(face, (angle(face) + 90) % 360)
    override fun ecouter(ecoute: Ecoute) { reglages.ecoute = ecoute; appliquer() }
    override fun parler(pcm: ByteArray) = hautParleur.jouer(pcm)
    override fun message(nom: String) = hautParleur.message(nom)
    override fun reserver(go: Int) { reglages.place = go }
    override fun prolonger(durees: Durees) { reglages.durees = durees; cameras.values.forEach { it.durees = durees } }
    override fun horodater(coin: Coin) { reglages.coin = coin; cameras.values.forEach { it.coin = coin } }
    override fun voir(v: Vision) { reglages.vision = v; cameras.values.forEach { it.vision = v } }
    override fun trier(tri: Tri) { reglages.tri = tri; cameras.values.forEach { it.tri = tri } }
    override fun masquer(face: Face, v: Voile) { reglages.masquer(face, v); cameras[face]?.voile = v }
    override fun cadrer(face: Face, c: Cadrage) { reglages.cadrer(face, c); cameras[face]?.let { it.cadrage = c; it.viser(false) } }
    override fun viser(face: Face, actif: Boolean) { cameras[face]?.viser(actif) }
    override fun focaliser(face: Face, n: Nettete) { reglages.focaliser(face, n); cameras[face]?.nettete = n }
    override fun delimiter(face: Face, zones: Zones) { reglages.delimiter(face, zones); cameras[face]?.zones = zones }
    /** Copie hors de l'application : Android ne lit la version que dans un vrai fichier. */
    private val embarquee by lazy {
        try {
            val f = File(cacheDir, "alertes.apk")
            assets.open("alertes.apk").use { e -> f.outputStream().use { e.copyTo(it) } }
            val v = packageManager.getPackageArchiveInfo(f.path, 0)!!
            Paquet(f, v.longVersionCode, v.versionName ?: "", Coffre.sha256(f.readBytes()).hex())
        } catch (e: Exception) { Log.e(TAG, "Alertes non embarquee", e); null }
    }
    override fun alertesEmbarquee() = embarquee?.takeIf { it.fichier.exists() }

    override fun adresseTor() = tor?.adresse(20_000)

    override fun mettreAJour(apk: ByteArray): String? = try {
        Installation.lancer(this, apk); null
    } catch (e: Exception) { Log.w(TAG, "Mise a jour refusee", e); e.message ?: "mise à jour impossible" }

    override fun enregistrer() = cameras.values.forEach { it.declencher() }
    override fun image(face: Face) = cameras[face]?.jpeg()
    override fun direct(face: Face, son: Boolean) = cameras[face]?.regarder(son)

    override fun etatJson(): String {
        val b = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val niveau = b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val temp = (b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10
        val vues = reglages.faces.joinToString(",") {
            """{"face":"${it.code}","etat":"${etatDe(it)}","rotation":${angle(it)},"zones":"${reglages.zones(it).texte}","voile":"${reglages.voile(it).texte}","cadrage":"${cameras[it]?.enPlace?.texte ?: "0,0,1000"}","voulu":"${reglages.cadrage(it).texte}","nettete":"${reglages.nettete(it).code}","objectif":"${cameras[it]?.objectif?.code ?: ""}","visible":[${cameras[it]?.visible ?: "1,1"}]}"""
        }
        return """{"version":"${Installation.nom(this)}","arme":${reglages.arme},"disponibles":[${disponibles.joinToString(",") { "\"${it.code}\"" }}],"choisis":[${reglages.faces.joinToString(",") { "\"${it.code}\"" }}],"detectionSon":"${reglages.ecoute.detection.code}","sonVideo":${reglages.ecoute.son},"etatMicro":"${micro.etat}","fond":${micro.fond.toInt()},"pointe":${micro.pointe.toInt()},"seuil":${DetecteurSon.seuil(micro.fond, reglages.ecoute.detection.marge ?: 0f).toInt()},"dernierBruit":${micro.dernierBruit},"avant":${reglages.durees.avant},"apres":${reglages.durees.apres},"coin":"${reglages.coin.code}","tri":"${reglages.tri.code}","vision":"${reglages.vision.code}","secteur":${secteur(b)},"reconnaissance":${!reconnaissance.enPanne},"cameras":[$vues],"batterie":$niveau,"temperature":$temp,"chaleur":${chaleur.palier},"libre_go":${filesDir.usableSpace / 1_000_000_000}}"""
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("veille", "Surveillance", NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(this, "veille").setSmallIcon(R.drawable.icone)
            .setContentTitle(if (reglages.arme) "Surveillance activée" else "Surveillance désactivée : rien n'est filmé").setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, Ecran::class.java), PendingIntent.FLAG_IMMUTABLE)).build()
    }

    companion object {
        private const val TAG = "Sentinelle"
        /** Service actif, pour l'ecran de diagnostic. */
        @Volatile var enCours: Veille? = null; private set
        /** Le script root publie regulierement l'etat de la prise, et si sa derniere commande de charge a ete acceptee. */
        fun charge(c: Context) = Charge.lire(Settings.Global.getString(c.contentResolver, "sentinelle_secteur"),
            Settings.Global.getString(c.contentResolver, "sentinelle_charge"), System.currentTimeMillis() / 1000)
        fun lancer(c: Context) { c.startForegroundService(Intent(c, Veille::class.java)) }
    }
}

class Demarrage : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if ((i.action != Intent.ACTION_BOOT_COMPLETED && i.action != Intent.ACTION_MY_PACKAGE_REPLACED) || Reglages(c).coffre() == null) return
        Reprise.lancer(c)
    }
}
