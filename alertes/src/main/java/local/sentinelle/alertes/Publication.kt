package local.sentinelle.alertes

import android.content.Context
import android.content.Intent
import local.sentinelle.camera.coeur.Avis
import local.sentinelle.camera.coeur.Coffre
import local.sentinelle.camera.coeur.Versions
import local.sentinelle.camera.coeur.hex
import local.sentinelle.commun.Installation
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Versions publiees sur GitHub. Ce telephone les cherche une fois par jour, sans rien envoyer sur la camera ni sur lui.
 * La camera est mise a jour en premier : elle contient la version d'Alertes qui va avec, et la lui transmet ensuite.
 */
class Publication(val nom: String, private val url: String, private val sha256: String, val taille: Int,
                  /** Journal des versions, la plus recente en premier, ou un texte vide. */
                  private val journal: String) {
    /** Ce que cette version change pour quelqu'un qui a la version [installee]. */
    fun nouveautes(installee: String) = Versions.nouveautes(journal, installee, nom)

    private val texte get() = "$nom $url $sha256 $taille"

    fun telecharger(avance: (Long) -> Unit): ByteArray {
        val c = ouvrir(url)
        try {
            if (c.responseCode != 200) throw IOException("réponse ${c.responseCode}")
            val o = ByteArray(taille)
            Chantier.recevoir(c.inputStream, o, avance)
            if (Coffre.sha256(o).hex() != sha256) throw IOException("fichier altéré")
            return o
        } finally { c.disconnect() }
    }

    /** L'application Alertes de cette version : celle de la camera la contient. */
    fun alertes(avance: (Long) -> Unit): ByteArray {
        java.util.zip.ZipInputStream(telecharger(avance).inputStream()).use { z ->
            while (true) { val e = z.nextEntry ?: break; if (e.name == "assets/alertes.apk") return z.readBytes() }
        }
        throw IOException("Alertes est absente de cette version")
    }

    companion object {
        /** Toujours la derniere version publiee. */
        const val ALERTES = "https://github.com/Joe14-94/OldPhoneCam/releases/latest/download/oldphonecam-alertes.apk"
        private const val API = "https://api.github.com/repos/Joe14-94/OldPhoneCam/releases/latest"
        private const val FICHIERS = "https://github.com/Joe14-94/OldPhoneCam/releases/download/"
        private const val CAMERA = "oldphonecam-camera.apk"
        private const val JOUR = 86_400_000L

        private fun ouvrir(u: String) = (URL(u).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 60_000; useCaches = false
            setRequestProperty("User-Agent", "OldPhoneCam")
        }

        /** Version connue et plus recente que celle-ci, ou null. */
        fun connue(c: Context) = derniere(c)?.takeIf { Versions.plusRecente(it.nom, Installation.nom(c)) }

        /** Derniere version publiee, meme si Alertes l'a deja : une camera peut etre en retard. */
        fun derniere(c: Context): Publication? {
            val m = Commun(c).publiee?.split(' ') ?: return null
            if (m.size != 4) return null
            return Publication(m[0], m[1], m[2], m[3].toInt(), Commun(c).journal)
        }

        /** Interroge GitHub. Null si rien n'est publie, ou si la version publiee est incomplete. */
        private fun lire(): Publication? {
            val h = ouvrir(API)
            try {
                h.setRequestProperty("Accept", "application/vnd.github+json")
                if (h.responseCode == 404) return null
                if (h.responseCode != 200) throw IOException("réponse ${h.responseCode}")
                val j = JSONObject(h.inputStream.bufferedReader().use { it.readText() })
                val a = j.getJSONArray("assets")
                val f = (0 until a.length()).map(a::getJSONObject).firstOrNull { it.getString("name") == CAMERA } ?: return null
                val url = f.getString("browser_download_url")
                val sha = f.optString("digest").removePrefix("sha256:")
                val taille = f.getInt("size")
                val nom = j.getString("tag_name").removePrefix("v")
                if (!url.startsWith(FICHIERS) || ' ' in url || ' ' in nom || !Regex("[0-9a-f]{64}").matches(sha) || taille !in 1..30_000_000) return null
                return Publication(nom, url, sha, taille, journal(nom) ?: "## $nom\n${j.optString("body")}")
            } finally { h.disconnect() }
        }

        /** Changements de chaque version. Null s'il est illisible : le texte de la publication le remplace. */
        private fun journal(nom: String): String? = try {
            val h = ouvrir("https://api.github.com/repos/Joe14-94/OldPhoneCam/contents/NOUVEAUTES.md?ref=v" + java.net.URLEncoder.encode(nom, "UTF-8"))
            try {
                h.setRequestProperty("Accept", "application/vnd.github.raw+json")
                if (h.responseCode != 200) null else h.inputStream.bufferedReader().use { r ->
                    val t = CharArray(Versions.JOURNAL_MAX); var n = 0
                    while (n < t.size) { val k = r.read(t, n, t.size - n); if (k < 0) break; n += k }
                    String(t, 0, n)
                }
            } finally { h.disconnect() }
        } catch (_: IOException) { null }

        /** Garde la version trouvee. A appeler hors du fil d'affichage. */
        @Synchronized
        fun chercher(c: Context): Publication? {
            val r = Commun(c)
            lire().let { r.publiee = it?.texte; r.journal = it?.journal ?: "" }
            r.chercheeLe = System.currentTimeMillis()
            return connue(c)
        }

        /** Une fois par jour au plus : previent une seule fois de chaque version. */
        @Synchronized
        fun surveiller(c: Context) {
            val r = Commun(c)
            if (!r.versions || System.currentTimeMillis() - r.chercheeLe in 0 until JOUR) return
            val p = chercher(c) ?: return
            if (r.annoncee == p.nom) return
            r.annoncee = p.nom
            Installation.avertir(c, Avis.NOUVELLE, "OldPhoneCam ${p.nom} est disponible", "Touchez, puis « Mettre à jour » : d'abord la caméra, puis Alertes sur ce téléphone.", Intent(c, Ecran::class.java), p.nom)
        }
    }
}
