package local.sentinelle.alertes

import java.util.Date
import java.text.DateFormat
import android.widget.LinearLayout
import android.widget.ImageView
import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.text.InputType
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import local.sentinelle.camera.coeur.Coffre
import local.sentinelle.camera.coeur.Invitation
import local.sentinelle.camera.coeur.Parc
import local.sentinelle.camera.coeur.Retour
import local.sentinelle.camera.coeur.Versions
import local.sentinelle.camera.coeur.hex
import local.sentinelle.commun.Explications
import local.sentinelle.commun.Installation
import local.sentinelle.commun.Page
import local.sentinelle.commun.expliquer
import java.io.OutputStream
import kotlin.concurrent.thread

/** Attente du retour d'une camera mise a jour, en millisecondes. */
private const val ATTENTE_INSTALLATION = 300_000L

/** Accueil : etat de la liaison, acces a la camera, version de l'application, reglages de ce telephone. */
class Ecran : Activity() {
    private lateinit var page: Page
    private val main = Handler(Looper.getMainLooper())
    /** Etat affiche de chaque camera, et rappels visibles tant que sa surveillance est desarmee. */
    private class Suivie(val id: String, val etat: TextView, val desarmee: List<View>)
    private var suivies: List<Suivie> = emptyList()
    /** Camera dont les reglages sont ouverts. */
    private var ouverte: String? = null
    /** Page « Ajouter une camera » ouverte. */
    private var ajout = false
    private var onglet = Onglet.ACCUEIL
    private var occupe = false
    /** Explications de securite ouvertes. */
    private var lecture = false
    private var avisQr: TextView? = null
    /** Camera dont l'acces va etre donne, une fois l'utilisateur reconnu par Android. */
    private var aPartager: String? = null

    override fun onCreate(sauve: Bundle?) {
        super.onCreate(sauve)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        page = Page(this)
        afficher()
    }

    // Au retour des reglages d'Android, les demandes satisfaites disparaissent. Une saisie en cours est gardee.
    override fun onRestart() { super.onRestart(); if (!occupe && !lecture && !ajout && (Cameras.liste(this).isNotEmpty() || CameraLocale.chercher(this) != null)) afficher() }
    override fun onStart() { super.onStart(); main.post(suivi); if (Chantier.actif) main.post(bandeau) }
    override fun onStop() { main.removeCallbacks(suivi); main.removeCallbacks(bandeau); super.onStop() }

    private val suivi = object : Runnable {
        override fun run() { suivies.forEach(::rafraichir); if (tableau != null) { montrerTableau(); if (SystemClock.elapsedRealtime() - luesLe > 30_000) lireVersions() }; main.postDelayed(this, 2_000) }
    }

    private fun rafraichir(s: Suivie) {
        val e = Ecoute.etatDe(this, s.id)
        val (t, ton) = liaison(e)
        page.teinter(s.etat, t, ton)
        s.desarmee.forEach { it.visibility = if (e.arme == false && e.joignable == true) View.VISIBLE else View.GONE }
    }

    private fun liaison(e: Parc.Etat) = if (e.refuse) "● Ce téléphone n'est plus relié à la caméra" to Page.Ton.ALERTE else when (e.joignable) {
        true -> (if (e.parTor) "● Connectée à distance, par Tor" else "● Connectée en Wi-Fi") to Page.Ton.BON
        false -> e.retour?.let { "● $it" to Page.Ton.NEUTRE } ?: ("● Caméra injoignable" to Page.Ton.ALERTE)
        null -> "● ${e.retour ?: "Connexion…"}" to Page.Ton.NEUTRE
    }

    private fun liaisonAvec(id: String) = Liaison(Route.de(this, id).adresse(), Reglages(this, id).empreinte)

    /** Une surveillance coupee par erreur ne previendrait plus de rien : la demande est confirmee. */
    private fun desarmer(b: Button, id: String) {
        AlertDialog.Builder(this).setTitle("Désactiver « ${Reglages(this, id).nom} » ?")
            .setMessage("Cette caméra ne filmera plus et n'enverra plus d'alerte de mouvement ou de bruit, jusqu'à ce que vous la réactiviez.")
            .setPositiveButton("Désactiver") { _, _ -> armer(b, id, false) }.setNegativeButton("Annuler", null).show()
    }

    /** Ne change rien sur la camera, ni sur les autres telephones. */
    private fun taire(id: String) {
        val r = Reglages(this, id)
        if (r.muette) { Ecoute.taire(this, id, false); montrerTableau(); return }
        AlertDialog.Builder(this).setTitle("Couper les notifications de « ${r.nom} » ?")
            .setMessage("Ce téléphone n'affichera plus rien pour cette caméra : ni personne détectée, ni panne, ni coupure de courant, jusqu'à ce que vous les réactiviez. La caméra continue de filmer, et les alertes restent dans l'historique. Les autres caméras et les autres téléphones ne changent pas.")
            .setPositiveButton("Couper") { _, _ -> Ecoute.taire(this, id, true); montrerTableau() }.setNegativeButton("Annuler", null).show()
    }

    private fun armer(b: Button, id: String, actif: Boolean) {
        val jeton = Reglages(this, id).acces()?.first ?: return voir("direct", id)
        b.isEnabled = false
        thread {
            val fait = try { liaisonAvec(id).armer(jeton, actif) } catch (_: Exception) { false }
            if (fait) Ecoute.confirmer(id, actif)
            runOnUiThread { b.isEnabled = true; if (fait) montrerTableau(); if (!fait && !isDestroyed) voir("direct", id) }
        }
    }

    private fun normaliser(t: String): String? {
        val a = t.trim().removePrefix("https://").trimEnd('/')
        if (!Regex("[A-Za-z0-9.-]+(:[0-9]{1,5})?").matches(a)) return null
        return if (':' in a) a else "$a:8443"
    }

    /** [id] : camera reliee, ou null pour celle de ce meme telephone. */
    private fun voir(rubrique: String, id: String?) =
        startActivity(Intent(this, Vue::class.java).putExtra(Vue.ICI, id == null).putExtra(Vue.CAMERA, id).putExtra(Vue.RUBRIQUE, rubrique))

    private fun afficher() {
        val cameras = Cameras.liste(this)
        if (ouverte !in cameras) ouverte = null
        tableau = null
        ouverte?.let { reglagesCamera(it); return }
        page.vider()
        suivies = emptyList()
        val ici = CameraLocale.chercher(this)
        if (cameras.isEmpty() || ajout) {
            page.entete("OldPhoneCam Alertes", "Version ${Installation.nom(this)}")
            if (ici != null && !ajout) { cameraIci(); miseAJour { listOf(Liaison(ici.adresse, ici.empreinte)) }; return }
            if (cameras.isEmpty() && !Commun(this).securiteLue) { securite(); return }
            jumelage(cameras.isNotEmpty())
            return
        }
        Ecoute.lancer(this, tout = true)
        when (onglet) {
            Onglet.PARTAGER -> partage(cameras)
            Onglet.REGLAGES -> reglagesGeneraux(cameras)
            else -> { onglet = Onglet.ACCUEIL; accueil(cameras); if (ici != null) cameraIci() }
        }
        page.barre(Onglet.BARRE, onglet.ordinal, ::aller)
    }

    private fun aller(n: Int) {
        val o = Onglet.entries[n]
        if (o == Onglet.HISTORIQUE) { startActivity(Intent(this, Journal::class.java)); return }
        onglet = o; ouverte = null; page.haut(); afficher()
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        // Accueil demande depuis une camera, une notification ou l'historique.
        if (occupe) return
        onglet = Onglet.entries.getOrElse(i.getIntExtra(ONGLET, 0)) { Onglet.ACCUEIL }
        ouverte = null; ajout = false; lecture = false; page.haut(); afficher()
    }

    private fun cameraIci() {
        page.carte("Caméra de ce téléphone")
        page.paire("Direct", { voir("direct", null) }, "Vidéos", { voir("videos", null) })
        page.texte("La phrase secrète est demandée à chaque ouverture : si ce téléphone est volé, les vidéos restent illisibles.")
    }

    /** Ce qui manque pour recevoir les alertes, ou rien. */
    private fun autorisations() {
        val notifications = Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        val veille = !getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        val droits = !packageManager.isAutoRevokeWhitelisted
        if (!notifications && !veille && !droits) return
        page.carte("Pour ne manquer aucune alerte")
        page.texte("Android demande encore votre accord.")
        if (notifications) page.second("Autoriser les notifications") { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1) }
        if (veille) page.second("Autoriser les alertes en veille") {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
        if (droits) {
            page.texte(Installation.DROITS)
            page.second("Garder les autorisations") { Installation.garderDroits(this) }
        }
    }

    /** Deux QR codes differents : l'un installe l'application, l'autre donne acces a une camera. */
    private fun partage(cameras: List<String>) {
        page.entete("Partager", "Avec un autre téléphone")
        page.carte("1. Installer Alertes")
        page.texte("Sur l'autre téléphone, scannez ce code avec l'appareil photo : il télécharge OldPhoneCam Alertes depuis GitHub. Il ne donne accès à aucune caméra. Il faut Android 11 ou plus récent.")
        page.qr(Publication.ALERTES, "QR code pour télécharger OldPhoneCam Alertes")
        page.second("Envoyer le lien") {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "OldPhoneCam Alertes pour Android : ${Publication.ALERTES}"), "Envoyer le lien"))
        }
        page.carte("2. Donner accès à une caméra")
        page.texte("Dans Alertes, l'autre téléphone scanne ensuite un second code, valable 10 minutes. Il aura les mêmes droits que celui-ci, pour cette caméra seulement.")
        for (id in cameras) page.principal("QR code de « ${Reglages(this, id).nom} »") { confirmerPartage(id) }
    }

    private fun reglagesGeneraux(cameras: List<String>) {
        val commun = Commun(this)
        page.entete("Réglages", "Alertes ${Installation.nom(this)}, sur ce téléphone")
        page.carte("Caméras")
        for (id in cameras) page.second(Reglages(this, id).nom) { ouverte = id; page.haut(); afficher() }
        if (cameras.size < Parc.MAXIMUM) page.discret("Ajouter une caméra") { ajout = true; page.haut(); afficher() }
        page.carte("Nouvelles versions")
        page.texte(if (commun.versions) "Alertes cherche chaque jour une nouvelle version sur GitHub et vous prévient." else "Recherche quotidienne coupée : vous ne serez plus prévenu des nouvelles versions, corrections de sécurité comprises. La surveillance continue normalement.")
        page.second(if (commun.versions) "Ne plus chercher les versions sur GitHub" else "Chercher les versions sur GitHub chaque jour") { commun.versions = !commun.versions; afficher() }
        page.carte("Sécurité")
        page.second("Comment la connexion est protégée") { securite() }
    }

    private fun reglagesCamera(id: String) {
        val r = Reglages(this, id)
        page.vider()
        page.entete("OldPhoneCam Alertes", r.nom)
        page.carte()
        val (t, ton) = liaison(Ecoute.etatDe(this, id))
        suivies = listOf(Suivie(id, page.pastille(t, ton), emptyList()))
        val nom = page.champ("Nom de la caméra", "Jardin", InputType.TYPE_TEXT_FLAG_CAP_SENTENCES).apply { setText(r.nom) }
        page.second("Enregistrer le nom") {
            val n = Parc.nettoyer(nom.text.toString())
            when {
                n == null -> nom.error = "Donnez un nom"
                Cameras.liste(this).any { it != id && Reglages(this, it).nom.equals(n, true) } -> nom.error = "Ce nom est déjà pris"
                else -> { r.nom = n; Ecoute.lancer(this); afficher() }
            }
        }

        if (!Ecoute.etatDe(this, id).consultation) {
            page.carte("Image, détection et micro")
            page.texte("Mise au point, sensibilité, durée des vidéos et son se règlent sur la caméra. Les zones et le cadrage sont sous l'image en direct.")
            page.second("Ouvrir les réglages de la caméra") { voir("reglages", id) }
        }

        page.carte("Accès à distance")
        page.texte(if (r.torAdresse.isEmpty()) "Pas encore prêt. Gardez ce téléphone sur le Wi-Fi de la caméra une minute, puis rouvrez Alertes."
            else "Prêt. Hors de chez vous, la liaison passe par Tor, sans VPN à installer.")
        val a = page.champ("Adresse Wi-Fi ou VPN de la caméra", "192.168.1.20", InputType.TYPE_TEXT_VARIATION_URI).apply { setText(r.adresse) }
        page.second("Enregistrer l'adresse") {
            val n = normaliser(a.text.toString())
            if (n == null) a.error = "Adresse incorrecte" else { r.adresse = n; Route.de(this, id).recommencer(); afficher() }
        }

        page.carte("Ajouter un autre téléphone")
        page.texte("Affichez un QR code sur ce téléphone, puis scannez-le avec OldPhoneCam Alertes sur l'autre. Il aura les mêmes droits que celui-ci, pour cette caméra seulement.")
        page.second("Afficher un QR code") { confirmerPartage(id) }

        page.carte()
        page.principal("Retour") { fermerReglages() }
        page.discret("Oublier cette caméra", danger = true) {
            AlertDialog.Builder(this).setTitle("Oublier « ${r.nom} » ?")
                .setMessage("Ce téléphone ne recevra plus ses alertes, et son historique est effacé. Pour la relier de nouveau, il faudra un nouveau QR code ou la phrase secrète.")
                .setPositiveButton("Oublier") { _, _ -> oublier(r) }.setNegativeButton("Annuler", null).show()
        }
    }

    private fun fermerReglages() { ouverte = null; page.haut(); afficher() }
    private fun fermerAjout() { ajout = false; page.haut(); afficher() }

    /** Lue une fois avant de relier la camera, puis a la demande. */
    private fun securite() {
        lecture = true
        page.vider(); suivies = emptyList(); tableau = null; page.haut()
        page.entete("OldPhoneCam Alertes", Explications.SECURITE.titre)
        page.expliquer(Explications.SECURITE)
        page.carte()
        page.principal(if (Cameras.liste(this).isNotEmpty()) "Retour" else "Continuer") { fermerSecurite() }
    }

    private fun fermerSecurite() { lecture = false; Commun(this).securiteLue = true; page.haut(); afficher() }

    @Deprecated("Suffisant ici : retour ferme d'abord les explications.")
    @Suppress("DEPRECATION")
    @SuppressLint("GestureBackNavigation")
    override fun onBackPressed() {
        when {
            lecture && Commun(this).securiteLue -> fermerSecurite()
            occupe -> super.onBackPressed()
            ajout -> fermerAjout()
            ouverte != null -> fermerReglages()
            onglet != Onglet.ACCUEIL -> aller(0)
            else -> super.onBackPressed()
        }
    }

    @Deprecated("Suffisant ici : deux retours d'ecran.")
    @Suppress("DEPRECATION")
    override fun onActivityResult(code: Int, resultat: Int, i: Intent?) {
        super.onActivityResult(code, resultat, i)
        if (resultat != RESULT_OK) return
        if (code == SCAN) i?.getStringExtra(Scan.TEXTE)?.let(Invitation::lire)?.let(::rejoindre)
        if (code == PARTAGE) aPartager?.let(::partager)
    }

    private fun rejoindre(i: Invitation) {
        occupe = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        page.vider(); suivies = emptyList(); tableau = null; page.haut()
        page.entete("OldPhoneCam Alertes", "Relier ce téléphone")
        page.carte("QR code lu")
        val message = page.texte("Contact de la caméra…")
        thread {
            var nouvelle: Reglages? = null
            val erreur = try {
                val r = Cameras.preparer(this, i.empreinte.hex()).also { nouvelle = it }
                r.preparer(i)
                val vue = i.empreinte.hex()
                val direct = Liaison(i.adresse, vue)
                val j = if (try { direct.verifier(5_000); true } catch (_: Exception) { false }) direct.accepter(i)
                else if (i.torPrive == null) throw java.io.IOException("caméra injoignable. ${conseil(this)}")
                else {
                    runOnUiThread { message.text = (if (vpnActif(this)) "Pas de réponse sur le Wi-Fi, peut-être à cause du VPN de ce téléphone" else "La caméra ne répond pas sur ce Wi-Fi") + " : connexion par Tor. Cela peut prendre quelques minutes, gardez cet écran ouvert." }
                    parTor(i, vue, r.id)
                }
                r.jumeler(i.adresse, vue, j.alertes)
                r.garder(j.acces, j.cle)
                if (i.torPrive != null) r.torInscrit(i.torAdresse, r.accesChiffre)
                adopter(r)
                null
            } catch (e: Exception) { nouvelle?.let { Cameras.effacer(this, it.id) }; "Échec : ${raison(e, "caméra injoignable. ${conseil(this)}")}" }
            runOnUiThread {
                occupe = false
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (erreur == null) ajout = false
                if (!isDestroyed) { page.haut(); afficher(); if (erreur != null) avisQr?.text = erreur }
            }
        }
    }

    /** La camera est reliee. Si elle l'etait deja, l'ancienne inscription est retiree. A appeler hors du fil d'affichage. */
    private fun adopter(r: Reglages) {
        val avant = Cameras.adopter(this, r) ?: return
        val jeton = Reglages(this, avant).acces()?.first
        if (jeton != null) try { liaisonAvec(r.id).revoquer(jeton) } catch (_: Exception) {}
        Cameras.effacer(this, avant)
    }

    /** La camera vient d'admettre ce telephone : son adresse cachee met parfois quelques minutes a l'annoncer. */
    private fun parTor(i: Invitation, vue: String, id: String): Liaison.Jumelage {
        val fin = SystemClock.elapsedRealtime() + 480_000
        while (true) try { return Liaison(Route.de(this, id).adresse(), vue).accepter(i) }
        catch (e: java.io.IOException) {
            if (isDestroyed || SystemClock.elapsedRealtime() > fin) throw java.io.IOException("la caméra ne répond pas par Tor. Réessayez, si possible sur son Wi-Fi.")
            Thread.sleep(5_000)
        }
    }

    /** Un telephone laisse deverrouille ne doit pas suffire pour donner un acces durable a quelqu'un d'autre. */
    private fun confirmerPartage(id: String) {
        aPartager = id
        val k = getSystemService(KeyguardManager::class.java)
        if (!k.isDeviceSecure) {
            AlertDialog.Builder(this).setTitle("Protégez d'abord ce téléphone")
                .setMessage("Ajoutez un code, un schéma ou une empreinte dans les réglages d'Android. Sans cela, toute personne qui prend ce téléphone pourrait donner accès à votre caméra.")
                .setPositiveButton("Compris", null).show()
            return
        }
        @Suppress("DEPRECATION")
        startActivityForResult(k.createConfirmDeviceCredentialIntent("Ajouter un téléphone", "Confirmez que c'est bien vous."), PARTAGE)
    }

    private fun partager(id: String) {
        val r = Reglages(this, id)
        occupe = true; lecture = false
        page.vider(); suivies = emptyList(); tableau = null; page.haut()
        page.entete("OldPhoneCam Alertes", "Ajouter un autre téléphone")
        page.carte()
        val message = page.texte("Demande à la caméra…")
        val jeton = r.acces()?.first ?: ""
        val l = liaisonAvec(id)
        var fini = false
        fun quitter() { fini = true; occupe = false; window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); page.haut(); afficher() }
        page.discret("Retour") { quitter() }
        thread {
            val i = try { l.inviter(r) } catch (e: Exception) { runOnUiThread { message.text = "Impossible : ${raison(e, "la caméra ne répond pas. Réessayez dans un instant.")}" }; return@thread }
            runOnUiThread {
                if (fini || isDestroyed) return@runOnUiThread
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                page.vider()
                page.entete("OldPhoneCam Alertes", "Ajouter un autre téléphone")
                page.carte("Scannez ce QR code")
                page.texte("Sur l'autre téléphone, ouvrez OldPhoneCam Alertes puis touchez « Scanner le QR code ».")
                page.qr(i.texte(), "QR code à scanner avec OldPhoneCam Alertes")
                page.texte(if (i.torPrive != null) "Valable 10 minutes, pour un seul téléphone, même loin de la caméra. Hors de son Wi-Fi, la liaison peut prendre quelques minutes."
                    else "Valable 10 minutes, pour un seul téléphone, relié au même Wi-Fi que la caméra.")
                page.texte("Ne photographiez pas ce code et ne l'envoyez à personne : tant qu'il n'a pas servi, il donne accès à la caméra et aux vidéos.")
                page.second("Terminé") { quitter() }
            }
            val fin = SystemClock.elapsedRealtime() + 600_000
            var prise = false
            while (!fini && !isDestroyed && !prise && SystemClock.elapsedRealtime() < fin) {
                Thread.sleep(3_000)
                prise = try { l.invitationPrise(i, jeton) } catch (_: Exception) { false }
            }
            if (!prise) try { l.annulerInvitation(i, jeton) } catch (_: Exception) {}
            runOnUiThread {
                if (fini || isDestroyed) return@runOnUiThread
                page.vider(); page.haut()
                page.entete("OldPhoneCam Alertes", "Ajouter un autre téléphone")
                page.carte(if (prise) "Téléphone relié" else "QR code expiré")
                page.texte(if (prise) "Vous pouvez le retirer dans les réglages de la caméra, rubrique « Téléphones reconnus »." else "Affichez-en un nouveau si l'autre téléphone n'est pas encore relié.")
                page.principal("Terminé") { quitter() }
            }
        }
    }

    private fun oublier(r: Reglages) {
        val acces = r.acces()
        val l = liaisonAvec(r.id)
        val historique = Historiques.de(this, r.id)
        // Le suivi s'arrete d'abord : le refus attendu de la camera ne doit pas declencher d'alerte.
        Cameras.retirer(this, r.id)
        Ecoute.lancer(this)
        ouverte = null
        page.vider(); suivies = emptyList(); tableau = null; occupe = true
        page.carte(); page.texte("La caméra oublie ce téléphone…")
        thread {
            // La camera cesse aussi de reconnaitre ce telephone, si elle repond vite : une camera eteinte ne doit pas bloquer l'ecran.
            if (acces != null) thread(name = "revocation") { try { l.revoquer(acces.first) } catch (_: Exception) {} }.join(20_000)
            historique.effacer()
            Cameras.effacer(this, r.id)
            runOnUiThread { occupe = false; CookieManager.getInstance().removeAllCookies(null); if (!isDestroyed) afficher() }
        }
    }

    /** Une ligne du tableau de bord. */
    private class Rang(val id: String, val etat: TextView, val batterie: TextView, val armer: Button, val desarmer: Button, val muette: TextView, val taire: Button, val version: TextView, val bouton: Button)
    private class Bandeau(val carte: View, val titre: TextView, val barre: android.widget.ProgressBar, val detail: TextView, val fermer: Button)
    private class Tableau(val bandeau: Bandeau, val rangs: List<Rang>, val alertes: Button, val toutes: Button, val chercher: Button, val avis: TextView, val synthese: TextView)
    private var tableau: Tableau? = null
    /** Version de chaque camera, lue depuis l'ouverture de l'ecran. */
    private val versions = HashMap<String, Liaison.Version>()
    private val lectures = HashSet<String>()
    private var luesLe = 0L
    /** Mise a jour ou recherche en cours : les boutons attendent. */
    private var travail = false
    private var avis = ""

    /** Toutes les cameras, puis Alertes : etat, version, et ce qu'il y a a faire. */
    private fun accueil(cameras: List<String>) {
        page.entete("OldPhoneCam Alertes", if (cameras.size > 1) "${cameras.size} caméras" else "Vos alertes et votre caméra")
        val bandeau = page.carte().let { c ->
            Bandeau(c, page.fort("", 17f), page.avancement(), page.texte("").apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE }, page.discret("Fermer") { Chantier.fermer(); montrerTableau() })
        }
        bandeau.titre.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        val rangs = cameras.map { id ->
            page.carte(Reglages(this, id).nom)
            val etat = page.pastille("", Page.Ton.NEUTRE)
            val batterie = page.texte("")
            val armer = page.principal("Activer la surveillance") { armer(it, id, true) }
            page.paire("Direct", { voir("direct", id) }, "Vidéos", { voir("videos", id) })
            val desarmer = page.second("Désactiver la surveillance") { desarmer(it, id) }
            val muette = page.texte("")
            val taire = page.second("Couper les notifications") { taire(id) }
            Rang(id, etat, batterie, armer, desarmer, muette, taire, page.texte("Lecture de la version…"), page.second("Mettre à jour cette caméra") { mettreAJour(listOf(id)) })
        }
        autorisations()
        page.carte("Versions")
        page.texte("Alertes, sur ce téléphone : ${Installation.nom(this)}")
        val alertes = page.second("Mettre à jour") { mettreAlertesAJour() }
        val toutes = page.principal("Mettre à jour toutes les caméras") { mettreAJour(enRetard()) }
        val message = page.texte(avis)
        val chercher = page.discret("Rechercher une nouvelle version") { chercherVersion(true) }
        tableau = Tableau(bandeau, rangs, alertes, toutes, chercher, message, page.texte(""))
        montrerTableau()
        lireVersions()
        if (Commun(this).versions && !travail && SystemClock.elapsedRealtime() - chercheeA > 60_000) chercherVersion(false)
        if (cameras.size < Parc.MAXIMUM) {
            page.carte()
            page.discret("Ajouter une caméra") { ajout = true; page.haut(); afficher() }
        }
    }
    private var chercheeA = -60_001L

    private fun enRetard(): List<String> {
        val p = Publication.derniere(this) ?: return emptyList()
        return tableau?.rangs.orEmpty().map { it.id }.filter { !Ecoute.etatDe(this, it).consultation }.filter { id -> versions[id]?.let { Versions.plusRecente(p.nom, it.nom) } == true }
    }

    /** Alertes proposee par une camera a jour, plus recente que celle-ci. */
    private fun chezUneCamera() = versions.entries.filter { it.value.code > Installation.version(this) }.maxByOrNull { it.value.code }

    private fun montrerBandeau(b: Bandeau) {
        val v = Chantier.vue
        b.carte.visibility = if (v == null) View.GONE else View.VISIBLE
        if (Chantier.actif) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (v == null) return
        if (b.titre.text.toString() != v.titre) b.titre.text = v.titre
        if (b.detail.text.toString() != v.detail) b.detail.text = v.detail
        b.barre.visibility = if (v.fini) View.GONE else View.VISIBLE
        b.barre.isIndeterminate = v.pourcent == null
        v.pourcent?.let { b.barre.progress = it }
        b.fermer.visibility = if (v.fini) View.VISIBLE else View.GONE
    }

    /** Plus souvent que le reste du tableau, pour que la barre avance sans a-coups. */
    private val bandeau = object : Runnable {
        override fun run() { tableau?.let { montrerBandeau(it.bandeau) }; if (Chantier.actif) main.postDelayed(this, 300) else if (tableau != null) montrerTableau() }
    }

    private fun montrerTableau() {
        val t = tableau ?: return
        val p = Publication.derniere(this)
        val retard = enRetard()
        fun montrer(b: Button, oui: Boolean) { b.visibility = if (oui) View.VISIBLE else View.GONE; b.isEnabled = !travail && !Chantier.actif }
        montrerBandeau(t.bandeau)
        for (r in t.rangs) {
            val e = Ecoute.etatDe(this, r.id)
            val (texte, ton) = Parc.statut(e).let { (x, bon) -> x to (if (bon == null) Page.Ton.NEUTRE else if (bon) Page.Ton.BON else Page.Ton.ALERTE) }
            if (r.etat.text.toString() != texte) page.teinter(r.etat, texte, ton)
            val b = Parc.batterie(e)
            if (r.batterie.text.toString() != b?.first.orEmpty()) page.imager(r.batterie, b?.first.orEmpty(), R.drawable.batterie, if (e.secteur == true) R.drawable.prise else 0, b?.second == true)
            val v = versions[r.id]
            val absence = if (e.joignable == true || e.refuse) "" else Reglages(this, r.id).retour?.message(System.currentTimeMillis()).orEmpty()
            val ligne = when {
                absence.isNotEmpty() -> absence
                v == null -> if (r.id in lectures) "Lecture de la version…" else "Version inconnue : la caméra n'a pas répondu"
                r.id in retard -> "Version ${v.nom}, la ${p?.nom} est disponible"
                else -> "Version ${v.nom}"
            } + if (e.consultation) ". Ce téléphone est en consultation : il ne peut pas désactiver ni régler cette caméra." else ""
            if (r.version.text.toString() != ligne) r.version.text = ligne
            r.armer.visibility = if (!e.consultation && e.arme == false && e.joignable == true) View.VISIBLE else View.GONE
            r.desarmer.visibility = if (!e.consultation && e.arme == true && e.joignable == true) View.VISIBLE else View.GONE
            val note = if (e.muette) "Notifications coupées sur ce téléphone. Les alertes restent dans l'historique." else ""
            if (r.muette.text.toString() != note) r.muette.text = note
            val geste = if (e.muette) "Réactiver les notifications" else "Couper les notifications"
            if (r.taire.text.toString() != geste) r.taire.text = geste
            r.taire.visibility = if (e.refuse) View.GONE else View.VISIBLE
            montrer(r.bouton, r.id in retard)
        }
        val nouvelle = listOfNotNull(Publication.connue(this)?.nom, chezUneCamera()?.value?.nom).reduceOrNull { a, b -> if (Versions.plusRecente(b, a)) b else a }
        t.alertes.text = "Mettre à jour Alertes en $nouvelle"
        montrer(t.alertes, nouvelle != null)
        montrer(t.toutes, retard.size > 1)
        t.chercher.isEnabled = !travail && !Chantier.actif
        if (t.avis.text.toString() != avis) t.avis.text = avis
        // Seulement ce qui change pour l'application la plus en retard, parmi celles a mettre a jour.
        val installee = (retard.mapNotNull { versions[it]?.nom } + listOfNotNull(nouvelle?.let { Installation.nom(this) })).reduceOrNull { a, b -> if (Versions.plusRecente(a, b)) b else a }
        val synthese = installee?.let { i -> p?.nouveautes(i)?.takeIf { it.isNotEmpty() }?.let { "Ce qui change depuis la $i\n\n$it" } } ?: ""
        if (t.synthese.text.toString() != synthese) t.synthese.text = synthese
    }

    private fun lireVersions() {
        luesLe = SystemClock.elapsedRealtime()
        for (r in tableau?.rangs.orEmpty()) if (lectures.add(r.id)) thread {
            val v = try { liaisonAvec(r.id).version() } catch (_: Exception) { null }
            runOnUiThread { lectures.remove(r.id); if (v != null) versions[r.id] = v; if (!isDestroyed) montrerTableau() }
        }
    }

    /** [demandee] : l'utilisateur a touche le bouton, le resultat est dit meme s'il n'y a rien de nouveau. */
    private fun chercherVersion(demandee: Boolean) {
        chercheeA = SystemClock.elapsedRealtime()
        if (demandee) { travail = true; avis = "Recherche…"; montrerTableau(); lireVersions() }
        thread {
            val t = try { Publication.chercher(this); Publication.derniere(this)?.let { "Dernière version publiée : ${it.nom}." } ?: "Aucune version publiée." }
                catch (_: Exception) { "Recherche impossible : vérifiez la connexion de ce téléphone." }
            runOnUiThread { if (demandee) { travail = false; avis = t }; if (!isDestroyed) montrerTableau() }
        }
    }

    /** Lance [action] hors du fil d'affichage ; elle rend le titre et le detail du bilan. Le suivi s'affiche en haut de la page. */
    private fun travailler(debut: String, action: () -> Pair<String, String>) {
        if (travail || Chantier.actif) return
        Chantier.etape(debut)
        avis = ""
        montrerTableau(); page.haut()
        main.removeCallbacks(bandeau); main.post(bandeau)
        thread {
            val (titre, detail) = try { action() }
                catch (e: java.io.IOException) { "Mise à jour impossible" to raison(e, "La liaison a été coupée. Vérifiez votre connexion, puis réessayez.").replaceFirstChar { it.uppercase() } }
                catch (e: Exception) { android.util.Log.w("SentinelleAlertes", "Mise a jour impossible", e); "Mise à jour impossible" to "Réessayez dans un instant." }
            Chantier.finir(titre, detail)
            runOnUiThread { if (!isDestroyed) { montrerTableau(); lireVersions() } }
        }
    }

    private fun mettreAJour(cameras: List<String>) {
        val p = Publication.derniere(this) ?: return
        if (cameras.isEmpty()) return
        AlertDialog.Builder(this).setTitle(if (cameras.size > 1) "Mettre à jour ${cameras.size} caméras en ${p.nom} ?" else "Mettre à jour « ${Reglages(this, cameras[0]).nom} » en ${p.nom} ?")
            .setMessage("La surveillance s'interrompt quelques instants. Les vidéos et les réglages sont conservés. ${Parc.avantMiseAJour(cameras.map { Reglages(this, it).let { r -> r.nom to r.android } })}".trim())
            .setPositiveButton("Mettre à jour") { _, _ ->
                travailler("Étape 1 sur 3 : téléchargement de la version ${p.nom}") {
                    val apk = p.telecharger(Chantier.mesurer("Étape 1 sur 3 : téléchargement de la version ${p.nom}", p.taille.toLong()))
                    // Une camera absente ne doit pas empecher les autres d'etre mises a jour.
                    val bilans = LinkedHashMap<String, String>()
                    val envoyees = cameras.filter { id ->
                        val r = Reglages(this, id)
                        try {
                            val jeton = r.acces()?.first ?: throw java.io.IOException("ouvrez d'abord cette caméra sur ce téléphone")
                            Chantier.etape("Étape 2 sur 3 : connexion à « ${r.nom} »")
                            val l = liaisonAvec(id)
                            val refus = l.mettreAJour(apk, jeton, Chantier.mesurer("Étape 2 sur 3 : envoi à « ${r.nom} »", apk.size.toLong()).let { note ->
                                { n -> if (n < apk.size) note(n) else Chantier.etape("Étape 2 sur 3 : « ${r.nom} » vérifie le fichier") } })
                            if (refus != null) bilans[id] = "refusée, $refus"
                            if (refus == null) r.retour = Retour(Retour.CAMERA, System.currentTimeMillis())
                            refus == null
                        } catch (e: Exception) { bilans[id] = "échec, ${raison(e, "la liaison a été coupée. Réessayez.")}"; false }
                    }
                    for (id in envoyees) bilans[id] = if (attendre(id, p.nom)) "à jour, en version ${p.nom}."
                        else "toujours pas revenue en version ${p.nom}. " + when (Parc.confirme(Reglages(this, id).android)) {
                            true -> "Confirmez sur son écran."
                            false -> "Attendez quelques minutes : sa version s'affiche plus bas."
                            null -> "Regardez si son écran demande une confirmation, ou attendez quelques minutes : sa version s'affiche plus bas."
                        }
                    val bon = bilans.values.count { it.startsWith("à jour") }
                    val suite = Versions.plusRecente(p.nom, Installation.nom(this)) && bon > 0
                    if (suite) Commun(this).suivie = true
                    (if (bon == cameras.size) "Mise à jour terminée" else if (bon > 0) "Mise à jour partielle" else "Mise à jour non terminée") to
                        cameras.joinToString("\n") { "${Reglages(this, it).nom} : ${bilans[it]}" } + if (!suite) "" else
                            if (packageManager.canRequestPackageInstalls()) "\n\nAlertes se mettra à jour ensuite. Si une notification « Mise à jour prête » apparaît, touchez-la. Alertes se fermera quelques instants, puis une notification confirmera la nouvelle version."
                            else "\n\nIl reste Alertes à mettre à jour : touchez le bouton plus bas."
                }
            }.setNegativeButton("Annuler", null).show()
    }

    /** Attend que la camera reponde avec sa nouvelle version. */
    private fun attendre(id: String, nom: String): Boolean {
        val debut = SystemClock.elapsedRealtime()
        while (true) {
            val passe = SystemClock.elapsedRealtime() - debut
            if (passe > ATTENTE_INSTALLATION) return false
            Chantier.etape("Étape 3 sur 3 : « ${Reglages(this, id).nom} » s'installe et redémarre",
                "Depuis ${passe / 1000} s. " + when (Parc.confirme(Reglages(this, id).android)) {
                    true -> "Confirmez sur l'écran de la caméra. "
                    false -> if (passe < 25_000) "Cela prend souvent moins d'une minute. " else ""
                    null -> if (passe < 25_000) "Cela prend souvent moins d'une minute. " else "Regardez si son écran demande une confirmation. "
                } + if (passe < 25_000) "" else "Par Tor, son retour peut prendre plusieurs minutes.")
            val v = try { liaisonAvec(id).version() } catch (_: Exception) { null }
            if (v != null && !Versions.plusRecente(nom, v.nom)) return true
            Thread.sleep(3_000)
        }
    }

    private fun mettreAlertesAJour() {
        if (!packageManager.canRequestPackageInstalls()) {
            avis = "Android demande d'abord votre accord, puis touchez de nouveau ce bouton."; montrerTableau()
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        val c = chezUneCamera()?.toPair()
        val p = Publication.connue(this)
        val publiee = p != null && (c == null || Versions.plusRecente(p.nom, c.second.nom))
        if (p == null && c == null) return
        val titre = "Étape 1 sur 2 : téléchargement d'Alertes"
        travailler(titre) {
            val apk = if (publiee) p!!.alertes(Chantier.mesurer(titre, p.taille.toLong())) else liaisonAvec(c!!.first).telecharger(c.second) { Chantier.mesurer(titre, it) }
            Chantier.etape("Étape 2 sur 2 : installation d'Alertes", "Alertes va se fermer quelques instants.")
            Commun(this).suivie = true
            Installation.lancer(this, apk)
            Thread.sleep(20_000)
            "Installation confiée à Android" to "Si Android demande une confirmation, acceptez-la ou ouvrez la notification. Alertes se fermera, puis une notification confirmera la nouvelle version."
        }
    }

    /** Version installee, et recherche automatique d'une nouvelle a chaque ouverture. */
    private fun miseAJour(liaisons: () -> List<Liaison>) {
        page.carte("Version ${Installation.nom(this)}")
        val suivi = page.texte("Recherche d'une mise à jour…")
        var trouvee: Pair<Liaison, Liaison.Version>? = null
        var chercher = {}
        val b = page.second("Rechercher une mise à jour") { b ->
            val (l, v) = trouvee ?: run { chercher(); return@second }
            if (!packageManager.canRequestPackageInstalls()) {
                suivi.text = "Android demande d'abord votre accord, puis touchez de nouveau ce bouton."
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                return@second
            }
            b.isEnabled = false
            suivi.text = "Téléchargement de la version ${v.nom}…"
            thread {
                val t = try { Installation.lancer(this, l.telecharger(v)); "Installation en cours. Si Android demande une confirmation, ouvrez la notification." }
                    catch (e: Exception) { "Mise à jour impossible : ${raison(e, "la caméra ne répond pas. Réessayez dans un instant.")}" }
                runOnUiThread { suivi.text = t; b.isEnabled = true }
            }
        }
        chercher = {
            b.isEnabled = false
            suivi.text = "Recherche d'une mise à jour…"
            thread {
                val t = try {
                    val reponses = liaisons().map { l -> try { l to l.version() } catch (_: Exception) { null } }
                    if (reponses.all { it == null }) throw java.io.IOException()
                    val m = reponses.mapNotNull { x -> x?.second?.let { x.first to it } }.maxByOrNull { it.second.code }
                    if (m != null && m.second.code > Installation.version(this)) { trouvee = m; "La version ${m.second.nom} est disponible." } else "Votre application est à jour."
                } catch (_: Exception) { "Caméra injoignable : recherche impossible pour le moment." }
                runOnUiThread { suivi.text = t; b.text = trouvee?.let { "Installer la version ${it.second.nom}" } ?: "Rechercher une mise à jour"; b.isEnabled = true }
            }
        }
        chercher()
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) { afficher() }

    private fun jumelage(retour: Boolean) {
        page.carte(if (retour) "Ajouter une caméra" else "Une liaison protégée")
        page.texte("Alertes parle directement à votre caméra, par une liaison chiffrée. Aucun compte n'est nécessaire.")
        page.second("Comment la connexion est protégée") { securite() }
        page.carte("Avec le QR code (conseillé)")
        page.texte("Sur la caméra, ouvrez OldPhoneCam puis « Afficher le QR code ». Vous pouvez aussi scanner celui d'un téléphone déjà relié.")
        page.texte("Pour aller plus vite, reliez ce téléphone au même Wi-Fi que la caméra et coupez son VPN. Vous pourrez le réactiver ensuite.")
        page.principal("Scanner le QR code") { startActivityForResult(Intent(this, Scan::class.java), SCAN) }
        avisQr = page.texte("")
        page.carte("Avec la phrase secrète")
        page.texte("Connectez ce téléphone au même Wi-Fi que la caméra et coupez son VPN : Tor ne sert pas ici. L'adresse est affichée dans l'application OldPhoneCam de la caméra. Comparez ensuite l'empreinte affichée des deux côtés : si elle diffère, arrêtez.")
        val a = page.champ("Adresse de la caméra", "192.168.1.20", InputType.TYPE_TEXT_VARIATION_URI)
        val p = page.champ("Phrase secrète", "", InputType.TYPE_TEXT_VARIATION_PASSWORD)
        lateinit var message: TextView
        page.second("Relier") { b ->
            val adresse = normaliser(a.text.toString())
            if (adresse == null) { a.error = "Adresse incorrecte"; return@second }
            b.isEnabled = false
            message.text = "Contact de la caméra…"
            fun fin(t: String) = runOnUiThread { message.text = t; b.isEnabled = true }
            thread {
                try {
                    val vue = Liaison(adresse, null).run { appeler("/api/parametres"); this.vue }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        AlertDialog.Builder(this).setTitle("Même empreinte sur la caméra ?")
                            .setMessage(vue.uppercase().chunked(2).joinToString(":"))
                            .setCancelable(false)
                            .setNegativeButton("Non") { _, _ -> fin("Annulé : ce n'est peut-être pas votre caméra.") }
                            .setPositiveButton("Oui, identique") { _, _ ->
                                message.text = "Vérification de la phrase…"
                                thread {
                                    var nouvelle: Reglages? = null
                                    try {
                                        val j = Liaison(adresse, vue).jumeler(p.text.toString())
                                        val r = Cameras.preparer(this, vue).also { nouvelle = it }
                                        r.jumeler(adresse, vue, j.alertes)
                                        r.garder(j.acces, j.cle)
                                        adopter(r)
                                        runOnUiThread { p.text.clear(); ajout = false; if (!isDestroyed) { page.haut(); afficher() } }
                                    } catch (e: Exception) { nouvelle?.let { Cameras.effacer(this, it.id) }; fin("Échec : ${raison(e, "la caméra ne répond pas. Réessayez dans un instant.")}") }
                                }
                            }.show()
                    }
                } catch (e: Exception) { fin(raison(e, "Caméra injoignable. ${conseil(this)}")) }
            }
        }
        message = page.texte("")
    }
}

/** Rubriques d'Alertes, dans l'ordre de la barre du bas. */
enum class Onglet(val nom: String, val dessin: Int) {
    ACCUEIL("Accueil", R.drawable.onglet_accueil), HISTORIQUE("Historique", R.drawable.onglet_historique),
    PARTAGER("Partager", R.drawable.onglet_partager), REGLAGES("Réglages", R.drawable.onglet_reglages);

    companion object { val BARRE = entries.map { it.nom to it.dessin } }
}

const val ONGLET = "onglet"
private const val SCAN = 21
private const val PARTAGE = 22

/** Services rendus a la page : enregistrer une video deja dechiffree, et faire reconnaitre ce telephone. */
class Pont(private val contexte: Context, private val ici: Boolean, private val id: String) {
    private var uri: Uri? = null
    private var sortie: OutputStream? = null
    private val reglages = Reglages(contexte, id)

    /** La page a quelque chose a montrer : elle remplace la photo de la notification. */
    @JavascriptInterface
    fun afficher() { (contexte as? Vue)?.run { runOnUiThread { devoiler() } } }

    /** Photo deja recue avec la notification, en JPEG, ou un texte vide. [cle] : « instance/numero ». */
    @JavascriptInterface
    fun photo(cle: String): String = Ecoute.photos.get(cle)?.let { b ->
        java.io.ByteArrayOutputStream().also { b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray().let { Base64.encodeToString(it, Base64.NO_WRAP) }
    } ?: ""

    /** Vrai sur le telephone-camera : la page ne propose pas de rester connecte. */
    @JavascriptInterface
    fun ici() = ici

    /** Vrai si l'Historique d'Alertes montre deja le journal de cette camera : la page ne le repete pas. */
    @JavascriptInterface
    fun journal() = !ici

    /** Ouvre l'Historique d'Alertes sur les acces et l'activite de cette camera. */
    @JavascriptInterface
    fun ouvrirJournal() { if (!ici) contexte.startActivity(Intent(contexte, Journal::class.java).putExtra(Journal.ACTIVITE, id)) }

    @JavascriptInterface
    fun version(): String = Installation.nom(contexte)

    /** Ouvre l'accueil d'Alertes, ou se fait la mise a jour. */
    @JavascriptInterface
    fun accueil() = contexte.startActivity(Intent(contexte, Ecran::class.java))

    /** Appele apres une connexion reussie dans la page. Le jeton est lu dans son cookie. */
    @JavascriptInterface
    fun garder(cle: String): Boolean {
        if (ici) return false
        val jeton = CookieManager.getInstance().getCookie("https://${Route.de(contexte, id).adresse()}/")?.split(';')?.map { it.trim() }
            ?.firstOrNull { it.startsWith("sentinelle=") }?.substringAfter('=')
        if (jeton == null || !Regex("[0-9a-f]{64}").matches(jeton) || !Regex("[0-9a-f]{64}").matches(cle)) return false
        CookieManager.getInstance().flush()
        return reglages.garder(jeton, cle)
    }

    @JavascriptInterface
    fun cle(): String? = if (ici) null else reglages.acces()?.second

    @JavascriptInterface
    fun oublier() { if (!ici) reglages.oublierAcces() }

    @JavascriptInterface @Synchronized
    fun commencer(nom: String): Boolean {
        abandonner()
        if (!Regex("sentinelle-[0-9a-z-]{10,40}\\.mp4").matches(nom)) return false
        return try {
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, nom)
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/OldPhoneCam")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            uri = contexte.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
            sortie = uri?.let { contexte.contentResolver.openOutputStream(it) }
            sortie != null
        } catch (_: Exception) { abandonner(); false }
    }

    /** Vrai si cette video a deja ete enregistree par cette application. */
    @JavascriptInterface
    fun existe(nom: String): Boolean = try {
        contexte.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf(nom, "Download/OldPhoneCam/"), null)
            ?.use { it.count > 0 } == true
    } catch (_: Exception) { false }

    /** Sortie confirmee dans la page. */
    @JavascriptInterface
    fun quitter() { (contexte as? Activity)?.run { runOnUiThread { finish() } } }

    /** Garde l'ecran allume pendant un long telechargement. */
    @JavascriptInterface
    fun veiller(actif: Boolean) {
        (contexte as? Activity)?.run { runOnUiThread { window.run { if (actif) addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } } }
    }

    @JavascriptInterface @Synchronized
    fun ajouter(base64: String): Boolean = try {
        sortie!!.write(Base64.decode(base64, Base64.DEFAULT)); true
    } catch (_: Exception) { abandonner(); false }

    @JavascriptInterface @Synchronized
    fun terminer(): Boolean = try {
        sortie!!.close()
        contexte.contentResolver.update(uri!!, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        sortie = null; uri = null
        true
    } catch (_: Exception) { abandonner(); false }

    /** Efface une copie incomplete. */
    @Synchronized
    fun abandonner() {
        try { sortie?.close() } catch (_: Exception) {}
        try { uri?.let { contexte.contentResolver.delete(it, null, null) } } catch (_: Exception) {}
        sortie = null; uri = null
    }
}

/** Affiche la page de la camera, uniquement si son certificat est celui du jumelage. */
class Vue : Activity() {
    private var web: WebView? = null
    private var pleinEcran: View? = null
    private var finPleinEcran: WebChromeClient.CustomViewCallback? = null
    private var demandeMicro: PermissionRequest? = null
    private val pont by lazy { Pont(this, camera != null, id) }
    /** Camera reliee affichee ici. */
    private var id = Parc.PREMIERE
    /** Camera de ce meme telephone, ou null pour la camera jumelee. */
    private var camera: CameraLocale? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(etat: Bundle?) {
        super.onCreate(etat)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val connues = Cameras.liste(this)
        // Une notification d'avant la version 0.20.0 ne nomme pas sa camera.
        id = intent.getStringExtra(CAMERA) ?: connues.firstOrNull() ?: Parc.PREMIERE
        val r = Reglages(this, id)
        if (intent.getBooleanExtra(ICI, false)) camera = CameraLocale.chercher(this) ?: run { finish(); return }
        else if (id !in connues) { finish(); return }
        val empreinte = camera?.empreinte ?: r.empreinte
        val racine = "https://${camera?.adresse ?: Route.de(this, id).adresse()}/"
        val rubrique = intent.getStringExtra(RUBRIQUE) ?: "direct"
        val alerte = Ecoute.ALERTE.matchEntire(rubrique)
        val attente = TextView(this).apply {
            text = patience(CONTACT); textSize = 18f; gravity = Gravity.CENTER
            setTextColor(getColor(R.color.doux)); setBackgroundColor(getColor(R.color.fond))
        }
        // Photo deja recue avec la notification : visible sans attendre la camera.
        val photo = alerte?.let { Ecoute.photos.get(it.groupValues[1]) }
        val voile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(getColor(R.color.fond)); isClickable = true
            if (photo != null) addView(ImageView(this@Vue).apply {
                setImageBitmap(photo); setBackgroundColor(Color.BLACK)
                contentDescription = "Photo de l'alerte de " + DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(alerte.groupValues[2].toLong()))
            }, LinearLayout.LayoutParams(-1, 0, 3f))
            addView(attente, LinearLayout.LayoutParams(-1, 0, 1f))
            // La barre du bas vient de la camera : tant qu'elle ne repond pas, ce bouton la remplace.
            addView(TextView(this@Vue).apply {
                text = "Accueil"; textSize = 16f; gravity = Gravity.CENTER; setTextColor(getColor(R.color.action))
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                val m = (18 * resources.displayMetrics.density).toInt(); setPadding(m, m, m, m); isFocusable = true
                setOnClickListener { startActivity(Intent(this@Vue, Ecran::class.java)); finish() }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        this.voile = voile
        val depart = "$racine#$rubrique"
        web = WebView(this).apply {
            setBackgroundColor(getColor(R.color.fond))
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            // La lecture part seule apres un chargement plus long que le delai accorde a un appui.
            settings.mediaPlaybackRequiresUserGesture = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, q: WebResourceRequest) = !q.url.toString().startsWith(racine)
                override fun onPageCommitVisible(v: WebView, u: String) {
                    if (enPanne) return
                    // Une alerte garde sa photo a l'ecran jusqu'a ce que la page montre la sienne.
                    if (alerte == null) devoiler() else v.postDelayed({ if (!enPanne) devoiler() }, 30_000)
                }
                override fun onReceivedError(v: WebView, q: WebResourceRequest, e: WebResourceError) {
                    if (!q.isForMainFrame) return
                    enPanne = true
                    voile.visibility = View.VISIBLE
                    attente.text = patience("Caméra injoignable.") + "\nTouchez pour réessayer."
                }
                @SuppressLint("WebViewClientOnReceivedSslError")
                override fun onReceivedSslError(v: WebView, h: SslErrorHandler, e: SslError) {
                    val vue = e.certificate.x509Certificate?.let { Coffre.sha256(it.encoded).hex() }
                    if (vue == empreinte) h.proceed() else h.cancel()
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onShowCustomView(v: View, fin: CustomViewCallback) {
                    if (pleinEcran != null) { fin.onCustomViewHidden(); return }
                    pleinEcran = v
                    finPleinEcran = fin
                    v.setBackgroundColor(Color.BLACK)
                    (window.decorView as ViewGroup).addView(v, ViewGroup.LayoutParams(-1, -1))
                    window.insetsController?.apply {
                        systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                        hide(WindowInsets.Type.systemBars())
                    }
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    // La video suit l'orientation du telephone, meme si la rotation automatique est coupee.
                    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
                }
                override fun onHideCustomView() = quitterPleinEcran()

                // Micro de ce telephone, pour parler sur place : seulement pour la page de la camera.
                override fun onPermissionRequest(q: PermissionRequest) {
                    val permis = q.origin.toString().trimEnd('/') == racine.trimEnd('/') &&
                        q.resources.all { it == PermissionRequest.RESOURCE_AUDIO_CAPTURE }
                    if (!permis) { q.deny(); return }
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) q.grant(q.resources)
                    else { demandeMicro = q; requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 5) }
                }
            }
            // Seule la page de la camera, au certificat verifie, peut etre chargee ici.
            addJavascriptInterface(pont, "Telechargement")
        }
        attente.setOnClickListener { if (enPanne) { enPanne = false; attente.text = patience(CONTACT); web?.loadUrl(depart) } }
        val contenu = FrameLayout(this).apply { addView(web); addView(voile, ViewGroup.LayoutParams(-1, -1)) }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; setBackgroundColor(getColor(R.color.fond))
            // Avec plusieurs cameras, savoir toujours laquelle est a l'ecran.
            if (camera == null && connues.size > 1) addView(TextView(this@Vue).apply {
                text = r.nom; textSize = 15f; gravity = Gravity.CENTER; setTextColor(getColor(R.color.texte))
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                val m = (8 * resources.displayMetrics.density).toInt(); setPadding(m, m, m, m)
            }, LinearLayout.LayoutParams(-1, -2))
            addView(contenu, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        val acces = if (camera != null) null else r.acces()
        if (camera != null) CookieManager.getInstance().removeAllCookies { web?.loadUrl(depart) }
        else if (acces == null) web?.loadUrl(depart)
        // Le jeton suit ce telephone, meme si l'adresse de la camera a change (Wi-Fi ou Tor).
        else CookieManager.getInstance().setCookie(racine, "sentinelle=${acces.first}; Path=/; Max-Age=34560000; Secure; HttpOnly; SameSite=Strict") { web?.loadUrl(depart) }
    }

    /** Apres une mise a jour, dit pourquoi la camera tarde ; sinon [sinon]. */
    private fun patience(sinon: String): String = if (camera != null || Ecoute.etatDe(this, id).joignable == true) sinon
        else Reglages(this, id).retour?.message(System.currentTimeMillis())?.ifEmpty { null } ?: sinon

    override fun onStart() { super.onStart(); ouvertes++; if (camera == null) Route.de(this, id).occupe = true }
    override fun onStop() {
        ouvertes--; if (camera == null) Route.de(this, id).occupe = false; super.onStop()
        // Sur le telephone-camera, quitter l'ecran ferme la session.
        if (camera != null && !isChangingConfigurations) { CookieManager.getInstance().removeAllCookies(null); finish() }
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        val q = demandeMicro ?: return
        demandeMicro = null
        if (r.firstOrNull() == PackageManager.PERMISSION_GRANTED) q.grant(q.resources) else q.deny()
    }

    private fun quitterPleinEcran() {
        val v = pleinEcran ?: return
        pleinEcran = null
        (window.decorView as ViewGroup).removeView(v)
        window.insetsController?.show(WindowInsets.Type.systemBars())
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        finPleinEcran?.onCustomViewHidden()
        finPleinEcran = null
    }

    @Deprecated("Suffisant ici : retour ferme d'abord le plein ecran.")
    @Suppress("DEPRECATION")
    @SuppressLint("GestureBackNavigation")
    override fun onBackPressed() {
        if (pleinEcran != null) { quitterPleinEcran(); return }
        val w = web
        if (w == null || enPanne) { super.onBackPressed(); return }
        // La page ferme d'abord sa fenetre ouverte. Une camera d'avant la version 0.17.0 n'a pas cette fonction.
        w.evaluateJavascript("typeof retour === 'function' && retour()") { if (it != "true" && !isFinishing) finish() }
    }

    override fun onDestroy() { pont.abandonner(); web?.destroy(); web = null; super.onDestroy() }

    private var enPanne = false
    private var voile: View? = null
    fun devoiler() { if (!enPanne) voile?.visibility = View.GONE }

    companion object {
        const val ICI = "ici"
        const val RUBRIQUE = "rubrique"
        const val CAMERA = "camera"
        /** Passer d'une camera a l'autre ouvre la suivante avant de fermer la premiere. */
        @Volatile private var ouvertes = 0
        val visible get() = ouvertes > 0
        private const val CONTACT = "Connexion à la caméra…\nJusqu'à une minute à distance."
    }
}
