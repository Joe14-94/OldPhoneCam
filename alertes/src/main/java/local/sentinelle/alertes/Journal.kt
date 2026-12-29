package local.sentinelle.alertes

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.widget.ImageView
import local.sentinelle.camera.coeur.Famille
import local.sentinelle.camera.coeur.Historique
import local.sentinelle.camera.coeur.Recu
import local.sentinelle.commun.Page
import java.io.File
import java.security.KeyStore
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Historique de chaque camera, chiffre par une cle materielle d'Android qui ne sort pas de ce telephone. */
object Historiques {
    private val ouverts = HashMap<String, Historique>()

    /** Range par empreinte : relier de nouveau la meme camera garde son historique. */
    @Synchronized
    fun de(c: Context, id: String): Historique = Reglages(c, id).empreinte.take(16).let { e ->
        ouverts.getOrPut(e) { Historique(File(c.filesDir, "historique/$e"), ::sceller, ::ouvrir) }
    }

    private fun sceller(o: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.ENCRYPT_MODE, cle()); iv + doFinal(o) }

    private fun ouvrir(o: ByteArray): ByteArray? = try {
        Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.DECRYPT_MODE, cle(), GCMParameterSpec(128, o, 0, 12)); doFinal(o, 12, o.size - 12) }
    } catch (_: Exception) { null }

    @Synchronized
    private fun cle(): SecretKey {
        val m = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (m.getKey("historique", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("historique", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }
}

/** Alertes recues, par jour, avec leur photo. Rien n'est demande a la camera. */
class Journal : Activity() {
    private class Ligne(val camera: String, val nom: String, val recu: Recu)

    private lateinit var page: Page
    private val fil = Executors.newSingleThreadExecutor()
    private var famille = Famille.TOUT
    private var camera: String? = null
    private var montrees = LOT
    private var toutes = emptyList<Ligne>()
    /** Change a chaque dessin : une photo en retard ne se pose pas sur une autre page. */
    private var dessin = 0

    override fun onCreate(etat: Bundle?) {
        super.onCreate(etat)
        page = Page(this)
        famille = Famille.entries.getOrElse(etat?.getInt("famille") ?: 0) { Famille.TOUT }
        camera = etat?.getString("camera")
        montrees = etat?.getInt("montrees") ?: LOT
    }

    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putInt("famille", famille.ordinal); o.putString("camera", camera); o.putInt("montrees", montrees) }
    override fun onStart() { super.onStart(); lire() }
    override fun onDestroy() { fil.shutdownNow(); super.onDestroy() }

    private fun lire() = fil.execute {
        val l = Cameras.liste(this).flatMap { id ->
            val nom = Reglages(this, id).nom
            Historiques.de(this, id).run { try { purger() } catch (_: Exception) {}; liste().map { Ligne(id, nom, it) } }
        }.sortedByDescending { it.recu.heure }
        runOnUiThread { if (!isDestroyed) { toutes = l; dessiner() } }
    }

    private fun dessiner() {
        val n = ++dessin
        val connues = Cameras.liste(this)
        if (camera !in connues) camera = null
        val vues = toutes.filter { (camera == null || it.camera == camera) && famille.garde(it.recu) }
        page.vider()
        page.barre(Onglet.BARRE, Onglet.HISTORIQUE.ordinal, ::aller)
        page.entete("Historique", "Gardé ${Historique.JOURS} jours, chiffré sur ce téléphone")
        page.carte()
        page.choix("Afficher", Famille.entries.map { it.nom }, famille.ordinal) { famille = Famille.entries[it]; recommencer() }
        if (connues.size > 1) page.choix("Caméra", listOf("Toutes") + connues.map { Reglages(this, it).nom }, connues.indexOf(camera) + 1) { camera = connues.getOrNull(it - 1); recommencer() }
        if (vues.isEmpty()) page.texte(if (toutes.isEmpty()) "Aucune alerte pour le moment. Les prochaines apparaîtront ici avec leur photo." else "Aucune alerte de ce type.")

        var jour = ""
        val parJour = vues.groupBy { jour(it.recu.heure) }
        for (x in vues.take(montrees)) {
            val j = jour(x.recu.heure)
            if (j != jour) { jour = j; page.carte(j); page.texte(Famille.bilan(parJour.getValue(j).map { it.recu })) }
            val h = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(x.recu.heure))
            val illustree = Historiques.de(this, x.camera).illustree(x.recu)
            val image = page.ligne(x.recu.titre, if (connues.size > 1) "$h · ${x.nom}" else h, illustree) { ouvrir(x) }
            if (illustree) charger(x, 4) { b -> if (n == dessin) image?.setImageBitmap(b) }
        }
        if (vues.size > montrees) { page.carte(); page.second("Afficher les ${minOf(LOT, vues.size - montrees)} suivantes") { montrees += LOT; dessiner() } }

        if (toutes.isNotEmpty()) page.carte()
        if (toutes.isNotEmpty()) page.discret("Effacer l'historique", danger = true) {
            AlertDialog.Builder(this).setTitle("Effacer l'historique ?")
                .setMessage("Les alertes et leurs photos sont effacées de ce téléphone, pour toutes les caméras. Les vidéos restent sur les caméras.")
                .setPositiveButton("Effacer") { _, _ -> fil.execute { connues.forEach { Historiques.de(this, it).effacer() }; runOnUiThread { if (!isDestroyed) lire() } } }
                .setNegativeButton("Annuler", null).show()
        }
    }

    private fun aller(n: Int) {
        if (n == Onglet.HISTORIQUE.ordinal) { page.haut(); return }
        startActivity(Intent(this, Ecran::class.java).putExtra(ONGLET, n)); finish()
    }

    private fun recommencer() { montrees = LOT; page.haut(); dessiner() }

    private fun charger(x: Ligne, reduction: Int, poser: (android.graphics.Bitmap) -> Unit) = fil.execute {
        val o = Historiques.de(this, x.camera).photo(x.recu) ?: return@execute
        val taille = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(o, 0, o.size, it) }
        if (taille.outWidth !in 1..4096 || taille.outHeight !in 1..4096) return@execute
        val b = BitmapFactory.decodeByteArray(o, 0, o.size, BitmapFactory.Options().apply { inSampleSize = reduction }) ?: return@execute
        runOnUiThread { if (!isDestroyed) poser(b) }
    }

    /** Photo en grand, sans joindre la camera. La video, elle, est sur la camera. */
    private fun ouvrir(x: Ligne) {
        val quand = DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.MEDIUM).format(Date(x.recu.heure))
        val video = Ecoute.ALERTE.matches(x.recu.ouverture) && x.recu.clip.isNotEmpty()
        val image = ImageView(this).apply { adjustViewBounds = true; contentDescription = "Photo de l'alerte : ${x.recu.titre}" }
        val d = AlertDialog.Builder(this).setTitle(x.recu.titre).setMessage("$quand\n${x.nom}").setNegativeButton("Fermer", null)
        if (video) d.setPositiveButton("Voir la vidéo") { _, _ ->
            startActivity(Intent(this, Vue::class.java).putExtra(Vue.CAMERA, x.camera).putExtra(Vue.RUBRIQUE, x.recu.ouverture))
        }
        if (Historiques.de(this, x.camera).illustree(x.recu)) { d.setView(image); charger(x, 1) { image.setImageBitmap(it) } }
        d.show()
    }

    private fun jour(t: Long): String {
        fun cle(c: Calendar) = c.get(Calendar.YEAR) * 1000 + c.get(Calendar.DAY_OF_YEAR)
        val c = Calendar.getInstance(); val auj = cle(c); c.add(Calendar.DAY_OF_YEAR, -1); val hier = cle(c)
        return when (cle(Calendar.getInstance().apply { timeInMillis = t })) {
            auj -> "Aujourd'hui"; hier -> "Hier"
            else -> DateFormat.getDateInstance(DateFormat.FULL).format(Date(t)).replaceFirstChar { it.uppercase() }
        }
    }

    companion object { private const val LOT = 40 }
}
