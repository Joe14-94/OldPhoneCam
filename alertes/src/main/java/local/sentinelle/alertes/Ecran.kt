package local.sentinelle.alertes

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
    private var etat: TextView? = null
    private var occupe = false
    /** Explications de securite ouvertes. */
    private var lecture = false
    private var avisQr: TextView? = null
    /** Rappel affiche tant que la surveillance est desarmee. */
    private var desarmee: List<View> = emptyList()

    override fun onCreate(sauve: Bundle?) {
        super.onCreate(sauve)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        page = Page(this)
        afficher()
    }

    // Au retour des reglages d'Android, les demandes satisfaites disparaissent. Une saisie en cours est gardee.
    override fun onRestart() { super.onRestart(); if (!occupe && !lecture && (Reglages(this).jumele || CameraLocale.chercher(this) != null)) afficher() }
    override fun onStart() { super.onStart(); main.post(suivi) }
    override fun onStop() { main.removeCallbacks(suivi); super.onStop() }

    private val suivi = object : Runnable {
        override fun run() { etat?.let { val (t, ton) = liaison(); page.teinter(it, t, ton) }; rappeler(); main.postDelayed(this, 2_000) }
    }

    private fun liaison() = if (Reglages(this).refuse) "● Ce téléphone n'est plus relié à la caméra" to Page.Ton.ALERTE else when (Ecoute.joignable) {
        true -> (if (Route.parTor) "● Connectée à distance, par Tor" else "● Connectée en Wi-Fi") to Page.Ton.BON
        false -> "● Caméra injoignable" to Page.Ton.ALERTE
        null -> "● Connexion…" to Page.Ton.NEUTRE
    }

    private fun rappeler() = desarmee.forEach { it.visibility = if (Ecoute.arme == false && Ecoute.joignable == true) View.VISIBLE else View.GONE }

    private fun armer(b: Button) {
        val r = Reglages(this)
        val jeton = r.acces()?.first ?: return voir("direct", false)
        b.isEnabled = false
        thread {
            val fait = try { Liaison(Route.adresse(this), r.empreinte).armer(jeton) } catch (_: Exception) { false }
            runOnUiThread { b.isEnabled = true; if (!fait && !isDestroyed) voir("direct", false) }
        }
    }

    private fun normaliser(t: String): String? {
        val a = t.trim().removePrefix("https://").trimEnd('/')
        if (!Regex("[A-Za-z0-9.-]+(:[0-9]{1,5})?").matches(a)) return null
        return if (':' in a) a else "$a:8443"
    }

    private fun voir(rubrique: String, ici: Boolean) =
        startActivity(Intent(this, Vue::class.java).putExtra(Vue.ICI, ici).putExtra(Vue.RUBRIQUE, rubrique))

    private fun afficher() {
        page.vider()
        etat = null; desarmee = emptyList()
        page.entete("OldPhoneCam Alertes", "Version ${Installation.nom(this)}")
        val r = Reglages(this)
        val ici = CameraLocale.chercher(this)
        if (ici != null) {
            page.carte("Caméra de ce téléphone")
            page.texte("Réglez la surveillance et regardez les enregistrements ici même.")
            page.principal("Ouvrir la caméra") { voir("direct", true) }
            page.second("Voir les vidéos") { voir("videos", true) }
            page.texte("La phrase secrète est demandée à chaque ouverture : si ce téléphone est volé, les vidéos restent illisibles.")
            if (!r.jumele) { miseAJour { Liaison(ici.adresse, ici.empreinte) }; return }
        }
        if (!r.jumele && !r.securiteLue) { securite(r); return }
        if (!r.jumele) { jumelage(r); return }
        Ecoute.lancer(this)

        page.carte()
        liaison().let { (t, ton) -> etat = page.pastille(t, ton) }
        desarmee = listOf(page.pastille("● Surveillance désarmée : rien n'est filmé", Page.Ton.ALERTE), page.principal("Armer la surveillance") { armer(it) })
        rappeler()
        page.principal("Voir la caméra") { voir("direct", false) }
        page.second("Voir les vidéos") { voir("videos", false) }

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

        nouvelleVersion(r)
        miseAJour { Liaison(Route.adresse(this), r.empreinte) }
        page.second(if (r.versions) "Ne plus chercher les versions sur GitHub" else "Chercher les versions sur GitHub chaque jour") { r.versions = !r.versions; afficher() }

        page.carte("Accès à distance")
        page.texte(if (r.torAdresse.isEmpty()) "Pas encore prêt. Gardez ce téléphone sur le Wi-Fi de la caméra une minute, puis rouvrez Alertes."
            else "Prêt. Hors de chez vous, la liaison passe par Tor, sans VPN à installer.")
        page.second("Comment la connexion est protégée") { securite(r) }

        page.carte("Ajouter un autre téléphone")
        page.texte("Affichez un QR code sur ce téléphone, puis scannez-le avec OldPhoneCam Alertes sur l'autre. Il aura les mêmes droits que celui-ci.")
        page.second("Afficher un QR code") { confirmerPartage() }

        page.carte("Caméra jumelée")
        val a = page.champ("Adresse Wi-Fi ou VPN de la caméra", "192.168.1.20", InputType.TYPE_TEXT_VARIATION_URI).apply { setText(r.adresse) }
        page.second("Enregistrer l'adresse") {
            val n = normaliser(a.text.toString())
            if (n == null) a.error = "Adresse incorrecte" else { r.adresse = n; Route.recommencer(); afficher() }
        }
        page.discret("Oublier cette caméra", danger = true) {
            AlertDialog.Builder(this).setTitle("Oublier cette caméra ?")
                .setMessage("Ce téléphone ne recevra plus d'alertes. Pour le jumeler de nouveau, il faudra être sur le Wi-Fi de la caméra.")
                .setPositiveButton("Oublier") { _, _ -> oublier(r) }.setNegativeButton("Annuler", null).show()
        }
    }

    /** Lue une fois avant de relier la camera, puis a la demande. */
    private fun securite(r: Reglages) {
        lecture = true
        page.vider(); etat = null; page.haut()
        page.entete("OldPhoneCam Alertes", Explications.SECURITE.titre)
        page.expliquer(Explications.SECURITE)
        page.carte()
        page.principal(if (r.jumele) "Retour" else "Continuer") { fermerSecurite() }
    }

    private fun fermerSecurite() { lecture = false; Reglages(this).securiteLue = true; page.haut(); afficher() }

    @Deprecated("Suffisant ici : retour ferme d'abord les explications.")
    @Suppress("DEPRECATION")
    @SuppressLint("GestureBackNavigation")
    override fun onBackPressed() { if (lecture && Reglages(this).securiteLue) fermerSecurite() else super.onBackPressed() }

    @Deprecated("Suffisant ici : deux retours d'ecran.")
    @Suppress("DEPRECATION")
    override fun onActivityResult(code: Int, resultat: Int, i: Intent?) {
        super.onActivityResult(code, resultat, i)
        if (resultat != RESULT_OK) return
        if (code == SCAN) i?.getStringExtra(Scan.TEXTE)?.let(Invitation::lire)?.let(::rejoindre)
        if (code == PARTAGE) partager()
    }

    private fun rejoindre(i: Invitation) {
        val r = Reglages(this)
        occupe = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        page.vider(); etat = null; page.haut()
        page.entete("OldPhoneCam Alertes", "Relier ce téléphone")
        page.carte("QR code lu")
        val message = page.texte("Contact de la caméra…")
        thread {
            val erreur = try {
                Route.oublier()
                r.preparer(i)
                val vue = i.empreinte.hex()
                val direct = Liaison(i.adresse, vue)
                val j = if (try { direct.verifier(5_000); true } catch (_: Exception) { false }) direct.accepter(i)
                else if (i.torPrive == null) throw java.io.IOException("caméra introuvable. Connectez ce téléphone au même Wi-Fi qu'elle, puis scannez de nouveau.")
                else {
                    runOnUiThread { message.text = "La caméra n'est pas sur ce Wi-Fi : connexion par Tor. Cela peut prendre quelques minutes, gardez cet écran ouvert." }
                    parTor(i, vue)
                }
                r.jumeler(i.adresse, vue, j.alertes)
                r.garder(j.acces, j.cle)
                if (i.torPrive != null) r.torInscrit(i.torAdresse, r.accesChiffre)
                null
            } catch (e: Exception) { r.oublier(); r.securiteLue = true; Route.oublier(); "Échec : ${e.message}" }
            runOnUiThread {
                occupe = false
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (!isDestroyed) { page.haut(); afficher(); if (erreur != null) avisQr?.text = erreur }
            }
        }
    }

    /** La camera vient d'admettre ce telephone : son adresse cachee met parfois quelques minutes a l'annoncer. */
    private fun parTor(i: Invitation, vue: String): Liaison.Jumelage {
        val fin = SystemClock.elapsedRealtime() + 480_000
        while (true) try { return Liaison(Route.adresse(this), vue).accepter(i) }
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

    private fun partager() {
        val r = Reglages(this)
        occupe = true; lecture = false
        page.vider(); etat = null; page.haut()
        page.entete("OldPhoneCam Alertes", "Ajouter un autre téléphone")
        page.carte()
        val message = page.texte("Demande à la caméra…")
        val jeton = r.acces()?.first ?: ""
        val l = Liaison(Route.adresse(this), r.empreinte)
        var fini = false
        fun quitter() { fini = true; occupe = false; window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); page.haut(); afficher() }
        page.discret("Retour") { quitter() }
        thread {
            val i = try { l.inviter(r) } catch (e: Exception) { runOnUiThread { message.text = "Impossible : ${e.message}" }; return@thread }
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
        stopService(Intent(this, Ecoute::class.java))
        val acces = r.acces()
        val l = Liaison(Route.adresse(this), r.empreinte)
        page.vider(); etat = null; occupe = true
        page.carte(); page.texte("La caméra oublie ce téléphone…")
        thread {
            // La camera cesse aussi de reconnaitre ce telephone, si elle est joignable.
            if (acces != null) try { l.revoquer(acces.first) } catch (_: Exception) {}
            r.oublier(); Route.oublier()
            runOnUiThread { occupe = false; CookieManager.getInstance().removeAllCookies(null); if (!isDestroyed) afficher() }
        }
    }

    private var montree: String? = null

    /** Version publiee sur GitHub : envoyee a la camera, qui transmet ensuite la sienne a Alertes. */
    private fun nouvelleVersion(r: Reglages) {
        val p = Publication.connue(this)
        montree = p?.nom
        if (p == null) return
        page.carte("Version ${p.nom} disponible")
        val suivi = page.texte("Ce téléphone la télécharge depuis GitHub et l'envoie à la caméra. Alertes se met à jour ensuite.")
        page.principal("Mettre à jour") { b ->
            AlertDialog.Builder(this).setTitle("Mettre à jour la caméra ?")
                .setMessage("La surveillance s'interrompt quelques instants. Les vidéos et les réglages sont conservés. Si la caméra a Android 11, il faudra confirmer sur son écran.")
                .setPositiveButton("Mettre à jour") { _, _ ->
                    b.isEnabled = false
                    suivi.text = "Téléchargement, puis envoi à la caméra… Plusieurs minutes à distance. Gardez cette page ouverte."
                    thread {
                        val t = try {
                            val jeton = r.acces()?.first ?: throw java.io.IOException("ouvrez d'abord la caméra sur ce téléphone")
                            val apk = p.telecharger()
                            Liaison(Route.adresse(this), r.empreinte).mettreAJour(apk, jeton)?.let { "Refusée par la caméra : $it" }
                                ?: "Installation lancée sur la caméra. Alertes se mettra à jour dans quelques minutes."
                        } catch (e: java.io.IOException) { "Mise à jour impossible : ${e.message}" } catch (e: Exception) { "Mise à jour impossible." }
                        runOnUiThread { suivi.text = t; b.isEnabled = true }
                    }
                }.setNegativeButton("Annuler", null).show()
        }
    }

    /** Version installee, et recherche automatique d'une nouvelle a chaque ouverture. */
    private fun miseAJour(liaison: () -> Liaison) {
        page.carte("Version ${Installation.nom(this)}")
        val suivi = page.texte("Recherche d'une mise à jour…")
        var trouvee: Liaison.Version? = null
        var chercher = {}
        val b = page.second("Rechercher une mise à jour") { b ->
            val v = trouvee
            if (v == null) { chercher(); return@second }
            if (!packageManager.canRequestPackageInstalls()) {
                suivi.text = "Android demande d'abord votre accord, puis touchez de nouveau ce bouton."
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                return@second
            }
            b.isEnabled = false
            suivi.text = "Téléchargement de la version ${v.nom}…"
            thread {
                val t = try { Installation.lancer(this, liaison().telecharger(v)); "Installation en cours. Si Android demande une confirmation, ouvrez la notification." }
                    catch (e: Exception) { "Mise à jour impossible : ${e.message}" }
                runOnUiThread { suivi.text = t; b.isEnabled = true }
            }
        }
        chercher = {
            b.isEnabled = false
            suivi.text = "Recherche d'une mise à jour…"
            thread {
                val t = try {
                    val v = liaison().version()
                    if (v != null && v.code > Installation.version(this)) { trouvee = v; "La version ${v.nom} est disponible." } else "Votre application est à jour."
                } catch (_: Exception) { "Caméra injoignable : recherche impossible pour le moment." }
                val r = Reglages(this)
                val p = if (r.jumele && r.versions) try { Publication.chercher(this) } catch (_: Exception) { null } else null
                runOnUiThread { if (p != null && p.nom != montree && !isDestroyed && !occupe && !lecture) { afficher(); return@runOnUiThread }; suivi.text = t; b.text = trouvee?.let { "Installer la version ${it.nom}" } ?: "Rechercher une mise à jour"; b.isEnabled = true }
            }
        }
        chercher()
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) { afficher() }

    private fun jumelage(r: Reglages) {
        page.carte("Une liaison protégée")
        page.texte("Alertes parle directement à votre caméra, par une liaison chiffrée. Aucun compte n'est nécessaire.")
        page.second("Comment la connexion est protégée") { securite(r) }
        page.carte("Avec le QR code (conseillé)")
        page.texte("Sur la caméra, ouvrez OldPhoneCam puis « Afficher le QR code ». Vous pouvez aussi scanner celui d'un téléphone déjà relié.")
        page.principal("Scanner le QR code") { startActivityForResult(Intent(this, Scan::class.java), SCAN) }
        avisQr = page.texte("")
        page.carte("Avec la phrase secrète")
        page.texte("Connectez ce téléphone au même Wi-Fi que la caméra. L'adresse est affichée dans l'application OldPhoneCam de la caméra. Comparez ensuite l'empreinte affichée des deux côtés : si elle diffère, arrêtez.")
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
                                    try {
                                        val j = Liaison(adresse, vue).jumeler(p.text.toString())
                                        r.jumeler(adresse, vue, j.alertes)
                                        r.garder(j.acces, j.cle)
                                        runOnUiThread { p.text.clear(); afficher() }
                                    } catch (e: Exception) { fin("Échec : ${e.message}") }
                                }
                            }.show()
                    }
                } catch (e: Exception) { fin("Caméra injoignable : ${e.message}") }
            }
        }
        message = page.texte("")
    }
}

private const val SCAN = 21
private const val PARTAGE = 22

/** Services rendus a la page : enregistrer une video deja dechiffree, et faire reconnaitre ce telephone. */
class Pont(private val contexte: Context, private val ici: Boolean) {
    private var uri: Uri? = null
    private var sortie: OutputStream? = null
    private val reglages = Reglages(contexte)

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
        val jeton = CookieManager.getInstance().getCookie("https://${Route.adresse(contexte)}/")?.split(';')?.map { it.trim() }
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
    private val pont by lazy { Pont(this, camera != null) }
    /** Camera de ce meme telephone, ou null pour la camera jumelee. */
    private var camera: CameraLocale? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(etat: Bundle?) {
        super.onCreate(etat)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val r = Reglages(this)
        if (intent.getBooleanExtra(ICI, false)) camera = CameraLocale.chercher(this) ?: run { finish(); return }
        else if (!r.jumele) { finish(); return }
        val empreinte = camera?.empreinte ?: r.empreinte
        val racine = "https://${camera?.adresse ?: Route.adresse(this)}/"
        val attente = TextView(this).apply {
            text = CONTACT; textSize = 18f; gravity = Gravity.CENTER
            setTextColor(getColor(R.color.doux)); setBackgroundColor(getColor(R.color.fond))
        }
        val depart = racine + "#" + (intent.getStringExtra(RUBRIQUE) ?: "direct")
        web = WebView(this).apply {
            setBackgroundColor(getColor(R.color.fond))
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, q: WebResourceRequest) = !q.url.toString().startsWith(racine)
                override fun onPageCommitVisible(v: WebView, u: String) { if (!enPanne) attente.visibility = View.GONE }
                override fun onReceivedError(v: WebView, q: WebResourceRequest, e: WebResourceError) {
                    if (!q.isForMainFrame) return
                    enPanne = true
                    attente.visibility = View.VISIBLE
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
        setContentView(FrameLayout(this).apply { fitsSystemWindows = true; addView(web); addView(attente, ViewGroup.LayoutParams(-1, -1)) })
        val acces = if (camera != null) null else r.acces()
        if (camera != null) CookieManager.getInstance().removeAllCookies { web?.loadUrl(depart) }
        else if (acces == null) web?.loadUrl(depart)
        // Le jeton suit ce telephone, meme si l'adresse de la camera a change (Wi-Fi ou Tor).
        else CookieManager.getInstance().setCookie(racine, "sentinelle=${acces.first}; Path=/; Max-Age=34560000; Secure; HttpOnly; SameSite=Strict") { web?.loadUrl(depart) }
    }

    override fun onStart() { super.onStart(); visible = true; Route.occupe = true }
    override fun onStop() {
        visible = false; Route.occupe = false; super.onStop()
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

    companion object {
        const val ICI = "ici"
        const val RUBRIQUE = "rubrique"
        @Volatile var visible = false
        private const val CONTACT = "Connexion à la caméra…\nJusqu'à une minute à distance."
    }
}
