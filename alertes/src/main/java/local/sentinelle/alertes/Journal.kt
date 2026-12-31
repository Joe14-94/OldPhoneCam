package local.sentinelle.alertes

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import android.widget.ImageView
import local.sentinelle.camera.coeur.Activite
import local.sentinelle.camera.coeur.Avis
import local.sentinelle.camera.coeur.Famille
import local.sentinelle.camera.coeur.Historique
import local.sentinelle.camera.coeur.Recu
import local.sentinelle.commun.Installation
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
import kotlin.concurrent.thread

/** Historique de chaque camera, chiffre par une cle materielle d'Android qui ne sort pas de ce telephone. */
object Historiques {
    private val ouverts = HashMap<String, Historique>()

    /** Range par empreinte : relier de nouveau la meme camera garde son historique. */
    @Synchronized
    fun de(c: Context, id: String): Historique = Reglages(c, id).empreinte.take(16).let { e ->
        ouverts.getOrPut(e) { Historique(File(c.filesDir, "historique/$e"), ::sceller, ::ouvrir) }
    }

    /** Notifications qui ne viennent d'aucune camera : nouvelles versions et mises a jour. */
    @Synchronized
    fun application(c: Context): Historique = ouverts.getOrPut("application") { Historique(File(c.filesDir, "historique/application"), ::sceller, ::ouvrir) }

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

/** Garde aussi les notifications de mise a jour, d'ou qu'elles partent. */
class Application : android.app.Application() {
    override fun onCreate() {
        super.onCreate()
        Installation.noter = { c, type, version ->
            try { Avis.creer(type, System.currentTimeMillis(), version)?.let { Historiques.application(c).ajouter(listOf(it)) } } catch (e: Exception) { Log.w("Journal", "Historique non ecrit", e) }
        }
    }
}

/** Alertes recues, avec leur photo, gardees sur ce telephone. Et activite de chaque camera, demandee a la camera a chaque ouverture. */
class Journal : Activity() {
    private class Ligne(/** Null pour l'application elle-meme. */ val camera: String?, val nom: String, val recu: Recu)

    private lateinit var page: Page
    private val fil = Executors.newSingleThreadExecutor()
    private var famille = Famille.TOUT
    private var camera: String? = null
    private var montrees = LOT
    private var toutes = emptyList<Ligne>()
    private var activite = false
    private var tri = Activite.Tri.TOUT
    /** Journal recu de chaque camera, garde en memoire tant que l'ecran est ouvert. */
    private val journaux = HashMap<String, Recus>()
    private val enCours = HashSet<String>()

    private class Recus(val lignes: List<Activite>, val moi: String?, /** Ce qui a empeche la derniere lecture, ou null. */ val souci: String?)
    /** Change a chaque dessin : une photo en retard ne se pose pas sur une autre page. */
    private var dessin = 0

    override fun onCreate(etat: Bundle?) {
        super.onCreate(etat)
        page = Page(this)
        famille = Famille.entries.getOrElse(etat?.getInt("famille") ?: 0) { Famille.TOUT }
        val voulue = if (etat == null) intent.getStringExtra(ACTIVITE) else null
        camera = etat?.getString("camera") ?: voulue
        montrees = etat?.getInt("montrees") ?: LOT
        activite = etat?.getBoolean("activite") ?: (voulue != null)
        tri = Activite.Tri.entries.getOrElse(etat?.getInt("tri") ?: 0) { Activite.Tri.TOUT }
    }

    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putInt("famille", famille.ordinal); o.putString("camera", camera); o.putInt("montrees", montrees); o.putBoolean("activite", activite); o.putInt("tri", tri.ordinal) }
    override fun onStart() { super.onStart(); lire(); if (activite) demander() }
    override fun onDestroy() { fil.shutdownNow(); super.onDestroy() }

    private fun lire() = fil.execute {
        fun lignes(h: Historique, id: String?, nom: String): List<Ligne> { try { h.purger() } catch (_: Exception) {}; return h.liste().map { Ligne(id, nom, it) } }
        val l = (Cameras.liste(this).flatMap { lignes(Historiques.de(this, it), it, Reglages(this, it).nom) } + lignes(Historiques.application(this), null, "Alertes")).sortedByDescending { it.recu.heure }
        runOnUiThread { if (!isDestroyed) { toutes = l; dessiner() } }
    }

    private fun dessiner() {
        val n = ++dessin
        val connues = Cameras.liste(this)
        if (camera !in connues) camera = null
        if (activite) { dessinerActivite(connues); return }
        val vues = toutes.filter { (camera == null || it.camera == camera) && famille.garde(it.recu) }
        page.vider()
        page.barre(Onglet.BARRE, Onglet.HISTORIQUE.ordinal, ::aller)
        page.entete("Historique", "Gardé ${Historique.JOURS} jours, chiffré sur ce téléphone")
        choisirVue()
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
            val illustree = x.camera != null && Historiques.de(this, x.camera).illustree(x.recu)
            val image = page.ligne(x.recu.titre, if (connues.size > 1) "$h · ${x.nom}" else h, illustree) { ouvrir(x) }
            if (illustree) charger(x, 4) { b -> if (n == dessin) image?.setImageBitmap(b) }
        }
        if (vues.size > montrees) { page.carte(); page.second("Afficher les ${minOf(LOT, vues.size - montrees)} suivantes") { montrees += LOT; dessiner() } }

        if (toutes.isNotEmpty()) page.carte()
        if (toutes.isNotEmpty()) page.discret("Effacer l'historique", danger = true) {
            AlertDialog.Builder(this).setTitle("Effacer l'historique ?")
                .setMessage("Les notifications et leurs photos sont effacées de ce téléphone, pour toutes les caméras. Les vidéos restent sur les caméras.")
                .setPositiveButton("Effacer") { _, _ -> fil.execute { connues.forEach { Historiques.de(this, it).effacer() }; Historiques.application(this).effacer(); runOnUiThread { if (!isDestroyed) lire() } } }
                .setNegativeButton("Annuler", null).show()
        }
    }

    private fun choisirVue() = page.vues(listOf("Alertes", "Accès et activité"), if (activite) 1 else 0) { activite = it == 1; if (activite) demander(); recommencer() }

    /** Une camera lente ou injoignable ne retarde pas les autres. */
    private fun demander() {
        for (id in Cameras.liste(this)) {
            if (!enCours.add(id)) continue
            val ancien = journaux[id]
            thread(name = "activite", isDaemon = true) {
                val avant = ancien?.lignes ?: emptyList()
                val r = try {
                    val jeton = Reglages(this, id).acces()?.first
                    val l = jeton?.let { Liaison(Route.de(this, id).adresse(), Reglages(this, id).empreinte).activite(it) }
                    if (l == null) Recus(emptyList(), null, "Ouvrez cette caméra une fois depuis l'accueil, puis revenez ici.") else Recus(l, identifiant(jeton), null)
                } catch (e: Exception) {
                    Log.w("Journal", "Activite non recue : ${e.javaClass.simpleName}")
                    Recus(avant, ancien?.moi, "Caméra injoignable." + if (avant.isEmpty()) "" else " Voici ce qu'elle avait envoyé.")
                }
                runOnUiThread { enCours.remove(id); if (!isDestroyed) { journaux[id] = r; if (activite) dessiner() } }
            }
        }
    }

    private fun dessinerActivite(connues: List<String>) {
        page.vider()
        page.barre(Onglet.BARRE, Onglet.HISTORIQUE.ordinal, ::aller)
        page.entete("Historique", "Qui ouvre vos caméras, les active ou les désactive")
        choisirVue()
        page.carte()
        page.choix("Afficher", Activite.Tri.entries.map { it.nom }, tri.ordinal) { tri = Activite.Tri.entries[it]; recommencer() }
        if (connues.size > 1) page.choix("Caméra", listOf("Toutes") + connues.map { Reglages(this, it).nom }, connues.indexOf(camera) + 1) { camera = connues.getOrNull(it - 1); recommencer() }
        page.texte("Ce journal est gardé par chaque caméra, qui doit donc être joignable. La référence est celle que donne l'appareil. Par Tor, l'adresse d'origine est inconnue.")

        val choisies = connues.filter { camera == null || it == camera }
        for (id in choisies) {
            val nom = Reglages(this, id).nom
            journaux[id]?.souci?.let { page.fort(nom, 16f); page.texte(it) }
            if (id in enCours && journaux[id] == null) page.texte("$nom : lecture en cours…")
        }
        if (choisies.any { journaux[it]?.souci != null && it !in enCours }) page.second("Réessayer") { demander(); dessiner() }

        val vues = choisies.flatMap { id -> journaux[id]?.lignes.orEmpty().filter { it.garde(tri) }.map { id to it } }.sortedByDescending { it.second.fin }
        if (vues.isEmpty() && choisies.any { journaux[it]?.souci == null && journaux[it] != null }) page.texte("Rien de ce type dans le journal.")
        var jour = ""
        val heure = DateFormat.getTimeInstance(DateFormat.SHORT)
        for ((id, x) in vues.take(montrees)) {
            val j = jour(x.fin)
            if (j != jour) { jour = j; page.carte(j) }
            page.fort(x.titre, 16f)
            val depuis = if (jour(x.debut) == j) heure.format(Date(x.debut)) else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(x.debut))
            page.texte(listOfNotNull(heure.format(Date(x.fin)), if (connues.size > 1) Reglages(this, id).nom else null, x.detail(journaux[id]?.moi), if (x.fois > 1) "${x.fois} fois depuis $depuis" else null).joinToString(" · "))
        }
        if (vues.size > montrees) { page.carte(); page.second("Afficher les ${minOf(LOT, vues.size - montrees)} suivantes") { montrees += LOT; dessiner() } }
    }

    private fun aller(n: Int) {
        if (n == Onglet.HISTORIQUE.ordinal) { page.haut(); return }
        startActivity(Intent(this, Ecran::class.java).putExtra(ONGLET, n)); finish()
    }

    private fun recommencer() { montrees = LOT; page.haut(); dessiner() }

    private fun charger(x: Ligne, reduction: Int, poser: (android.graphics.Bitmap) -> Unit) = fil.execute {
        val o = Historiques.de(this, x.camera ?: return@execute).photo(x.recu) ?: return@execute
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
        if (x.camera != null && Historiques.de(this, x.camera).illustree(x.recu)) { d.setView(image); charger(x, 1) { image.setImageBitmap(it) } }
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

    companion object {
        private const val LOT = 40
        /** Camera dont il faut montrer d'abord les acces et l'activite. */
        const val ACTIVITE = "activite"
    }
}
