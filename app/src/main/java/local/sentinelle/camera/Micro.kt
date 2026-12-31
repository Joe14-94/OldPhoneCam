package local.sentinelle.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.util.Log
import local.sentinelle.camera.coeur.Fragments
import local.sentinelle.camera.coeur.DetecteurSon
import local.sentinelle.camera.coeur.Ecoute
import kotlin.concurrent.thread
import kotlin.math.abs

/** Garde les dernieres minutes de son compressees en memoire vive ; seules les parties jointes a un clip sont conservees. */
class Micro(private val contexte: Context, private val sourd: () -> Boolean, private val bruit: () -> Unit) {
    class Morceau(val octets: ByteArray, val tempsUs: Long)

    private val memoire = ArrayDeque<Morceau>()
    private var format: MediaFormat? = null
    /** Seul ce fil a le droit d'ecouter : un fil remplace s'arrete, meme si l'ecoute a deja ete relancee. */
    @Volatile private var fil: Thread? = null
    @Volatile private var actif = false
    @Volatile var ecoute = Ecoute.DEFAUT
        set(v) { field = v; if (!v.son) synchronized(memoire) { memoire.clear() } }
    @Volatile var etat = "coupe"; private set
    @Volatile var niveau = -99f; private set
    @Volatile var fond = -99f; private set
    /** Plus forte pointe des quatre dernieres secondes, pour l'affichage. */
    @Volatile var pointe = -99f; private set
    private var instantPointe = 0L
    @Volatile var dernierBruit = 0L; private set

    @Synchronized
    fun demarrer() {
        if (actif) return
        actif = true
        val precedent = fil
        thread(name = "micro", start = false) { precedent?.join(5_000); boucle() }.also { fil = it }.start()
    }

    @Synchronized
    fun arreter() { actif = false; fil?.interrupt() }

    /** Son entre deux instants de System.nanoTime(), en microsecondes. */
    fun extraire(debutUs: Long, finUs: Long): List<Morceau> = synchronized(memoire) {
        if (ecoute.son) memoire.filter { it.tempsUs in debutUs..finUs } else emptyList()
    }

    /** Description de la piste, ou null si le son n'est pas a enregistrer ou n'arrive pas encore. */
    fun piste(debutUs: Long, finUs: Long): Fragments.Son? {
        if (extraire(debutUs, finUs).size < 2) return null
        val config = synchronized(memoire) { format }?.getByteBuffer("csd-0") ?: return null
        return Fragments.Son(FREQUENCE, 1, ByteArray(config.remaining()).also { config.duplicate().get(it) })
    }

    private fun aMoi() = actif && Thread.currentThread() === fil

    private fun boucle() {
        var attente = 5_000L
        while (aMoi()) {
            if (contexte.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) etat = "non autorise"
            else try { if (capter()) attente = 5_000L } catch (e: Exception) { etat = "en panne"; Log.w(TAG, "Micro en panne", e) }
            if (!aMoi()) break
            try { Thread.sleep(attente) } catch (_: InterruptedException) {}
            attente = minOf(60_000, attente * 2)
        }
        if (!actif) etat = "coupe"
        synchronized(memoire) { memoire.clear() }
    }

    /** Rend vrai si du son a ete recu avant l'interruption. */
    @SuppressLint("MissingPermission")
    private fun capter(): Boolean {
        val tampon = maxOf(FREQUENCE, 2 * AudioRecord.getMinBufferSize(FREQUENCE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT))
        // VOICE_RECOGNITION : pas de gain automatique, qui rendrait les niveaux incomparables.
        val prise = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, FREQUENCE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, tampon)
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        var recu = false
        try {
            codec.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, FREQUENCE, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 64_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            prise.startRecording()
            check(prise.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "micro occupe" }
            val detecteur = DetecteurSon()
            val s = ShortArray(TRANCHE)
            val info = MediaCodec.BufferInfo()
            var base = 0L
            var lus = 0L
            var muettes = 0
            var tranches = 0
            var pic = -99f
            while (aMoi()) {
                val n = prise.read(s, 0, s.size)
                if (n <= 0) throw IllegalStateException("lecture $n")
                val duree = n * 1_000_000L / FREQUENCE
                val reel = System.nanoTime() / 1000 - duree
                var t = base + lus * 1_000_000L / FREQUENCE
                // L'horloge du micro derive un peu : on la recale sur celle du telephone.
                if (abs(t - reel) > 100_000) { base = reel; lus = 0; t = reel }
                lus += n

                // Android rend un silence parfait quand il coupe le micro d'une application.
                if ((0 until n).all { s[it].toInt() == 0 }) { if (++muettes > 100) throw IllegalStateException("micro coupe par Android") }
                else { muettes = 0; recu = true; etat = "actif" }

                val niveau = detecteur.niveau(s, n)
                pic = maxOf(pic, detecteur.pointe)
                val maintenant = System.nanoTime()
                if (detecteur.pointe >= pointe || maintenant - instantPointe > 4_000_000_000L) { pointe = detecteur.pointe; instantPointe = maintenant }
                this.niveau = niveau
                fond = if (detecteur.fond.isNaN()) -99f else detecteur.fond
                if (!sourd() && detecteur.analyser(niveau, ecoute.detection.marge, detecteur.pointe)) {
                    dernierBruit = System.currentTimeMillis()
                    Log.i(TAG, "Bruit : ${niveau.toInt()} dB, pointe ${detecteur.pointe.toInt()} dB, fond ${detecteur.fond.toInt()} dB")
                    bruit()
                }
                // Releve technique, sans contenu : a 10 s puis toutes les 10 minutes.
                if (++tranches == 100 || tranches % 6000 == 0) {
                    Log.i(TAG, "Micro actif, fond ${detecteur.fond.toInt()} dB, maximum ${pic.toInt()} dB"); pic = -99f
                }

                // Sans son dans les videos, rien n'est garde : seul le niveau est mesure.
                if (!ecoute.son) continue
                val e = codec.dequeueInputBuffer(100_000)
                if (e >= 0) {
                    codec.getInputBuffer(e)!!.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer().put(s, 0, n)
                    codec.queueInputBuffer(e, 0, n * 2, t, 0)
                }
                vider(codec, info)
            }
        } finally {
            try { prise.stop() } catch (_: Exception) {}
            prise.release()
            try { codec.stop() } catch (_: Exception) {}
            codec.release()
        }
        return recu
    }

    private fun vider(codec: MediaCodec, info: MediaCodec.BufferInfo) {
        while (true) {
            val i = codec.dequeueOutputBuffer(info, 0)
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { synchronized(memoire) { format = codec.outputFormat }; continue }
            if (i < 0) return
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                val b = ByteArray(info.size)
                codec.getOutputBuffer(i)!!.apply { position(info.offset); get(b) }
                synchronized(memoire) {
                    // Le conteneur exige des instants strictement croissants, meme apres un recalage.
                    memoire.addLast(Morceau(b, maxOf(info.presentationTimeUs, (memoire.lastOrNull()?.tempsUs ?: 0) + 1)))
                    while (info.presentationTimeUs - memoire.first().tempsUs > MEMOIRE_US) memoire.removeFirst()
                }
            }
            codec.releaseOutputBuffer(i, false)
        }
    }

    companion object {
        private const val TAG = "Sentinelle"
        const val FREQUENCE = 48_000
        private const val TRANCHE = 4_800
        /** Plus long que le plus long clip possible ; environ 2 Mo. */
        private const val MEMOIRE_US = 240_000_000L
    }
}
