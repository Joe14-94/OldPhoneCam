package local.sentinelle.camera.coeur

import java.math.BigInteger

/** Cle X25519 (RFC 7748) d'un telephone, demandee par Tor pour ouvrir le service cache. */
object X25519 {
    private val P = BigInteger.ONE.shiftLeft(255) - BigInteger.valueOf(19)
    private val A24 = BigInteger.valueOf(121665)

    private fun lire(b: ByteArray) = BigInteger(1, b.reversedArray())

    fun multiplier(prive: ByteArray, point: ByteArray): ByteArray {
        require(prive.size == 32 && point.size == 32)
        val s = prive.copyOf()
        s[0] = (s[0].toInt() and 248).toByte()
        s[31] = (s[31].toInt() and 127 or 64).toByte()
        val k = lire(s)
        val x1 = lire(point).clearBit(255).mod(P)
        var x2 = BigInteger.ONE; var z2 = BigInteger.ZERO
        var x3 = x1; var z3 = BigInteger.ONE
        var croise = false
        for (t in 254 downTo 0) {
            val bit = k.testBit(t)
            if (bit != croise) { val x = x2; x2 = x3; x3 = x; val z = z2; z2 = z3; z3 = z }
            croise = bit
            val a = (x2 + z2).mod(P); val aa = (a * a).mod(P)
            val b = (x2 - z2).mod(P); val bb = (b * b).mod(P)
            val e = (aa - bb).mod(P)
            val da = ((x3 - z3) * a).mod(P)
            val cb = ((x3 + z3) * b).mod(P)
            x3 = (da + cb).pow(2).mod(P)
            z3 = (x1 * (da - cb).pow(2)).mod(P)
            x2 = (aa * bb).mod(P)
            z2 = (e * (aa + A24 * e)).mod(P)
        }
        if (croise) { x2 = x3; z2 = z3 }
        val r = (x2 * z2.modInverse(P)).mod(P).toByteArray().reversedArray()
        return ByteArray(32) { r.getOrElse(it) { 0 } }
    }

    fun publique(prive: ByteArray) = multiplier(prive, ByteArray(32).also { it[0] = 9 })
}

/** Base32 sans remplissage, format des cles de Tor. */
fun ByteArray.base32(): String {
    val s = StringBuilder()
    var v = 0; var n = 0
    for (x in this) {
        v = (v shl 8 or (x.toInt() and 255)) and 0xffff; n += 8
        while (n >= 5) { n -= 5; s.append(ALPHABET[v shr n and 31]) }
    }
    if (n > 0) s.append(ALPHABET[v shl (5 - n) and 31])
    return s.toString()
}
private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

/** Telephones admis par Tor : « identifiant:cle publique ». Sans aucun telephone, le service doit rester ferme. */
class AccesTor(initial: List<String> = emptyList(), private val enregistrer: (List<String>) -> Unit = {}, private val changer: () -> Unit = {}) {
    private val liste = ArrayList(initial.filter { it.substringAfter(':').matches(CLE) })

    @Synchronized fun cles(): List<String> = liste.map { it.substringAfter(':') }.sorted()
    @Synchronized fun telephones(): List<String> = liste.map { it.substringBefore(':') }

    @Synchronized
    fun inscrire(telephone: String, cle: String): Boolean {
        if (!cle.matches(CLE)) return false
        if ("$telephone:$cle" in liste) return true
        modifier {
            liste.removeAll { it.startsWith("$telephone:") || it.endsWith(":$cle") }
            liste.add("$telephone:$cle")
            while (liste.size > Sessions.MAXIMUM) liste.removeAt(0)
        }
        return true
    }

    @Synchronized
    fun retirer(telephone: String): Boolean {
        if (liste.none { it.startsWith("$telephone:") }) return false
        modifier { liste.removeAll { it.startsWith("$telephone:") } }
        return true
    }

    /** Tor n'est relance que si les cles changent, pas quand un telephone connu ouvre une nouvelle session. */
    private fun modifier(action: () -> Unit) {
        val avant = cles()
        action()
        enregistrer(liste.toList())
        if (cles() != avant) changer()
    }

    companion object { val CLE = Regex("[A-Z2-7]{52}") }
}
