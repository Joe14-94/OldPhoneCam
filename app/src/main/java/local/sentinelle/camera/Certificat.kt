package local.sentinelle.camera

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import local.sentinelle.camera.coeur.Coffre
import java.math.BigInteger
import java.net.ServerSocket
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.security.auth.x500.X500Principal

/** Certificat HTTPS auto-signe, dont la cle reste dans le coffre materiel d'Android. */
object Certificat {
    private const val ALIAS = "https"
    const val PORT = 8443

    private fun magasin(): KeyStore {
        val m = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!m.containsAlias(ALIAS)) {
            val jour = 24L * 3600 * 1000
            val t = System.currentTimeMillis()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                initialize(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256,
                        KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                    .setCertificateSubject(X500Principal("CN=Sentinelle"))
                    .setCertificateSerialNumber(BigInteger(1, Coffre.aleatoire(16)))
                    .setCertificateNotBefore(Date(t - jour))
                    .setCertificateNotAfter(Date(t + 3650 * jour)).build())
            }.generateKeyPair()
        }
        return m
    }

    fun empreinte(): String = Coffre.sha256(magasin().getCertificate(ALIAS).encoded)
        .joinToString(":") { "%02X".format(it) }

    /** Vrai si la cle est dans un composant protege du telephone ; null si Android ne le dit pas. */
    fun materiel(): Boolean? = try {
        val cle = magasin().getKey(ALIAS, null) as PrivateKey
        val i = KeyFactory.getInstance(cle.algorithm, "AndroidKeyStore").getKeySpec(cle, KeyInfo::class.java)
        if (Build.VERSION.SDK_INT >= 31) when (i.securityLevel) {
            KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT, KeyProperties.SECURITY_LEVEL_STRONGBOX, KeyProperties.SECURITY_LEVEL_UNKNOWN_SECURE -> true
            KeyProperties.SECURITY_LEVEL_SOFTWARE -> false
            else -> null
        } else @Suppress("DEPRECATION") i.isInsideSecureHardware
    } catch (_: Exception) { null }

    fun ecouter(): ServerSocket {
        val cles = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(magasin(), null) }
        val ctx = SSLContext.getInstance("TLS").apply { init(cles.keyManagers, null, null) }
        return (ctx.serverSocketFactory.createServerSocket(PORT) as SSLServerSocket).apply {
            enabledProtocols = supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
        }
    }
}
