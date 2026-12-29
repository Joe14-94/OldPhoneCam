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
import local.sentinelle.camera.coeur.hex
import local.sentinelle.commun.Explications
import local.sentinelle.commun.Installation
import local.sentinelle.commun.Page
import local.sentinelle.commun.expliquer
import java.io.OutputStream
import kotlin.concurrent.thread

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
    private var occupe = false
    /** Explications de securite ouvertes. */
    private var lecture = false
    private var avisQr: TextView? = null

    override fun onCreate(sauve: Bundle?) {
        super.onCreate(sauve)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        page = Page(this)
        afficher()
    }

    // Au retour des reglages d'Android, les demandes satisfaites disparaissent. Une saisie en cours est gardee.
    override fun onRestart() { super.onRestart(); if (!occupe && !lecture && !ajout && (Cameras.liste(this).isNotEmpty() || CameraLocale.chercher(this) != null)) afficher() }
    override fun onStart() { super.onStart(); main.post(suivi) }
    override fun onStop() { main.removeCallbacks(suivi); super.onStop() }

    private val suivi = object : Runnable {
        override fun run() { suivies.forEach(::rafraichir); main.postDelayed(this, 2_000) }
    }

    private fun rafraichir(s: Suivie) {
        val e = Ecoute.etatDe(this, s.id)
        val (t, ton) = liaison(e)
        page.teinter(s.etat, t, ton)
        s.desarmee.forEach { it.visibility = if (e.arme == false && e.joignable == true) View.VISIBLE else View.GONE }
    }

    private fun liaison(e: Parc.Etat) = if (e.refuse) "● Ce téléphone n'est plus relié à la caméra" to Page.Ton.ALERTE else when (e.joignable) {
        true -> (if (e.parTor) "● Connectée à distance, par Tor" else "● Connectée en Wi-Fi") to Page.Ton.BON
        false -> "● Caméra injoignable" to Page.Ton.ALERTE
        null -> "● Connexion…" to Page.Ton.NEUTRE
    }

    private fun liaisonAvec(id: String) = Liaison(Route.de(this, id).adresse(), Reglages(this, id).empreinte)

    private fun armer(b: Button, id: String) {
        val jeton = Reglages(this, id).acces()?.first ?: return voir("direct", id)
        b.isEnabled = false
        thread {
            val fait = try { liaisonAvec(id).armer(jeton) } catch (_: Exception) { false }
            runOnUiThread { b.isEnabled = true; if (!fait && !isDestroyed) voir("direct", id) }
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
        ouverte?.let { reglagesCamera(it); return }
        page.vider()
        suivies = emptyList()
        page.entete("OldPhoneCam Alertes", "Version ${Installation.nom(this)}")
        val commun = Commun(this)
        val ici = CameraLocale.chercher(this)
        // En premier : c'est ici que mene la notification d'une nouvelle version.
        if (cameras.isNotEmpty() && !ajout) nouvelleVersion(cameras)
        if (ici != null && !ajout) {
            page.carte("Caméra de ce téléphone")
            page.texte("Réglez la surveillance et regardez les enregistrements ici même.")
            page.principal("Ouvrir la caméra") { voir("direct", null) }
            page.second("Voir les vidéos") { voir("videos", null) }
            page.texte("La phrase secrète est demandée à chaque ouverture : si ce téléphone est volé, les vidéos restent illisibles.")
            if (cameras.isEmpty()) { miseAJour { listOf(Liaison(ici.adresse, ici.empreinte)) }; return }
        }
        if (cameras.isEmpty() && !commun.securiteLue) { securite(); return }
        if (cameras.isEmpty() || ajout) { jumelage(cameras.isNotEmpty()); return }
        Ecoute.lancer(this, tout = true)

        suivies = cameras.map { id ->
            page.carte(Reglages(this, id).nom)
            val (t, ton) = liaison(Ecoute.etatDe(this, id))
            val etat = page.pastille(t, ton)
            val desarmee = listOf(page.pastille("● Surveillance désarmée : rien n'est filmé", Page.Ton.ALERTE), page.principal("Armer la surveillance") { armer(it, id) })
            page.principal("Voir la caméra") { voir("direct", id) }
            page.second("Voir les vidéos") { voir("videos", id) }
            page.discret("Réglages de cette caméra") { ouverte = id; page.haut(); afficher() }
            Suivie(id, etat, desarmee).also(::rafraichir)
        }

        page.carte("Historique des alertes")
        page.texte("Toutes les alertes reçues, avec leur photo. Lisible même si la caméra est injoignable.")
        page.second("Voir l'historique") { startActivity(Intent(this, Journal::class.java)) }

        val notifications = Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        val veille = !getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        val droits = !packageManager.isAutoRevokeWhitelisted
        if (notifications || veille || droits) {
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

        if (cameras.size < Parc.MAXIMUM) {
            page.carte("Ajouter une caméra")
            page.texte("Reliez un autre téléphone qui filme. Ses vidéos et ses accès restent séparés de ceux des autres caméras.")
            page.second("Relier une autre caméra") { ajout = true; page.haut(); afficher() }
        }

        miseAJour { cameras.map(::liaisonAvec) }
        page.second(if (commun.versions) "Ne plus chercher les versions sur GitHub" else "Chercher les versions sur GitHub chaque jour") { commun.versions = !commun.versions; afficher() }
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
        page.second("Afficher un QR code") { confirmerPartage() }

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
        page.vider(); suivies = emptyList(); page.haut()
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
            else -> super.onBackPressed()
        }
    }

    @Deprecated("Suffisant ici : deux retours d'ecran.")
    @Suppress("DEPRECATION")
    override fun onActivityResult(code: Int, resultat: Int, i: Intent?) {
        super.onActivityResult(code, resultat, i)
        if (resultat != RESULT_OK) return
        if (code == SCAN) i?.getStringExtra(Scan.TEXTE)?.let(Invitation::lire)?.let(::rejoindre)
        if (code == PARTAGE) ouverte?.let(::partager)
    }

    private fun rejoindre(i: Invitation) {
        occupe = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        page.vider(); suivies = emptyList(); page.haut()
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
    private fun confirmerPartage() {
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
        page.vider(); suivies = emptyList(); page.haut()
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
        page.vider(); suivies = emptyList(); occupe = true
        page.carte(); page.texte("La caméra oublie ce téléphone…")
        thread {
            // La camera cesse aussi de reconnaitre ce telephone, si elle repond vite : une camera eteinte ne doit pas bloquer l'ecran.
            if (acces != null) thread(name = "revocation") { try { l.revoquer(acces.first) } catch (_: Exception) {} }.join(20_000)
            historique.effacer()
            Cameras.effacer(this, r.id)
            runOnUiThread { occupe = false; CookieManager.getInstance().removeAllCookies(null); if (!isDestroyed) afficher() }
        }
    }

    private var montree: String? = null

    /** Version publiee sur GitHub : envoyee a la camera, qui transmet ensuite la sienne a Alertes. */
    private fun nouvelleVersion(cameras: List<String>) {
        val p = Publication.connue(this)
        montree = p?.nom
        if (p == null) return
        page.carte("Version ${p.nom} disponible")
        val suivi = page.texte("1. Touchez « Mettre à jour » : ce téléphone envoie la nouvelle version ${if (cameras.size > 1) "à chaque caméra" else "à la caméra"}.\n2. Alertes se met à jour ensuite, en quelques minutes. Si Android demande une confirmation, ouvrez la notification.")
        page.principal("Mettre à jour") { b ->
            AlertDialog.Builder(this).setTitle(if (cameras.size > 1) "Mettre à jour les caméras ?" else "Mettre à jour la caméra ?")
                .setMessage("La surveillance s'interrompt quelques instants. Les vidéos et les réglages sont conservés. Si la caméra a Android 11, il faudra confirmer sur son écran.")
                .setPositiveButton("Mettre à jour") { _, _ ->
                    b.isEnabled = false
                    suivi.text = "Téléchargement, puis envoi… Plusieurs minutes à distance. Gardez cette page ouverte."
                    thread {
                        val t = try {
                            val apk = p.telecharger()
                            // Une camera absente ne doit pas empecher les autres d'etre mises a jour.
                            cameras.joinToString("\n") { id ->
                                val r = Reglages(this, id)
                                val bilan = try {
                                    val jeton = r.acces()?.first ?: throw java.io.IOException("ouvrez d'abord cette caméra sur ce téléphone")
                                    liaisonAvec(id).mettreAJour(apk, jeton)?.let { "refusée : $it" } ?: "installation lancée."
                                } catch (e: Exception) { "échec, ${raison(e, "la liaison a été coupée. Réessayez.")}" }
                                "${r.nom} : $bilan"
                            } + "\nIl reste Alertes : la mise à jour arrive dans quelques minutes. Si une notification apparaît, touchez-la pour confirmer."
                        } catch (e: java.io.IOException) { "Mise à jour impossible : ${raison(e, "la liaison a été coupée. Vérifiez votre connexion, puis réessayez.")}" } catch (e: Exception) { "Mise à jour impossible." }
                        runOnUiThread { suivi.text = t; b.isEnabled = true }
                    }
                }.setNegativeButton("Annuler", null).show()
        }
        // Apres le bouton : la liste peut remplir l'ecran.
        if (p.synthese.isNotEmpty()) page.texte(p.synthese)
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
                val r = Commun(this)
                val p = if (Cameras.liste(this).isNotEmpty() && r.versions) try { Publication.chercher(this) } catch (_: Exception) { null } else null
                runOnUiThread { if (p != null && p.nom != montree && !isDestroyed && !occupe && !lecture && !ajout && ouverte == null) { afficher(); return@runOnUiThread }; suivi.text = t; b.text = trouvee?.let { "Installer la version ${it.second.nom}" } ?: "Rechercher une mise à jour"; b.isEnabled = true }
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
            text = CONTACT; textSize = 18f; gravity = Gravity.CENTER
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
                    attente.text = "Caméra injoignable.\nTouchez pour réessayer."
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
        attente.setOnClickListener { if (enPanne) { enPanne = false; attente.text = CONTACT; web?.loadUrl(depart) } }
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
