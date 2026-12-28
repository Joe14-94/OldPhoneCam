package local.sentinelle.camera

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import local.sentinelle.camera.coeur.Wav
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Messages parles : fichier depose sur ce telephone, fichier de l'application, sinon voix de synthese du telephone, gardee ensuite. */
class Voix(private val contexte: Context) {
    private val dossier = File(contexte.filesDir, "voix")

    /** Son brut 16 kHz, ou null si ce telephone ne sait pas parler francais. A appeler hors du fil d'affichage. */
    @Synchronized
    fun lire(nom: String): ByteArray? {
        val garde = File(dossier, "$nom.wav")
        if (garde.isFile) Wav.brut(garde.readBytes())?.let { return it }
        try { contexte.assets.open("voix/$nom.wav").use { it.readBytes() } } catch (_: Exception) { null }?.let { return Wav.brut(it) }
        val texte = TEXTES[nom] ?: return null
        dossier.mkdirs()
        val tmp = File(dossier, "$nom.tmp")
        return try {
            if (!dire(texte, tmp)) return null
            Wav.brut(tmp.readBytes())?.also { tmp.renameTo(garde) }
        } catch (e: Exception) { Log.w("Sentinelle", "Voix de synthese impossible", e); null } finally { tmp.delete() }
    }

    /** Cree d'avance les messages manquants : le jour venu, ils partent sans attendre. */
    fun preparer() = TEXTES.keys.forEach { lire(it) }

    private fun dire(texte: String, f: File): Boolean {
        val pret = CountDownLatch(1)
        val fini = CountDownLatch(1)
        var etat = TextToSpeech.ERROR
        var reussi = false
        val t = TextToSpeech(contexte) { etat = it; pret.countDown() }
        try {
            if (!pret.await(10, TimeUnit.SECONDS) || etat != TextToSpeech.SUCCESS) { Log.w("Sentinelle", "Aucune voix de synthese"); return false }
            if (t.setLanguage(Locale.FRANCE) < TextToSpeech.LANG_AVAILABLE) { Log.w("Sentinelle", "Pas de voix francaise"); return false }
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { reussi = true; fini.countDown() }
                @Deprecated("Remplace par la version avec code") override fun onError(id: String?) { fini.countDown() }
                override fun onError(id: String?, code: Int) { fini.countDown() }
            })
            if (t.synthesizeToFile(texte, Bundle(), f, "message") != TextToSpeech.SUCCESS) return false
            return fini.await(20, TimeUnit.SECONDS) && reussi
        } finally { t.shutdown() }
    }

    companion object {
        private val TEXTES = mapOf(
            "filme" to "Attention. Vous êtes filmé et enregistré. Quittez les lieux immédiatement.",
            "police" to "Attention. Vous êtes filmé. La police a été appelée et elle est en route.")
    }
}
