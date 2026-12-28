package local.sentinelle.camera.coeur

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
        val rsa = Cipher.getInstance("RSA/ECB/OAEPPadding")
        rsa.init(Cipher.ENCRYPT_MODE, KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(clePublique)), OAEP)
        val cleChiffree = rsa.doFinal(cle)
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

    companion object {
        const val MAGIE = "VSC1"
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
