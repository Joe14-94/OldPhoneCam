package local.sentinelle.camera.coeur

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.text.Normalizer
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/**
 * Le telephone ne garde que la cle publique et la cle privee chiffree par la phrase secrete.
 * Il peut donc enregistrer des clips, mais pas les relire. Le dechiffrement se fait dans le navigateur.
 */
class Coffre(
    val sel: ByteArray,
    val iterations: Int,
    val empreinteAcces: ByteArray,
    val clePublique: ByteArray,
    val clePriveeChiffree: ByteArray,
) {
    fun accesValide(acces: ByteArray) = MessageDigest.isEqual(sha256(acces), empreinteAcces)

    /** Miniature d'un clip. Son nom different empeche de la confondre avec la video. */
    fun chiffrerMini(id: String, jpeg: ByteArray) = chiffrerClip("$id-mini", jpeg)

    /** Image entiere d'un clip. */
    fun chiffrerPhoto(id: String, jpeg: ByteArray) = chiffrerClip("$id-photo", jpeg)

    /** Positions detectees dans un clip. */
    fun chiffrerTraces(id: String, json: String) = chiffrerClip("$id-traces", json.toByteArray())

    /** VSC1 | longueur cle (2) | cle AES chiffree RSA | IV (12) | contenu AES-GCM. */
    fun chiffrerClip(id: String, clair: ByteArray): ByteArray {
        val cle = aleatoire(32)
        val cleChiffree = proteger(cle)
        val iv = aleatoire(12)
        val aes = Cipher.getInstance("AES/GCM/NoPadding")
        aes.init(Cipher.ENCRYPT_MODE, SecretKeySpec(cle, "AES"), GCMParameterSpec(128, iv))
        aes.updateAAD((MAGIE + id).toByteArray())
        val debut = 4 + 2 + cleChiffree.size + 12
        val sortie = ByteArray(debut + clair.size + 16)
        ByteBuffer.wrap(sortie).put(MAGIE.toByteArray()).putShort(cleChiffree.size.toShort()).put(cleChiffree).put(iv)
        check(aes.doFinal(clair, 0, clair.size, sortie, debut) == clair.size + 16)
        cle.fill(0)
        return sortie
    }

    private fun proteger(cle: ByteArray): ByteArray = Cipher.getInstance("RSA/ECB/OAEPPadding").run {
        init(Cipher.ENCRYPT_MODE, KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(clePublique)), OAEP)
        doFinal(cle)
    }

    /**
     * Video chiffree au fil de l'eau : VSC2 | longueur cle (2) | cle AES chiffree RSA | morceaux | longueur du dernier morceau (4).
     * Morceau : longueur (4) | contenu AES-GCM. La cle ne sert qu'a un fichier : le rang du morceau suffit comme IV.
     * Le rang est authentifie : un morceau retire, deplace ou venu d'une autre video est refuse. Le dernier morceau est un index ;
     * lui seul prouve que la video est complete, et il porte l'identifiant entier, connu seulement a la fin.
     */
    inner class Flux(private val souche: String) {
        private val cle = SecretKeySpec(aleatoire(32), "AES")
        private var rang = 0
        private val places = ArrayList<Long>()
        private val instants = ArrayList<Long>()
        private var taille = 0L

        val entete: ByteArray = proteger(cle.encoded).let { ByteBuffer.allocate(6 + it.size).put(MAGIE_FLUX.toByteArray()).putShort(it.size.toShort()).put(it).array() }.also { taille = it.size.toLong() }

        /** [instantMs] : debut de ce morceau dans la video. */
        fun morceau(clair: ByteArray, instantMs: Long): ByteArray {
            places.add(taille); instants.add(instantMs)
            return chiffrer(clair, "$MAGIE_FLUX$souche/$rang").also { taille += it.size }
        }

        fun fin(id: String, dureeMs: Long): ByteArray {
            val m = chiffrer("""{"duree":$dureeMs,"places":$places,"instants":$instants}""".toByteArray(), "$MAGIE_FLUX$id/fin/$rang")
            return ByteBuffer.allocate(m.size + 4).put(m).putInt(m.size - 4).array()
        }

        private fun chiffrer(clair: ByteArray, contexte: String): ByteArray {
            val aes = Cipher.getInstance("AES/GCM/NoPadding")
            aes.init(Cipher.ENCRYPT_MODE, cle, GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(8, rang++).array()))
            aes.updateAAD(contexte.toByteArray())
            val o = ByteArray(4 + clair.size + 16)
            ByteBuffer.wrap(o).putInt(clair.size + 16)
            check(aes.doFinal(clair, 0, clair.size, o, 4) == clair.size + 16)
            return o
        }
    }

    companion object {
        const val MAGIE = "VSC1"
        const val MAGIE_FLUX = "VSC2"

        /** Taille utile d'une video coupee par un arret : le morceau incomplet est ignore. 0 si rien n'y est lisible ; null pour l'ancien format. */
        fun utile(f: File): Long? = RandomAccessFile(f, "r").use { r ->
            val total = r.length()
            if (total < 6) return 0
            val m = ByteArray(4).also(r::readFully)
            if (String(m, Charsets.ISO_8859_1) == MAGIE) return null
            if (String(m, Charsets.ISO_8859_1) != MAGIE_FLUX) return 0
            var p = 6L + r.readUnsignedShort(); var n = 0
            while (p + 4 <= total) {
                r.seek(p)
                val t = r.readInt()
                if (t < 16 || p + 4 + t > total) break
                p += 4 + t; n++
            }
            // Le premier morceau ne contient aucune image.
            if (n < 2) 0 else p
        }
        const val ITERATIONS = 600_000
        const val LONGUEUR_MIN = 14
        val OAEP = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT)

        fun aleatoire(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }
        fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)

        /** 64 octets : 32 pour ouvrir la cle privee, 32 pour prouver l'identite au serveur. */
        fun deriver(phrase: String, sel: ByteArray, iterations: Int): ByteArray {
            val nfc = Normalizer.normalize(phrase, Normalizer.Form.NFC).toCharArray()
            val spec = PBEKeySpec(nfc, sel, iterations, 512)
            try {
                return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
                nfc.fill('\u0000')
            }
        }

        fun creer(phrase: String, iterations: Int = ITERATIONS): Coffre {
            require(phrase.length >= LONGUEUR_MIN) { "Phrase trop courte" }
            val sel = aleatoire(16)
            val derive = deriver(phrase, sel, iterations)
            val paire = KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.generateKeyPair()
            val iv = aleatoire(12)
            val aes = Cipher.getInstance("AES/GCM/NoPadding")
            aes.init(Cipher.ENCRYPT_MODE, SecretKeySpec(derive, 0, 32, "AES"), GCMParameterSpec(128, iv))
            val privee = iv + aes.doFinal(paire.private.encoded)
            val empreinte = sha256(derive.copyOfRange(32, 64))
            derive.fill(0)
            return Coffre(sel, iterations, empreinte, paire.public.encoded, privee)
        }
    }
}

fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

fun String.depuisHex(): ByteArray? {
    if (length % 2 != 0 || any { it !in '0'..'9' && it !in 'a'..'f' }) return null
    return ByteArray(length / 2) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
