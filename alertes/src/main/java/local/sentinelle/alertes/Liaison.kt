package local.sentinelle.alertes

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import local.sentinelle.camera.coeur.Activite
import local.sentinelle.camera.coeur.Coffre
import local.sentinelle.camera.coeur.Invitation
import local.sentinelle.camera.coeur.Parc
import local.sentinelle.camera.coeur.Retour
import local.sentinelle.camera.coeur.X25519
import local.sentinelle.camera.coeur.base32
import local.sentinelle.camera.coeur.depuisHex
import local.sentinelle.camera.coeur.hex
import local.sentinelle.commun.ServiceTor
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.InetSocketAddress
import java.net.URL
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** Un VPN bloque souvent les appareils du Wi-Fi local. */
@Suppress("DEPRECATION")
fun vpnActif(c: Context): Boolean = try {
    val m = c.getSystemService(ConnectivityManager::class.java)
    m.allNetworks.any { m.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
} catch (_: RuntimeException) { false }

/** Que verifier quand la camera ne repond pas sur le Wi-Fi. */
fun conseil(c: Context) = if (vpnActif(c)) "Un VPN est actif sur ce téléphone et peut bloquer la liaison : coupez-le, vérifiez que les deux téléphones sont sur le même Wi-Fi, puis réessayez."
    else "Vérifiez que les deux téléphones sont sur le même Wi-Fi, hors réseau invité, puis réessayez."

/** Raison lisible : les erreurs de reseau d'Android sont en anglais et ne disent pas quoi faire. */
fun raison(e: Exception, reseau: String): String = when {
    e is java.net.SocketException || e is java.net.SocketTimeoutException || e is java.net.UnknownHostException ||
        e is javax.net.ssl.SSLException || e is java.io.EOFException -> reseau
    e is IOException && e.message.orEmpty().startsWith("unexpected end of stream") -> reseau
    else -> e.message ?: "erreur inconnue"
}

/** Cameras suivies par ce telephone. Chacune a ses propres reglages, son acces et sa cle Tor. */
object Cameras {
    private fun prefs(c: Context) = c.getSharedPreferences("commun", Context.MODE_PRIVATE)
    fun fichier(id: String) = if (id == Parc.PREMIERE) "reglages" else "camera-$id"

    @Synchronized
    fun liste(c: Context): List<String> {
        val p = prefs(c)
        if (!p.contains("cameras")) {
            // Avant la version 0.20.0, une seule camera et tous les reglages dans le meme fichier.
            val a = c.getSharedPreferences(fichier(Parc.PREMIERE), Context.MODE_PRIVATE)
            p.edit().putBoolean("versions", a.getBoolean("versions", true)).putBoolean("securiteLue", a.getBoolean("securiteLue", false))
                .putString("publiee", a.getString("publiee", null)).putString("annoncee", a.getString("annoncee", null))
                .putLong("chercheeLe", a.getLong("chercheeLe", 0)).putLong("essai", a.getLong("essai", 0))
                .putString("cameras", if (a.getString("jeton", "").isNullOrEmpty()) "" else Parc.PREMIERE).commit()
        }
        return Parc.lire(p.getString("cameras", ""))
    }

    private fun garder(c: Context, l: List<String>) { prefs(c).edit().putString("cameras", l.joinToString(",")).commit() }

    fun avecEmpreinte(c: Context, empreinte: String) = liste(c).firstOrNull { Reglages(c, it).empreinte == empreinte }

    /** Reglages d'une camera en cours d'appairage : les autres ne sont pas touchees, meme en cas d'echec. */
    @Synchronized
    fun preparer(c: Context, empreinte: String?): Reglages {
        val l = liste(c)
        val meme = empreinte?.let { avecEmpreinte(c, it) }
        if (meme == null && l.size >= Parc.MAXIMUM) throw IOException("ce téléphone suit déjà ${Parc.MAXIMUM} caméras. Oubliez-en une d'abord.")
        // Restes d'un appairage interrompu.
        java.io.File(c.dataDir, "shared_prefs").list()?.filter { it.startsWith("camera-") }?.map { it.removePrefix("camera-").removeSuffix(".xml") }
            ?.filter { it !in l }?.forEach { effacer(c, it) }
        val autres = l.map { Reglages(c, it) }
        return Reglages(c, Coffre.aleatoire(4).hex()).apply {
            installer(Parc.hote(autres.map { it.hote }), meme?.let { Reglages(c, it).nom } ?: Parc.nom(autres.map { it.nom }))
        }
    }

    /** L'appairage a reussi. Rend l'ancienne inscription de la meme camera, desormais remplacee. */
    @Synchronized
    fun adopter(c: Context, r: Reglages): String? {
        val l = liste(c)
        val avant = l.firstOrNull { it != r.id && Reglages(c, it).empreinte == r.empreinte }
        garder(c, if (avant == null) l + r.id else l.map { if (it == avant) r.id else it })
        return avant
    }

    @Synchronized fun retirer(c: Context, id: String) = garder(c, liste(c) - id)
    fun effacer(c: Context, id: String) { Reglages(c, id).oublier(); Route.oublier(c, id); if (id != Parc.PREMIERE) c.deleteSharedPreferences(fichier(id)) }
}

/** Reglages de ce telephone, quelle que soit la camera. */
class Commun(c: Context) {
    init { Cameras.liste(c) }
    private val p = c.getSharedPreferences("commun", Context.MODE_PRIVATE)
    /** Derniere version essayee : un refus ne doit pas provoquer un nouvel essai a chaque connexion. */
    var essai: Long get() = p.getLong("essai", 0); set(v) { p.edit().putLong("essai", v).apply() }
    /** Recherche quotidienne des nouvelles versions sur GitHub. */
    var versions: Boolean get() = p.getBoolean("versions", true); set(v) { p.edit().putBoolean("versions", v).apply() }
    var publiee: String? get() = p.getString("publiee", null); set(v) { p.edit().putString("publiee", v).apply() }
    var journal: String get() = p.getString("journal", "")!!; set(v) { p.edit().putString("journal", v).remove("synthese").apply() }
    var chercheeLe: Long get() = p.getLong("chercheeLe", 0); set(v) { p.edit().putLong("chercheeLe", v).apply() }
    var annoncee: String? get() = p.getString("annoncee", null); set(v) { p.edit().putString("annoncee", v).apply() }

    /** L'utilisateur suit une mise a jour : Alertes lui dira quand elle-meme aura change de version. */
    var suivie: Boolean get() = p.getBoolean("suivie", false); set(v) { p.edit().putBoolean("suivie", v).commit() }

    var securiteLue: Boolean get() = p.getBoolean("securiteLue", false); set(v) { p.edit().putBoolean("securiteLue", v).apply() }
}

/** Reglages et acces d'une camera. */
class Reglages(c: Context, val id: String) {
    /** Retour attendu apres une mise a jour, ou null. */
    var retour: Retour? get() = Retour.lire(p.getString("retour", null)); set(v) { p.edit().putString("retour", v?.ecrire()).commit() }
    private val p = c.getSharedPreferences(Cameras.fichier(id), Context.MODE_PRIVATE)
    /** Nom choisi sur ce telephone : la camera ne le connait pas. */
    var nom: String get() = p.getString("nom", null) ?: "Caméra 1"; set(v) { p.edit().putString("nom", v).apply() }
    /** Adresse locale 127.0.0.x du relais, propre a cette camera. */
    val hote: Int get() = p.getInt("hote", 1)
    fun installer(hote: Int, nom: String) { p.edit().clear().putInt("hote", hote).putString("nom", nom).commit() }
    var adresse: String get() = p.getString("adresse", "")!!; set(v) { p.edit().putString("adresse", v).apply() }
    val empreinte: String get() = p.getString("empreinte", "")!!
    val jeton: String get() = p.getString("jeton", "")!!
    val jumele: Boolean get() = jeton.isNotEmpty()
    fun jumeler(adresse: String, empreinte: String, jeton: String) {
        p.edit().putString("adresse", adresse).putString("empreinte", empreinte).putString("jeton", jeton).remove("lu").remove("refuse").remove("android").remove("muette").commit()
    }
    /** La camera ne reconnait plus ce telephone. Prevenir une fois suffit. */
    var refuse: Boolean get() = p.getBoolean("refuse", false); set(v) { p.edit().putBoolean("refuse", v).commit() }
    /** Notifications de cette camera coupees sur ce telephone seulement. L'historique continue de se remplir. */
    var muette: Boolean get() = p.getBoolean("muette", false); set(v) { p.edit().putBoolean("muette", v).commit() }
    fun oublier() { p.edit().clear().commit() }

    /** Niveau d'API d'Android donne par la camera. Null avant la version 0.26.1. */
    var android: Int? get() = p.getInt("android", 0).takeIf { it > 0 }; set(v) { p.edit().putInt("android", v ?: 0).apply() }

    /** « instance/numero » de la derniere alerte affichee, ou null au premier contact. */
    var lu: String? get() = p.getString("lu", null); set(v) { p.edit().putString("lu", v).commit() }

    var port: Int get() = p.getInt("port", 0); set(v) { p.edit().putInt("port", v).apply() }
    /** Acces a distance recu dans un QR code, utilisable avant meme d'avoir joint la camera. */
    fun preparer(i: Invitation) {
        p.edit().putString("adresse", i.adresse).putString("empreinte", i.empreinte.hex())
            .putString("torAdresse", i.torAdresse).apply { i.torPrive?.let { putString("torPrive", it.hex()) } }.commit()
    }
    val torAdresse: String get() = p.getString("torAdresse", "")!!
    /** Cle Tor de ce telephone, creee ici. Seule la cle publique en sort. */
    private fun torPrive(): ByteArray = synchronized(Reglages::class.java) {
        p.getString("torPrive", null)?.depuisHex() ?: Coffre.aleatoire(32).also { p.edit().putString("torPrive", it.hex()).commit() }
    }
    fun torPriveBase32() = torPrive().base32()
    fun torPublique() = X25519.publique(torPrive()).base32()
    /** Vrai si la camera doit (de nouveau) apprendre la cle Tor : premier usage ou nouvelle session. */
    val torAInscrire: Boolean get() = p.getString("acces", null).let { it != null && it != p.getString("torPour", null) }
    fun torInscrit(adresse: String, pour: String?) { p.edit().putString("torAdresse", adresse).putString("torPour", pour).commit() }
    val accesChiffre: String? get() = p.getString("acces", null)

    /** Jeton revocable et cle du coffre, chiffres par une cle materielle d'Android. Jamais la phrase secrete. */
    fun garder(jeton: String, cle: String): Boolean = try {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, cleAndroid()) }
        p.edit().putString("acces", (c.iv + c.doFinal("$jeton:$cle".toByteArray())).hex()).commit()
    } catch (_: Exception) { false }

    /** Jeton puis cle, ou null si ce telephone n'est pas reconnu. */
    fun acces(): Pair<String, String>? = try {
        val o = p.getString("acces", null)?.depuisHex()
        if (o == null) null else {
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, cleAndroid(), GCMParameterSpec(128, o, 0, 12)) }
            String(c.doFinal(o, 12, o.size - 12)).split(':').let { it[0] to it[1] }
        }
    } catch (_: Exception) { null }

    fun oublierAcces() { p.edit().remove("acces").commit() }

    private fun cleAndroid(): SecretKey {
        val m = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (m.getKey("acces", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("acces", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }
}

/** OldPhoneCam installee sur ce meme telephone : son empreinte vient d'Android, qui garantit l'application interrogee. */
class CameraLocale(val adresse: String, val empreinte: String) {
    companion object {
        fun chercher(c: Context): CameraLocale? = try {
            // Une autre application pourrait prendre ce nom : la signature doit etre la meme.
            if (c.packageManager.checkSignatures(c.packageName, "local.sentinelle.camera") != android.content.pm.PackageManager.SIGNATURE_MATCH) null
            else c.contentResolver.call(android.net.Uri.parse("content://local.sentinelle.camera.identite"), "empreinte", null, null)
                ?.let { CameraLocale("127.0.0.1:${it.getInt("port")}", it.getString("empreinte")!!) }
        } catch (_: Exception) { null }
    }
}

/** Nom que la camera donne a ce telephone dans ses listes. Il ne donne aucun acces. */
fun identifiant(jeton: String) = Coffre.sha256(jeton.toByteArray()).hex().take(16)

/** Un seul objet : Android ne reutilise une liaison ouverte que si son verificateur est le meme. */
private val SANS_NOM = HostnameVerifier { _, _ -> true }

/** Connexion HTTPS a la camera : seul le certificat a l'empreinte attendue est accepte. */
class Liaison(private val adresse: String, private val empreinte: String?) {
    var vue = ""; private set
    @Volatile private var enCours: HttpsURLConnection? = null

    /** Abandonne la demande en cours. A appeler hors du fil d'affichage. */
    fun couper() { try { enCours?.disconnect() } catch (_: Exception) {} }

    private inner class Verificateur : X509TrustManager {
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        override fun checkClientTrusted(c: Array<out X509Certificate>?, t: String?) = throw CertificateException()
        override fun checkServerTrusted(c: Array<out X509Certificate>?, t: String?) {
            vue = Coffre.sha256((c?.firstOrNull() ?: throw CertificateException()).encoded).hex()
            // empreinte nulle : premier contact, seulement pour l'afficher. Rien de secret n'est envoye.
            if (empreinte != null && vue != empreinte) throw CertificateException("Certificat inattendu")
        }
    }

    private val fabrique = SSLContext.getInstance("TLS").apply { init(null, arrayOf(Verificateur()), null) }.socketFactory

    /** Etablit seulement la liaison chiffree, pour savoir si cette adresse est bien celle de la camera. */
    fun verifier(delaiMs: Int) {
        (fabrique.createSocket() as SSLSocket).use {
            it.connect(InetSocketAddress(adresse.substringBeforeLast(':'), adresse.substringAfterLast(':').toInt()), delaiMs)
            it.soTimeout = delaiMs
            it.startHandshake()
            if (vue != empreinte) throw CertificateException("Certificat inattendu")
        }
    }

    /** Fait admettre la cle Tor de ce telephone, reconnu par son jeton. */
    fun inscrireTor(r: Reglages): Boolean {
        val pour = r.accesChiffre
        val acces = r.acces() ?: return false
        val rep = appeler("/api/tor", r.torPublique(), mapOf("Cookie" to "sentinelle=${acces.first}", "X-Alertes" to r.jeton))
        if (rep.code != 200) return false
        val a = JSONObject(rep.texte).getString("adresse")
        if (!ServiceTor.ADRESSE.matches(a)) return false
        r.torInscrit(a, pour)
        return true
    }

    /** Vrai si la camera a accepte d'activer ou de couper la surveillance. */
    fun armer(jeton: String, actif: Boolean) = appeler(if (actif) "/api/armer" else "/api/desarmer", "", mapOf("Cookie" to "sentinelle=$jeton")).code == 200

    /** Journal de la camera : connexions, refus, activations. Null si elle ne reconnait plus cet acces. */
    fun activite(jeton: String): List<Activite>? {
        val r = appeler("/api/connexions", entetes = mapOf("Cookie" to "sentinelle=$jeton"))
        if (r.code == 401) return null
        if (r.code != 200) throw IOException("réponse ${r.code}")
        val l = JSONArray(r.texte)
        return (0 until minOf(l.length(), 1_000)).map { n ->
            val x = l.getJSONObject(n)
            Activite(x.getString("acces"), x.getBoolean("reussi"), x.getString("origine").take(70), x.getString("telephone").take(64), x.optString("modele").take(40), x.getLong("debut"), x.getLong("fin"), x.getInt("fois"))
        }
    }

    /** La camera oublie ce telephone : session, alertes et cle Tor. */
    fun revoquer(jeton: String) =
        appeler("/api/revoquer", identifiant(jeton), mapOf("Cookie" to "sentinelle=$jeton")).code == 200

    class Reponse(val code: Int, val texte: String, val cookie: String?)

    fun appeler(chemin: String, corps: String? = null, entetes: Map<String, String> = emptyMap(), attenteMs: Int = 60_000) =
        demander(chemin, corps?.toByteArray(), entetes, attenteMs)

    /** Envoie une nouvelle version a la camera. Rend le refus, ou null si l'installation commence. */
    fun mettreAJour(apk: ByteArray, jeton: String, avance: (Long) -> Unit): String? {
        val r = demander("/api/maj", apk, mapOf("Cookie" to "sentinelle=$jeton"), 300_000, avance)
        return when (r.code) { 200 -> null; 401 -> "la caméra ne reconnaît plus ce téléphone"; else -> r.texte.take(200) }
    }

    private fun demander(chemin: String, corps: ByteArray?, entetes: Map<String, String>, attenteMs: Int, avance: (Long) -> Unit = {}): Reponse {
        val c = URL("https://$adresse$chemin").openConnection() as HttpsURLConnection
        c.sslSocketFactory = fabrique
        // Le nom n'est pas compare : l'empreinte exacte du certificat l'est deja.
        c.hostnameVerifier = SANS_NOM
        c.connectTimeout = 15_000
        c.readTimeout = attenteMs
        c.instanceFollowRedirects = false
        c.useCaches = false
        entetes.forEach { (n, v) -> c.setRequestProperty(n, v) }
        enCours = c
        try {
            if (corps != null) {
                c.requestMethod = "POST"; c.doOutput = true
                c.setRequestProperty("X-Sentinelle", "1")
                c.setFixedLengthStreamingMode(corps.size)
                c.outputStream.use { Chantier.envoyer(corps, it, avance) }
            }
            val code = c.responseCode
            val flux = if (code < 400) c.inputStream else c.errorStream
            val t = flux?.use { it.bufferedReader().readText() } ?: ""
            return Reponse(code, t, c.getHeaderField("Set-Cookie")?.substringBefore(';'))
        } finally { enCours = null; if (corps != null) c.disconnect() }
    }

    /** Miniature d'une alerte, avec le jeton de consultation. Null si elle n'existe plus ou si ce telephone n'est plus reconnu. */
    fun miniature(instance: String, numero: Long, jeton: String): ByteArray? {
        val c = URL("https://$adresse/api/miniature/$instance/$numero").openConnection() as HttpsURLConnection
        c.sslSocketFactory = fabrique
        c.hostnameVerifier = SANS_NOM
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.instanceFollowRedirects = false
        c.useCaches = false
        c.setRequestProperty("Cookie", "sentinelle=$jeton")
        try {
            if (c.responseCode != 200 || c.contentLength !in 1..1_000_000) return null
            return ByteArray(c.contentLength).also { java.io.DataInputStream(c.inputStream).readFully(it) }
        } finally { c.disconnect() }
    }

    /** Version proposee par la camera. */
    class Version(val code: Long, val nom: String, val sha256: String)

    fun version(): Version? {
        val r = appeler("/api/version")
        if (r.code != 200) return null
        return JSONObject(r.texte).let { Version(it.getLong("code"), it.getString("nom"), it.getString("sha256")) }
    }

    /** [avance] recoit la taille totale, puis rend ce qui note l'avancement. */
    fun telecharger(v: Version, avance: (Long) -> (Long) -> Unit = { {} }): ByteArray {
        val c = URL("https://$adresse/alertes.apk").openConnection() as HttpsURLConnection
        c.sslSocketFactory = fabrique
        c.hostnameVerifier = SANS_NOM
        c.connectTimeout = 15_000
        c.readTimeout = 60_000
        c.instanceFollowRedirects = false
        try {
            val taille = c.contentLength
            if (c.responseCode != 200 || taille !in 1..30_000_000) throw IOException("fichier indisponible")
            val octets = ByteArray(taille)
            Chantier.recevoir(c.inputStream, octets, avance(taille.toLong()))
            if (Coffre.sha256(octets).hex() != v.sha256) throw IOException("fichier altéré")
            return octets
        } finally { c.disconnect() }
    }

    /** [alertes] : jeton limite aux alertes. [acces] : jeton de consultation. [cle] : ouvre le coffre des videos. */
    class Jumelage(val alertes: String, val acces: String, val cle: String)

    /** Refus definitif : reessayer ne sert a rien. */
    class Refus(m: String) : Exception(m)

    /** Echange le secret du QR code, une seule fois, contre un acces propre a ce telephone. */
    fun accepter(i: Invitation): Jumelage {
        checkNotNull(empreinte)
        val r = appeler("/api/invite", i.id)
        if (r.code == 404 || r.code == 401) throw Refus("ce QR code a expiré ou a déjà servi. Affichez-en un nouveau.")
        if (r.code != 200) throw IOException("réponse ${r.code}")
        val j = JSONObject(r.texte)
        return Jumelage(j.getString("alertes"), r.cookie!!.substringAfter('='), i.ouvrir(j.getString("scelle")).hex())
    }

    /** Prepare le QR code d'un autre telephone. La camera ne recoit que l'empreinte du secret et une cle chiffree. */
    fun inviter(r: Reglages): Invitation {
        val (jeton, cle) = r.acces() ?: throw IOException("ouvrez d'abord la caméra sur ce téléphone")
        val vue = r.empreinte.depuisHex()!!
        val i = Invitation(r.adresse, vue)
        val prive = Coffre.aleatoire(32)
        val rep = appeler("/api/invitation", "${i.id},${i.sceller(cle.depuisHex()!!)},${X25519.publique(prive).base32()}", mapOf("Cookie" to "sentinelle=$jeton"))
        when (rep.code) {
            200 -> {}
            401 -> throw IOException("la caméra ne reconnaît plus ce téléphone")
            403 -> throw IOException("ce téléphone est en consultation. Seul un téléphone en accès complet peut en relier un autre")
            404 -> throw IOException("mettez d'abord la caméra à jour")
            else -> throw IOException("réponse ${rep.code}")
        }
        val tor = JSONObject(rep.texte).getString("tor")
        return if (ServiceTor.ADRESSE.matches(tor)) Invitation(r.adresse, vue, i.secret, tor, prive) else i
    }

    fun invitationPrise(i: Invitation, jeton: String) =
        JSONObject(appeler("/api/invitation/etat", i.id, mapOf("Cookie" to "sentinelle=$jeton")).texte).getBoolean("prise")
    fun annulerInvitation(i: Invitation, jeton: String) { appeler("/api/invitation/annuler", i.id, mapOf("Cookie" to "sentinelle=$jeton")) }

    /** Fait reconnaitre ce telephone. La phrase n'est ni envoyee ni gardee. */
    fun jumeler(phrase: String): Jumelage {
        checkNotNull(empreinte)
        val p = JSONObject(appeler("/api/parametres").texte)
        val iterations = p.getInt("iterations")
        if (iterations < Coffre.ITERATIONS) throw IOException("réglages de sécurité inattendus")
        val derive = Coffre.deriver(phrase, p.getString("sel").depuisHex() ?: throw IOException("réponse illisible"), iterations)
        val r = appeler("/api/connexion", derive.copyOfRange(32, 64).hex(), mapOf("X-Souvenir" to "application"))
        val cle = derive.copyOfRange(0, 32).hex()
        derive.fill(0)
        when (r.code) {
            200 -> {}
            401 -> throw IOException("phrase secrète incorrecte")
            429 -> throw IOException("trop d'essais, réessayez plus tard")
            else -> throw IOException("réponse ${r.code}")
        }
        val session = mapOf("Cookie" to (r.cookie ?: throw IOException("session absente")))
        val j = appeler("/api/jumeler", "", session)
        if (j.code != 200) { appeler("/api/deconnexion", "", session); throw IOException("jumelage refusé") }
        return Jumelage(JSONObject(j.texte).getString("jeton"), r.cookie.substringAfter('='), cle)
    }
}
