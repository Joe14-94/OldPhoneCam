package local.sentinelle.alertes

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import local.sentinelle.camera.coeur.Alertes
import local.sentinelle.camera.coeur.Vigie
import local.sentinelle.commun.Installation
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import kotlin.concurrent.thread

/** Garde une liaison ouverte avec la camera et affiche les alertes, sans service tiers. */
class Ecoute : Service() {
    private val vigie = Vigie()
    private var fil: Thread? = null
    private val signal = Object()
    @Volatile private var detruit = false
    private lateinit var notes: NotificationManager
    private var texteEtat = ""
    private val veille by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sentinelle:alerte").apply { setReferenceCounted(false) }
    }
    @Volatile private var liaison: Liaison? = null
    /** Debut de l'attente en cours, ou 0. */
    @Volatile private var attente = 0L

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notes = getSystemService(NotificationManager::class.java)
        notes.createNotificationChannel(NotificationChannel("liaison", "Liaison avec la caméra", NotificationManager.IMPORTANCE_LOW))
        notes.createNotificationChannel(NotificationChannel("alertes", "Alertes", NotificationManager.IMPORTANCE_HIGH))
        notes.createNotificationChannel(NotificationChannel("infos", "Informations", NotificationManager.IMPORTANCE_DEFAULT))
        startForeground(1, etat("Connexion à la caméra…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    }

    override fun onStartCommand(i: Intent?, d: Int, id: Int): Int {
        if (!Reglages(this).jumele) { stopSelf(); return START_NOT_STICKY }
        if (!Reglages(this).refuse) Reveil.programmer(this)
        // Le reveil periodique ecourte aussi une pause en cours.
        synchronized(signal) { signal.notifyAll() }
        // En veille, le delai d'attente d'Android ne s'ecoule pas : une liaison morte resterait ouverte des heures.
        attente.let { if (it != 0L && SystemClock.elapsedRealtime() - it > ATTENTE_MAX) {
            Log.w(TAG, "Liaison muette, coupee")
            veille.acquire(30_000)
            liaison?.let { l -> thread(name = "coupure") { l.couper() } }
        } }
        if (fil == null) fil = thread(name = "ecoute") { boucle() }
        return START_STICKY
    }

    override fun onDestroy() { detruit = true; joignable = null; arme = null; fil?.interrupt(); super.onDestroy() }

    private fun boucle() {
        // Reprend apres la derniere alerte affichee : un redemarrage ne doit pas rejouer les anciennes.
        val lu = Reglages(this).lu?.split('/')
        var premier = lu == null
        var instance = lu?.getOrNull(0) ?: "-"
        var numero = lu?.getOrNull(1)?.toLongOrNull() ?: 0L
        var debutPanne = 0L
        var pause = 2_000L
        var aVerifier = true
        var prochainTor = 0L
        var prochaineVersion = 0L
        var prochainePublication = 0L
        Route.reveil = { synchronized(signal) { signal.notifyAll() } }
        while (!detruit) {
            val r = Reglages(this)
            try {
                // Juste le temps d'envoyer la demande : la reponse de la camera reveille le telephone.
                veille.acquire(if (liaison == null || debutPanne != 0L) 20_000 else 2_500)
                val liaison = this.liaison ?: Liaison(Route.adresse(this), r.empreinte).also { this.liaison = it }
                attente = SystemClock.elapsedRealtime()
                val rep = try { liaison.appeler("/api/alertes/$instance/$numero", entetes = mapOf("X-Alertes" to r.jeton), attenteMs = 70_000) } finally { attente = 0 }
                veille.acquire(60_000)
                if (rep.code == 401) {
                    joignable = null
                    if (!r.refuse) { r.refuse = true; alerter(4, "alertes", "Ce téléphone n'est plus relié à la caméra", "Il ne reçoit plus d'alertes. Ouvrez OldPhoneCam Alertes pour le relier de nouveau.") }
                    stopSelf(); return
                }
                if (rep.code != 200) throw java.io.IOException("réponse ${rep.code}")
                val j = JSONObject(rep.texte)
                if (r.refuse) { r.refuse = false; notes.cancel(4); Reveil.programmer(this) }
                if (vigie.contact(SystemClock.elapsedRealtime()) == Vigie.Avis.RETOUR) {
                    notes.cancel(2)
                    alerter(3, "infos", "La caméra répond de nouveau", heure(System.currentTimeMillis()))
                }
                joignable = true
                debutPanne = 0
                // Une camera d'avant la version 0.17.0 ne donne pas cette information.
                arme = if (j.has("arme")) j.getBoolean("arme") else null
                montrerEtat((if (Route.parTor) "Liaison active par Tor" else "Liaison active") + if (arme == false) ", surveillance désarmée" else "")
                if (r.torAInscrire && SystemClock.elapsedRealtime() >= prochainTor) {
                    prochainTor = SystemClock.elapsedRealtime() + 600_000
                    try { if (liaison.inscrireTor(r)) Log.i(TAG, "Acces par Tor inscrit") } catch (e: Exception) { Log.w(TAG, "Acces par Tor non inscrit", e) }
                }
                val liste = j.getJSONArray("evenements")
                // Au premier contact, les alertes sont anterieures au jumelage. Ensuite, une seule notification par type, avec leur nombre.
                if (!premier) (0 until liste.length()).map(liste::getJSONObject)
                    .groupBy { ident(it.getString("type"), it.optString("objet")) }.values.forEach { groupe ->
                        val e = groupe.last()
                        evenement(e.getString("type"), e.getLong("heure"), e.optString("objet"), e.optString("sorte"), groupe.size)
                        illustrer(e.getString("type"), e.getLong("heure"), j.getString("instance"), e.optLong("numero"), e.optBoolean("image"), e.optString("objet"), e.optString("sorte"), groupe.size)
                    }
                premier = false
                // La camera redemarre quand elle est mise a jour : c'est le moment de comparer les versions.
                if (instance != j.getString("instance")) { aVerifier = true; prochaineVersion = 0 }
                instance = j.getString("instance"); numero = j.getLong("numero")
                "$instance/$numero".let { if (r.lu != it) r.lu = it }
                pause = 2_000
                if (SystemClock.elapsedRealtime() >= prochainePublication) {
                    prochainePublication = SystemClock.elapsedRealtime() + 3_600_000
                    thread(name = "publication") { try { Publication.surveiller(this) } catch (e: Exception) { Log.w(TAG, "GitHub injoignable : ${e.javaClass.simpleName}") } }
                }
                // Pas pendant que l'utilisateur regarde la camera : l'installation ferme l'application.
                if (aVerifier && !Vue.visible && SystemClock.elapsedRealtime() >= prochaineVersion) {
                    aVerifier = !verifierVersion(liaison, r)
                    prochaineVersion = SystemClock.elapsedRealtime() + 1_800_000
                }
            } catch (e: Exception) {
                if (detruit) return
                val maintenant = SystemClock.elapsedRealtime()
                if (debutPanne == 0L) debutPanne = maintenant
                val enLigne = enLigne()
                // Reste eveille le temps de conclure, puis laisse dormir le telephone entre les essais.
                veille.acquire(if (enLigne && maintenant - debutPanne < 300_000) 120_000 else 10_000)
                Log.w(TAG, "Liaison interrompue : ${e.javaClass.simpleName}")
                joignable = false
                montrerEtat(if (enLigne) "Caméra injoignable, nouvel essai…" else "Ce téléphone est hors ligne")
                if (vigie.echec(maintenant, enLigne) == Vigie.Avis.SILENCE)
                    alerter(2, "alertes", "La caméra ne répond plus", "Coupure de courant, ou de réseau possible.")
                try { synchronized(signal) { signal.wait(pause) } } catch (_: InterruptedException) { return }
                pause = minOf(60_000, pause * 2)
            }
        }
    }

    /** Faux si la camera ou le reseau a manque : a refaire plus tard. */
    private fun verifierVersion(l: Liaison, r: Reglages): Boolean {
        try {
            val v = l.version() ?: return true
            if (v.code <= Installation.version(this) || v.code == r.essai) return true
            if (!packageManager.canRequestPackageInstalls()) {
                Installation.avertir(this, "Mise à jour ${v.nom} disponible", "Touchez pour l'installer.", Intent(this, Ecran::class.java))
                return true
            }
            val apk = l.telecharger(v)
            // Apres le telechargement : seul un refus d'Android ne doit pas etre redemande.
            r.essai = v.code
            Installation.lancer(this, apk)
        } catch (e: java.io.IOException) { Log.w(TAG, "Mise a jour remise a plus tard", e); return false }
        catch (e: Exception) { Log.w(TAG, "Mise a jour impossible", e) }
        return true
    }

    private fun enLigne(): Boolean {
        val c = getSystemService(ConnectivityManager::class.java)
        return c.getNetworkCapabilities(c.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    private fun heure(t: Long): String {
        val jour = DateFormat.getDateInstance(DateFormat.SHORT)
        val h = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(t))
        return if (jour.format(Date(t)) == jour.format(Date())) h else "${jour.format(Date(t))} à $h"
    }
    private fun detail(t: Long, nombre: Int) = heure(t) + if (nombre > 1) ", $nombre alertes pendant la coupure" else ""

    /** Une personne et un vehicule ont chacun leur notification : l'un ne remplace pas l'autre. */
    private fun ident(type: String, objet: String) = when (type) {
        Alertes.MOUVEMENT -> if (objet == "vehicule") 17 else 10
        Alertes.BRUIT -> 16
        Alertes.PANNE -> 11
        Alertes.DEBRANCHE, Alertes.REBRANCHE -> 12
        Alertes.BATTERIE, Alertes.CRITIQUE -> 13
        Alertes.CHALEUR -> 14
        Alertes.MASQUEE -> 18
        Alertes.STOCKAGE -> 19
        Alertes.PLACE -> 20
        else -> 15
    }

    private fun titreMouvement(objet: String, sorte: String) = when (objet) {
        "personne" -> "Personne détectée"
        "vehicule" -> when (sorte) {
            "voiture" -> "Voiture détectée"
            "camion" -> "Camion détecté"
            "moto" -> "Moto détectée"
            "bus" -> "Bus détecté"
            "velo" -> "Vélo détecté"
            else -> "Véhicule détecté"
        }
        else -> "Mouvement détecté"
    }

    private fun evenement(type: String, t: Long, objet: String, sorte: String, nombre: Int) {
        val h = detail(t, nombre)
        when (type) {
            Alertes.MOUVEMENT -> alerter(ident(type, objet), "alertes", titreMouvement(objet, sorte), h)
            Alertes.BRUIT -> alerter(16, "alertes", "Bruit détecté", h)
            Alertes.PANNE -> alerter(11, "alertes", "La caméra est en panne", h)
            Alertes.DEBRANCHE -> alerter(12, "alertes", "Alimentation de la caméra coupée", h)
            Alertes.REBRANCHE -> alerter(12, "infos", "Alimentation de la caméra rétablie", h)
            Alertes.BATTERIE -> alerter(13, "alertes", "Batterie de la caméra faible", h)
            Alertes.CRITIQUE -> alerter(13, "alertes", "Batterie de la caméra presque vide", h)
            Alertes.MASQUEE -> alerter(18, "alertes", MASQUEE, h)
            Alertes.STOCKAGE -> alerter(19, "alertes", "Une vidéo n'a pas pu être enregistrée", h)
            Alertes.PLACE -> alerter(20, "alertes", "La caméra n'a presque plus de place", h)
            Alertes.CHALEUR -> alerter(14, "alertes", "La caméra chauffe trop : mettez-la à l'ombre", h)
            Alertes.ARME -> alerter(15, "infos", "Surveillance armée", h)
            Alertes.DESARME -> alerter(15, "infos", "Surveillance désarmée", h)
        }
    }

    /** Derniere alerte affichee pour chaque type : une miniature en retard ne doit pas illustrer l'alerte suivante. */
    private val dernieres = java.util.concurrent.ConcurrentHashMap<Int, String>()

    /** L'alerte est deja affichee : la miniature s'y ajoute ensuite, sans nouvelle sonnerie. */
    private fun illustrer(type: String, t: Long, instance: String, numero: Long, image: Boolean, objet: String, sorte: String, nombre: Int) {
        val (id, titre) = when (type) {
            Alertes.MOUVEMENT -> ident(type, objet) to titreMouvement(objet, sorte)
            Alertes.BRUIT -> 16 to "Bruit détecté"
            Alertes.MASQUEE -> 18 to MASQUEE
            else -> return
        }
        val cle = "$instance/$numero"
        dernieres[id] = cle
        if (!image) return
        val r = Reglages(this)
        val jeton = r.acces()?.first ?: return
        thread(name = "miniature") {
            val eveil = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sentinelle:miniature")
            eveil.acquire(120_000)
            try {
                // La camera garde la meilleure image des deux premieres secondes.
                Thread.sleep(2_500)
                for (essai in 0 until 2) try {
                    val o = Liaison(Route.adresse(this), r.empreinte).miniature(instance, numero, jeton) ?: break
                    val b = BitmapFactory.decodeByteArray(o, 0, o.size) ?: break
                    // Alerte remplacee, ou deja effacee par l'utilisateur.
                    if (detruit || dernieres[id] != cle || notes.activeNotifications.none { it.id == id }) break
                    val h = detail(t, nombre)
                    val simple = base("alertes", titre, Vue::class.java, "videos").setContentText(h).build()
                    notes.notify(id, base("alertes", titre, Vue::class.java, "videos").setContentText(h).setAutoCancel(true).setOnlyAlertOnce(true)
                        .setLargeIcon(b).setStyle(Notification.BigPictureStyle().bigPicture(elargir(b)).bigLargeIcon(null as Bitmap?))
                        // Affichee a la place si l'ecran verrouille masque les contenus sensibles.
                        .setPublicVersion(simple).build())
                    break
                } catch (e: java.io.IOException) { Log.w(TAG, "Miniature non recue : ${e.javaClass.simpleName}"); Thread.sleep(3_000) }
            } catch (e: Exception) { Log.w(TAG, "Miniature abandonnee", e) }
            finally { if (eveil.isHeld) eveil.release() }
        }
    }

    /** Android rogne une image trop haute : des bandes sur les cotes la gardent entiere. */
    private fun elargir(b: Bitmap): Bitmap {
        val l = b.height * 16 / 9
        if (b.width >= l) return b
        return Bitmap.createBitmap(l, b.height, Bitmap.Config.ARGB_8888).also {
            Canvas(it).apply { drawColor(Color.BLACK); drawBitmap(b, (l - b.width) / 2f, 0f, null) }
        }
    }

    /** Retour depuis une notification : l'accueil, ou se trouvent la version et les reglages, et non la sortie. */
    private fun base(canal: String, titre: String, cible: Class<*>, rubrique: String = "direct"): Notification.Builder {
        val pile = if (cible == Ecran::class.java) arrayOf(Intent(this, Ecran::class.java))
            else arrayOf(Intent(this, Ecran::class.java), Intent(this, cible).setAction(rubrique).putExtra(Vue.RUBRIQUE, rubrique))
        pile[0].addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return Notification.Builder(this, canal).setSmallIcon(R.drawable.icone).setColor(getColor(R.color.action))
            .setContentTitle(titre).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(PendingIntent.getActivities(this, if (cible == Ecran::class.java) 0 else if (rubrique == "videos") 1 else 2, pile, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    }

    private fun alerter(id: Int, canal: String, titre: String, texte: String) =
        notes.notify(id, base(canal, titre, Vue::class.java, if (id == 10 || id == 16 || id == 17) "videos" else "direct").setContentText(texte).setAutoCancel(true).build())

    private fun etat(t: String) = base("liaison", t, Ecran::class.java).setOngoing(true).build()

    private fun montrerEtat(t: String) { if (t != texteEtat) { texteEtat = t; notes.notify(1, etat(t)) } }

    companion object {
        private const val TAG = "SentinelleAlertes"
        private const val MASQUEE = "Caméra masquée, déplacée ou sans lumière"
        /** Dernier contact avec la camera ; null tant qu'il n'a pas ete essaye. */
        @Volatile var joignable: Boolean? = null; private set
        /** Surveillance active ou non ; null si on ne le sait pas. */
        @Volatile var arme: Boolean? = null; private set
        /** La camera rend la main au bout de 50 secondes au plus. */
        private const val ATTENTE_MAX = 90_000L
        fun lancer(c: Context) { c.startForegroundService(Intent(c, Ecoute::class.java)) }
    }
}

/** Relance l'ecoute au demarrage et environ toutes les dix minutes, meme en veille. */
class Reveil : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (!Reglages(c).jumele || Reglages(c).refuse) return
        programmer(c)
        try { Ecoute.lancer(c) } catch (e: Exception) { Log.e("SentinelleAlertes", "Relance refusee", e) }
    }

    companion object {
        fun programmer(c: Context) {
            val p = PendingIntent.getBroadcast(c, 0, Intent(c, Reveil::class.java), PendingIntent.FLAG_IMMUTABLE)
            c.getSystemService(AlarmManager::class.java)
                .setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 600_000, p)
        }
    }
}
