package local.sentinelle.camera

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import local.sentinelle.camera.coeur.Coin
import local.sentinelle.camera.coeur.Fraction
import local.sentinelle.camera.coeur.Horodatage
import local.sentinelle.camera.coeur.Taille
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Recoit les images de la camera, y inscrit la date et l'heure, puis les donne a l'encodeur. Son propre fil evite tout blocage mutuel. */
class Incrustation(private val sortie: Surface, private val l: Int, private val h: Int, private val coin: () -> Coin,
                   private val angle: () -> Int, private val masques: List<Fraction>, private val source: Taille, private val fenetre: Fraction,
                   private val visible: () -> Boolean, private val panne: () -> Unit) {
    private val fil = HandlerThread("incrustation").apply { start() }
    private val main = Handler(fil.looper)
    private var ecran: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var contexte: EGLContext = EGL14.EGL_NO_CONTEXT
    private var cible: EGLSurface = EGL14.EGL_NO_SURFACE
    private var texture: SurfaceTexture? = null
    private var programmeImage = 0
    private var programmeTexte = 0
    private var programmeMasque = 0
    private var lieuMilieu = 0
    private var lieuPas = 0
    private val sommetsMasques by lazy { masques.map { tampon(floatArrayOf(2 * it.x - 1, 1 - 2 * it.y, 2 * (it.x + it.l) - 1, 1 - 2 * it.y, 2 * it.x - 1, 1 - 2 * (it.y + it.h), 2 * (it.x + it.l) - 1, 1 - 2 * (it.y + it.h))) } }
    /** Partie de l'image recue a garder : tout, ou le cadre choisi si le telephone ne sait pas cadrer lui-meme. */
    private val decoupe = tampon(floatArrayOf(fenetre.x, fenetre.y, fenetre.x + fenetre.l, fenetre.y, fenetre.x, fenetre.y + fenetre.h, fenetre.x + fenetre.l, fenetre.y + fenetre.h))
    private val textures = IntArray(2)
    private var ferme = false

    private val dessin = Bitmap.createBitmap(L_TEXTE, H_TEXTE, Bitmap.Config.ARGB_8888)
    private val toile = Canvas(dessin)
    private val encre = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 34f; typeface = Typeface.MONOSPACE; textAlign = Paint.Align.CENTER }
    private val format = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.ROOT)
    private var seconde = -1L

    /** Surface a donner a la camera. */
    lateinit var entree: Surface; private set

    init {
        var echec: Throwable? = null
        val fini = CountDownLatch(1)
        main.post { try { preparer() } catch (e: Throwable) { echec = e } finally { fini.countDown() } }
        if (!fini.await(5, TimeUnit.SECONDS)) echec = IllegalStateException("OpenGL ne repond pas")
        echec?.let { fermer(); throw IllegalStateException(it) }
    }

    private fun preparer() {
        ecran = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        check(EGL14.eglInitialize(ecran, v, 0, v, 1)) { "EGL" }
        val configs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        check(EGL14.eglChooseConfig(ecran, intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGLExt.EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE), 0, configs, 0, 1, n, 0) && n[0] > 0) { "config EGL" }
        contexte = EGL14.eglCreateContext(ecran, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        cible = EGL14.eglCreateWindowSurface(ecran, configs[0], sortie, intArrayOf(EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(ecran, cible, cible, contexte)) { "contexte EGL" }
        programmeImage = programme("#extension GL_OES_EGL_image_external : require\n", "samplerExternalOES")
        programmeTexte = programme("", "sampler2D")
        if (masques.isNotEmpty()) {
            // Une seule couleur par case : la moyenne de seize points.
            programmeMasque = programme("#extension GL_OES_EGL_image_external : require\n", "samplerExternalOES", "uniform vec2 milieu; uniform vec2 pas; ",
                "vec4 c = vec4(0.0); for (int i = 0; i < 4; i++) for (int j = 0; j < 4; j++) c += texture2D(s, milieu + pas * (vec2(float(i), float(j)) - 1.5)); gl_FragColor = vec4(c.rgb / 16.0, 1.0);")
            lieuMilieu = GLES20.glGetUniformLocation(programmeMasque, "milieu")
            lieuPas = GLES20.glGetUniformLocation(programmeMasque, "pas")
        }
        GLES20.glGenTextures(2, textures, 0)
        for ((k, type) in listOf(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_2D).withIndex()) {
            GLES20.glBindTexture(type, textures[k])
            GLES20.glTexParameteri(type, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(type, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(type, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(type, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, dessin, 0)
        texture = SurfaceTexture(textures[0]).apply {
            setDefaultBufferSize(source.l, source.h)
            setOnFrameAvailableListener({ if (!ferme) try { image(it) } catch (e: Exception) { ferme = true; panne() } }, main)
        }
        entree = Surface(texture)
        check(GLES20.glGetError() == GLES20.GL_NO_ERROR) { "OpenGL" }
    }

    private fun programme(entete: String, type: String, reglages: String = "", couleur: String = "gl_FragColor = texture2D(s, v);"): Int {
        fun partie(genre: Int, source: String) = GLES20.glCreateShader(genre).also {
            GLES20.glShaderSource(it, source); GLES20.glCompileShader(it)
            val ok = IntArray(1); GLES20.glGetShaderiv(it, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { GLES20.glGetShaderInfoLog(it) }
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, partie(GLES20.GL_VERTEX_SHADER,
            "attribute vec2 p; attribute vec2 t; varying vec2 v; void main() { gl_Position = vec4(p, 0.0, 1.0); v = t; }"))
        GLES20.glAttachShader(p, partie(GLES20.GL_FRAGMENT_SHADER,
            entete + "precision mediump float; varying vec2 v; uniform $type s; ${reglages}void main() { $couleur }"))
        GLES20.glBindAttribLocation(p, 0, "p"); GLES20.glBindAttribLocation(p, 1, "t")
        GLES20.glLinkProgram(p)
        val ok = IntArray(1); GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "programme OpenGL" }
        return p
    }

    private fun image(t: SurfaceTexture) {
        t.updateTexImage()
        // Cadre pas encore confirme par la camera : les masques pourraient etre a cote.
        if (!visible()) return
        // La rotation demandee par la camera est ignoree expres : comme avant, c'est le fichier MP4 qui la porte.
        dessiner(programmeImage, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textures[0], PLEIN, decoupe)
        masques.forEachIndexed { i, m ->
            GLES20.glUseProgram(programmeMasque)
            GLES20.glUniform2f(lieuMilieu, fenetre.x + (m.x + m.l / 2) * fenetre.l, fenetre.y + (m.y + m.h / 2) * fenetre.h)
            GLES20.glUniform2f(lieuPas, m.l * fenetre.l / 4, m.h * fenetre.h / 4)
            dessiner(programmeMasque, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textures[0], sommetsMasques[i])
        }
        val s = System.currentTimeMillis() / 1000
        if (s != seconde) {
            seconde = s
            toile.drawColor(0x99000000.toInt(), PorterDuff.Mode.SRC)
            toile.drawText(format.format(Date()), L_TEXTE / 2f, 34f, encre)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[1])
            GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, dessin)
        }
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        dessiner(programmeTexte, GLES20.GL_TEXTURE_2D, textures[1], tampon(Horodatage.sommets(coin(), angle(), l, h, L_TEXTE, H_TEXTE, 12)))
        GLES20.glDisable(GLES20.GL_BLEND)
        EGLExt.eglPresentationTimeANDROID(ecran, cible, t.timestamp)
        check(EGL14.eglSwapBuffers(ecran, cible)) { "encodeur ferme" }
    }

    private fun dessiner(programme: Int, type: Int, texture: Int, sommets: java.nio.FloatBuffer, points: java.nio.FloatBuffer = COORDONNEES) {
        GLES20.glViewport(0, 0, l, h)
        GLES20.glUseProgram(programme)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(type, texture)
        GLES20.glEnableVertexAttribArray(0); GLES20.glEnableVertexAttribArray(1)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, sommets)
        GLES20.glVertexAttribPointer(1, 2, GLES20.GL_FLOAT, false, 0, points)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    /** A appeler apres la fermeture de la camera et avant celle de l'encodeur. */
    fun fermer() {
        val fini = CountDownLatch(1)
        main.post {
            ferme = true
            try {
                texture?.setOnFrameAvailableListener(null); if (::entree.isInitialized) entree.release(); texture?.release()
                if (ecran != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglMakeCurrent(ecran, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    if (cible != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(ecran, cible)
                    if (contexte != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(ecran, contexte)
                    EGL14.eglReleaseThread()
                }
            } catch (_: Exception) {} finally { fini.countDown() }
        }
        fil.quitSafely()
        fini.await(2, TimeUnit.SECONDS)
    }

    companion object {
        private const val L_TEXTE = 416
        private const val H_TEXTE = 46
        private fun tampon(f: FloatArray) = ByteBuffer.allocateDirect(f.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(f); position(0) }
        /** Haut-gauche, haut-droite, bas-gauche, bas-droite ; la premiere ligne d'une image est en haut. */
        private val PLEIN = tampon(floatArrayOf(-1f, 1f, 1f, 1f, -1f, -1f, 1f, -1f))
        private val COORDONNEES = tampon(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))
    }
}
