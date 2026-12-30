package local.sentinelle.camera

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.view.WindowManager
import android.widget.TextView
import local.sentinelle.camera.coeur.Coffre
import local.sentinelle.camera.coeur.Charge
import local.sentinelle.camera.coeur.Invitation
import local.sentinelle.camera.coeur.Invitations
import local.sentinelle.commun.Explications
import local.sentinelle.commun.Installation
import local.sentinelle.commun.Page
import local.sentinelle.commun.Sujet
import local.sentinelle.commun.expliquer
import java.net.Inet4Address
import kotlin.concurrent.thread

/** Ecran de premiere configuration, puis d'information. */
class Ecran : Activity() {
    private lateinit var page: Page
    private var creation = false
    private var saisie = false
    /** Explication ou diagnostic ouvert depuis l'accueil. */
    private var lecture: (() -> Unit)? = null
    /** QR code affiche : cle des videos, gardee seulement tant que cet ecran est ouvert. */
    private var cleVideos: ByteArray? = null
    private var invitation: Invitation? = null
    /** Change des que l'ecran est quitte : une phrase verifiee trop tard n'affiche pas de QR code. */
    private var visite = 0

    override fun onCreate(etat: Bundle?) {
        super.onCreate(etat)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        page = Page(this)
    }

    override fun onResume() { super.onResume(); if (!creation && !saisie) afficher() }

    override fun onStop() { visite++; if (cleVideos != null) { oublierCle(); lecture = null; saisie = false }; super.onStop() }
    override fun onDestroy() { oublierCle(); super.onDestroy() }

    private fun oublierCle() {
        invitation?.let { Veille.enCours?.annulerInvitation(it.id) }
        invitation = null
        cleVideos?.fill(0); cleVideos = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        // Apres deux refus, Android ne pose plus la question : seule la fiche de l'application permet d'accepter.
        val i = p.indexOf(if (code == 2) Manifest.permission.RECORD_AUDIO else Manifest.permission.CAMERA)
        if (i >= 0 && r[i] != PackageManager.PERMISSION_GRANTED && !shouldShowRequestPermissionRationale(p[i])) {
            AlertDialog.Builder(this).setTitle("Android ne pose plus la question")
                .setMessage("Ouvrez la fiche d'OldPhoneCam, puis « Autorisations », et accordez l'accès.")
                .setPositiveButton("Ouvrir la fiche") { _, _ -> fiche() }.setNegativeButton("Plus tard", null).show()
        }
        afficher()
    }

    private fun fiche() = startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))

    private fun afficher() {
        lecture?.let { it(); return }
        page.vider()
        saisie = false
        page.entete("OldPhoneCam", "Version ${Installation.nom(this)}")
        val reglages = Reglages(this)
        // Premiere installation : les explications passent avant tout le reste.
        if (reglages.coffre() == null && reglages.etape < ETAPES.size) { etape(reglages); return }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            page.carte("Autoriser la caméra")
            page.texte("La caméra est nécessaire. Le micro sert à repérer un bruit anormal et à sonoriser les vidéos ; il se coupe dans les réglages d'OldPhoneCam.")
            if (reglages.coffre() == null) { page.texte("Étape ${ETAPES.size + 1} sur $TOTAL") }
            page.principal("Autoriser") {
                requestPermissions(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS), 1)
            }
            if (reglages.coffre() == null) page.discret("Relire les explications") { reglages.etape = 0; page.haut(); afficher() }
            return
        }
        if (reglages.coffre() == null) { configurer(reglages); return }
        Veille.lancer(this)

        page.carte("Surveillance")
        if (reglages.arme) {
            page.pastille("● Surveillance activée", Page.Ton.BON)
            page.texte("Un mouvement est filmé, enregistré et signalé. Pour désactiver la surveillance, utilisez OldPhoneCam Alertes : la phrase secrète ou un téléphone reconnu est nécessaire.")
        } else {
            page.pastille("● Surveillance désactivée : rien n'est filmé", Page.Ton.ALERTE)
            page.texte("Placez ce téléphone face à la zone à surveiller, puis activez la surveillance.")
            page.principal("Activer la surveillance") { b ->
                val v = Veille.enCours
                if (v == null) b.text = "Démarrage en cours, touchez de nouveau" else { v.activerIci(); afficher() }
            }
        }

        page.carte("Connexion directe en Wi-Fi")
        val wifi = adresse(NetworkCapabilities.TRANSPORT_WIFI)
        if (wifi == null) { page.pastille("● Wi-Fi non connecté", Page.Ton.ALERTE); page.texte("Reliez ce téléphone au Wi-Fi pour afficher son adresse.") }
        else {
            page.fort(wifi, 30f)
            page.texte("Dans OldPhoneCam Alertes, sur un téléphone relié au même Wi-Fi, saisissez cette adresse.\nDans un navigateur : https://$wifi:${Certificat.PORT}")
        }
        page.second("Actualiser") { afficher() }

        page.carte("Relier un téléphone")
        page.texte("Affichez un QR code, puis scannez-le avec OldPhoneCam Alertes sur l'autre téléphone.")
        page.principal("Afficher le QR code") { lecture = { demanderPhrase(reglages) }; page.haut(); afficher() }

        packageManager.getLaunchIntentForPackage("local.sentinelle.alertes")?.let { i ->
            page.carte("Sur ce téléphone")
            page.texte("Réglez la caméra et regardez les vidéos avec OldPhoneCam Alertes.")
            page.principal("Ouvrir OldPhoneCam Alertes") { startActivity(i) }
        }

        val maj = !packageManager.canRequestPackageInstalls()
        val micro = checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        val reprise = !Settings.canDrawOverlays(this)
        val veille = !getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        val charge = Veille.charge(this)
        if (charge == Charge.ECHEC) {
            page.carte("Protégez la batterie")
            page.pastille("● La limite de charge ne fonctionne pas", Page.Ton.ALERTE)
            page.texte("Le réglage root est lancé, mais le téléphone refuse sa commande : la batterie peut dépasser la limite. Redémarrez le téléphone. Si ce message revient, utilisez une prise programmable.")
        } else if (charge == Charge.ABSENTE) {
            page.carte("Protégez la batterie")
            page.pastille("● Réglage de charge root non détecté", Page.Ton.ALERTE)
            page.texte("Branché en permanence, ce téléphone peut voir sa batterie gonfler. L'application ne limite pas la charge elle-même. Il faut un téléphone rooté et un réglage propre à son modèle, à installer à part. Sinon, suivez les autres conseils.")
            page.second("Lire les conseils pour la batterie") { ouvrir(Explications.BATTERIE) }
        }
        val droits = !packageManager.isAutoRevokeWhitelisted
        if (maj || micro || reprise || veille || droits) {
            page.carte("À autoriser")
            if (droits) {
                page.texte(Installation.DROITS)
                page.second("Garder les autorisations") { Installation.garderDroits(this) }
            }
            if (reprise) {
                page.texte("L'affichage par-dessus les autres applications permet à la surveillance de reprendre seule après un redémarrage. Il ne sert qu'à cela.")
                page.second("Autoriser la reprise automatique") { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
            }
            if (veille) {
                page.texte("Sans cet accord, Android peut endormir la surveillance." + if (Build.MANUFACTURER.lowercase() in SEVERES)
                    " Sur cette marque, cherchez aussi dans les réglages de l'application une option de démarrage automatique ou d'activité en arrière-plan." else "")
                page.second("Autoriser la surveillance en veille") { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
                page.discret("Réglages de l'application") { fiche() }
            }
            if (micro) page.second("Autoriser le micro") { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2) }
            if (maj) page.second("Autoriser les mises à jour") { startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))) }
        }

        page.carte("Empreinte de sécurité")
        page.texte("À la première connexion d'un téléphone, vérifiez qu'il affiche bien ces mêmes caractères :")
        page.code(Certificat.empreinte())
        adresse(NetworkCapabilities.TRANSPORT_VPN)?.let {
            page.carte("Accès de secours par VPN")
            page.fort("$it", 18f)
        }
        page.carte("Comprendre et vérifier")
        page.second("Diagnostic de ce téléphone") { lecture = ::diagnostic; page.haut(); afficher() }
        page.second("Comment la connexion est protégée") { ouvrir(Explications.SECURITE) }
        page.second("Batterie et root") { ouvrir(Explications.BATTERIE) }
        page.second("Avant de commencer") { ouvrir(Explications.DEPART) }

        page.carte("Service")
        page.discret("Arrêter le service", danger = true) {
            AlertDialog.Builder(this).setTitle("Arrêter la surveillance ?")
                .setMessage("La caméra ne filmera plus et ne sera plus joignable, jusqu'à la prochaine ouverture d'OldPhoneCam ou au prochain redémarrage.")
                .setPositiveButton("Arrêter") { _, _ -> stopService(Intent(this, Veille::class.java)); finish() }.setNegativeButton("Annuler", null).show()
        }
    }

    private fun etape(reglages: Reglages) {
        val n = reglages.etape
        val s = ETAPES[n]
        page.carte()
        page.texte("Étape ${n + 1} sur $TOTAL")
        page.fort(s.titre)
        page.expliquer(s)
        page.carte()
        page.principal(if (s === Explications.BATTERIE) "J'ai compris le risque" else "Continuer") { reglages.etape = n + 1; page.haut(); afficher() }
        if (n > 0) page.discret("Revenir") { reglages.etape = n - 1; page.haut(); afficher() }
    }

    private fun ouvrir(s: Sujet) {
        lecture = { page.vider(); page.entete("OldPhoneCam", s.titre); page.expliquer(s); page.carte(); page.second("Retour") { fermerLecture() } }
        page.haut()
        afficher()
    }

    /** La camera ne garde pas la cle des videos : sans la phrase, un voleur ne peut pas relier son propre telephone. */
    private fun demanderPhrase(reglages: Reglages) {
        saisie = true
        page.vider()
        page.entete("OldPhoneCam", "Relier un téléphone")
        page.carte("Confirmez avec la phrase secrète")
        page.texte("Ainsi, une personne qui prend ce téléphone ne peut pas relier le sien.")
        val c = page.champ("Phrase secrète", "", InputType.TYPE_TEXT_VARIATION_PASSWORD)
        lateinit var message: TextView
        page.principal("Continuer") { b ->
            val coffre = reglages.coffre() ?: return@principal
            val ouvert = lecture
            val v = visite
            b.isEnabled = false
            message.text = "Vérification… Jusqu'à une minute sur un téléphone lent."
            val phrase = c.text.toString()
            thread {
                val d = Coffre.deriver(phrase, coffre.sel, coffre.iterations)
                val juste = coffre.accesValide(d.copyOfRange(32, 64))
                val cle = d.copyOf(32); d.fill(0)
                // Ralentit les essais a la main.
                if (!juste) Thread.sleep(2_000)
                runOnUiThread {
                    if (isDestroyed || lecture !== ouvert || v != visite || !juste) {
                        cle.fill(0); b.isEnabled = true
                        message.text = if (juste) "L'écran a été quitté pendant la vérification. Saisissez de nouveau la phrase." else "Phrase secrète incorrecte."
                        if (juste) c.text.clear()
                    }
                    else { c.text.clear(); montrerQr(cle) }
                }
            }
        }
        message = page.texte("")
        page.discret("Retour") { fermerLecture() }
    }

    private fun montrerQr(cle: ByteArray) {
        oublierCle()
        cleVideos = cle
        saisie = true
        val ecran = { dessinerQr() }
        lecture = ecran
        page.haut()
        ecran()
    }

    private fun dessinerQr() {
        val cle = cleVideos ?: return fermerLecture()
        invitation?.let { Veille.enCours?.annulerInvitation(it.id) }
        invitation = null
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        page.vider()
        page.entete("OldPhoneCam", "Relier un téléphone")
        val wifi = adresse(NetworkCapabilities.TRANSPORT_WIFI)
        val service = Veille.enCours
        page.carte("Scannez ce QR code")
        if (wifi == null || service == null) {
            page.texte(if (wifi == null) "Reliez d'abord ce téléphone au Wi-Fi." else "La surveillance démarre. Réessayez dans quelques secondes.")
            page.principal("Réessayer") { dessinerQr() }
            page.discret("Plus tard") { fermerLecture() }
            return
        }
        val attente = page.texte("Préparation du QR code… Jusqu'à 20 secondes la première fois.")
        page.discret("Annuler") { fermerLecture() }
        val copie = cle.copyOf()
        val ouvert = lecture
        thread {
            val i = try { service.inviter("$wifi:${Certificat.PORT}", copie) } catch (_: Exception) { null } finally { copie.fill(0) }
            runOnUiThread {
                // Ecran quitte entre-temps : ce QR code ne doit pas rester valable.
                if (isDestroyed || cleVideos !== cle || lecture !== ouvert) i?.let { service.annulerInvitation(it.id) }
                else if (i == null) attente.text = "Le QR code n'a pas pu être préparé. Touchez « Annuler », puis réessayez."
                else afficherQr(i)
            }
        }
    }

    private fun afficherQr(i: Invitation) {
        invitation = i
        page.vider()
        page.entete("OldPhoneCam", "Relier un téléphone")
        page.carte("Scannez ce QR code")
        page.texte("Sur l'autre téléphone, ouvrez OldPhoneCam Alertes puis touchez « Scanner le QR code ». Le plus rapide : même Wi-Fi que cette caméra et VPN coupé.")
        page.texte(if (i.torPrive != null) "Sinon, la liaison passe par Tor. Cela peut prendre quelques minutes."
            else "L'accès à distance n'est pas encore prêt : ce code ne marche que sur ce Wi-Fi, sans VPN.")
        page.qr(i.texte(), "QR code à scanner avec OldPhoneCam Alertes")
        val etat = page.texte("Valable 10 minutes, pour un seul téléphone.")
        page.texte("Ne photographiez pas ce code et ne l'envoyez à personne : tant qu'il n'a pas servi, il donne accès à la caméra et aux vidéos.")
        page.second("Terminé") { fermerLecture() }
        val debut = SystemClock.elapsedRealtime()
        val main = Handler(Looper.getMainLooper())
        main.postDelayed(object : Runnable {
            override fun run() {
                if (isDestroyed || invitation !== i) return
                val reste = Invitations.DUREE - (SystemClock.elapsedRealtime() - debut)
                if (Veille.enCours?.invitationPrise(i.id) == true) {
                    invitation = null
                    page.vider(); page.haut()
                    page.entete("OldPhoneCam", "Relier un téléphone")
                    page.carte("Téléphone relié")
                    page.texte("Il recevra les alertes. Vous pouvez le retirer dans les réglages de la caméra, rubrique « Téléphones reconnus ».")
                    page.principal("Terminé") { fermerLecture() }
                    page.second("Relier un autre téléphone") { dessinerQr() }
                    return
                }
                if (reste <= 0) {
                    // Pas de nouveau code sans personne devant l'ecran : il donne acces a distance, et changer de cle relance Tor.
                    Veille.enCours?.annulerInvitation(i.id)
                    invitation = null
                    page.vider(); page.haut()
                    page.entete("OldPhoneCam", "Relier un téléphone")
                    page.carte("QR code expiré")
                    page.principal("Afficher un nouveau QR code") { dessinerQr() }
                    page.discret("Terminé") { fermerLecture() }
                    return
                }
                etat.text = "Valable encore ${reste / 60_000 + 1} min, pour un seul téléphone."
                main.postDelayed(this, 1_000)
            }
        }, 1_000)
    }

    private fun fermerLecture() { oublierCle(); lecture = null; page.haut(); afficher() }

    private fun diagnostic() {
        page.vider()
        page.entete("OldPhoneCam", "Diagnostic de ce téléphone")
        page.carte()
        val attente = page.texte("Vérification en cours…")
        val ouvert = lecture
        thread {
            val l = try { Veille.enCours?.diagnostic() } catch (e: Exception) { listOf("Diagnostic interrompu" to e.javaClass.simpleName) }
            runOnUiThread {
                if (isDestroyed || lecture !== ouvert || attente.parent == null) return@runOnUiThread
                attente.text = if (l == null) "La surveillance n'est pas encore lancée. Réessayez dans quelques secondes." else ""
                l?.forEach { (nom, valeur) -> page.mesure(nom, valeur) }
                page.carte()
                if (l != null) {
                    page.texte("Ce rapport ne contient ni image, ni adresse, ni clé. Il peut être envoyé à la personne qui vous aide.")
                    page.principal("Copier le rapport") {
                        val t = "OldPhoneCam ${Installation.nom(this)}\n" + l.joinToString("\n") { (n, v) -> "$n : $v" }
                        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Diagnostic OldPhoneCam", t))
                        it.text = "Rapport copié"
                    }
                }
                page.second("Actualiser") { afficher() }
                page.second("Retour") { fermerLecture() }
            }
        }
    }

    @Deprecated("Suffisant ici : retour ferme d'abord la page ouverte.")
    @Suppress("DEPRECATION")
    @SuppressLint("GestureBackNavigation")
    override fun onBackPressed() { if (lecture != null) fermerLecture() else super.onBackPressed() }

    private fun configurer(reglages: Reglages) {
        saisie = true
        page.carte()
        page.texte("Étape $TOTAL sur $TOTAL")
        page.carte("Choisissez une phrase secrète")
        page.texte("Au moins ${Coffre.LONGUEUR_MIN} caractères, par exemple cinq mots au hasard.")
        page.texte("Elle seule permet de lire les vidéos. Elle n'est pas enregistrée : si vous l'oubliez, les vidéos sont perdues.")
        val a = page.champ("Phrase secrète", "", InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val b = page.champ("Répéter la phrase", "", InputType.TYPE_TEXT_VARIATION_PASSWORD)
        lateinit var message: TextView
        page.principal("Créer") { bouton ->
            val phrase = a.text.toString()
            when {
                phrase.length < Coffre.LONGUEUR_MIN -> message.text = "Phrase trop courte."
                phrase != b.text.toString() -> message.text = "Les deux phrases sont différentes."
                else -> {
                    bouton.isEnabled = false
                    creation = true
                    message.text = "Création des clés…"
                    thread {
                        var cle: ByteArray? = null
                        val ok = try {
                            val c = Coffre.creer(phrase)
                            cle = Coffre.deriver(phrase, c.sel, c.iterations).copyOf(32)
                            reglages.enregistrer(c)
                        } catch (_: Exception) { false }
                        runOnUiThread {
                            creation = false
                            if (ok) {
                                a.text.clear(); b.text.clear()
                                // Le plus simple est de relier un telephone tout de suite, sans retaper la phrase.
                                if (isDestroyed) cle?.fill(0)
                                else { afficher(); page.haut(); Handler(Looper.getMainLooper()).postDelayed({ if (!isDestroyed && lecture == null && !isFinishing) montrerQr(cle!!) }, 1_500) }
                            }
                            else { message.text = "Échec de la création des clés."; bouton.isEnabled = true }
                        }
                    }
                }
            }
        }
        message = page.texte("")
    }

    /** Adresse sur ce type de reseau. Le reseau actif serait celui du VPN, inutile pour une connexion directe. */
    private fun adresse(transport: Int): String? {
        val c = getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        return c.allNetworks.filter { n -> c.getNetworkCapabilities(n)?.let { it.hasTransport(transport) &&
            (transport == NetworkCapabilities.TRANSPORT_VPN || !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) } == true }
            .firstNotNullOfOrNull { n -> c.getLinkProperties(n)?.linkAddresses?.firstNotNullOfOrNull { (it.address as? Inet4Address)?.hostAddress } }
    }

    companion object {
        private val ETAPES = listOf(Explications.DEPART, Explications.BATTERIE, Explications.SECURITE)
        /** Les explications, puis les autorisations, puis la phrase secrete. */
        private val TOTAL = ETAPES.size + 2
        /** Marques connues pour arreter les applications en arriere-plan malgre l'accord donne a Android. */
        private val SEVERES = setOf("xiaomi", "redmi", "poco", "huawei", "honor", "samsung", "oppo", "realme", "oneplus", "vivo")
    }
}
