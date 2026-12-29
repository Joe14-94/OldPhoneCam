package local.sentinelle.camera

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.YuvImage
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import android.util.Range
import android.view.Surface
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import local.sentinelle.camera.coeur.Adaptation
import local.sentinelle.camera.coeur.Alertes
import local.sentinelle.camera.coeur.Cadre
import local.sentinelle.camera.coeur.Capteur
import local.sentinelle.camera.coeur.Carre
import local.sentinelle.camera.coeur.Cause
import local.sentinelle.camera.coeur.Chaleur
import local.sentinelle.camera.coeur.Coffre
import local.sentinelle.camera.coeur.Coin
import local.sentinelle.camera.coeur.Detecteur
import local.sentinelle.camera.coeur.Durees
import local.sentinelle.camera.coeur.Face
import local.sentinelle.camera.coeur.Genre
import local.sentinelle.camera.coeur.Nuit
import local.sentinelle.camera.coeur.Objet
import local.sentinelle.camera.coeur.Phares
import local.sentinelle.camera.coeur.Regard
import local.sentinelle.camera.coeur.Repere
import local.sentinelle.camera.coeur.Sorte
import local.sentinelle.camera.coeur.Suivi
import local.sentinelle.camera.coeur.Taille
import local.sentinelle.camera.coeur.Traces
import local.sentinelle.camera.coeur.Pisteur
import local.sentinelle.camera.coeur.Tournee
import local.sentinelle.camera.coeur.Tri
import local.sentinelle.camera.coeur.Vision
import local.sentinelle.camera.coeur.Voile
import local.sentinelle.camera.coeur.Zones
import local.sentinelle.camera.coeur.hex

/** Filme en continu en memoire et ne livre un clip que lorsqu'un mouvement est confirme. */
class Camera(private val contexte: Context, private val face: Face, private val rotation: () -> Int, private val micro: Micro, private val alertes: Alertes, private val reconnaissance: Reconnaissance, private val chaleur: Chaleur, private val livrer: (Livraison) -> Unit, private val oublier: (String) -> Unit) {
    /** Video en clair, en memoire vive seulement. [provisoire] : le clip n'est pas fini. */
    class Livraison(val id: String, val video: ByteArray, val mini: ByteArray?, val photo: ByteArray?, val traces: String?, val provisoire: Boolean)
    private class Morceau(val octets: ByteArray, val tempsUs: Long, val cle: Boolean)

    private val gestion = contexte.getSystemService(CameraManager::class.java)
    private val fil = HandlerThread("camera-${face.code}").apply { start() }
    private val h = Handler(fil.looper)

    // Tout ce qui suit n'est modifie que sur le fil "camera".
    private var appareil: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var codec: MediaCodec? = null
    private var surface: Surface? = null
    private var incrustation: Incrustation? = null
    private var lecteur: ImageReader? = null
    private var format: MediaFormat? = null
    private var detecteur = Detecteur()
    private val regard = Regard()
    private val phares = Phares(L_VUE, H_VUE)
    private val nuit = Nuit()
    /** Sensibilite ISO multipliee par la pose, en secondes ; null si le capteur ne la donne pas. */
    private var effort: Float? = null
    private var dernierSuivi = 0L
    /** Toute l'image a change d'un coup pendant ce clip : peut-etre quelqu'un qui couvre la camera. */
    private var bascule = false
    private val avant = ArrayDeque<Morceau>()
    private var clip: ArrayList<Morceau>? = null
    private var idClip = ""
    private var debutClip = 0L
    private var dernierMouvement = 0L
    private var mouvementSignale = false
    private val causes = HashSet<Cause>()
    private var derniereCause = Cause.MOUVEMENT
    /** Alerte dont la miniature peut encore etre amelioree. */
    private var alerteEnCours = 0L
    private var instantAlerte = 0L
    /** Image du clip en cours. Rang : 0 vue entiere, 1 mouvement, 2 vehicule, 3 personne. */
    private var vignette: ByteArray? = null
    private var imageVignette: ByteArray? = null
    private var zoneVignette: Cadre? = null
    /** Nombre de copies provisoires deja faites pour ce clip. */
    private var copies = 0
    /** Types de vehicules vus pendant ce clip. */
    private val sortes = HashMap<Sorte, Int>()
    private var rangVignette = -1
    private var tailleVignette = -1
    private var instantRang = 0L
    private val suivi = Suivi(L_VUE, H_VUE)
    private var traces = Traces()
    private var repere: Repere? = null
    /** Instant de la derniere image analysee, dans l'horloge System.nanoTime(). */
    private var instantUs = 0L
    /** Change a chaque ouverture ou fermeture : une reponse tardive d'Android est ainsi reconnue et ignoree. */
    private var ouverture = 0
    private var rechercheEnCours = false
    private var derniereRecherche = 0L
    private var dernierResultat = 0L
    private val tournee = Tournee()
    private val pisteur = Pisteur()
    /** Au moins une image de ce clip a ete analysee. */
    private var analyse = false
    /** Dernier passage de chaque genre : une presence continue ne donne qu'une alerte. */
    private val derniereVue = HashMap<Genre, Long>()
    private var premierMouvement = 0L
    /** Ecart entre l'horloge des images et System.nanoTime(), qui date le son. */
    private var decalageUs = 0L
    private var derniereAnalyse = 0L
    private var derniereImage = 0L
    /** Derniere image rendue par l'encodeur : sans elle, la camera semble marcher mais rien n'est enregistre. */
    private var derniereVideo = 0L
    private var voulu = false
    private var panneSignalee = false
    @Volatile var taille = Taille(1280, 720); private set
    private var delaiReprise = 5_000L

    @Volatile var zones = Zones.TOUT
        set(v) { field = v; surveillees = v.sans(voile) }
    /** Parties de l'image jamais montrees ni enregistrees. La camera est rouverte : aucune image d'avant le masque ne reste en memoire. */
    @Volatile var voile = Voile.AUCUN
        set(v) {
            if (v.texte == field.texte) return
            field = v; surveillees = zones.sans(v)
            h.post { if (voulu) { finirClip(); fermer(OUVERTURE); regard.oublier(); h.removeCallbacks(reouvrir); h.postDelayed(reouvrir, 300) } }
        }
    @Volatile private var surveillees = Zones.TOUT
    @Volatile var durees = Durees.DEFAUT
    @Volatile var coin = Coin.DEFAUT
    @Volatile var tri = Tri.DEFAUT
    @Volatile var vision = Vision.DEFAUT
        set(v) { field = v; suivi.vision = v; h.post { detecteur.regler(v) } }
    private val verrouImage = Any()
    private var nv21: ByteArray? = null
    @Volatile var etat = "arretee"; private set
    @Volatile var capteur = if (face == Face.AVANT) 270 else 90; private set

    fun demarrer() = h.post { if (!voulu) { voulu = true; regard.oublier(); ouvrir(); h.postDelayed(gardien, 10_000) } }

    fun arreter() = h.post { voulu = false; h.removeCallbacks(gardien); h.removeCallbacks(reouvrir); finirClip(); fermer("coupee") }

    fun detruire() { arreter(); h.post { fil.quitSafely() } }

    /** Enregistre un clip sur demande, comme si un mouvement venait d'etre vu. */
    fun declencher() = h.post { if (session != null) evenement(SystemClock.elapsedRealtime(), Cause.DEMANDE) }

    /** Un bruit filme la scene sans envoyer en plus une alerte de mouvement. */
    fun bruit() = h.post { if (session != null) evenement(SystemClock.elapsedRealtime(), Cause.BRUIT, signaler = false) }

    /** Clip d'essai, sans alerte. */
    fun essayer() = h.post { if (session != null) evenement(SystemClock.elapsedRealtime(), Cause.DEMANDE, signaler = false) }

    fun jpeg(): ByteArray? {
        val copie = synchronized(verrouImage) { nv21?.copyOf() } ?: return null
        return ByteArrayOutputStream().also {
            YuvImage(copie, ImageFormat.NV21, L_VUE, H_VUE, null).compressToJpeg(Rect(0, 0, L_VUE, H_VUE), 75, it)
        }.toByteArray()
    }

    /** Image entiere et droite. Null si la camera est coupee. */
    fun miniature() = synchronized(verrouImage) { nv21 }?.let { miniature(it, null, null) }

    /** Image droite, resserree sur [objet] (en cases du detecteur), ou entiere sans objet. [zone] : pixels a entourer. */
    private fun miniature(copie: ByteArray, objet: Cadre?, zone: Cadre?): ByteArray? {
        val c = objet?.autour(L_VUE, H_VUE) ?: Cadre(0, 0, L_VUE, H_VUE)
        val brut = ByteArrayOutputStream().also {
            YuvImage(copie, ImageFormat.NV21, L_VUE, H_VUE, null).compressToJpeg(Rect(c.x, c.y, c.x + c.l, c.y + c.h), 85, it)
        }.toByteArray()
        val angle = rotation()
        if (angle % 360 == 0 && zone == null) return brut
        val b = BitmapFactory.decodeByteArray(brut, 0, brut.size, BitmapFactory.Options().apply { inMutable = true }) ?: return null
        if (zone != null) entourer(b, zone, c)
        val droite = Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(angle.toFloat()) }, true)
        return ByteArrayOutputStream().also { droite.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
    }

    /** Trait jaune borde de noir : visible de jour comme de nuit. [vue] : partie de l'image contenue dans [b]. */
    private fun entourer(b: Bitmap, zone: Cadre, vue: Cadre) {
        val trait = maxOf(2f, b.width / 110f)
        val toile = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        val x = (zone.x - vue.x).toFloat(); val y = (zone.y - vue.y).toFloat()
        val r = RectF(maxOf(trait, x), maxOf(trait, y), minOf(b.width - trait, x + zone.l), minOf(b.height - trait, y + zone.h))
        for ((largeur, couleur) in listOf(trait * 2 to Color.BLACK, trait to 0xFFFFD43B.toInt())) {
            p.strokeWidth = largeur; p.color = couleur
            toile.drawRoundRect(r, trait * 2, trait * 2, p)
        }
    }

    private val reouvrir = Runnable { if (voulu && appareil == null) ouvrir() }

    private val gardien = object : Runnable {
        override fun run() {
            val silence = SystemClock.elapsedRealtime() - derniereImage
            val muet = SystemClock.elapsedRealtime() - derniereVideo
            if (appareil != null && silence > 20_000) panne("aucune image")
            else if (appareil != null && muet > 20_000) panne("rien n'est enregistre")
            // Panne finie seulement quand la video est vraiment enregistree : sinon, une alerte a chaque essai.
            else if (appareil != null && silence < 2_000 && muet < 2_000) { delaiReprise = 5_000; panneSignalee = false }
            else if (etat == OUVERTURE && silence > 20_000) panne("ouverture sans reponse")
            h.postDelayed(this, 10_000)
        }
    }

    private fun panne(raison: String) {
        Log.w(TAG, "Panne camera ${face.code} : $raison")
        if (!panneSignalee) { panneSignalee = true; alertes.ajouter(Alertes.PANNE) }
        finirClip()
        fermer("en panne ($raison)")
        h.removeCallbacks(reouvrir)
        // Deux capteurs peuvent etre incompatibles : on espace les essais au lieu d'insister.
        if (voulu) h.postDelayed(reouvrir, delaiReprise)
        delaiReprise = minOf(60_000, delaiReprise * 2)
    }

    @SuppressLint("MissingPermission")
    private fun ouvrir() {
        try {
            derniereImage = SystemClock.elapsedRealtime()
            derniereVideo = derniereImage
            etat = OUVERTURE
            val n = ++ouverture
            phares.oublier(); effort = null
            detecteur = Detecteur().also { it.regler(vision) }
            val id = identifiant(contexte, face)
            if (id == null) { panne("capteur introuvable"); return }
            val infos = gestion.getCameraCharacteristics(id)
            capteur = infos.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            taille = tailleVideo(infos)
            val vue = Adaptation.vue(tailles(infos, ImageFormat.YUV_420_888)) ?: Taille(L_VUE, H_VUE)
            repere = infos.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)?.let { Repere(Taille(it.width(), it.height()), vue, taille, L_VUE, H_VUE) }
            preparerCodec()
            lecteur = ImageReader.newInstance(vue.l, vue.h, ImageFormat.YUV_420_888, 3).apply {
                setOnImageAvailableListener({ r -> r.acquireLatestImage()?.use(::analyser) }, h)
            }
            gestion.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(c: CameraDevice) { if (voulu && n == ouverture) { appareil = c; configurer(c, infos) } else c.close() }
                override fun onDisconnected(c: CameraDevice) { c.close(); if (n == ouverture) panne("camera reprise par le systeme") }
                override fun onError(c: CameraDevice, code: Int) { c.close(); if (n == ouverture) panne(raison(code)) }
            }, h)
        } catch (e: CameraAccessException) {
            panne(when (e.reason) {
                CameraAccessException.MAX_CAMERAS_IN_USE -> raison(CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE)
                CameraAccessException.CAMERA_IN_USE -> raison(CameraDevice.StateCallback.ERROR_CAMERA_IN_USE)
                CameraAccessException.CAMERA_DISABLED -> raison(CameraDevice.StateCallback.ERROR_CAMERA_DISABLED)
                else -> "erreur ${e.reason}"
            })
        } catch (e: Exception) { panne(e.javaClass.simpleName) }
    }

    private val mesures = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, q: CaptureRequest, r: TotalCaptureResult) {
            if (r.frameNumber % 15 != 0L) return
            val iso = r.get(CaptureResult.SENSOR_SENSITIVITY); val pose = r.get(CaptureResult.SENSOR_EXPOSURE_TIME)
            val gain = (r.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100) / 100f
            effort = if (iso == null || pose == null) null else iso * gain * (pose / 1e9f)
        }
    }

    private fun configurer(c: CameraDevice, infos: CameraCharacteristics) {
        val cibles = listOf(incrustation?.entree ?: surface!!, lecteur!!.surface)
        val plages = infos.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
        // 15 images/s au plus : moins de chauffe, et une pose plus longue dans la penombre.
        val plage = plages.filter { it.upper <= 15 }.maxByOrNull { it.upper * 100 - it.lower } ?: plages.minByOrNull { it.upper } ?: Range(15, 30)
        try {
            c.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, cibles.map(::OutputConfiguration),
                { h.post(it) }, object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        if (appareil !== c) return
                        try {
                            session = s
                            val r = c.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                                cibles.forEach(::addTarget)
                                set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, plage)
                            }.build()
                            s.setRepeatingRequest(r, mesures, h)
                            etat = if (incrustation != null) "camera active" else "camera active, sans date dans l'image"
                            Log.i(TAG, "Camera ${face.code} active, $plage images/s")
                        } catch (e: Exception) { panne(e.javaClass.simpleName) }
                    }
                    override fun onConfigureFailed(s: CameraCaptureSession) { if (appareil === c) panne("configuration refusee") }
                }))
        } catch (e: Exception) { panne(e.javaClass.simpleName) }
    }

    private fun preparerCodec() {
        val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, taille.l, taille.h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, Adaptation.debit(taille, contexte.getSystemService(ActivityManager::class.java).largeMemoryClass))
            setInteger(MediaFormat.KEY_FRAME_RATE, 15)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec = c
        c.setCallback(object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(m: MediaCodec, i: Int) {}
            override fun onOutputFormatChanged(m: MediaCodec, n: MediaFormat) { if (m === codec) format = n }
            override fun onError(m: MediaCodec, e: MediaCodec.CodecException) { if (m === codec) panne("encodeur") }
            override fun onOutputBufferAvailable(m: MediaCodec, i: Int, info: MediaCodec.BufferInfo) {
                if (m !== codec) return
                try {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val b = ByteArray(info.size)
                        m.getOutputBuffer(i)!!.apply { position(info.offset); get(b) }
                        recevoir(Morceau(b, info.presentationTimeUs, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0))
                    }
                    m.releaseOutputBuffer(i, false)
                } catch (e: Exception) { panne("encodeur") }
            }
        }, h)
        c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val s = c.createInputSurface()
        surface = s
        c.start()
        // Mieux vaut filmer sans la date que ne pas filmer.
        val masques = if (voile.vide) emptyList() else voile.video(repere ?: Repere(Taille(L_VUE, H_VUE), Taille(L_VUE, H_VUE), taille, L_VUE, H_VUE), L_VUE, H_VUE)
        incrustation = try { Incrustation(s, taille.l, taille.h, { coin }, rotation, masques) { h.post { if (codec === c) panne("horodatage") } } }
            // Sans dessin, le masque manquerait dans la video : mieux vaut alors une panne signalee.
            catch (e: Exception) { if (!voile.vide) throw e; Log.e(TAG, "Date non inscrite dans l'image", e); null }
    }

    /** Selon le telephone, les images sont datees avec ou sans le temps de veille. Rend l'ecart avec System.nanoTime(). */
    private fun decalage(tempsUs: Long): Long {
        val nano = System.nanoTime() / 1000
        val total = SystemClock.elapsedRealtimeNanos() / 1000
        return if (abs(total - tempsUs) < abs(nano - tempsUs)) total - nano else 0
    }

    private fun recevoir(m: Morceau) {
        derniereVideo = SystemClock.elapsedRealtime()
        decalageUs = decalage(m.tempsUs)
        val c = clip
        if (c != null) {
            c.add(m)
            val t = SystemClock.elapsedRealtime()
            val apres = durees.apres * 1000L
            if (copies < COPIES.size && t - debutClip >= COPIES[copies]) { copies++; livrerClip(c, true) }
            // Decoupe seulement si le mouvement continue : sinon le delai « apres » va a son terme.
            val long = t - debutClip > DUREE_MAX && t - dernierMouvement < 2_000
            if (long || t - dernierMouvement > apres) {
                finirClip()
                if (long) commencerClip()
            }
            return
        }
        avant.addLast(m)
        // Garde les secondes demandees, en commencant toujours par une image complete.
        while (true) {
            val suivante = (1 until avant.size).firstOrNull { avant[it].cle } ?: break
            if (m.tempsUs - avant[suivante].tempsUs < durees.avant * 1_000_000L) break
            repeat(suivante) { avant.removeFirst() }
        }
    }

    private fun analyser(image: Image) {
        val t = SystemClock.elapsedRealtime()
        derniereImage = t
        // Entre deux analyses, seuls les feux qui se deplacent la nuit sont suivis.
        val complete = t - derniereAnalyse >= 200
        if (!complete && !(nuit.active && phares.presse(image.timestamp / 1_000_000) && t - dernierSuivi >= 90)) return
        dernierSuivi = t
        if (complete) derniereAnalyse = t
        instantUs = image.timestamp / 1000 - decalage(image.timestamp / 1000)
        val n = versNv21(image)
        synchronized(verrouImage) { nv21 = n }
        if (!complete) { suivrePhares(n, t, image.timestamp / 1_000_000, false); return }
        val grille = Detecteur.grille(n, L_VUE, H_VUE)
        val mouvement = detecteur.analyser(grille, surveillees, Detecteur.detail(n, L_VUE, H_VUE))
        if (mouvement) {
            evenement(t, Cause.MOUVEMENT)
            if (detecteur.cadre == null) bascule = true
            reconnaitre(t, n)
        } else detecteur.piste?.let { pister(t, n) }
        val sombre = nuit.active
        if (nuit.mesurer(grille.sortedArray()[grille.size / 2], effort, t)) suivrePhares(n, t, image.timestamp / 1_000_000, mouvement) else if (sombre) phares.oublier()
        if (nuit.active != sombre) Log.i(TAG, "Camera ${face.code} : ${if (sombre) "jour" else "nuit"}, effort ${effort?.toInt()}")
        if (regard.analyser(grille, t, nuit.active)) {
            Log.w(TAG, "Camera ${face.code} : vue perdue ou changee")
            alertes.ajouter(Alertes.MASQUEE) { miniature() }
        }
    }

    /** La nuit, un vehicule se reconnait a ses feux : le modele ne voit que des taches. [filme] : ce mouvement est deja pris en compte. */
    private fun suivrePhares(image: ByteArray, t: Long, instantMs: Long, filme: Boolean) {
        val o = phares.voir(image, surveillees, instantMs) ?: return
        val c = o.cases(L_VUE, H_VUE)
        if (!filme) evenement(t, Cause.MOUVEMENT, cadre = c, taille = c.l * c.h)
        analyse = true
        reconnu(o, image, t, instantUs)
    }

    private fun evenement(t: Long, cause: Cause, signaler: Boolean = true, cadre: Cadre? = detecteur.cadre, taille: Int = detecteur.taille) {
        dernierMouvement = t
        derniereCause = cause
        if (clip == null) { commencerClip(); mouvementSignale = false }
        causes.add(cause)
        val vu = cause == Cause.MOUVEMENT
        traces.noter(if (vu) instantUs else System.nanoTime() / 1000, cause, if (vu) cadre?.pixels(L_VUE, H_VUE) else null)
        synchronized(verrouImage) { nv21 }?.let { choisirVignette(t, it, if (vu) cadre else null, if (vu) cadre?.pixels(L_VUE, H_VUE) else null, if (vu) 1 else 0, if (vu) taille else 0) }
        if (!vu) { if (signaler) alerterMouvement(t); return }
        // Reconnaissance en panne : mieux vaut trop d'alertes que pas du tout.
        if (reconnaissance.enPanne) alerterMouvement(t)
        if (premierMouvement == 0L) {
            premierMouvement = t
            h.postDelayed({ if (dernierResultat < t && voulu) { Log.w(TAG, "Reconnaissance sans reponse"); alerterMouvement(SystemClock.elapsedRealtime()) } },
                (3 * reconnaissance.dureeMs).coerceIn(REPONSE_MAX, 20_000L))
        }
    }

    private fun alerterMouvement(t: Long) {
        if (mouvementSignale) return
        mouvementSignale = true
        alerteEnCours = alertes.ajouter(Alertes.MOUVEMENT, clip = idClip) { vignette }
        instantAlerte = t
    }

    /** Cherche une personne ou un vehicule, tour a tour en gros plan sur le mouvement et sur l'image entiere. */
    private fun reconnaitre(t: Long, image: ByteArray) {
        // Le vent peut durer des heures : analyses serrees au debut, puis espacees.
        val pas = chaleur.pas(t - premierMouvement < 5_000, reconnaissance.dureeMs, Cause.PERSONNE in causes)
        if (rechercheEnCours || t - derniereRecherche < pas) return
        rechercheEnCours = true
        derniereRecherche = t
        val vue = tournee.suivante(detecteur.groupes, L_VUE, H_VUE)
        val mobiles = detecteur.mobiles
        val instant = instantUs
        val n = ouverture
        reconnaissance.chercher(image, L_VUE, H_VUE, vue, Math.floorMod(rotation(), 360)) { r ->
            h.post {
                rechercheEnCours = false
                // Camera rouverte entre-temps : cette image peut dater d'avant un nouveau masque.
                if (n != ouverture) return@post
                if (r == null) { if (clip != null) alerterMouvement(t) }
                else {
                    dernierResultat = SystemClock.elapsedRealtime()
                    if (clip != null) { analyse = true; suivi.retenir(r, mobiles, vue, t)?.let { reconnu(it, image, t, instant) } }
                }
            }
        }
    }

    /** Petit mouvement : rien n'est enregistre tant qu'une personne ou un vehicule n'est pas reconnu. */
    private fun pister(t: Long, image: ByteArray) {
        val pas = maxOf(pisteur.pas(t, chaleur.palier), 2 * reconnaissance.dureeMs)
        if (reconnaissance.enPanne || rechercheEnCours || t - derniereRecherche < pas) return
        rechercheEnCours = true
        derniereRecherche = t
        val vue = Carre.autour(detecteur.piste, L_VUE, H_VUE)
        val mobiles = detecteur.mobiles
        val instant = instantUs
        val n = ouverture
        reconnaissance.chercher(image, L_VUE, H_VUE, vue, Math.floorMod(rotation(), 360)) { r ->
            h.post {
                rechercheEnCours = false
                if (r == null || session == null || n != ouverture) return@post
                dernierResultat = SystemClock.elapsedRealtime()
                val o = suivi.retenir(r, mobiles, vue, t) ?: return@post
                if (!pisteur.confirmer(o, t) && !suivi.avance(o)) return@post
                val c = o.cases(L_VUE, H_VUE)
                evenement(t, Cause.MOUVEMENT, cadre = c, taille = c.l * c.h)
                analyse = true
                reconnu(o, image, t, instant)
            }
        }
    }

    /** Derniers vehicules vus par le modele, pour le diagnostic. */
    fun bilans() = suivi.bilans.toList() + phares.bilans.map { "feux, $it" }
    fun lumiere() = "${if (nuit.active) "nuit" else "jour"}, effort ${effort?.let { "%.1f".format(Locale.ROOT, it) } ?: "inconnu"}"

    private fun reconnu(o: Objet, image: ByteArray, t: Long, instant: Long) {
        traces.noter(instant, o.genre.cause, o.zone, o.score, o.sorte)
        o.sorte?.let { sortes[it] = (sortes[it] ?: 0) + 1 }
        causes.add(o.genre.cause)
        val c = o.cases(L_VUE, H_VUE)
        val mieux = choisirVignette(t, image, c, o.zone, if (o.genre == Genre.PERSONNE) 3 else 2, c.l * c.h)
        val precedente = derniereVue.put(o.genre, t)
        if (precedente == null || t - precedente > ABSENCE) {
            Log.i(TAG, "Camera ${face.code} : ${o.genre.code}, score ${(o.score * 100).toInt()} %")
            alerteEnCours = alertes.ajouter(Alertes.MOUVEMENT, o.genre.code, o.sorte?.code, idClip) { vignette }
            instantAlerte = t
        } else if (mieux && alerteEnCours != 0L && t - instantAlerte < CHOIX_IMAGE) vignette?.let { alertes.illustrer(alerteEnCours, it) }
    }

    /** Garde, pour ce clip, l'image la plus parlante, puis celle ou l'objet est le plus grand dans les deux secondes. Rend vrai si elle a change. */
    private fun choisirVignette(t: Long, image: ByteArray, cadre: Cadre?, zone: Cadre?, rang: Int, taille: Int): Boolean {
        if (rang < rangVignette || (rang == rangVignette && (taille <= tailleVignette || t - instantRang >= CHOIX_IMAGE))) return false
        val m = try { miniature(image, cadre, zone) } catch (e: Exception) { Log.w(TAG, "Miniature impossible", e); null } ?: return false
        if (rang > rangVignette) instantRang = t
        vignette = m
        imageVignette = image
        zoneVignette = zone
        rangVignette = rang
        tailleVignette = taille
        return true
    }

    /** Reduit une image pour la liste des videos : quelques kilo-octets. */
    private fun reduire(jpeg: ByteArray): ByteArray? {
        val b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return null
        val k = minOf(1f, COTE_LISTE / maxOf(b.width, b.height))
        val r = Bitmap.createScaledBitmap(b, maxOf(1, (b.width * k).toInt()), maxOf(1, (b.height * k).toInt()), true)
        return ByteArrayOutputStream().also { r.compress(Bitmap.CompressFormat.JPEG, 75, it) }.toByteArray()
    }

    private fun commencerClip() {
        idClip = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date()) + "-" + Coffre.aleatoire(2).hex() + "-" + face.code
        debutClip = SystemClock.elapsedRealtime()
        causes.clear()
        sortes.clear()
        copies = 0
        bascule = false
        traces = Traces()
        vignette = null
        imageVignette = null
        zoneVignette = null
        rangVignette = -1
        tailleVignette = -1
        premierMouvement = 0L
        analyse = false
        // Suite d'un clip decoupe : meme cause. Sinon, l'appelant vient de la fixer.
        causes.add(derniereCause)
        clip = ArrayList(avant)
        avant.clear()
    }

    private fun finirClip() {
        val brut = clip ?: return
        clip = null
        val souche = idClip
        // Apres la video entiere, ou si elle n'est pas gardee, les copies provisoires n'ont plus d'interet.
        if (!livrerClip(brut, false)) ecriture.execute { oublier(souche) }
        vignette = null
        imageVignette = null
    }

    /** Rend faux si la video n'est pas a garder. A la suite d'un echec d'ecriture, la derniere copie provisoire reste. */
    private fun livrerClip(brut: List<Morceau>, provisoire: Boolean): Boolean {
        val f = format
        val id = idClip + "-" + Cause.etiquette(causes, analyse, Sorte.retenues(sortes))
        val apercu = vignette
        val entiere = imageVignette
        val zone = zoneVignette
        val vues = traces
        // La premiere copie est toujours faite : si le telephone disparait, le debut de la scene reste.
        if (provisoire && copies > 1 && !bascule && !Cause.aGarder(causes, analyse, tri)) return false
        if (!provisoire && !bascule && !Cause.aGarder(causes, analyse, tri)) { Log.i(TAG, "Clip ${face.code} non garde : ni personne ni vehicule"); return false }
        val debut = brut.indexOfFirst { it.cle }
        if (f == null || debut < 0 || brut.size - debut < 2) return false
        val angle = rotation()
        // Copie : le clip continue de grandir pendant l'ecriture d'une copie provisoire.
        val images = brut.subList(debut, brut.size).toList()
        val son = micro.extraire(images[0].tempsUs - decalageUs, images.last().tempsUs - decalageUs)
        val decalage = decalageUs
        val debutUs = images[0].tempsUs - decalage
        val positions = vues.json(debutUs, images.last().tempsUs - decalage, System.currentTimeMillis() - (System.nanoTime() / 1000 - debutUs) / 1000, repere, angle)
        if (!provisoire) Log.i(TAG, "Clip ${face.code} : image ${(images.last().tempsUs - images[0].tempsUs) / 1000} ms, " +
            if (son == null) "sans son" else "son ${(son.morceaux.last().tempsUs - son.morceaux[0].tempsUs) / 1000} ms, decale de ${(son.morceaux[0].tempsUs + decalage - images[0].tempsUs) / 1000} ms")
        ecriture.execute {
            try {
                val mini = try { apercu?.let(::reduire) } catch (e: Exception) { Log.w(TAG, "Clip sans miniature", e); null }
                val photo = try { entiere?.let { miniature(it, null, zone) } } catch (e: Exception) { Log.w(TAG, "Clip sans photo", e); null }
                livrer(Livraison(id, mp4(f, images, angle, son, decalage), mini, photo, positions, provisoire))
            }
            catch (e: Throwable) { Log.e(TAG, if (provisoire) "Copie provisoire impossible" else "Clip perdu", e); if (!provisoire) alertes.ajouter(Alertes.STOCKAGE) }
        }
        return true
    }

    /** Assemble le MP4 en memoire vive : aucune video en clair n'est ecrite sur le stockage. */
    private fun mp4(f: MediaFormat, m: List<Morceau>, angle: Int, son: Micro.Extrait?, decalage: Long): ByteArray {
        val fd = Os.memfd_create("clip", 0)
        try {
            val mux = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                mux.setOrientationHint(angle)
                val piste = mux.addTrack(f)
                val pisteSon = son?.let { mux.addTrack(it.format) }
                mux.start()
                var s = 0
                val infoSon = MediaCodec.BufferInfo()
                val info = MediaCodec.BufferInfo()
                for (x in m) {
                    while (son != null && s < son.morceaux.size && son.morceaux[s].tempsUs + decalage <= x.tempsUs) {
                        val b = son.morceaux[s++]
                        infoSon.set(0, b.octets.size, b.tempsUs + decalage - m[0].tempsUs, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                        mux.writeSampleData(pisteSon!!, ByteBuffer.wrap(b.octets), infoSon)
                    }
                    info.set(0, x.octets.size, x.tempsUs - m[0].tempsUs, if (x.cle) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    mux.writeSampleData(piste, ByteBuffer.wrap(x.octets), info)
                }
                mux.stop()
            } finally { mux.release() }
            // Taille exacte : evite les copies intermediaires d'une video de plusieurs dizaines de Mo.
            val octets = ByteArray(Os.lseek(fd, 0, OsConstants.SEEK_END).toInt())
            Os.lseek(fd, 0, OsConstants.SEEK_SET)
            DataInputStream(FileInputStream(fd)).readFully(octets)
            return octets
        } finally { Os.close(fd) }
    }

    private fun fermer(raison: String) {
        etat = raison
        ouverture++
        try { session?.close() } catch (_: Exception) {}
        try { appareil?.close() } catch (_: Exception) {}
        incrustation?.fermer()
        incrustation = null
        val c = codec
        codec = null
        try { c?.stop() } catch (_: Exception) {}
        try { c?.release() } catch (_: Exception) {}
        surface?.release()
        lecteur?.close()
        session = null; appareil = null; surface = null; lecteur = null; format = null
        avant.clear()
        synchronized(verrouImage) { nv21 = null }
    }

    private fun versNv21(i: Image): ByteArray {
        val (y, u, v) = i.planes.map { Adaptation.Plan(it.buffer, it.rowStride, it.pixelStride) }
        return Adaptation.nv21(Taille(i.width, i.height), y, u, v, L_VUE, H_VUE).also { voile.poser(it, L_VUE, H_VUE) }
    }

    companion object {
        private const val TAG = "Sentinelle"

        /** Identifiant Android du capteur demande, ou null s'il n'existe pas ou reste cache aux applications. */
        fun identifiant(c: Context, face: Face): String? {
            val g = c.getSystemService(CameraManager::class.java)
            // Certains systemes ne listent que deux capteurs, mais acceptent d'ouvrir les suivants.
            val tous = (g.cameraIdList.toList() + (0..7).map { it.toString() }).distinct().mapNotNull { id ->
                try { id to g.getCameraCharacteristics(id) } catch (_: Exception) { null }
            }
            val sens = if (face == Face.AVANT) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
            // Les capteurs de profondeur se presentent comme des cameras, mais ne savent pas filmer.
            val bons = tous.filter { it.second.get(CameraCharacteristics.LENS_FACING) == sens && tailles(it.second, null).isNotEmpty() }
            if (face != Face.ZOOM) return bons.firstOrNull()?.first
            return Capteur.zoom(bons.map { (id, x) ->
                val focale = x.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.maxOrNull() ?: 0f
                val largeur = x.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width ?: 0f
                val combine = x.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                    ?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) == true
                Capteur(id, if (largeur > 0) focale / largeur else 0f, combine)
            })?.id
        }

        /** Tailles proposees par ce capteur ; [format] nul : pour la video. */
        private fun tailles(x: CameraCharacteristics, format: Int?): List<Taille> {
            val s = x.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return emptyList()
            return (if (format == null) s.getOutputSizes(SurfaceTexture::class.java) else s.getOutputSizes(format)).orEmpty().map { Taille(it.width, it.height) }
        }

        /** Taille que le capteur sait donner et que l'encodeur sait recevoir. */
        fun tailleVideo(x: CameraCharacteristics): Taille {
            val possibles = tailles(x, null)
            val encodeurs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { it.isEncoder && MediaFormat.MIMETYPE_VIDEO_AVC in it.supportedTypes }
                .mapNotNull { it.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities }
            return Adaptation.video(possibles.filter { t -> encodeurs.any { it.isSizeSupported(t.l, t.h) } }) ?: Taille(1280, 720)
        }

        private fun raison(code: Int) = when (code) {
            CameraDevice.StateCallback.ERROR_CAMERA_IN_USE -> "utilisée par une autre application"
            CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE -> "ce téléphone n'accepte pas plus de caméras à la fois"
            CameraDevice.StateCallback.ERROR_CAMERA_DISABLED -> "interdite par un réglage d'Android"
            else -> "erreur $code"
        }

        /** Commun aux deux cameras : un seul clip est assemble a la fois, pour limiter la memoire. */
        private val ecriture = Executors.newSingleThreadExecutor()
        private const val OUVERTURE = "ouverture"
        private const val L_VUE = 640
        private const val H_VUE = 480
        /** Sans reponse du modele dans ce delai, l'alerte part quand meme. */
        private const val REPONSE_MAX = 6_000L
        /** Absence apres laquelle un nouveau passage redonne une alerte. */
        private const val ABSENCE = 60_000L
        /** Plus grand cote, en pixels, des miniatures de la liste. */
        private const val COTE_LISTE = 240f
        private const val DUREE_MAX = 60_000L
        /** Instants, depuis le debut du clip, ou une copie provisoire est ecrite. Chacune contient tout le clip. */
        private val COPIES = longArrayOf(4_000, 10_000, 20_000, 30_000, 45_000)

        /** Le telephone s'eteint : range les videos en cours, sans attendre plus de [delaiMs]. */
        fun conclure(cameras: Collection<Camera>, delaiMs: Long) {
            val fin = SystemClock.elapsedRealtime() + delaiMs
            val prets = CountDownLatch(cameras.size)
            cameras.forEach { c -> if (!c.h.post { // La camera est fermee ici : sinon Android la ferme, et une fausse panne est signalee.
                try { c.voulu = false; c.h.removeCallbacks(c.reouvrir); c.finirClip(); c.fermer("coupee") } finally { prets.countDown() } }) prets.countDown() }
            try {
                prets.await(delaiMs, TimeUnit.MILLISECONDS)
                ecriture.submit {}.get(maxOf(1, fin - SystemClock.elapsedRealtime()), TimeUnit.MILLISECONDS)
            } catch (e: Exception) { Log.w(TAG, "Videos en cours non rangees a temps", e) }
        }
        /** Alertes attend un peu plus longtemps avant de demander la miniature. */
        private const val CHOIX_IMAGE = 2_000L
    }
}
