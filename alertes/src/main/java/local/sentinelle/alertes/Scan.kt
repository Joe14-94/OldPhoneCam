package local.sentinelle.alertes

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import local.sentinelle.camera.coeur.Invitation
import local.sentinelle.commun.QrCode

/** Lit le QR code affiche par la camera ou par un telephone deja relie. Les images ne sont ni gardees ni envoyees. */
class Scan : Activity(), TextureView.SurfaceTextureListener {
    private lateinit var apercu: TextureView
    private lateinit var consigne: TextView
    private val fil = HandlerThread("scan").apply { start() }
    private val h = Handler(fil.looper)
    // Modifies sur le fil « scan » seulement.
    private var appareil: CameraDevice? = null
    private var lecteur: ImageReader? = null
    private var demande = false
    private var trouve = false

    override fun onCreate(etat: Bundle?) {
        super.onCreate(etat)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_SECURE)
        apercu = TextureView(this).apply { surfaceTextureListener = this@Scan; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        consigne = TextView(this).apply {
            text = CONSIGNE; textSize = 18f; setTextColor(Color.WHITE); setBackgroundColor(0xB0000000.toInt()); gravity = Gravity.CENTER
            val m = (20 * resources.displayMetrics.density).toInt(); setPadding(m, m, m, m)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val large = resources.displayMetrics.widthPixels
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK); fitsSystemWindows = true
            // Image du capteur en 16/9, tenue droite : meme proportion a l'ecran.
            addView(apercu, FrameLayout.LayoutParams(large, large * L / H, Gravity.CENTER))
            addView(consigne, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        })
    }

    override fun onResume() {
        super.onResume()
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) { if (apercu.isAvailable) ouvrir() }
        else if (!demande) { demande = true; requestPermissions(arrayOf(Manifest.permission.CAMERA), 7) }
        else consigne.text = "Alertes n'a pas accès à l'appareil photo. Autorisez-le dans les réglages d'Android, ou revenez en arrière pour saisir la phrase secrète."
    }

    override fun onPause() { h.post(::fermer); super.onPause() }
    override fun onDestroy() { h.post { fermer(); fil.quitSafely() }; super.onDestroy() }

    override fun onSurfaceTextureAvailable(t: SurfaceTexture, l: Int, ht: Int) {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) ouvrir()
    }
    override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, l: Int, ht: Int) {}
    override fun onSurfaceTextureDestroyed(t: SurfaceTexture) = true
    override fun onSurfaceTextureUpdated(t: SurfaceTexture) {}

    private fun echec(e: Any) { Log.w("SentinelleAlertes", "Lecture du QR code impossible : $e"); runOnUiThread { consigne.text = "L'appareil photo ne répond pas. Fermez les autres applications qui l'utilisent, puis réessayez." } }

    @SuppressLint("MissingPermission")
    private fun ouvrir() {
        val t = apercu.surfaceTexture ?: return
        h.post {
            if (appareil != null || lecteur != null || trouve) return@post
            try {
                val g = getSystemService(CameraManager::class.java)
                val id = g.cameraIdList.firstOrNull { g.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
                    ?: g.cameraIdList.first()
                t.setDefaultBufferSize(L, H)
                val vue = Surface(t)
                val r = ImageReader.newInstance(L, H, ImageFormat.YUV_420_888, 2).also { lecteur = it }
                r.setOnImageAvailableListener({ x -> x.acquireLatestImage()?.use { i ->
                    if (trouve) return@use
                    val p = i.planes[0]
                    val y = ByteArray(L * H)
                    for (k in 0 until H) { p.buffer.position(k * p.rowStride); p.buffer.get(y, k * L, L) }
                    val texte = QrCode.lire(y, L, H) ?: return@use
                    if (Invitation.lire(texte) == null) { runOnUiThread { consigne.text = "Ce QR code n'est pas celui d'OldPhoneCam.\n$CONSIGNE" }; return@use }
                    trouve = true
                    runOnUiThread { setResult(RESULT_OK, Intent().putExtra(TEXTE, texte)); finish() }
                } }, h)
                g.openCamera(id, object : CameraDevice.StateCallback() {
                    override fun onOpened(c: CameraDevice) {
                        if (lecteur !== r) { c.close(); return }
                        appareil = c
                        try {
                            c.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(vue, r.surface).map(::OutputConfiguration), { h.post(it) },
                                object : CameraCaptureSession.StateCallback() {
                                    override fun onConfigured(s: CameraCaptureSession) = try {
                                        s.setRepeatingRequest(c.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                            addTarget(vue); addTarget(r.surface)
                                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                        }.build(), null, h); Unit
                                    } catch (e: Exception) { echec(e) }
                                    override fun onConfigureFailed(s: CameraCaptureSession) = echec("configuration")
                                }))
                        } catch (e: Exception) { echec(e) }
                    }
                    override fun onDisconnected(c: CameraDevice) { c.close(); if (appareil === c) fermer() }
                    override fun onError(c: CameraDevice, code: Int) { c.close(); fermer(); echec(code) }
                }, h)
            } catch (e: Exception) { fermer(); echec(e) }
        }
    }

    private fun fermer() {
        try { appareil?.close() } catch (_: Exception) {}
        lecteur?.close()
        appareil = null; lecteur = null
    }

    companion object {
        const val TEXTE = "texte"
        private const val L = 1280
        private const val H = 720
        private const val CONSIGNE = "Visez le QR code affiché par la caméra ou par un téléphone déjà relié."
    }
}
