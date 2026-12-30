package local.sentinelle.camera.coeur

import java.io.File
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Contenu du QR code qui relie un telephone. Le secret de 256 bits ne sert qu'une fois : il prouve l'invitation et ouvre la cle des videos.
 * La camera ne recoit que son empreinte ([id]) et la cle des videos chiffree, donc rien qui permette de lire une video.
 */
class Invitation(val adresse: String, val empreinte: ByteArray, val secret: ByteArray = Coffre.aleatoire(32),
                 /** Adresse cachee et cle Tor prete a l'emploi, pour relier un telephone loin de la camera. */
                 val torAdresse: String = "", val torPrive: ByteArray? = null) {
    init { require(empreinte.size == 32 && secret.size == 32 && adresse.length <= 100 && (torPrive == null || torPrive.size == 32 && ONION.matches(torAdresse))) }

    private fun derive(usage: String) = Coffre.sha256("sentinelle-invitation-$usage".toByteArray() + secret)
    val id: String get() = derive("id").hex()

    /** Cle des videos, chiffree pour le seul telephone qui lira ce QR code. */
    fun sceller(cle: ByteArray): String {
        require(cle.size == 32)
        val iv = Coffre.aleatoire(12)
        return (iv + chiffre(Cipher.ENCRYPT_MODE, iv).doFinal(cle)).hex()
    }

    fun ouvrir(scelle: String): ByteArray {
        val o = scelle.depuisHex()
        require(o != null && o.size == TAILLE_SCELLEE)
        return chiffre(Cipher.DECRYPT_MODE, o.copyOf(12)).doFinal(o, 12, o.size - 12)
    }

    private fun chiffre(mode: Int, iv: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(derive("cle"), "AES"), GCMParameterSpec(128, iv)); updateAAD(id.toByteArray())
    }

    fun texte(): String {
        val a = adresse.toByteArray(Charsets.US_ASCII)
        var o = byteArrayOf(a.size.toByte()) + a + empreinte + secret
        if (torPrive != null) o += torPrive + torAdresse.toByteArray(Charsets.US_ASCII)
        return PREFIXE + Base64.getUrlEncoder().withoutPadding().encodeToString(o)
    }

    companion object {
        private const val PREFIXE = "SENTINELLE1:"
        const val TAILLE_SCELLEE = 12 + 32 + 16
        private val ONION = Regex("[a-z2-7]{56}\\.onion")
        private val ADRESSE = Regex("[A-Za-z0-9.-]{1,80}:[0-9]{1,5}")

        /** Null si ce n'est pas un QR code d'OldPhoneCam. */
        fun lire(t: String): Invitation? = try {
            if (!t.startsWith(PREFIXE) || t.length > 600) null else {
                val o = Base64.getUrlDecoder().decode(t.removePrefix(PREFIXE))
                val n = o[0].toInt()
                val a = String(o, 1, n, Charsets.US_ASCII)
                val e = 1 + n
                val reste = o.size - e - 64
                if (!ADRESSE.matches(a) || reste != 0 && reste != 32 + 62) null
                else Invitation(a, o.copyOfRange(e, e + 32), o.copyOfRange(e + 32, e + 64),
                    if (reste == 0) "" else String(o, e + 96, 62, Charsets.US_ASCII), if (reste == 0) null else o.copyOfRange(e + 64, e + 96))
            }
        } catch (_: RuntimeException) { null }
    }
}

/** Invitations en attente, en memoire vive seulement : usage unique, dix minutes au plus. */
class Invitations(private val maintenant: () -> Long = System::currentTimeMillis, private val oublier: (String) -> Unit = {}) {
    class Attente(val scelle: String, val tor: String?, val fin: Long, val auteur: String?)
    private val attentes = LinkedHashMap<String, Attente>()
    private val prises = LinkedHashSet<String>()

    /** [tor] : cle publique deja admise pour ce futur telephone. [auteur] : telephone qui invite, null pour la camera elle-meme. */
    @Synchronized
    fun deposer(id: String, scelle: String, tor: String? = null, auteur: String? = null): Boolean {
        purger()
        if (!ID.matches(id) || !SCELLE.matches(scelle) || tor != null && !AccesTor.CLE.matches(tor) || id in attentes || id in prises) return false
        while (attentes.size >= MAXIMUM) retirer(attentes.keys.first())
        attentes[id] = Attente(scelle, tor, maintenant() + DUREE, auteur)
        return true
    }

    /**
     * Invitation affichee par la camera elle-meme. Avec Tor, le telephone peut la joindre meme si un VPN ou le Wi-Fi bloque la liaison directe.
     * [adresseTor] peut attendre que l'adresse cachee existe. Sans elle, le QR code ne sert que sur le Wi-Fi.
     */
    fun creer(adresse: String, empreinte: ByteArray, cle: ByteArray, tor: AccesTor, adresseTor: () -> String?): Invitation {
        val prive = Coffre.aleatoire(32)
        val publique = X25519.publique(prive).base32()
        val i = Invitation(adresse, empreinte)
        check(deposer(i.id, i.sceller(cle), publique))
        val cachee = if (tor.inscrire(provisoire(i.id), publique)) adresseTor() else null
        return if (cachee == null) i else Invitation(adresse, empreinte, i.secret, cachee, prive)
    }

    @Synchronized
    fun prendre(id: String): Attente? {
        purger()
        val a = attentes.remove(id) ?: return null
        prises.add(id)
        while (prises.size > 50) prises.remove(prises.first())
        return a
    }

    @Synchronized fun prise(id: String) = id in prises
    @Synchronized fun retirer(id: String) { if (attentes.remove(id) != null) oublier(id) }
    /** Un telephone retire ne doit pas pouvoir revenir par une invitation qu'il a lui-meme preparee. */
    @Synchronized fun retirerDe(auteur: String) = attentes.filterValues { it.auteur == auteur }.keys.toList().forEach(::retirer)
    @Synchronized fun purger() { attentes.filterValues { it.fin <= maintenant() || it.fin > maintenant() + DUREE }.keys.toList().forEach(::retirer) }

    companion object {
        const val DUREE = 600_000L
        private const val MAXIMUM = 3
        private val ID = Regex("[0-9a-f]{64}")
        private val SCELLE = Regex("[0-9a-f]{${2 * Invitation.TAILLE_SCELLEE}}")
        /** Nom provisoire, dans les acces Tor, d'un telephone invite. */
        fun provisoire(id: String) = "invite" + id.take(10)
        fun estProvisoire(telephone: String) = telephone.startsWith("invite")
    }
}

/** Journal des connexions, reussies ou non, et des activations de la surveillance. Ni la phrase, ni la cle, ni le jeton essayes n'y figurent. */
class Journal(private val fichier: File? = null, private val maintenant: () -> Long = System::currentTimeMillis) {
    enum class Acces(val code: String, val reussi: Boolean) {
        PHRASE("phrase", true), QR("qr", true), RECONNU("reconnu", true), ACTIVE("active", true), DESACTIVE("desactive", true),
        PHRASE_REFUSEE("phrase-refusee", false), BLOQUE("bloque", false), QR_REFUSE("qr-refuse", false), INCONNU("inconnu", false)
    }
    class Ligne(val acces: Acces, val origine: String, val telephone: String, val debut: Long, var fin: Long, var fois: Int, /** Reference que le telephone donne de lui-meme : utile, mais pas une preuve. */ val modele: String = "") {
        val texte get() = "${acces.code}\t$origine\t$telephone\t$debut\t$fin\t$fois\t$modele"
    }

    private val lignes = ArrayList<Ligne>()
    private var ecrit = 0L

    init {
        try { fichier?.takeIf { it.isFile }?.readLines()?.takeLast(MAXIMUM)?.mapNotNullTo(lignes, ::lire) } catch (_: Exception) {}
    }

    private fun lire(t: String): Ligne? {
        val m = t.split('\t')
        if (m.size !in 6..7) return null
        return Ligne(Acces.entries.firstOrNull { it.code == m[0] } ?: return null, m[1], m[2], m[3].toLongOrNull() ?: return null, m[4].toLongOrNull() ?: return null, m[5].toIntOrNull() ?: return null, m.getOrElse(6) { "" })
    }

    @Synchronized
    fun noter(acces: Acces, origine: String, telephone: String = "", modele: String = "") {
        val t = maintenant()
        val o = origine.filter { it.isLetterOrDigit() || it in ".:%-" }.take(60)
        val q = nettoyer(modele)
        // Une rafale de tentatives ne doit ni effacer le reste du journal, ni user le stockage.
        val meme = if (acces == Acces.ACTIVE || acces == Acces.DESACTIVE) null else lignes.takeLast(20).lastOrNull { it.modele == q && it.acces == acces && it.origine == o && it.telephone == telephone && t - it.fin in 0..REGROUPER }
        if (meme != null) { meme.fin = t; meme.fois++; if (t - ecrit in 0..60_000) return }
        else {
            lignes.add(Ligne(acces, o, telephone, t, t, 1, q))
            // Les connexions ordinaires partent avant les echecs.
            while (lignes.size > MAXIMUM) lignes.removeAt(lignes.indexOfFirst { it.acces == Acces.RECONNU }.takeIf { it in 0 until MAXIMUM / 2 } ?: 0)
        }
        ecrit = t
        val f = fichier ?: return
        try {
            val tmp = File(f.path + ".tmp")
            tmp.writeText(lignes.joinToString("\n") { it.texte })
            java.nio.file.Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Exception) {}
    }

    /** Derniere reference donnee par ce telephone, ou un texte vide. */
    @Synchronized
    fun modeleDe(telephone: String) = lignes.filter { it.telephone == telephone && it.modele.isNotEmpty() }.maxByOrNull { it.fin }?.modele ?: ""

    /** Du plus recent au plus ancien. */
    @Synchronized
    fun json() = lignes.sortedByDescending { it.fin }.joinToString(",", "[", "]") {
        """{"acces":"${it.acces.code}","reussi":${it.acces.reussi},"origine":"${it.origine}","telephone":"${it.telephone.filter(Char::isLetterOrDigit)}","modele":"${it.modele}","debut":${it.debut},"fin":${it.fin},"fois":${it.fois}}"""
    }

    companion object {
        const val MAXIMUM = 300
        const val REGROUPER = 600_000L
        private fun nettoyer(m: String) = m.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in " .-_()+" }.trim().take(40)

        /** Reference du telephone, lue dans l'en-tete que le systeme ajoute a chaque demande : « Android 16; Pixel 10 Pro Build/… ». Vide si elle manque. */
        fun modele(agent: String?): String {
            val a = agent?.take(400) ?: return ""
            // Les navigateurs recents remplacent la reference par « K ».
            Regex("Android [^;)]*;(?: [a-z]{2}[-_][A-Za-z]{2};)? *([^;)]+)").find(a)?.let { r ->
                return nettoyer(r.groupValues[1].substringBefore(" Build/")).let { if (it == "K" || it.isEmpty()) "Android" else it }
            }
            return listOf("iPhone" to "iPhone", "iPad" to "iPad", "Windows" to "PC Windows", "Macintosh" to "Mac", "Android" to "Android", "Linux" to "Linux").firstOrNull { it.first in a }?.second ?: ""
        }
    }
}
