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
import local.sentinelle.camera.coeur.Avis
import local.sentinelle.camera.coeur.Parc
import local.sentinelle.camera.coeur.Recu
import local.sentinelle.camera.coeur.Retour
import local.sentinelle.camera.coeur.Vigie
import local.sentinelle.commun.Installation
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import kotlin.concurrent.thread

/** Garde une liaison ouverte avec chaque camera et affiche les alertes, sans service tiers. */
class Ecoute : Service() {
    private lateinit var notes: NotificationManager
    private var texteEtat = ""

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
        val connues = Cameras.liste(this)
        suivis.keys.filter { it !in connues }.forEach { suivis.remove(it)?.arreter() }
        // Une camera qui refuse ce telephone n'est de nouveau essayee qu'a l'ouverture de l'application.
        val tout = i?.getBooleanExtra(TOUT, false) == true
        for (c in connues) {
            val s = suivis[c]
            if (s != null) s.relancer() else if (tout || !Reglages(this, c).refuse) Suivi(c).also { suivis[c] = it }.demarrer()
        }
        if (suivis.isEmpty()) { stopSelf(); return START_NOT_STICKY }
        if (connues.any { !Reglages(this, it).refuse }) Reveil.programmer(this)
        montrerEtat()
        return START_STICKY
    }

    override fun onDestroy() { suivis.values.forEach { it.arreter() }; suivis.clear(); super.onDestroy() }

    /** Suivi d'une camera : sa liaison, ses pannes et ses alertes ne dependent pas des autres. [id] sert aussi d'etiquette a ses notifications. */
    private inner class Suivi(val id: String) {
        private val vigie = Vigie()
        private val route = Route.de(this@Ecoute, id)
        private val signal = Object()
        @Volatile private var detruit = false
        private val veille = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sentinelle:alerte").apply { setReferenceCounted(false) }
        @Volatile private var liaison: Liaison? = null
        /** Debut de l'attente en cours, ou 0. */
        @Volatile private var attente = 0L
        /** Dernier contact avec la camera ; null tant qu'il n'a pas ete essaye. */
        @Volatile var joignable: Boolean? = null
        /** Surveillance active ou non ; null si on ne le sait pas. */
        @Volatile var arme: Boolean? = null
        /** Etat que la camera vient de confirmer : jusqu'a cet instant, une reponse partie avant ne le remplace pas. */
        @Volatile var certainJusqua = 0L
        /** Batterie et cable ; null pour une camera d'avant la version 0.24.1. */
        @Volatile var batterie: Int? = null
        @Volatile var secteur: Boolean? = null
        /** Droits de ce telephone. Faux pour une camera d'avant la version 0.28.0. */
        @Volatile var consultation = false
        private val fil = thread(name = "ecoute-$id", start = false) { boucle() }

        fun demarrer() = fil.start()

        fun relancer() {
            // Le reveil periodique ecourte aussi une pause en cours.
            synchronized(signal) { signal.notifyAll() }
            // En veille, le delai d'attente d'Android ne s'ecoule pas : une liaison morte resterait ouverte des heures.
            attente.let { if (it != 0L && SystemClock.elapsedRealtime() - it > ATTENTE_MAX) {
                Log.w(TAG, "Liaison muette, coupee")
                veille.acquire(30_000)
                liaison?.let { l -> thread(name = "coupure") { l.couper() } }
            } }
        }

        fun arreter() {
            detruit = true
            fil.interrupt()
            liaison?.let { l -> thread(name = "coupure") { l.couper() } }
        }

        /** Telephone refuse par cette camera : les autres restent suivies. */
        private fun terminer() { detruit = true; android.os.Handler(mainLooper).post { suivis.remove(id, this); if (suivis.isEmpty()) stopSelf() else montrerEtat() } }

        private fun boucle() {
            // Reprend apres la derniere alerte affichee : un redemarrage ne doit pas rejouer les anciennes.
            val lu = Reglages(this@Ecoute, id).lu?.split('/')
            var premier = lu == null
            var instance = lu?.getOrNull(0) ?: "-"
            var numero = lu?.getOrNull(1)?.toLongOrNull() ?: 0L
            var debutPanne = 0L
            var pause = 2_000L
            var aVerifier = true
            var prochainTor = 0L
            var prochaineVersion = 0L
            var prochainePublication = 0L
            route.reveil = { synchronized(signal) { signal.notifyAll() } }
            while (!detruit) {
                val r = Reglages(this@Ecoute, id)
                try {
                    // Juste le temps d'envoyer la demande : la reponse de la camera reveille le telephone.
                    veille.acquire(if (liaison == null || debutPanne != 0L) 20_000 else 2_500)
                    val liaison = this.liaison ?: Liaison(route.adresse(), r.empreinte).also { this.liaison = it }
                    // La demande d'alertes peut attendre 50 secondes sans rien dire : ce contact-ci repond tout de suite.
                    if (joignable != true) r.retour?.let { liaison.version(); if (it.cause == Retour.ALERTES) revenue(r); joignable = true; montrerEtat() }
                    attente = SystemClock.elapsedRealtime()
                    val rep = try { liaison.appeler("/api/alertes/$instance/$numero", entetes = mapOf("X-Alertes" to r.jeton), attenteMs = 70_000) } finally { attente = 0 }
                    veille.acquire(60_000)
                    if (detruit) return
                    if (rep.code == 401) {
                        joignable = null
                        if (!r.refuse) { r.refuse = true; garder(Avis.REFUS); alerter(REFUSE, "alertes", "Ce téléphone n'est plus relié à la caméra", "Il ne reçoit plus d'alertes. Ouvrez OldPhoneCam Alertes pour le relier de nouveau.") }
                        terminer(); return
                    }
                    if (rep.code != 200) throw java.io.IOException("réponse ${rep.code}")
                    val j = JSONObject(rep.texte)
                    if (r.refuse) { r.refuse = false; notes.cancel(id, REFUSE); Reveil.programmer(this@Ecoute) }
                    if (vigie.contact(SystemClock.elapsedRealtime()) == Vigie.Avis.RETOUR) {
                        notes.cancel(id, 2)
                        garder(Avis.RETOUR)
                        alerter(3, "infos", "La caméra répond de nouveau", heure(System.currentTimeMillis()), HISTORIQUE)
                    }
                    // La camera repond encore un peu avant de redemarrer : seule une nouvelle instance prouve son retour.
                    if (instance != j.getString("instance")) revenue(r)
                    joignable = true
                    debutPanne = 0
                    // Une camera d'avant la version 0.17.0 ne donne pas cette information.
                    if (SystemClock.elapsedRealtime() >= certainJusqua) arme = if (j.has("arme")) j.getBoolean("arme") else null
                    batterie = if (j.has("batterie")) j.getInt("batterie") else null
                    j.optInt("android").let { if (it > 0 && it != r.android) r.android = it }
                    secteur = if (j.has("secteur")) j.getBoolean("secteur") else null
                    consultation = j.optBoolean("consultation")
                    montrerEtat()
                    if (r.torAInscrire && SystemClock.elapsedRealtime() >= prochainTor) {
                        prochainTor = SystemClock.elapsedRealtime() + 600_000
                        try { if (liaison.inscrireTor(r)) Log.i(TAG, "Acces par Tor inscrit") } catch (e: Exception) { Log.w(TAG, "Acces par Tor non inscrit", e) }
                    }
                    val liste = j.getJSONArray("evenements")
                    // Au premier contact, les alertes sont anterieures au jumelage. Ensuite, une seule notification par type, avec leur nombre.
                    val recues = if (premier) emptyList() else (0 until liste.length()).map(liste::getJSONObject)
                    val groupes = recues.groupBy { ident(it.getString("type"), it.optString("objet")) }.values
                    ranger(j.getString("instance"), recues, groupes.mapTo(HashSet()) { it.last() })
                    groupes.forEach { groupe ->
                            val e = groupe.last()
                            val ouverture = ouverture(j.getString("instance"), e)
                            evenement(e.getString("type"), e.getLong("heure"), e.optString("objet"), e.optString("sorte"), groupe.size, ouverture)
                            illustrer(e.getString("type"), e.getLong("heure"), j.getString("instance"), e.optLong("numero"), e.optBoolean("image"), e.optString("objet"), e.optString("sorte"), groupe.size, ouverture, recu(j.getString("instance"), e))
                        }
                    premier = false
                    // La camera redemarre quand elle est mise a jour : c'est le moment de comparer les versions.
                    if (instance != j.getString("instance")) { aVerifier = true; prochaineVersion = 0 }
                    instance = j.getString("instance"); numero = j.getLong("numero")
                    "$instance/$numero".let { if (r.lu != it) r.lu = it }
                    pause = 2_000
                    if (SystemClock.elapsedRealtime() >= prochainePublication) {
                        prochainePublication = SystemClock.elapsedRealtime() + 3_600_000
                        thread(name = "publication") { try { Publication.surveiller(this@Ecoute) } catch (e: Exception) { Log.w(TAG, "GitHub injoignable : ${e.javaClass.simpleName}") } }
                    }
                    // Pas pendant que l'utilisateur regarde la camera : l'installation ferme l'application.
                    if (aVerifier && !Vue.visible && !Chantier.actif && SystemClock.elapsedRealtime() >= prochaineVersion) {
                        aVerifier = !verifierVersion(liaison)
                        prochaineVersion = SystemClock.elapsedRealtime() + 1_800_000
                    }
                } catch (e: Exception) {
                    if (detruit) return
                    val maintenant = SystemClock.elapsedRealtime()
                    if (debutPanne == 0L) debutPanne = maintenant
                    val enLigne = enLigne()
                    // Reste eveille le temps de conclure, puis laisse dormir le telephone entre les essais.
                    veille.acquire(if (enLigne && maintenant - debutPanne < EVEIL_PANNE) 120_000 else 10_000)
                    Log.w(TAG, "Liaison interrompue : ${e.javaClass.simpleName}")
                    joignable = false
                    montrerEtat()
                    if (vigie.echec(maintenant, enLigne) == Vigie.Avis.SILENCE) {
                        garder(Avis.SILENCE)
                        alerter(2, "alertes", "La caméra ne répond plus", if (r.retour?.normal(System.currentTimeMillis()) == true) "Une mise à jour vient d'avoir lieu : son retour peut prendre plusieurs minutes." else "Coupure de courant, ou de réseau possible.", HISTORIQUE)
                    }
                    try { synchronized(signal) { signal.wait(pause) } } catch (_: InterruptedException) { return }
                    pause = minOf(if (maintenant - debutPanne < EVEIL_PANNE) 15_000 else 60_000, pause * 2)
                }
            }
        }

        /** Faux si la camera ou le reseau a manque : a refaire plus tard. */
        private fun verifierVersion(l: Liaison): Boolean = synchronized(MISE_A_JOUR) {
            val r = Commun(this@Ecoute)
            try {
                val v = l.version() ?: return@synchronized true
                if (v.code <= Installation.version(this@Ecoute) || v.code == r.essai) return@synchronized true
                if (!packageManager.canRequestPackageInstalls()) {
                    Installation.avertir(this@Ecoute, Avis.RESTE, "Il reste Alertes à mettre à jour", "La caméra est en version ${v.nom}. Touchez, puis « Mettre à jour Alertes en ${v.nom} ».", Intent(this@Ecoute, Ecran::class.java))
                    return@synchronized true
                }
                val apk = l.telecharger(v)
                // Apres le telechargement : seul un refus d'Android ne doit pas etre redemande.
                r.essai = v.code
                Installation.lancer(this@Ecoute, apk)
            } catch (e: java.io.IOException) { Log.w(TAG, "Mise a jour remise a plus tard", e); return@synchronized false }
            catch (e: Exception) { Log.w(TAG, "Mise a jour impossible", e) }
            true
        }

        private fun heure(t: Long): String {
            val jour = DateFormat.getDateInstance(DateFormat.SHORT)
            val h = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(t))
            return if (jour.format(Date(t)) == jour.format(Date())) h else "${jour.format(Date(t))} à $h"
        }
        private fun detail(t: Long, nombre: Int) = heure(t) + if (nombre > 1) ", $nombre alertes pendant la coupure" else ""

        /** Une personne, un vehicule et un autre mouvement ont chacun leur notification : l'un ne remplace pas l'autre. */
        private fun ident(type: String, objet: String) = when (type) {
            Alertes.MOUVEMENT -> when (objet) { "vehicule" -> 17; "personne" -> 10; else -> 21 }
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

        private fun evenement(type: String, t: Long, objet: String, sorte: String, nombre: Int, ouverture: String) {
            val canal = if (type in setOf(Alertes.REBRANCHE, Alertes.ARME, Alertes.DESARME)) "infos" else "alertes"
            alerter(ident(type, objet), canal, Recu.titre(type, objet, sorte) ?: return, detail(t, nombre), if (type == Alertes.MOUVEMENT || type == Alertes.BRUIT) ouverture else "direct")
        }

        private fun recu(instance: String, e: JSONObject) = Recu.creer(e.getLong("heure"), e.getString("type"), e.optString("objet"), e.optString("sorte"), instance, e.optLong("numero"), e.optString("clip"))

        /** Range toutes les alertes, et les photos de celles que la notification ne montre pas. */
        private fun ranger(instance: String, l: List<JSONObject>, illustrees: Set<JSONObject>) {
            val h = Historiques.de(this@Ecoute, id)
            try { h.ajouter(l.mapNotNull { recu(instance, it) }) } catch (e: Exception) { Log.w(TAG, "Historique non ecrit", e); return }
            val autres = l.filter { it !in illustrees && it.optBoolean("image") }.mapNotNull { recu(instance, it) }
            if (autres.isEmpty()) return
            val r = Reglages(this@Ecoute, id)
            val jeton = r.acces()?.first ?: return
            thread(name = "photos") {
                try { for (x in autres) Liaison(route.adresse(), r.empreinte).miniature(instance, x.numero, jeton)?.let { h.illustrer(x, it) } }
                catch (e: Exception) { Log.w(TAG, "Photos de l'historique non recues : ${e.javaClass.simpleName}") }
            }
        }

        /** La camera repond apres une mise a jour : la duree de la coupure va dans l'historique. */
        private fun revenue(r: Reglages) {
            val m = (r.retour ?: return).mesure(System.currentTimeMillis(), route.parTor)
            r.retour = null
            if (m != null) { Log.i(TAG, "Retour apres mise a jour : $m"); garder(Avis.REVENUE, m) }
        }

        /** Notification creee par ce telephone. Gardee meme si les notifications de cette camera sont coupees. */
        private fun garder(type: String, precision: String = "") {
            try { Avis.creer(type, System.currentTimeMillis(), precision)?.let { Historiques.de(this@Ecoute, id).ajouter(listOf(it)) } } catch (e: Exception) { Log.w(TAG, "Historique non ecrit", e) }
        }

        /** Page a ouvrir : la photo de l'alerte, ou la liste des videos si la camera date d'avant la version 0.19.0. */
        private fun ouverture(instance: String, e: JSONObject): String {
            val cause = e.optString("sorte").ifEmpty { e.optString("objet") }.ifEmpty { e.getString("type") }
            val o = "alerte/$instance/${e.optLong("numero")}/${e.getLong("heure")}/$cause/${e.optString("clip")}"
            return if (e.has("clip") && ALERTE.matches(o)) o else "videos"
        }

        /** Derniere alerte affichee pour chaque type : une miniature en retard ne doit pas illustrer l'alerte suivante. */
        private val dernieres = java.util.concurrent.ConcurrentHashMap<Int, String>()

        /** L'alerte est deja affichee : la miniature s'y ajoute ensuite, sans nouvelle sonnerie. */
        private fun illustrer(type: String, t: Long, instance: String, numero: Long, image: Boolean, objet: String, sorte: String, nombre: Int, ouverture: String, recu: Recu?) {
            if (type != Alertes.MOUVEMENT && type != Alertes.BRUIT && type != Alertes.MASQUEE) return
            val note = ident(type, objet)
            val titre = Recu.titre(type, objet, sorte) ?: return
            val cle = "$instance/$numero"
            dernieres[note] = cle
            if (!image) return
            val r = Reglages(this@Ecoute, id)
            val jeton = r.acces()?.first ?: return
            thread(name = "miniature") {
                val eveil = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sentinelle:miniature")
                eveil.acquire(120_000)
                try {
                    // La camera garde la meilleure image des deux premieres secondes.
                    Thread.sleep(2_500)
                    for (essai in 0 until 2) try {
                        val o = Liaison(route.adresse(), r.empreinte).miniature(instance, numero, jeton) ?: break
                        val b = BitmapFactory.decodeByteArray(o, 0, o.size) ?: break
                        photos.put(cle, b)
                        try { recu?.let { Historiques.de(this@Ecoute, id).illustrer(it, o) } } catch (e: Exception) { Log.w(TAG, "Photo non gardee", e) }
                        // Alerte remplacee, ou deja effacee par l'utilisateur.
                        if (detruit || dernieres[note] != cle || notes.activeNotifications.none { it.id == note && it.tag == id }) break
                        val h = detail(t, nombre)
                        val simple = base("alertes", titre, ouverture).setContentText(h).build()
                        notes.notify(id, note, base("alertes", titre, ouverture).setContentText(h).setAutoCancel(true).setOnlyAlertOnce(true)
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

        /** Avec plusieurs cameras, son nom ouvre le titre : c'est ce que montre une montre ou un ecran verrouille. */
        private fun base(canal: String, titre: String, rubrique: String): Notification.Builder {
            val nom = if (suivis.size > 1) "${Reglages(this@Ecoute, id).nom} : " else ""
            // Camera injoignable : sa page ne montrerait rien, l'historique si.
            if (rubrique == HISTORIQUE) return note(canal, nom + titre, Intent(this@Ecoute, Journal::class.java).setAction("$id/$rubrique"))
            return note(canal, nom + titre, Intent(this@Ecoute, Vue::class.java).setAction("$id/$rubrique").putExtra(Vue.CAMERA, id).putExtra(Vue.RUBRIQUE, rubrique))
        }

        private fun alerter(note: Int, canal: String, titre: String, texte: String, ouverture: String = "direct") {
            // Un telephone qui n'est plus relie est toujours prevenu : il ne recevrait plus rien, meme apres avoir reactive les notifications.
            if (note != REFUSE && Reglages(this@Ecoute, id).muette) return
            if (!detruit) notes.notify(id, note, base(canal, titre, ouverture).setContentText(texte).setAutoCancel(true).build())
        }
    }

    private fun enLigne(): Boolean {
        val c = getSystemService(ConnectivityManager::class.java)
        return c.getNetworkCapabilities(c.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    /** Retour depuis une notification : l'accueil, ou se trouvent la version et les reglages, et non la sortie. */
    private fun note(canal: String, titre: String, cible: Intent?): Notification.Builder {
        val accueil = Intent(this, Ecran::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return Notification.Builder(this, canal).setSmallIcon(R.drawable.icone).setColor(getColor(R.color.action))
            .setContentTitle(titre).setVisibility(Notification.VISIBILITY_PRIVATE)
            // L'action de [cible] nomme la camera et la rubrique : Android garde donc une ouverture distincte pour chacune.
            .setContentIntent(PendingIntent.getActivities(this, if (cible == null) 0 else 2, listOfNotNull(accueil, cible).toTypedArray(), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    }

    private fun etat(t: String) = note("liaison", t, null).setOngoing(true).build()

    @Synchronized
    private fun montrerEtat() {
        val t = Parc.resume(Cameras.liste(this).map { etatDe(this, it) }, enLigne())
        if (t != texteEtat) { texteEtat = t; notes.notify(1, etat(t)) }
    }

    companion object {
        val ALERTE = Regex("alerte/([0-9a-f]{16}/[0-9]+)/([0-9]{13})/[a-z]+/[0-9a-z-]*")
        /** Photos des dernieres alertes, en memoire vive seulement : la notification touchee s'ouvre dessus sans attendre la camera. */
        val photos = android.util.LruCache<String, Bitmap>(20)
        private const val TAG = "SentinelleAlertes"
        private const val TOUT = "tout"
        private val MISE_A_JOUR = Any()
        private val suivis = java.util.concurrent.ConcurrentHashMap<String, Suivi>()
        fun etatDe(c: Context, id: String): Parc.Etat {
            val r = Reglages(c, id); val s = suivis[id]
            return Parc.Etat(r.nom, s?.joignable, s?.arme, Route.de(c, id).parTor, r.refuse, s?.batterie, s?.secteur, r.muette, s?.consultation == true,
                r.retour?.takeIf { it.normal(System.currentTimeMillis()) }?.statut)
        }
        private const val REFUSE = 4
        private const val HISTORIQUE = "historique"
        /** Coupe ou retablit les notifications d'une camera sur ce telephone. Celles deja affichees s'effacent. */
        fun taire(c: Context, id: String, muette: Boolean) {
            Reglages(c, id).muette = muette
            if (muette) c.getSystemService(NotificationManager::class.java).let { n -> n.activeNotifications.filter { it.tag == id && it.id != REFUSE }.forEach { n.cancel(id, it.id) } }
            lancer(c)
        }
        /** La camera a accepte la demande faite depuis l'accueil. */
        fun confirmer(id: String, actif: Boolean) { suivis[id]?.let { it.certainJusqua = SystemClock.elapsedRealtime() + 5_000; it.arme = actif } }
        /** La camera rend la main au bout de 50 secondes au plus. */
        private const val ATTENTE_MAX = 90_000L
        /** Camera perdue : duree pendant laquelle les essais restent serres, meme telephone en veille. */
        private const val EVEIL_PANNE = 900_000L
        fun lancer(c: Context, tout: Boolean = false) { c.startForegroundService(Intent(c, Ecoute::class.java).putExtra(TOUT, tout)) }
    }
}

/** Relance l'ecoute au demarrage et environ toutes les dix minutes, meme en veille. */
class Reveil : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == Intent.ACTION_MY_PACKAGE_REPLACED && Commun(c).suivie) {
            Commun(c).suivie = false
            Installation.avertir(c, Avis.FAITE, "Alertes est à jour", "Version ${Installation.nom(c)} installée. Touchez pour ouvrir.", Intent(c, Ecran::class.java), Installation.nom(c))
        }
        // Alertes relance sa liaison avec chaque camera. Celle qui redemarre elle-meme garde sa propre mesure.
        if (i.action == Intent.ACTION_MY_PACKAGE_REPLACED) for (id in Cameras.liste(c)) Reglages(c, id).let {
            if (!it.refuse && it.retour?.ecoule(System.currentTimeMillis()) == null) it.retour = Retour(Retour.ALERTES, System.currentTimeMillis())
        }
        if (Cameras.liste(c).all { Reglages(c, it).refuse }) return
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
