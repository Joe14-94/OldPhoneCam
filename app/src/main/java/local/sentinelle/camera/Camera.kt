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
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.view.Surface
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import local.sentinelle.camera.coeur.Adaptation
import local.sentinelle.camera.coeur.Alertes
import local.sentinelle.camera.coeur.Cadre
import local.sentinelle.camera.coeur.Cadrage
import local.sentinelle.camera.coeur.Fraction
import local.sentinelle.camera.coeur.Capteur
import local.sentinelle.camera.coeur.Carre
import local.sentinelle.camera.coeur.Cause
import local.sentinelle.camera.coeur.Chaleur
import local.sentinelle.camera.coeur.Clips
import local.sentinelle.camera.coeur.Coffre
import local.sentinelle.camera.coeur.Coin
import local.sentinelle.camera.coeur.Detecteur
import local.sentinelle.camera.coeur.Direct
import local.sentinelle.camera.coeur.Durees
import local.sentinelle.camera.coeur.Face
import local.sentinelle.camera.coeur.Fragments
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
import local.sentinelle.camera.coeur.Nettete
import local.sentinelle.camera.coeur.Voile
import local.sentinelle.camera.coeur.Zones
import local.sentinelle.camera.coeur.hex

/** Filme en continu en memoire et ne livre un clip que lorsqu'un mouvement est confirme. */
class Camera(private val contexte: Context, private val face: Face, private val rotation: () -> Int, private val micro: Micro, private val alertes: Alertes, private val reconnaissance: Reconnaissance, private val chaleur: Chaleur, private val ouvrirVideo: (String) -> Clips.Enregistrement) {
    private class Morceau(val octets: ByteArray, val tempsUs: Long, val cle: Boolean)

    /** Video en cours. Rien n'est ecrit en clair ; seule la derniere seconde reste en memoire vive, sauf si la video n'est peut-etre pas a garder. */
    private class EnCours(val format: MediaFormat?, val angle: Int) {
        // Fil « camera ».
        var images = ArrayList<Morceau>()
        var nombre = 0
        var completes = 0
        /** Premiere image, dans l'horloge des images ; -1 avant elle. */
        var debutUs = -1L
        var decalage = 0L
        var finUs = 0L
        var sonUs = 0L
        var mp4: Fragments? = null
        var avecSon = false
        // Fil « ecriture ».
        var sortie: Clips.Enregistrement? = null
        val retenus = ArrayList<Pair<Long, ByteArray>>()
        @Volatile var perdue = false
    }

    /** Quelqu'un qui regarde en direct. Il recoit la video deja encodee, donc avec les memes masques que les enregistrements. Fil « camera ». */
    private inner class Spectateur(val flux: Direct, val son: Boolean) {
        private var mp4: Fragments? = null
        private var avecSon = false
        private var debutUs = -1L
        private var ecartUs = 0L
        private var sonUs = 0L
        private var images = ArrayList<Morceau>()

        /** Faux si plus personne ne regarde. */
        fun suivre(m: Morceau): Boolean {
            if (debutUs < 0) {
                if (!m.cle) return !flux.ferme
                debutUs = m.tempsUs; ecartUs = decalage(m.tempsUs); sonUs = m.tempsUs - ecartUs
            }
            // L'encodeur ne doit jamais remonter le temps.
            if (images.isNotEmpty() && m.tempsUs <= images.last().tempsUs) return !flux.ferme
            if (images.size >= IMAGES_DIRECT && !envoyer(m.tempsUs)) return false
            images.add(m)
            return !flux.ferme
        }

        private fun envoyer(finUs: Long): Boolean {
            val debutSon = debutUs - ecartUs
            val m = mp4 ?: run {
                val f = format ?: return false
                val piste = if (son) micro.piste(System.nanoTime() / 1000 - 3_000_000, System.nanoTime() / 1000) else null
                avecSon = piste != null
                // Sans rotation : la page tourne l'image elle-meme, comme les photos.
                Fragments(Fragments.Video(taille.l, taille.h, 0, donnees(f, "csd-0"), donnees(f, "csd-1")), piste).also { mp4 = it; if (!flux.donner(it.entete())) return false }
            }
            val sons = if (avecSon) sonsDe(sonUs, debutSon, finUs - ecartUs) else emptyList()
            if (sons.isNotEmpty()) sonUs = debutSon + sons.last().tempsUs + 10_000
            val l = images
            images = ArrayList()
            return flux.donner(m.fragment(l.map { Fragments.Image(it.octets, it.tempsUs - debutUs, it.cle) }, sons, finUs - debutUs))
        }
    }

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
    /** Analyses de ce clip dont le mouvement vient d'un objet hors des zones, et les autres. */
    private var horsZone = 0
    private var ailleurs = 0
    private val avant = ArrayDeque<Morceau>()
    private var clip: EnCours? = null
    /** Images depuis la derniere image complete : un spectateur qui arrive voit tout de suite quelque chose. */
    private val recentes = ArrayList<Morceau>()
    private val spectateurs = ArrayList<Spectateur>()
    private var derniereCleUs = 0L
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
    /** Nombre de fois ou l'etiquette et les images de ce clip ont ete rangees avant sa fin. */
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
        set(v) { field = v; h.post(delimiter) }
    /** Parties de l'image jamais montrees ni enregistrees. La camera est rouverte : aucune image d'avant le masque ne reste en memoire. */
    @Volatile var voile = Voile.AUCUN
        set(v) {
            if (v.texte == field.texte) return
            field = v; h.post(delimiter); h.post(relancer)
        }
    /** Partie de la vue a filmer. Prend effet a la reouverture de la camera, en meme temps que les masques qui lui correspondent. */
    @Volatile var cadrage = Cadrage.ENTIER
        set(v) { if (v != field) { field = v; h.post(relancer) } }
    /** Vue entiere montree le temps de choisir un nouveau cadre. Les masques restent poses. */
    private var visee = false
    private val finVisee = Runnable { viser(false) }

    /** A renouveler : sans nouvelle de la page pendant [VISEE_MAX], le cadre choisi revient. */
    fun viser(actif: Boolean) { h.post {
        h.removeCallbacks(finVisee)
        if (actif) h.postDelayed(finVisee, VISEE_MAX)
        if (visee != actif) { visee = actif; if (!cadrage.entier) relancer.run() } }
    }
    /** Cadrage de la camera ouverte. Change seulement sur le fil « camera », pendant qu'elle est fermee. */
    @Volatile var enPlace = Cadrage.ENTIER; private set
    /** Part de l'image analysee que la video montre : « largeur,hauteur ». */
    @Volatile var visible = "1,1"; private set
    /** Cadre demande au capteur ; null : vue entiere, ou cadrage fait par l'application. */
    private var region: Rect? = null
    /** Le capteur n'a pas suivi le cadre demande : l'application s'en charge. */
    private var capteurRefuse = false
    /** Faux tant que la camera n'a pas confirme son cadre : aucune image n'est alors montree, analysee ni enregistree. */
    @Volatile private var confirme = true
    private var essais = 0
    private val delimiter = Runnable { surveillees = zones.sans(voile, enPlace) }
    private val relancer = Runnable { if (voulu) { finirClip(); fermer(OUVERTURE); regard.oublier(); h.removeCallbacks(reouvrir); h.postDelayed(reouvrir, 300) } }
    @Volatile private var surveillees = Zones.TOUT
    @Volatile var durees = Durees.DEFAUT
    @Volatile var coin = Coin.DEFAUT
    @Volatile var tri = Tri.DEFAUT
    @Volatile var vision = Vision.DEFAUT
        set(v) { field = v; suivi.vision = v; h.post { detecteur.regler(v) } }
    /** Mise au point choisie. S'applique sans rouvrir la camera. */
    @Volatile var nettete = Nettete.DEFAUT
        set(v) { if (v != field) { field = v; h.post(refocaliser) } }
    /** Ce que l'objectif permet, ou null tant que la camera n'a pas ete ouverte. */
    @Volatile var objectif: Nettete.Etat? = null; private set
    private var objectifMin = 0f
    private var ecarts = 0
    private var demande: CaptureRequest.Builder? = null
    private val refocaliser = Runnable {
        val s = session; val d = demande
        if (s != null && d != null) try { focaliser(d); s.setRepeatingRequest(d.build(), mesures, h) } catch (e: Exception) { panne(e.javaClass.simpleName) }
    }

    private fun focaliser(d: CaptureRequest.Builder) {
        ecarts = 0
        if (objectif == Nettete.Etat.IGNOREE) objectif = Nettete.Etat.REGLABLE
        val distance = nettete.dioptries
        if (distance != null && objectif == Nettete.Etat.REGLABLE) {
            d.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            d.set(CaptureRequest.LENS_FOCUS_DISTANCE, minOf(distance, objectifMin))
        } else autofocus?.let { d.set(CaptureRequest.CONTROL_AF_MODE, it) }
    }
    /** Mode d'origine de ce telephone, a remettre quand la distance n'est plus imposee. */
    private var autofocus: Int? = null

    private fun verifierNettete(q: CaptureRequest, r: TotalCaptureResult) {
        if (objectif != Nettete.Etat.REGLABLE || q.get(CaptureRequest.CONTROL_AF_MODE) != CaptureRequest.CONTROL_AF_MODE_OFF) return
        val voulue = q.get(CaptureRequest.LENS_FOCUS_DISTANCE) ?: return
        val obtenue = r.get(CaptureResult.LENS_FOCUS_DISTANCE)
        if (obtenue != null && Nettete.tenue(voulue, obtenue)) {
            if (ecarts >= 0) Log.i(TAG, "Camera ${face.code} : mise au point bloquee, $obtenue dioptrie")
            ecarts = -1
        } else if (ecarts >= 0 && ++ecarts > 60) {
            Log.w(TAG, "Camera ${face.code} : mise au point $voulue demandee, $obtenue obtenue")
            objectif = Nettete.Etat.IGNOREE
        }
    }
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

    /** Video en direct. Elle se ferme aussitot si la camera ne filme pas. */
    fun regarder(son: Boolean): Direct {
        val d = Direct()
        val pris = h.post {
            if (session == null) { d.fermer(); return@post }
            val s = Spectateur(d, son)
            if (recentes.all(s::suivre)) spectateurs.add(s) else d.fermer()
        }
        if (!pris) d.fermer()
        return d
    }

    /** Une image de plus pour ceux qui regardent. */
    private fun montrer(m: Morceau) {
        // Un encodeur qui ne rend plus d'image complete ne doit pas remplir la memoire.
        if (m.cle || recentes.size >= 60) recentes.clear()
        if (m.cle || recentes.isNotEmpty()) recentes.add(m)
        if (spectateurs.isNotEmpty()) spectateurs.removeAll { s ->
            val suit = try { s.suivre(m) } catch (e: Exception) { Log.w(TAG, "Direct interrompu", e); false }
            if (!suit) s.flux.fermer()
            !suit
        }
    }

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
            var vue = Adaptation.vue(tailles(infos, ImageFormat.YUV_420_888)) ?: Taille(L_VUE, H_VUE)
            val actif = infos.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)?.let { Taille(it.width(), it.height()) }
            repere = actif?.let { Repere(it, vue, taille, L_VUE, H_VUE) }
            var source = taille; var fenetre = Fraction(0f, 0f, 1f, 1f)
            region = null; confirme = true; essais = 0; enPlace = Cadrage.ENTIER
            val c = if (visee) Cadrage.ENTIER else cadrage; val r = repere
            if (!c.entier && actif != null && r != null) {
                val libre = infos.get(CameraCharacteristics.SCALER_CROPPING_TYPE) == CameraCharacteristics.SCALER_CROPPING_TYPE_FREEFORM
                val zoom = infos.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
                val f = c.capteur(r.vueL, r.vueH)
                val x = (f.x * actif.l).toInt(); val y = (f.y * actif.h).toInt(); val l = (f.l * actif.l).toInt(); val h = (f.h * actif.h).toInt()
                // Certains telephones ne zooment qu'au centre.
                val centre = Cadrage.conforme(Cadre(x, y, l, h), Cadre((actif.l - l) / 2, (actif.h - h) / 2, l, h))
                if ((libre || centre) && !capteurRefuse && zoom * c.part >= 1) {
                    region = Rect(x, y, x + l, y + h); confirme = false; enPlace = c
                } else {
                    val s = Cadrage.source(actif, tailles(infos, null), 1920)
                    val v = Cadrage.source(actif, tailles(infos, ImageFormat.YUV_420_888), (L_VUE / c.part).toInt())
                    if (s != null && v != null) {
                        source = s; vue = v; fenetre = r.fenetre(c); enPlace = c
                        repere = Repere(actif, v, taille, L_VUE, H_VUE)
                    }
                }
            }
            visible = repere?.visible?.let { String.format(Locale.ROOT, "%.3f,%.3f", it.first, it.second) } ?: "1,1"
            delimiter.run()
            preparerCodec(source, fenetre)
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
            if (s !== session) return
            region?.let { v ->
                val o = r.get(CaptureResult.SCALER_CROP_REGION)
                val bon = o != null && Cadrage.conforme(Cadre(v.left, v.top, v.width(), v.height()), Cadre(o.left, o.top, o.width(), o.height()))
                if (bon) { if (!confirme) { confirme = true; Log.i(TAG, "Camera ${face.code} : cadre $o confirme") } }
                else if (confirme || ++essais > 20) {
                    Log.w(TAG, "Camera ${face.code} : cadre $v demande, $o obtenu ; l'application cadre elle-meme")
                    confirme = false; capteurRefuse = true; relancer.run(); return
                }
            }
            verifierNettete(q, r)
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
                            objectifMin = infos.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
                            objectif = Nettete.etat(objectifMin, infos.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.contains(CameraCharacteristics.CONTROL_AF_MODE_OFF) == true &&
                                infos.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true)
                            val d = c.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                                cibles.forEach(::addTarget)
                                set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, plage)
                                region?.let { set(CaptureRequest.SCALER_CROP_REGION, it) }
                                autofocus = get(CaptureRequest.CONTROL_AF_MODE)
                                focaliser(this)
                            }
                            demande = d
                            s.setRepeatingRequest(d.build(), mesures, h)
                            etat = if (cadrage != enPlace && !visee) "camera active, cadrage impossible" else if (incrustation != null) "camera active" else "camera active, sans date dans l'image"
                            Log.i(TAG, "Camera ${face.code} active, $plage images/s, cadrage ${enPlace.texte}${if (enPlace.entier) "" else if (region != null) " par le capteur" else " par l'application"}")
                        } catch (e: Exception) { panne(e.javaClass.simpleName) }
                    }
                    override fun onConfigureFailed(s: CameraCaptureSession) { if (appareil === c) panne("configuration refusee") }
                }))
        } catch (e: Exception) { panne(e.javaClass.simpleName) }
    }

    /** [source] : taille des images demandees a la camera ; [fenetre] : partie a en garder. */
    private fun preparerCodec(source: Taille, fenetre: Fraction) {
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
        val masques = if (voile.vide) emptyList() else voile.video(repere ?: Repere(Taille(L_VUE, H_VUE), Taille(L_VUE, H_VUE), taille, L_VUE, H_VUE), enPlace)
        incrustation = try { Incrustation(s, taille.l, taille.h, { coin }, rotation, masques, source, fenetre, { confirme }) { h.post { if (codec === c) panne("horodatage") } } }
            // Sans dessin, le masque manquerait dans la video : mieux vaut alors une panne signalee.
            catch (e: Exception) { if (!voile.vide || !enPlace.entier) throw e; Log.e(TAG, "Date non inscrite dans l'image", e); null }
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
        // Certains encodeurs ignorent l'intervalle demande entre deux images completes.
        if (m.cle) derniereCleUs = m.tempsUs
        else if (m.tempsUs - derniereCleUs > CLE_MAX_US) {
            derniereCleUs = m.tempsUs
            try { codec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) } catch (e: Exception) { Log.w(TAG, "Image complete refusee", e) }
        }
        montrer(m)
        val c = clip
        if (c != null) {
            suivre(c, m)
            val t = SystemClock.elapsedRealtime()
            val apres = durees.apres * 1000L
            if (copies < COPIES.size && t - debutClip >= COPIES[copies]) { copies++; decrire(c) }
            // Decoupe seulement si le mouvement continue : sinon le delai « apres » va a son terme.
            val long = t - debutClip > DUREE_MAX && t - dernierMouvement < 2_000
            // Une analyse en cours peut encore reconnaitre quelqu'un : la video l'attend, pour garder son etiquette.
            val attendue = rechercheEnCours && t - derniereRecherche < ANALYSE_MAX
            if (long || t - dernierMouvement > apres && !attendue) {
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
        if (!confirme) return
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
        if (regard.analyser(grille, t, nuit.active, effort, java.time.LocalTime.now().hour)) {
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
        val filme = clip; val nom = idClip
        val zones = surveillees; val angle = Math.floorMod(rotation(), 360)
        reconnaissance.chercher(image, L_VUE, H_VUE, vue, angle) { r ->
            h.post {
                rechercheEnCours = false
                // Camera rouverte entre-temps : cette image peut dater d'avant un nouveau masque.
                if (n != ouverture) return@post
                if (clip !== filme) {
                    // La video a change pendant l'analyse : l'alerte part quand meme, avec la video ou l'objet a ete vu.
                    if (r == null) { alertes.ajouter(Alertes.MOUVEMENT, clip = nom); return@post }
                    dernierResultat = SystemClock.elapsedRealtime()
                    suivi.retenir(r, mobiles, vue, t, zones, angle)?.let { signalerTard(it, image, t, nom) }
                }
                else if (r == null) { if (clip != null) alerterMouvement(t) }
                else {
                    dernierResultat = SystemClock.elapsedRealtime()
                    if (clip != null) {
                        analyse = true
                        val o = suivi.retenir(r, mobiles, vue, t, zones, angle)
                        if (suivi.explique) horsZone++ else ailleurs++
                        if (o != null) reconnu(o, image, t, instant)
                    }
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
        val zones = surveillees; val angle = Math.floorMod(rotation(), 360)
        reconnaissance.chercher(image, L_VUE, H_VUE, vue, angle) { r ->
            h.post {
                rechercheEnCours = false
                if (r == null || session == null || n != ouverture) return@post
                dernierResultat = SystemClock.elapsedRealtime()
                val o = suivi.retenir(r, mobiles, vue, t, zones, angle) ?: return@post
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

    /** Ne touche pas a la video en cours : ni etiquette, ni positions, ni image. */
    private fun signalerTard(o: Objet, image: ByteArray, t: Long, nom: String) {
        val precedente = derniereVue.put(o.genre, t)
        if (precedente != null && t - precedente <= ABSENCE) return
        Log.i(TAG, "Camera ${face.code} : ${o.genre.code}, reconnu apres la fin de la video")
        alertes.ajouter(Alertes.MOUVEMENT, o.genre.code, o.sorte?.code, nom) { miniature(image, o.cases(L_VUE, H_VUE), o.zone) }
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
        horsZone = 0; ailleurs = 0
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
        val c = EnCours(format, rotation())
        clip = c
        avant.forEach { suivre(c, it) }
        avant.clear()
    }

    /** Ajoute une image. Une image complete termine le fragment precedent. */
    private fun suivre(c: EnCours, m: Morceau) {
        if (c.debutUs < 0) {
            if (!m.cle || c.format == null) return
            c.debutUs = m.tempsUs; c.decalage = decalage(m.tempsUs); c.finUs = m.tempsUs
            c.sonUs = m.tempsUs - c.decalage
        }
        // Sans image complete depuis trop longtemps, le fragment part quand meme : la video doit s'ecrire au fil de l'eau.
        if (c.images.isNotEmpty() && (m.cle || m.tempsUs - c.images[0].tempsUs > FRAGMENT_MAX_US)) fragment(c, m.tempsUs)
        if (m.cle) c.completes++
        // L'encodeur ne doit jamais remonter le temps.
        if (m.tempsUs <= c.finUs && c.nombre > 0) return
        c.images.add(m); c.nombre++; c.finUs = m.tempsUs
    }

    /** Chiffre et ecrit les images recues depuis le fragment precedent. */
    private fun fragment(c: EnCours, finUs: Long) {
        val images = c.images
        if (images.isEmpty() || c.perdue) return
        c.images = ArrayList()
        val f = c.format!!
        val debutSon = c.debutUs - c.decalage
        val premier = c.mp4 == null
        val mp4 = c.mp4 ?: Fragments(Fragments.Video(taille.l, taille.h, c.angle, donnees(f, "csd-0"), donnees(f, "csd-1")),
            micro.piste(debutSon, System.nanoTime() / 1000).also { c.avecSon = it != null }).also { c.mp4 = it }
        // Un son arrive en retard part avec le fragment suivant.
        val sons = if (c.avecSon) sonsDe(c.sonUs, debutSon, finUs - c.decalage) else emptyList()
        // Une trame dure 21 ms : la suivante est acceptee des la moitie, car l'horloge du micro peut etre recalee.
        if (sons.isNotEmpty()) c.sonUs = debutSon + sons.last().tempsUs + 10_000
        val poids = images.sumOf { it.octets.size.toLong() }
        if (enAttente.addAndGet(poids) > ATTENTE_MAX) { enAttente.addAndGet(-poids); perdre(c, "stockage trop lent", null); return }
        val id = identifiant()
        // Le debut est toujours ecrit : si le telephone disparait, le debut de la scene reste.
        val garder = images[0].tempsUs - c.debutUs < DEBUT_US || aGarder()
        ecriture.execute {
            try {
                if (c.perdue) return@execute
                if (premier) c.retenus.add(0L to mp4.entete())
                c.retenus.add((images[0].tempsUs - c.debutUs) / 1000 to mp4.fragment(images.map { Fragments.Image(it.octets, it.tempsUs - c.debutUs, it.cle) },
                    sons, finUs - c.debutUs))
                if (garder || c.retenus.sumOf { it.second.size } > RETENUE_MAX) vider(c, id)
            } catch (e: Throwable) { perdre(c, "ecriture impossible", e) } finally { enAttente.addAndGet(-poids) }
        }
    }

    /** Son de [depuisUs] a [finUs], sans trou, date a partir de [debutUs]. Horloge System.nanoTime(). */
    private fun sonsDe(depuisUs: Long, debutUs: Long, finUs: Long) =
        Fragments.combler(micro.extraire(depuisUs, finUs).map { Fragments.Image(it.octets, it.tempsUs - debutUs, true) }, depuisUs - debutUs, finUs - debutUs, Micro.FREQUENCE)

    private fun donnees(f: MediaFormat, nom: String) = f.getByteBuffer(nom)!!.duplicate().let { b -> ByteArray(b.remaining()).also { b.get(it) } }

    /** Sur le fil « ecriture » : ecrit ce qui etait garde en memoire. */
    private fun vider(c: EnCours, id: String) {
        val s = c.sortie ?: ouvrirVideo(id).also { c.sortie = it }
        for ((t, o) in c.retenus) { s.ajouter(o, t); o.fill(0) }
        c.retenus.clear()
    }

    /** La suite de cette video ne sera pas ecrite ; ce qui l'est deja reste lisible. */
    private fun perdre(c: EnCours, raison: String, e: Throwable?) {
        if (c.perdue) return
        c.perdue = true
        Log.e(TAG, "Clip incomplet : $raison", e)
        alertes.ajouter(Alertes.STOCKAGE)
    }

    private fun identifiant() = idClip + "-" + Cause.etiquette(causes, analyse, Sorte.retenues(sortes))
    private fun aGarder() = bascule || Cause.aGarder(causes, analyse, tri, horsZone > 0 && horsZone >= ailleurs)

    /** Images et positions connues a cet instant. A calculer sur le fil « camera », a chiffrer sur l'autre. */
    private fun annexes(c: EnCours): () -> Clips.Annexes {
        val apercu = vignette
        val entiere = imageVignette
        val zone = zoneVignette
        val debutUs = c.debutUs - c.decalage
        val positions = traces.json(debutUs, c.finUs - c.decalage, System.currentTimeMillis() - (System.nanoTime() / 1000 - debutUs) / 1000, repere, c.angle)
        return {
            val mini = try { apercu?.let(::reduire) } catch (e: Exception) { Log.w(TAG, "Clip sans miniature", e); null }
            val photo = try { entiere?.let { miniature(it, null, zone) } } catch (e: Exception) { Log.w(TAG, "Clip sans photo", e); null }
            Clips.Annexes(mini, photo, positions)
        }
    }

    private fun decrire(c: EnCours) {
        if (c.debutUs < 0 || copies > 1 && !aGarder()) return
        val id = identifiant()
        val a = annexes(c)
        ecriture.execute { try { c.sortie?.decrire(id, a()) } catch (e: Throwable) { Log.w(TAG, "Images du clip non rangees", e) } }
    }

    private fun finirClip() {
        val c = clip ?: return
        clip = null
        // La derniere image dure autant que les autres.
        fragment(c, c.finUs + 1_000_000 / 15)
        val id = identifiant()
        val garder = aGarder() && c.nombre > 1
        if (!garder) Log.i(TAG, "Clip ${face.code} non garde : ni personne ni vehicule")
        val a = if (garder) annexes(c) else null
        val dureeMs = (c.finUs - c.debutUs) / 1000 + 1000 / 15
        ecriture.execute {
            try {
                if (a == null) { c.sortie?.abandonner(); return@execute }
                try { if (!c.perdue) vider(c, id) } catch (e: Throwable) { perdre(c, "ecriture impossible", e) }
                c.sortie?.finir(id, dureeMs, a(), !c.perdue)
                Log.i(TAG, "Clip chiffre enregistre : $dureeMs ms, ${if (c.avecSon) "avec" else "sans"} son, ${c.completes} images completes sur ${c.nombre}")
            } catch (e: Throwable) { perdre(c, "fin impossible", e) } finally { c.retenus.clear() }
        }
        vignette = null
        imageVignette = null
    }

    private fun fermer(raison: String) {
        etat = raison
        ouverture++
        spectateurs.forEach { it.flux.fermer() }
        spectateurs.clear(); recentes.clear()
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
        return Adaptation.nv21(Taille(i.width, i.height), y, u, v, L_VUE, H_VUE, if (region == null) enPlace else Cadrage.ENTIER).also { voile.poser(it, L_VUE, H_VUE, enPlace) }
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

        /** Commun a toutes les cameras : les fragments sont chiffres et ecrits un par un. */
        private val ecriture = Executors.newSingleThreadExecutor()
        /** Octets d'images qui attendent d'etre ecrits. Au-dela, le stockage ne suit plus : mieux vaut une video courte qu'un arret par manque de memoire. */
        private val enAttente = AtomicLong()
        private const val ATTENTE_MAX = 48_000_000L
        /** Octets gardes en memoire tant qu'une video n'est peut-etre pas a garder. */
        private const val RETENUE_MAX = 12_000_000
        /** Debut de video ecrit sans attendre de savoir si elle est a garder. */
        private const val DEBUT_US = 4_000_000L
        private const val CLE_MAX_US = 1_100_000L
        private const val FRAGMENT_MAX_US = 3_000_000L
        /** Images par envoi en direct : moins d'un tiers de seconde d'attente. */
        private const val IMAGES_DIRECT = 4
        private const val OUVERTURE = "ouverture"
        private const val L_VUE = 640
        private const val H_VUE = 480
        /** Sans reponse du modele dans ce delai, l'alerte part quand meme. */
        private const val REPONSE_MAX = 6_000L
        private const val VISEE_MAX = 45_000L
        /** Au-dela, une video finie n'attend plus son analyse. */
        private const val ANALYSE_MAX = 10_000L
        /** Absence apres laquelle un nouveau passage redonne une alerte. */
        private const val ABSENCE = 60_000L
        /** Plus grand cote, en pixels, des miniatures de la liste. */
        private const val COTE_LISTE = 240f
        private const val DUREE_MAX = 60_000L
        /** Instants, depuis le debut du clip, ou son etiquette, sa photo et ses positions sont rangees. */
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
