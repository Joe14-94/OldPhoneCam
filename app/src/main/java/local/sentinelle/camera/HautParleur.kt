package local.sentinelle.camera

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Joue la voix de l'utilisateur ou un message, au volume maximal. Son brut 16 kHz, mono, 16 bits. */
class HautParleur(private val contexte: Context) {
    private val file = LinkedBlockingQueue<ByteArray>(40)
    private var fil: Thread? = null
    @Volatile private var silenceA = 0L

    /** Vrai pendant la lecture et juste apres : le micro ne doit pas prendre cette voix pour une anomalie. */
    val parle get() = SystemClock.elapsedRealtime() < silenceA

    @Synchronized
    fun jouer(pcm: ByteArray) {
        if (pcm.size < 2) return
        // File pleine : la liaison a pris du retard, on perd un morceau plutot que d'accumuler un decalage.
        if (!file.offer(pcm)) return
        signaler(pcm.size)
        if (fil == null) fil = thread(name = "haut-parleur") { boucle() }
    }

    /** Remplace ce qui est en cours par un message embarque. */
    fun message(nom: String): Boolean {
        val wav = try { contexte.assets.open("voix/$nom.wav").use { it.readBytes() } } catch (_: Exception) { return false }
        val debut = donnees(wav) ?: return false
        file.clear()
        jouer(wav.copyOfRange(debut, wav.size))
        return true
    }

    private fun signaler(octets: Int) {
        val fin = maxOf(silenceA - RETOMBEE, SystemClock.elapsedRealtime()) + octets * 1000L / (2 * FREQUENCE)
        silenceA = fin + RETOMBEE
    }

    private fun boucle() {
        val audio = contexte.getSystemService(AudioManager::class.java)
        val volume = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        var piste: AudioTrack? = null
        try {
            audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
            piste = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(FREQUENCE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(FREQUENCE).setTransferMode(AudioTrack.MODE_STREAM).build()
            // Petite reserve, pour que la voix ne soit pas hachee par le reseau.
            Thread.sleep(300)
            piste.play()
            while (true) {
                val b = file.poll(1500, TimeUnit.MILLISECONDS) ?: break
                piste.write(b, 0, b.size and 1.inv())
            }
            piste.stop()
        } catch (e: Exception) { Log.w(TAG, "Haut-parleur en panne", e); file.clear() }
        finally {
            piste?.release()
            try { audio.setStreamVolume(AudioManager.STREAM_ALARM, volume, 0) } catch (_: Exception) {}
            synchronized(this) { fil = null; if (file.isNotEmpty()) fil = thread(name = "haut-parleur") { boucle() } }
        }
    }

    companion object {
        private const val TAG = "Sentinelle"
        private const val FREQUENCE = 16_000
        private const val RETOMBEE = 2_500L

        /** Position des echantillons dans un fichier WAV. */
        fun donnees(w: ByteArray): Int? {
            var i = 12
            while (i + 8 <= w.size) {
                val taille = (0..3).sumOf { (w[i + 4 + it].toInt() and 255) shl (8 * it) }
                if (String(w, i, 4) == "data") return i + 8
                if (taille < 0) return null
                i += 8 + taille + (taille and 1)
            }
            return null
        }
    }
}
