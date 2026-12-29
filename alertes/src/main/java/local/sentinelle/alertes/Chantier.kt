package local.sentinelle.alertes

import android.os.SystemClock
import local.sentinelle.camera.coeur.Avancement
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/** Mise a jour en cours. Elle survit a la fermeture de l'ecran : celui-ci la relit a son retour. */
object Chantier {
    /** [pourcent] : null si la duree est inconnue. */
    class Vue(val titre: String, val detail: String, val pourcent: Int?, val fini: Boolean = false)

    @Volatile var vue: Vue? = null; private set
    val actif: Boolean get() = vue?.fini == false
    private var debut = 0L
    private var dernier = 0L

    /** Etape sans mesure possible : la barre bouge sans avancer. */
    fun etape(titre: String, detail: String = "") { vue = Vue(titre, detail, null) }

    /** Rend ce qui note l'avancement, en octets, d'une etape mesurable. */
    fun mesurer(titre: String, total: Long): (Long) -> Unit {
        debut = SystemClock.elapsedRealtime(); dernier = 0
        vue = Vue(titre, Avancement.texte(0, total, 0), 0)
        return { fait ->
            val t = SystemClock.elapsedRealtime()
            if (t - dernier > 200 || fait >= total) { dernier = t; vue = Vue(titre, Avancement.texte(fait, total, t - debut), Avancement.pourcent(fait, total)) }
        }
    }

    fun finir(titre: String, detail: String) { vue = Vue(titre, detail, null, true) }
    fun fermer() { if (!actif) vue = null }

    fun recevoir(e: InputStream, o: ByteArray, avance: (Long) -> Unit) {
        var n = 0
        while (n < o.size) { val k = e.read(o, n, o.size - n); if (k < 0) throw EOFException(); n += k; avance(n.toLong()) }
    }

    fun envoyer(o: ByteArray, s: OutputStream, avance: (Long) -> Unit) {
        var n = 0
        while (n < o.size) { val k = minOf(16_384, o.size - n); s.write(o, n, k); n += k; avance(n.toLong()) }
    }
}
