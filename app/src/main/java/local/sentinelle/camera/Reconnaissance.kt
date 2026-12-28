package local.sentinelle.camera

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import local.sentinelle.camera.coeur.Carre
import local.sentinelle.camera.coeur.ChoixMoteur
import local.sentinelle.camera.coeur.Genre
import local.sentinelle.camera.coeur.Objet
import local.sentinelle.camera.coeur.Sorte
import local.sentinelle.camera.coeur.Suivi
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors

/** Reconnait personnes et vehicules sur ce telephone : aucune image n'en sort. Commun aux cameras, une analyse a la fois. */
class Reconnaissance(private val contexte: Context) {
    private val fil = Executors.newSingleThreadExecutor()
    private var moteur: Interpreter? = null
    private val entree = ByteBuffer.allocateDirect(TAILLE * TAILLE * 3).order(ByteOrder.nativeOrder())
    @Volatile var etat = "chargement"; private set
    /** Duree de la derniere analyse. */
    @Volatile var dureeMs = 0L; private set
    /** Facon de calculer retenue sur ce telephone. */
    @Volatile var mode = ""; private set
    val enPanne get() = etat == "en panne"

    init { fil.execute { try { charger() } catch (e: Throwable) { echec(e) } } }

    private fun charger(): Interpreter = moteur ?: run {
        val o = contexte.assets.open("modele/objets.tflite").use { it.readBytes() }
        val b = ByteBuffer.allocateDirect(o.size).order(ByteOrder.nativeOrder()).put(o).apply { rewind() }
        val fils = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        fun ouvrir(m: String) = Interpreter(b, Interpreter.Options().setUseXNNPACK(m == RAPIDE).setNumThreads(fils))
        // Le plus rapide depend du telephone : sur le Mi 8, XNNPACK met 1 s par image, contre 0,53 s sans (mesure du 28/12/2026).
        val choisi = choix().choisir(listOf(SIMPLE, RAPIDE)) { m ->
            ouvrir(m).use { i ->
                // La premiere analyse prepare la memoire : seule la seconde est representative.
                var d = 0L
                repeat(2) { val t = SystemClock.elapsedRealtime(); lancer(i); d = SystemClock.elapsedRealtime() - t }
                Log.i(TAG, "Reconnaissance, essai $m : $d ms")
                dureeMs = d
                d
            }
        } ?: throw IllegalStateException("aucun mode de calcul ne marche sur ce telephone")
        ouvrir(choisi).also { moteur = it; mode = choisi; etat = "active"; Log.i(TAG, "Reconnaissance prete, mode $choisi") }
    }

    /** Choix garde jusqu'a une mise a jour d'Android ou du modele. */
    private fun choix(): ChoixMoteur {
        val p = contexte.getSharedPreferences("reconnaissance", Context.MODE_PRIVATE)
        val cle = "$MODELE ${Build.FINGERPRINT}"
        if (p.getString("cle", null) != cle) p.edit().clear().putString("cle", cle).commit()
        // Ecriture immediate : elle doit survivre a un plantage de l'essai qui suit.
        return ChoixMoteur({ p.getString(it, null) }, { n, v -> p.edit().putString(n, v).commit() })
    }

    private class Sortie {
        val cadres = Array(1) { Array(NOMBRE) { FloatArray(4) } }
        val classes = Array(1) { FloatArray(NOMBRE) }
        val scores = Array(1) { FloatArray(NOMBRE) }
    }

    private fun lancer(m: Interpreter): Sortie {
        val s = Sortie()
        entree.rewind()
        m.runForMultipleInputsOutputs(arrayOf<Any>(entree), mapOf<Int, Any>(0 to s.cadres, 1 to s.classes, 2 to s.scores, 3 to FloatArray(1)))
        return s
    }

    private fun echec(e: Throwable) {
        if (!enPanne) Log.e(TAG, "Reconnaissance en panne", e)
        etat = "en panne"
        try { moteur?.close() } catch (_: Throwable) {}
        moteur = null
    }

    /** [rendre] recoit les objets, ou null si l'analyse a echoue. Il est appele sur un autre fil. */
    fun chercher(nv21: ByteArray, largeur: Int, hauteur: Int, vue: Carre, angle: Int, rendre: (List<Objet>?) -> Unit) = try {
        fil.execute {
            rendre(try { analyser(nv21, largeur, hauteur, vue, angle) } catch (e: Throwable) { echec(e); null })
        }
    } catch (_: Exception) { rendre(null) }

    private fun analyser(nv21: ByteArray, largeur: Int, hauteur: Int, vue: Carre, angle: Int): List<Objet> {
        val m = charger()
        val debut = SystemClock.elapsedRealtime()
        vue.remplir(nv21, largeur, hauteur, angle, TAILLE, entree)
        val s = lancer(m)
        val cadres = s.cadres; val classes = s.classes; val scores = s.scores
        dureeMs = SystemClock.elapsedRealtime() - debut
        return (0 until NOMBRE).mapNotNull { i ->
            if (scores[0][i] < Suivi.SCORE_MIN) return@mapNotNull null
            val g = Genre.lire(classes[0][i].toInt()) ?: return@mapNotNull null
            val (h, l, b, d) = cadres[0][i]
            vue.replacer(h, l, b, d, angle, largeur, hauteur)?.let { Objet(g, scores[0][i], it, Sorte.lire(classes[0][i].toInt())) }
        }
    }

    fun arreter() { fil.execute { try { moteur?.close() } catch (_: Throwable) {}; moteur = null }; fil.shutdown() }

    companion object {
        private const val TAG = "Sentinelle"
        private const val MODELE = "efficientdet-lite2-1"
        private const val SIMPLE = "simple"
        private const val RAPIDE = "xnnpack"
        private const val TAILLE = 448
        private const val NOMBRE = 25
    }
}
