package local.sentinelle.camera.coeur

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Une alerte recue. [instance] et [numero] la designent sur la camera ; [clip] est la video, ou un texte vide. */
data class Recu(val heure: Long, val type: String, val objet: String, val sorte: String, val instance: String, val numero: Long, val clip: String) {
    /** La meme alerte peut etre renvoyee apres un redemarrage de la camera, sous une autre instance. */
    val cle get() = "$heure-$numero"
    val titre get() = titre(type, objet, sorte) ?: Avis.titre(type, clip) ?: "Alerte"
    /** Page de la camera qui montre cette alerte. */
    val ouverture get() = if (type != Alertes.MOUVEMENT && type != Alertes.BRUIT) "direct"
        else "alerte/$instance/$numero/$heure/${sorte.ifEmpty { objet }.ifEmpty { type }}/$clip"

    internal fun ligne() = "$heure $type $objet $sorte $instance $numero $clip"

    companion object {
        private val MOT = Regex("[a-z]{0,20}")
        private val INSTANCE = Regex("[0-9a-f]{0,32}")
        private val CLIP = Regex("[0-9a-z-]{0,60}")

        /** Null si la camera envoie autre chose que ce qui est attendu. */
        fun creer(heure: Long, type: String, objet: String, sorte: String, instance: String, numero: Long, clip: String): Recu? =
            if (heure <= 0 || numero < 0 || type.isEmpty() || listOf(type, objet, sorte).any { !MOT.matches(it) } || !INSTANCE.matches(instance) || !CLIP.matches(clip)) null
            else Recu(heure, type, objet, sorte, instance, numero, clip)

        internal fun lire(l: String): Recu? {
            val m = l.split(' ')
            if (m.size != 7) return null
            return creer(m[0].toLongOrNull() ?: return null, m[1], m[2], m[3], m[4], m[5].toLongOrNull() ?: return null, m[6])
        }

        /** Null pour un type inconnu, envoye par une camera plus recente. */
        fun titre(type: String, objet: String, sorte: String): String? = when (type) {
            Alertes.MOUVEMENT -> when (objet) {
                "personne" -> "Personne détectée"
                "vehicule" -> when (sorte) {
                    "voiture" -> "Voiture détectée"
                    "camion" -> "Camion détecté"
                    "moto" -> "Moto détectée"
                    "bus" -> "Bus détecté"
                    "velo" -> "Vélo détecté"
                    else -> "Véhicule détecté"
                }
                else -> "Mouvement détecté"
            }
            Alertes.BRUIT -> "Bruit détecté"
            Alertes.PANNE -> "La caméra est en panne"
            Alertes.DEBRANCHE -> "Alimentation de la caméra coupée"
            Alertes.REBRANCHE -> "Alimentation de la caméra rétablie"
            Alertes.BATTERIE -> "Batterie de la caméra faible"
            Alertes.CRITIQUE -> "Batterie de la caméra presque vide"
            Alertes.MASQUEE -> "Caméra masquée, déplacée ou sans lumière"
            Alertes.STOCKAGE -> "Une vidéo n'a pas pu être enregistrée"
            Alertes.PLACE -> "La caméra n'a presque plus de place"
            Alertes.CHALEUR -> "La caméra chauffe trop : mettez-la à l'ombre"
            Alertes.ARME -> "Surveillance activée"
            Alertes.DESARME -> "Surveillance désactivée"
            else -> null
        }
    }
}

/** Notifications que ce telephone cree lui-meme : la camera ne les a pas envoyees, souvent parce qu'elle est injoignable. */
object Avis {
    const val SILENCE = "silence"
    const val RETOUR = "retour"
    const val REFUS = "refus"
    const val NOUVELLE = "nouvelle"
    const val RESTE = "restemaj"
    const val PRETE = "majprete"
    const val REFUSEE = "majrefusee"
    const val FAITE = "majfaite"
    /** Retour apres une mise a jour, avec la duree de la coupure. */
    const val REVENUE = "revenue"
    private val VERSIONS = setOf(NOUVELLE, RESTE, PRETE, REFUSEE, FAITE, REVENUE)

    fun deVersion(type: String) = type in VERSIONS

    /** [version] : par exemple « 0.30.0 », ou un texte vide. */
    fun creer(type: String, heure: Long, version: String = ""): Recu? = Recu.creer(heure, type, "", "", "", 0, version.replace('.', '-'))

    internal fun titre(type: String, version: String): String? {
        val v = version.replace('-', '.')
        return when (type) {
            SILENCE -> "La caméra ne répond plus"
            RETOUR -> "La caméra répond de nouveau"
            REFUS -> "Ce téléphone n'est plus relié à la caméra"
            NOUVELLE -> "OldPhoneCam $v est disponible"
            RESTE -> "Il reste Alertes à mettre à jour"
            PRETE -> "Mise à jour prête"
            REFUSEE -> "Mise à jour refusée"
            REVENUE -> Retour.titre(version) ?: "Liaison rétablie après une mise à jour"
            FAITE -> "Alertes est à jour" + if (v.isEmpty()) "" else ", version $v"
            else -> null
        }
    }
}

/** Tri de l'historique. */
enum class Famille(val nom: String) {
    TOUT("Tout"), PERSONNE("Personnes"), VEHICULE("Véhicules"), MOUVEMENT("Autres mouvements"), BRUIT("Bruits"), ETAT("État de la caméra"), VERSIONS("Mises à jour");
    fun garde(r: Recu) = this == TOUT || this == de(r)

    companion object {
        fun de(r: Recu) = when {
            r.type == Alertes.BRUIT -> BRUIT
            Avis.deVersion(r.type) -> VERSIONS
            r.type != Alertes.MOUVEMENT -> ETAT
            r.objet == "personne" -> PERSONNE
            r.objet == "vehicule" -> VEHICULE
            else -> MOUVEMENT
        }

        /** Exemple : « 2 personnes, 1 véhicule, 4 bruits ». */
        fun bilan(l: List<Recu>): String {
            fun n(f: Famille, un: String, plusieurs: String) = l.count { de(it) == f }.let { if (it == 0) null else "$it ${if (it == 1) un else plusieurs}" }
            return listOfNotNull(n(PERSONNE, "personne", "personnes"), n(VEHICULE, "véhicule", "véhicules"), n(MOUVEMENT, "autre mouvement", "autres mouvements"),
                n(BRUIT, "bruit", "bruits"), n(ETAT, "message sur la caméra", "messages sur la caméra"), n(VERSIONS, "message sur les mises à jour", "messages sur les mises à jour")).joinToString(", ")
        }
    }
}

/**
 * Alertes recues d'une camera, avec leurs photos, gardees sur le telephone qui les recoit : elles restent lisibles sans joindre la camera.
 * Tout est chiffre avant d'etre ecrit. [ouvrir] rend null si le contenu est illisible.
 */
class Historique(private val dossier: File, private val sceller: (ByteArray) -> ByteArray, private val ouvrir: (ByteArray) -> ByteArray?,
                 private val maintenant: () -> Long = System::currentTimeMillis) {
    private val index = File(dossier, "index")
    private var memoire: List<Recu>? = null

    /** De la plus recente a la plus ancienne. */
    @Synchronized
    fun liste(): List<Recu> = memoire ?: (try { if (index.isFile) ouvrir(index.readBytes()) else null } catch (_: Exception) { null })
        ?.let { String(it).split('\n').mapNotNull(Recu::lire) }.orEmpty().also { memoire = it }

    /** Alertes deja connues ignorees. */
    @Synchronized
    fun ajouter(nouvelles: List<Recu>) {
        val l = liste()
        val connues = l.mapTo(HashSet()) { it.cle }
        val ajout = nouvelles.filter { connues.add(it.cle) }
        if (ajout.isEmpty()) return
        garder((l + ajout).sortedWith(compareByDescending<Recu> { it.heure }.thenByDescending { it.numero }))
    }

    @Synchronized
    fun illustrer(r: Recu, photo: ByteArray) {
        if (photo.size > PHOTO_MAX || liste().none { it.cle == r.cle }) return
        ecrire(fichier(r), sceller(photo))
    }

    fun photo(r: Recu): ByteArray? = try { fichier(r).takeIf { it.isFile }?.let { ouvrir(it.readBytes()) } } catch (_: Exception) { null }
    fun illustree(r: Recu) = fichier(r).isFile

    /** Retire ce qui depasse la duree ou le nombre. */
    @Synchronized
    fun purger() { val l = liste(); if (gardees(l).size != l.size) garder(l) }

    @Synchronized
    fun effacer() { memoire = emptyList(); dossier.deleteRecursively() }

    private fun gardees(l: List<Recu>) = l.filter { maintenant() - it.heure < DUREE }.take(NOMBRE)

    private fun garder(l: List<Recu>) {
        val g = gardees(l)
        dossier.mkdirs()
        ecrire(index, sceller(g.joinToString("\n") { it.ligne() }.toByteArray()))
        memoire = g
        val utiles = g.mapTo(HashSet()) { "${it.cle}.photo" }
        dossier.listFiles()?.forEach { if (it.name != index.name && it.name !in utiles) it.delete() }
    }

    private fun fichier(r: Recu) = File(dossier, "${r.cle}.photo")

    private fun ecrire(f: File, o: ByteArray) {
        val tmp = File(f.path + ".tmp")
        try {
            FileOutputStream(tmp).use { it.write(o); it.fd.sync() }
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: Exception) { tmp.delete(); throw e }
    }

    companion object {
        const val JOURS = 30
        private const val DUREE = JOURS * 86_400_000L
        /** Par camera : au plus une centaine de megaoctets, en general bien moins. */
        const val NOMBRE = 500
        private const val PHOTO_MAX = 1_000_000
    }
}
