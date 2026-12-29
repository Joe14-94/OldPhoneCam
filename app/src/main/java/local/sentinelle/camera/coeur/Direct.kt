package local.sentinelle.camera.coeur

/**
 * Video en direct pour un seul spectateur. La camera y depose l'entete puis les fragments, le serveur les envoie.
 * Si la liaison ne suit pas, tout s'arrete : une video en retard ne montre plus ce qui se passe, et la page revient aux photos.
 */
class Direct(private val octetsMax: Int = RETARD_MAX) {
    private val file = ArrayDeque<ByteArray>()
    private var octets = 0
    var ferme = false; private set
    /** Arret du a une liaison trop lente, et non a la camera. */
    var lent = false; private set

    /** Faux si plus personne ne regarde. Ne bloque jamais la camera. */
    @Synchronized
    fun donner(o: ByteArray): Boolean {
        if (ferme) return false
        if (octets + o.size > octetsMax) { lent = true; fermer(); return false }
        file.addLast(o); octets += o.size
        (this as Object).notifyAll()
        return true
    }

    /** Prochain morceau, ou null si le direct est fini ou si rien n'arrive pendant [delaiMs]. */
    @Synchronized
    fun prendre(delaiMs: Long): ByteArray? {
        val fin = System.nanoTime() + delaiMs * 1_000_000
        while (file.isEmpty() && !ferme) {
            val reste = (fin - System.nanoTime()) / 1_000_000
            if (reste <= 0) return null
            (this as Object).wait(reste)
        }
        return file.removeFirstOrNull()?.also { octets -= it.size }
    }

    @Synchronized
    fun fermer() { ferme = true; file.clear(); octets = 0; (this as Object).notifyAll() }

    companion object {
        /** Environ cinq secondes de video. */
        const val RETARD_MAX = 1_600_000
        /** Spectateurs simultanes, toutes cameras confondues. */
        const val MAXIMUM = 4
    }
}
