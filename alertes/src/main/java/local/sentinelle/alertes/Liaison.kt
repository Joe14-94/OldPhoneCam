package local.sentinelle.alertes

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import local.sentinelle.camera.coeur.Coffre
import local.sentinelle.camera.coeur.Invitation
import local.sentinelle.camera.coeur.X25519
import local.sentinelle.camera.coeur.base32
import local.sentinelle.camera.coeur.depuisHex
import local.sentinelle.camera.coeur.hex
import local.sentinelle.commun.ServiceTor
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

class Reglages(c: Context) {
    private val p = c.getSharedPreferences("reglages", Context.MODE_PRIVATE)
    var adresse: String get() = p.getString("adresse", "")!!; set(v) { p.edit().putString("adresse", v).apply() }
    val empreinte: String get() = p.getString("empreinte", "")!!
    val jeton: String get() = p.getString("jeton", "")!!
    val jumele: Boolean get() = jeton.isNotEmpty()
    fun jumeler(adresse: String, empreinte: String, jeton: String) {
        p.edit().putString("adresse", adresse).putString("empreinte", empreinte).putString("jeton", jeton).remove("lu").remove("refuse").commit()
    }
    /** Derniere version essayee : un refus ne doit pas provoquer un nouvel essai a chaque connexion. */
    var essai: Long get() = p.getLong("essai", 0); set(v) { p.edit().putLong("essai", v).apply() }
    /** Recherche quotidienne des nouvelles versions sur GitHub. */
    var versions: Boolean get() = p.getBoolean("versions", true); set(v) { p.edit().putBoolean("versions", v).apply() }
    var publiee: String? get() = p.getString("publiee", null); set(v) { p.edit().putString("publiee", v).apply() }
    var chercheeLe: Long get() = p.getLong("chercheeLe", 0); set(v) { p.edit().putLong("chercheeLe", v).apply() }
    var annoncee: String? get() = p.getString("annoncee", null); set(v) { p.edit().putString("annoncee", v).apply() }

    /** La camera ne reconnait plus ce telephone. Prevenir une fois suffit. */
    var refuse: Boolean get() = p.getBoolean("refuse", false); set(v) { p.edit().putBoolean("refuse", v).commit() }
    fun oublier() { p.edit().clear().commit() }

    /** « instance/numero » de la derniere alerte affichee, ou null au premier contact. */
    var lu: String? get() = p.getString("lu", null); set(v) { p.edit().putString("lu", v).commit() }

    var securiteLue: Boolean get() = p.getBoolean("securiteLue", false); set(v) { p.edit().putBoolean("securiteLue", v).apply() }
    var port: Int get() = p.getInt("port", 0); set(v) { p.edit().putInt("port", v).apply() }
    /** Acces a distance recu dans un QR code, utilisable avant meme d'avoir joint la camera. */
    fun preparer(i: Invitation) {
        p.edit().clear().putBoolean("securiteLue", true).putString("adresse", i.adresse).putString("empreinte", i.empreinte.hex())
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

    /** Vrai si la camera a accepte d'armer la surveillance. */
    fun armer(jeton: String) = appeler("/api/armer", "", mapOf("Cookie" to "sentinelle=$jeton")).code == 200

    /** La camera oublie ce telephone : session, alertes et cle Tor. */
    fun revoquer(jeton: String) =
        appeler("/api/revoquer", Coffre.sha256(jeton.toByteArray()).hex().take(16), mapOf("Cookie" to "sentinelle=$jeton")).code == 200

    class Reponse(val code: Int, val texte: String, val cookie: String?)

    fun appeler(chemin: String, corps: String? = null, entetes: Map<String, String> = emptyMap(), attenteMs: Int = 60_000) =
        demander(chemin, corps?.toByteArray(), entetes, attenteMs)

    /** Envoie une nouvelle version a la camera. Rend le refus, ou null si l'installation commence. */
    fun mettreAJour(apk: ByteArray, jeton: String): String? {
        val r = demander("/api/maj", apk, mapOf("Cookie" to "sentinelle=$jeton"), 300_000)
        return when (r.code) { 200 -> null; 401 -> "la caméra ne reconnaît plus ce téléphone"; else -> r.texte.take(200) }
    }

    private fun demander(chemin: String, corps: ByteArray?, entetes: Map<String, String>, attenteMs: Int): Reponse {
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
                c.outputStream.use { it.write(corps) }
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

    fun telecharger(v: Version): ByteArray {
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
            java.io.DataInputStream(c.inputStream).readFully(octets)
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
