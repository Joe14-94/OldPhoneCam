package local.sentinelle.camera.coeur

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile

/** Mouvements a enregistrer. */
enum class Tri(val code: String) {
    TOUT("tout"), UTILES("utiles");
    companion object {
        val DEFAUT = TOUT
        fun lire(t: String?) = entries.firstOrNull { it.code == t }
    }
}

/** Ce qui a declenche un enregistrement. */
enum class Cause(val lettre: Char) {
    PERSONNE('p'), VEHICULE('v'),
    /** Mouvement analyse : ni personne ni vehicule. */
    AUTRE('a'),
    /** Mouvement non analyse. */
    MOUVEMENT('m'), BRUIT('b'), DEMANDE('d');

    companion object {
        /** Faux seulement pour un mouvement analyse, sans personne, vehicule, bruit ni demande, ou explique par un passage hors des zones ([horsZone]) : dans le doute, la video est gardee. */
        fun aGarder(c: Set<Cause>, analyse: Boolean, tri: Tri, horsZone: Boolean = false) = tri == Tri.TOUT && !horsZone || !analyse || c.any { it != MOUVEMENT && it != AUTRE }

        /** Etiquette placee a la fin de l'identifiant du clip : elle est donc authentifiee avec la video. Les types de vehicules la terminent. */
        fun etiquette(c: Set<Cause>, analyse: Boolean, sortes: Set<Sorte> = emptySet()): String {
            val s = c.toMutableSet()
            if (PERSONNE in s || VEHICULE in s) s -= MOUVEMENT
            else if (analyse && s.remove(MOUVEMENT)) s += AUTRE
            if (s.size > 1) s -= DEMANDE
            return s.sorted().joinToString("") { it.lettre.toString() }.ifEmpty { "d" } +
                if (VEHICULE in s) sortes.sorted().joinToString("") { it.lettre.toString() } else ""
        }
    }
}

/**
 * Range les clips deja chiffres. Rotation selon l'age, puis selon la place : les mouvements sans personne ni vehicule partent d'abord.
 * Un clip archive (« identifiant.garde » a cote) n'est jamais efface tant que ce statut n'est pas retire.
 */
class Clips(
    private val dossier: File,
    private val ageMaxMs: Long = 30L * 24 * 3600 * 1000,
    octetsMax: Long = 10L * GO,
    private val archivesMax: Long = 15L * GO,
    private val libreMin: Long = 3L * GO,
    private val libre: () -> Long = { dossier.usableSpace },
    private val maintenant: () -> Long = System::currentTimeMillis,
    /** Faux tant que la date du telephone est douteuse : aucune video n'est alors effacee selon son age. */
    private val dateFiable: () -> Boolean = { true },
    /** Le telephone est presque plein, et les videos n'en sont pas la cause. */
    private val aCourt: () -> Unit = {},
) {
    class Clip(val id: String, val octets: Long, val archive: Boolean, val mini: Boolean, val traces: Boolean, val photo: Boolean = false)

    /** Place reservee aux videos non archivees. */
    @Volatile var octetsMax = octetsMax; private set

    private val serie = Coffre.aleatoire(4).hex()
    private var changements = 0L
    private var memoire: List<Clip>? = null

    /**
     * Videos enregistrees alors que l'horloge avait recule : leur nom, une date, les ferait passer pour anciennes.
     * Souche de la video, puis son rang : la souche de la plus recente d'alors, suivie d'un numero.
     */
    private val fichierRangs = File(dossier, "rangs")
    private val rangs = HashMap<String, String>().apply {
        try { if (fichierRangs.isFile) fichierRangs.readLines().map { it.split(' ') }.filter { it.size == 2 }.forEach { put(it[0], it[1]) } } catch (_: IOException) {}
    }
    private fun rang(id: String) = souche(id).let { rangs[it] ?: it }

    private fun garderRangs() {
        try {
            if (rangs.isEmpty()) { fichierRangs.delete(); return }
            val tmp = File(dossier, "rangs.tmp")
            tmp.writeText(rangs.entries.joinToString("\n") { "${it.key} ${it.value}" })
            java.nio.file.Files.move(tmp.toPath(), fichierRangs.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        } catch (_: IOException) {}
    }

    /** A appeler quand une video vient d'etre ajoutee. Deux cameras finissent rarement dans l'ordre : un petit ecart est normal. */
    private fun classer(id: String) {
        val dernier = liste().filter { it.id != id }.maxOfOrNull { rang(it.id) } ?: return
        val moi = souche(id)
        if (moi > dernier || instant(dernier) - instant(moi) < RECUL) return
        rangs[moi] = dernier.substringBefore('~') + "~%08d".format(java.util.Locale.ROOT, (dernier.substringAfter('~', "0").toIntOrNull() ?: 0) + 1)
        garderRangs()
    }

    init {
        dossier.mkdirs()
        dossier.listFiles { f -> f.name.endsWith(".tmp") }?.forEach { it.delete() }
        // Video en cours quand le telephone s'est eteint : sa derniere copie provisoire devient la video.
        val entieres = dossier.list().orEmpty().filter { it.endsWith(".vsc") }.mapTo(HashSet()) { souche(it.removeSuffix(".vsc")) }
        dossier.listFiles { f -> f.extension == PROVISOIRE }?.sortedByDescending { it.lastModified() }?.forEach { f ->
            val id = f.nameWithoutExtension
            val utile = try { Coffre.utile(f) } catch (_: Exception) { 0L }
            if (utile != null && utile > 0 && utile < f.length()) try { RandomAccessFile(f, "rw").use { it.setLength(utile) } } catch (_: Exception) {}
            if (utile == 0L || !ID.matches(id) || !entieres.add(souche(id)) || !f.renameTo(File(dossier, "$id.vsc"))) f.delete()
        }
        dossier.list().orEmpty().filter { it.endsWith(".vsc") }.mapTo(HashSet()) { souche(it.removeSuffix(".vsc")) }.let { la -> if (rangs.keys.retainAll(la)) garderRangs() }
        // Miniature ou positions sans video : coupure pendant un enregistrement ou un effacement.
        dossier.listFiles { f -> f.extension in ANNEXES && !File(dossier, f.nameWithoutExtension + ".vsc").isFile }?.forEach { it.delete() }
    }

    private fun change() { changements++; memoire = null }
    private fun marque(id: String) = File(dossier, "$id.garde")
    private fun annexe(id: String, type: String) = File(dossier, "$id.$type")
    private fun sansAnnexes(id: String) = ANNEXES.forEach { annexe(id, it).delete() }

    /** Efface une video, puis sa miniature et ses positions. */
    private fun effacer(id: String): Boolean {
        val fait = File(dossier, "$id.vsc").delete()
        if (fait) { sansAnnexes(id); if (rangs.remove(souche(id)) != null) garderRangs() }
        change()
        return fait
    }

    @Synchronized
    fun ajouter(id: String, chiffre: ByteArray, mini: ByteArray? = null, traces: ByteArray? = null, photo: ByteArray? = null) {
        try { ecrire(id, "vsc", chiffre, mini, traces, photo) } catch (e: Exception) {
            // Stockage plein : la nouvelle video prend la place des moins utiles.
            if (!liberer(chiffre.size + MARGE)) throw e
            ecrire(id, "vsc", chiffre, mini, traces, photo)
        }
        change()
        classer(id)
        purger()
    }

    /** Photo, miniature et positions d'une video, en clair. */
    class Annexes(val mini: ByteArray?, val photo: ByteArray?, val traces: String?)

    /**
     * Video ecrite au fil de l'eau. Elle n'apparait dans la liste qu'une fois finie, ou au demarrage suivant si le telephone s'est eteint.
     * A utiliser depuis un seul fil. [id] peut changer d'etiquette, pas de souche.
     */
    inner class Enregistrement(private var id: String, private val coffre: Coffre) {
        private val flux = coffre.Flux(souche(id))
        private var sortie: RandomAccessFile
        private var taille = 0L
        private var synchro = System.nanoTime()

        init {
            require(ID.matches(id))
            annexe(id, PROVISOIRE).delete()
            sortie = RandomAccessFile(annexe(id, PROVISOIRE), "rw")
            try { ecrire(flux.entete) } catch (e: Exception) { abandonner(); throw e }
        }

        private fun ecrire(o: ByteArray) {
            try { sortie.write(o) } catch (e: IOException) {
                // Stockage plein : la nouvelle video prend la place des moins utiles, et ce morceau est reecrit entier.
                if (!synchronized(this@Clips) { liberer(o.size + MARGE) }) throw e
                sortie.setLength(taille); sortie.seek(taille); sortie.write(o)
            }
            taille += o.size
        }

        fun ajouter(clair: ByteArray, instantMs: Long) {
            ecrire(flux.morceau(clair, instantMs))
            // Une coupure de courant fait perdre au plus ces dernieres secondes.
            if (System.nanoTime() - synchro > SYNCHRO_NS) { sortie.fd.sync(); synchro = System.nanoTime() }
        }

        /** Etiquette et images connues a cet instant, au cas ou le telephone s'eteindrait. */
        fun decrire(nouveau: String, a: Annexes) = synchronized(this@Clips) { renommer(nouveau); poser(a) }

        private fun renommer(nouveau: String) {
            require(ID.matches(nouveau) && souche(nouveau) == souche(id))
            if (nouveau == id) return
            // Les annexes sont chiffrees avec l'ancien nom : elles ne s'ouvriraient plus.
            sansAnnexes(id)
            fermer()
            check(annexe(id, PROVISOIRE).renameTo(annexe(nouveau, PROVISOIRE))) { "Clip non renomme" }
            id = nouveau
            sortie = RandomAccessFile(annexe(id, PROVISOIRE), "rw").apply { seek(taille) }
        }

        private fun poser(a: Annexes) {
            for ((nom, octets) in listOf(MINI to a.mini?.let { coffre.chiffrerMini(id, it) }, PHOTO to a.photo?.let { coffre.chiffrerPhoto(id, it) }, TRACES to a.traces?.let { coffre.chiffrerTraces(id, it) }))
                if (octets != null) try { annexe(id, nom).writeBytes(octets) } catch (_: Exception) { annexe(id, nom).delete() }
        }

        /** [entier] : faux si une ecriture a echoue ; la video reste lisible, signalee comme incomplete. */
        fun finir(nouveau: String, dureeMs: Long, a: Annexes, entier: Boolean = true) {
            try {
                if (entier) ecrire(flux.fin(nouveau, dureeMs)) else sortie.setLength(taille)
                sortie.fd.sync()
            } finally { fermer() }
            synchronized(this@Clips) {
                renommer(nouveau); fermer(); poser(a)
                check(annexe(id, PROVISOIRE).renameTo(annexe(id, "vsc"))) { "Clip non enregistre" }
                change()
                classer(id)
                purger()
            }
        }

        internal fun fermer() { try { sortie.close() } catch (_: Exception) {} }

        fun abandonner() {
            fermer()
            synchronized(this@Clips) { annexe(id, PROVISOIRE).delete(); sansAnnexes(id) }
        }
    }

    private fun ecrire(id: String, type: String, chiffre: ByteArray, mini: ByteArray?, traces: ByteArray?, photo: ByteArray?) {
        require(ID.matches(id))
        // La video compte plus que ses annexes : un echec ici est sans consequence.
        for ((nom, octets) in listOf(MINI to mini, TRACES to traces, PHOTO to photo))
            if (octets != null) try { annexe(id, nom).writeBytes(octets) } catch (_: Exception) { annexe(id, nom).delete() }
        val tmp = File(dossier, "$id.tmp")
        try { FileOutputStream(tmp).use { it.write(chiffre); it.fd.sync() } } catch (e: Exception) { tmp.delete(); sansAnnexes(id); throw e }
        check(tmp.renameTo(annexe(id, type))) { "Clip non enregistre" }
    }

    /** Du plus recent au plus ancien. */
    @Synchronized
    fun liste(): List<Clip> = memoire ?: run {
        val noms = dossier.list().orEmpty()
        val gardes = noms.filter { it.endsWith(".garde") }.mapTo(HashSet()) { it.removeSuffix(".garde") }
        val minis = noms.filter { it.endsWith(".mini") }.mapTo(HashSet()) { it.removeSuffix(".mini") }
        val traces = noms.filter { it.endsWith(".$TRACES") }.mapTo(HashSet()) { it.removeSuffix(".$TRACES") }
        val photos = noms.filter { it.endsWith(".$PHOTO") }.mapTo(HashSet()) { it.removeSuffix(".$PHOTO") }
        noms.filter { it.endsWith(".vsc") }.map { it.removeSuffix(".vsc") }.filter(ID::matches).sortedDescending()
            .map { Clip(it, File(dossier, "$it.vsc").length(), it in gardes, it in minis, it in traces, it in photos) }.also { memoire = it }
    }

    fun fichier(id: String): File? =
        if (ID.matches(id)) File(dossier, "$id.vsc").takeIf { it.isFile } else null

    fun miniature(id: String): File? = if (fichier(id) != null) annexe(id, MINI).takeIf { it.isFile } else null

    /** Image entiere, plus grande que la miniature. Absente des videos d'avant la version 0.17.0. */
    fun photo(id: String): File? = if (fichier(id) != null) annexe(id, PHOTO).takeIf { it.isFile } else null

    /** Ou et quand quelque chose a ete detecte. Absent des videos d'avant la version 0.16.0. */
    fun traces(id: String): File? = if (fichier(id) != null) annexe(id, TRACES).takeIf { it.isFile } else null

    @Synchronized
    fun supprimer(id: String): Boolean {
        if (fichier(id) == null || marque(id).exists()) return false
        return effacer(id)
    }

    enum class Archivage { FAIT, ABSENT, PLEIN }

    @Synchronized
    fun archiver(id: String): Archivage {
        val f = fichier(id) ?: return Archivage.ABSENT
        if (marque(id).exists()) return Archivage.FAIT
        // Des archives sans limite finiraient par empecher tout nouvel enregistrement.
        if (liste().filter { it.archive }.sumOf { it.octets } + f.length() > archivesMax) return Archivage.PLEIN
        FileOutputStream(marque(id)).use { it.fd.sync() }
        change()
        return Archivage.FAIT
    }

    @Synchronized
    fun desarchiver(id: String): Boolean {
        if (fichier(id) == null) return false
        if (marque(id).exists() && !marque(id).delete()) return false
        change()
        return true
    }

    @Synchronized
    fun purger() {
        val restants = ArrayList<Clip>()
        val sure = dateFiable()
        for (c in liste().filter { !it.archive }) {
            val date = File(dossier, "${c.id}.vsc").lastModified()
            // Date anterieure au projet : horloge pas encore reglee apres une coupure, l'age ne veut rien dire.
            if (sure && date >= DATE_MIN && maintenant() - date > ageMaxMs) effacer(c.id) else restants.add(c)
        }
        var total = restants.sumOf { it.octets }
        // Le plus recent est toujours garde. Les autres partent du moins utile au plus utile, puis du plus ancien au plus recent.
        var nombre = restants.size
        for (c in aEffacer(restants)) {
            val trop = total > octetsMax
            if (!trop && libre() >= libreMin) break
            // Autre chose remplit le telephone : effacer toutes les videos n'y changerait rien.
            if (!trop && nombre <= GARDEES) break
            if (effacer(c.id)) { total -= c.octets; nombre-- }
        }
        if (libre() < libreMin / 2) aCourt()
    }

    /** Place que les videos non archivees peuvent prendre sur ce telephone, sans entamer la reserve. */
    @Synchronized
    fun possibles(): Long = maxOf(0, liste().filter { !it.archive }.sumOf { it.octets } + libre() - libreMin)

    /** Change la place reservee aux videos. Une place plus petite efface aussitot ce qui depasse, sauf la video la plus recente. */
    @Synchronized
    fun limiter(octets: Long) { octetsMax = octets; change(); purger() }

    private fun aEffacer(l: List<Clip>) = l.sortedBy { rang(it.id) }.dropLast(1).sortedBy { interet(it.id) }

    /** Fait de la place pour une video qui n'a pas pu etre ecrite. */
    private fun liberer(octets: Long): Boolean {
        for (c in aEffacer(liste().filter { !it.archive })) {
            if (libre() >= octets) break
            effacer(c.id)
        }
        return libre() >= octets
    }

    /** [version] change a chaque ajout, suppression ou archivage : la page ne relit la liste qu'a ce moment. */
    @Synchronized
    fun resume(): String {
        val (a, o) = liste().partition { it.archive }
        return """{"version":"$serie-$changements","clips":${o.size},"octets":${o.sumOf { it.octets }},"octetsMax":$octetsMax,""" +
            """"jours":${ageMaxMs / 86_400_000},"archives":${a.size},"octetsArchives":${a.sumOf { it.octets }},"archivesMax":$archivesMax}"""
    }

    companion object {
        /** 0 : mouvement sans personne ni vehicule ; 2 : personne ou vehicule ; 1 : tout le reste, dont les videos sans etiquette. */
        fun interet(id: String): Int {
            val e = id.split('-').getOrNull(4) ?: return 1
            // Les anciennes etiquettes sont des mots entiers.
            if (e in setOf("mouvement", "bruit", "mixte", "demande")) return 1
            return if ('p' in e || 'v' in e) 2 else if (e == "a") 0 else 1
        }

        val ID = Regex("[0-9]{8}-[0-9]{6}-[0-9a-f]{4}((-arriere|-zoom|-avant)(-mouvement|-bruit|-mixte|-demande|-[pvambd]{1,6}[ocstl]{0,5})?)?")

        /** Identifiant sans etiquette : le meme pour la copie provisoire et pour la video entiere. */
        fun souche(id: String) = id.split('-').take(4).joinToString("-")
        private const val RECUL = 15 * 60_000L
        /** Date portee par une souche, sans fuseau : sert seulement a mesurer un ecart. */
        private fun instant(souche: String) = try {
            java.time.LocalDateTime.parse(souche.take(15), java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")).toEpochSecond(java.time.ZoneOffset.UTC) * 1000
        } catch (_: java.time.DateTimeException) { 0L }
        /** Places proposees dans les reglages, en Go. */
        val CHOIX = listOf(1, 2, 5, 10, 20, 30, 50, 100, 200)
        /** Videos gardees meme si autre chose remplit le telephone. */
        const val GARDEES = 20
        /** Photo, miniature et positions. */
        private const val MARGE = 1_000_000L
        private const val MINI = "mini"
        private const val TRACES = "traces"
        private const val PHOTO = "photo"
        private const val PROVISOIRE = "part"
        private const val SYNCHRO_NS = 4_000_000_000L
        private val ANNEXES = listOf(MINI, TRACES, PHOTO)
        const val GO = 1_000_000_000L
        private const val DATE_MIN = 1_767_225_600_000L // 01/01/2026
    }
}
