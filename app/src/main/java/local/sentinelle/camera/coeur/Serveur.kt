package local.sentinelle.camera.coeur

import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Capteurs utilisables : grand-angle arriere, teleobjectif arriere, avant. */
enum class Face(val code: String) {
    ARRIERE("arriere"), ZOOM("zoom"), AVANT("avant");

    companion object {
        /** Le Mi 8 refuse un troisieme capteur ouvert en meme temps (essai du 27/12/2026). */
        const val MAXIMUM = 2

        /** « arriere,zoom » ; null si la liste est vide, inconnue, repetee ou trop longue. */
        fun lireListe(t: String): List<Face>? {
            val l = t.split(',').map { c -> entries.firstOrNull { it.code == c } ?: return null }
            return l.takeIf { it.distinct().size == it.size && it.size <= MAXIMUM }?.sorted()
        }
    }
}

/** Capteur arriere vu par Android. [grossissement] : focale divisee par la largeur du capteur. */
class Capteur(val id: String, val grossissement: Float, val combine: Boolean) {
    companion object {
        /** Le teleobjectif est le capteur simple qui grossit nettement plus que le premier. */
        fun zoom(arriere: List<Capteur>): Capteur? {
            val principal = arriere.firstOrNull() ?: return null
            return arriere.drop(1).filter { !it.combine && it.grossissement > principal.grossissement * 1.3f }
                .maxByOrNull { it.grossissement }
        }
    }
}

/** Secondes enregistrees avant et apres le mouvement. « Avant » est garde en permanence en memoire vive. */
data class Durees(val avant: Int, val apres: Int) {
    companion object {
        val CHOIX = setOf(5, 10, 30, 60)
        val DEFAUT = Durees(5, 10)
        fun lire(t: String): Durees? {
            val v = t.split(',').map { it.toIntOrNull() ?: return null }
            return if (v.size == 2 && v[0] in CHOIX && v[1] in CHOIX) Durees(v[0], v[1]) else null
        }
    }
}

/** Application Alertes embarquee, proposee en telechargement. */
class Paquet(val fichier: File, val code: Long, val nom: String, val empreinte: String)

/** Ce que le serveur demande au telephone. */
interface Appareil {
    /** Vrai si la surveillance est active. */
    val surveille: Boolean
    /** Niveau de la batterie en pour cent, ou -1, et presence du cable. */
    val alimentation: Pair<Int, Boolean>
    /** Niveau d'API d'Android. Donne seulement aux telephones relies. */
    val apiAndroid: Int
    fun etatJson(): String
    fun image(face: Face): ByteArray?
    /** Video en direct pour un spectateur, ou null si cette camera ne filme pas. */
    fun direct(face: Face, son: Boolean): Direct?
    fun armer(actif: Boolean)
    fun tourner(face: Face)
    fun choisir(faces: List<Face>)
    fun enregistrer()
    fun prolonger(durees: Durees)
    /** Place reservee aux videos, en Go. */
    fun reserver(go: Int)
    fun horodater(coin: Coin)
    fun trier(tri: Tri)
    fun voir(v: Vision)
    fun ecouter(ecoute: Ecoute)
    /** Son brut 16 kHz, mono, 16 bits. */
    fun parler(pcm: ByteArray)
    fun message(nom: String): Boolean
    fun masquer(face: Face, v: Voile)
    fun delimiter(face: Face, zones: Zones)
    /** Choisit la partie filmee par cette camera. */
    fun cadrer(face: Face, c: Cadrage)
    /** Montre un moment la vue entiere, pour choisir un cadre. */
    fun viser(face: Face, actif: Boolean)
    /** Mise au point automatique ou bloquee a une distance. */
    fun focaliser(face: Face, n: Nettete)
    fun alertesEmbarquee(): Paquet?
    /** Adresse du service cache, ou null si Tor n'est pas disponible. */
    fun adresseTor(): String?
    /** Null si l'installation est lancee, sinon la raison du refus. */
    fun mettreAJour(apk: ByteArray): String?
}

/** Serveur HTTPS minimal, limite au reseau prive. Aucune donnee ne sort sans session. */
class Serveur(
    private val ecoute: ServerSocket,
    private val coffre: Coffre,
    private val clips: Clips,
    private val appareil: Appareil,
    private val sessions: Sessions = Sessions(),
    private val alertes: Alertes = Alertes(),
    private val jumelages: Jumelages = Jumelages(emptyList()) {},
    private val tor: AccesTor = AccesTor(),
    private val invitations: Invitations = Invitations(),
    private val journal: Journal = Journal(),
    private val demandeMax: Long = 30_000,
    private val page: (String) -> ByteArray?,
) {
    private val fils = ThreadPoolExecutor(1, 48, 30, TimeUnit.SECONDS, SynchronousQueue())
    @Volatile private var actif = true

    class Requete(val methode: String, val chemin: String, val entetes: Map<String, String>, val corps: ByteArray, val origine: String = "") {
        val jeton = jeton(entetes)
    }

    class Reponse(val code: Int, val type: String, val corps: ByteArray = ByteArray(0),
                  val fichier: File? = null, val entetes: List<String> = emptyList(), val debut: Long = 0,
                  /** Envoi sans fin connue, reserve aux sessions. */
                  val direct: Direct? = null)

    fun demarrer() {
        Thread({
            while (actif) {
                val s = try { ecoute.accept() } catch (e: Exception) {
                    if (actif) { Thread.sleep(200); continue } else break
                }
                if (!adressePrivee(s.inetAddress)) { fermer(s); continue }
                val a = s.inetAddress
                // Un seul appareil du reseau ne doit pas pouvoir occuper tout le serveur.
                if (ouvertes.merge(a, 1, Int::plus)!! > PAR_ADRESSE) { liberer(a); fermer(s); continue }
                accueillir(s)
                try { fils.execute { try { servir(s) } finally { reconnue(s); liberer(a) } } } catch (e: RejectedExecutionException) { reconnue(s); liberer(a); fermer(s) }
            }
        }, "serveur").start()
    }

    /** Coupe les liaisons trop lentes. */
    private val gardien = java.util.concurrent.ScheduledThreadPoolExecutor(4) { Thread(it, "gardien").apply { isDaemon = true } }.apply { removeOnCancelPolicy = true }
    private fun couper(s: Socket, delaiMs: Long) = try { gardien.schedule({ fermer(s) }, delaiMs, TimeUnit.MILLISECONDS) } catch (_: RejectedExecutionException) { null }

    /** Liaisons qui n'ont pas encore montre un jeton valable, de la plus ancienne a la plus recente. */
    private val anonymes = LinkedHashSet<Socket>()
    private fun reconnue(s: Socket) { synchronized(anonymes) { anonymes.remove(s) } }

    /** Trop de liaisons anonymes : la plus ancienne de l'appareil qui en a le plus laisse sa place. */
    private fun accueillir(s: Socket) {
        val sortante = synchronized(anonymes) {
            anonymes.add(s)
            if (anonymes.size <= ANONYMES) null
            else anonymes.groupBy { it.inetAddress }.values.maxBy { it.size }.first().also { anonymes.remove(it) }
        }
        if (sortante != null) couper(sortante, 0)
    }

    private val ouvertes = java.util.concurrent.ConcurrentHashMap<InetAddress, Int>()
    private fun liberer(a: InetAddress) { ouvertes.computeIfPresent(a) { _, n -> if (n > 1) n - 1 else null } }

    fun arreter() { actif = false; try { ecoute.close() } catch (_: Exception) {}; fils.shutdownNow(); gardien.shutdownNow() }

    private fun fermer(s: Socket) { try { s.close() } catch (_: Exception) {} }

    private fun servir(s: Socket) {
        try {
            s.soTimeout = 10_000
            s.tcpNoDelay = true
            val entree = BufferedInputStream(s.getInputStream())
            repeat(1000) {
                // Le delai de la prise ne limite que chaque octet : celui-ci limite toute la demande.
                var fin = couper(s, demandeMax)
                var envoi = false
                try {
                val r = try { lire(entree, origine(s), { envois.tryAcquire().also { envoi = it } }) { fin?.cancel(false); reconnue(s); fin = couper(s, ENVOI_MAX) } } finally { fin?.cancel(false) } ?: return
                val connue = sessions.valide(r.jeton) || jumelages.valide(r.entetes["x-alertes"])
                if (connue) reconnue(s)
                fin = couper(s, if (connue) ENVOI_MAX else ANONYME_MAX)
                try {
                    val rep = repondre(r)
                    if (rep.direct != null) { fin?.cancel(false); diffuser(s, rep.direct, r.jeton); return }
                    envoyer(s, rep, r.methode == "HEAD")
                } finally { fin?.cancel(false) }
                } finally { if (envoi) envois.release() }
            }
        } catch (_: Occupe) {
            try { envoyer(s, texte(503, "Une autre mise a jour est en cours"), false) } catch (_: Exception) {}
        } catch (_: RequeteInvalide) {
            try { envoyer(s, texte(400, "Requete invalide"), false) } catch (_: Exception) {}
        } catch (_: Exception) {
            // Client parti ou delai depasse.
        } finally { fermer(s) }
    }

    private class RequeteInvalide : Exception()
    private class Occupe : Exception()
    /** Une mise a jour tient entiere en memoire : une seule a la fois. */
    private val envois = java.util.concurrent.Semaphore(1)

    private fun ligne(e: InputStream): String? {
        val b = StringBuilder()
        while (true) {
            val c = e.read()
            if (c < 0) return if (b.isEmpty()) null else throw RequeteInvalide()
            if (c == '\n'.code) return b.toString().trimEnd('\r')
            if (b.length >= 8192) throw RequeteInvalide()
            b.append(c.toChar())
        }
    }

    /** Tor livre ses connexions sur une adresse locale a part ; leur vraie origine est inconnue par principe. */
    private fun origine(s: Socket): String {
        val a = s.inetAddress
        return when {
            s.localAddress.hostAddress == PORTE_TOR -> "tor"
            a.isLoopbackAddress -> "local"
            a.address.size == 4 && a.address[0].toInt() == 100 -> "vpn ${a.hostAddress}".replace(' ', '-')
            else -> a.hostAddress ?: ""
        }
    }

    private fun lire(e: InputStream, origine: String, reserver: () -> Boolean, grosse: () -> Unit): Requete? {
        val premiere = (ligne(e) ?: return null).split(' ')
        if (premiere.size != 3 || !premiere[1].startsWith("/")) throw RequeteInvalide()
        val entetes = HashMap<String, String>()
        while (true) {
            val l = ligne(e) ?: throw RequeteInvalide()
            if (l.isEmpty()) break
            if (entetes.size >= 60 || ':' !in l) throw RequeteInvalide()
            entetes[l.substringBefore(':').lowercase()] = l.substringAfter(':').trim()
        }
        if ("transfer-encoding" in entetes) throw RequeteInvalide()
        val taille = entetes["content-length"]?.let { it.toIntOrNull() ?: throw RequeteInvalide() } ?: 0
        // Seule une session ouverte peut envoyer un gros contenu : mise a jour ou voix.
        val grande = when (premiere[1]) { "/api/maj" -> TAILLE_MAJ; "/api/parler" -> TAILLE_VOIX; else -> 4096 }
        val limite = if (grande > 4096 && premiere[0] == "POST" && entetes["x-sentinelle"] == "1" &&
            sessions.valide(jeton(entetes)) && !sessions.consultation(sessions.identifiant(jeton(entetes)))) grande else 4096
        if (taille !in 0..limite) throw RequeteInvalide()
        if (limite > 4096) grosse()
        if (taille > TAILLE_VOIX && !reserver()) throw Occupe()
        val corps = ByteArray(taille)
        var lu = 0
        while (lu < taille) {
            val n = e.read(corps, lu, taille - lu)
            if (n < 0) throw RequeteInvalide()
            lu += n
        }
        return Requete(premiere[0], premiere[1].substringBefore('?'), entetes, corps, origine)
    }

    fun repondre(r: Requete): Reponse {
        if (r.methode == "POST") {
            // Un autre site ne peut pas ajouter cet en-tete sans autorisation du serveur.
            if (r.entetes["x-sentinelle"] != "1") return texte(403, "Refuse")
        } else if (r.methode != "GET" && r.methode != "HEAD") return texte(405, "Methode refusee")

        when (r.chemin) {
            "/" -> return fichierWeb(r, "index.html", "text/html; charset=utf-8")
            "/app.js" -> return fichierWeb(r, "app.js", "text/javascript; charset=utf-8")
            "/video.js" -> return fichierWeb(r, "video.js", "text/javascript; charset=utf-8")
            "/style.css" -> return fichierWeb(r, "style.css", "text/css; charset=utf-8")
            "/api/parametres" -> return json("""{"sel":"${coffre.sel.hex()}","iterations":${coffre.iterations}}""")
            // Sans session : il faut pouvoir installer l'application avant de se connecter. Elle ne contient aucun secret.
            "/alertes.apk" -> return appareil.alertesEmbarquee()?.let {
                Reponse(200, "application/vnd.android.package-archive", fichier = it.fichier,
                    entetes = listOf("Content-Disposition: attachment; filename=\"sentinelle-alertes-${it.nom}.apk\""))
            } ?: texte(404, "Introuvable")
            "/api/version" -> return appareil.alertesEmbarquee()?.let {
                json("""{"code":${it.code},"nom":"${it.nom}","sha256":"${it.empreinte}"}""")
            } ?: texte(404, "Introuvable")
            "/api/invite" -> return if (r.methode == "POST") accepter(r) else texte(405, "Methode refusee")
            "/api/connexion" -> return if (r.methode == "POST") connexion(r) else texte(405, "Methode refusee")
        }
        if (r.chemin.startsWith("/api/alertes/")) {
            if (!jumelages.valide(r.entetes["x-alertes"])) {
                if (r.entetes["x-alertes"] != null) noter(r, Journal.Acces.INCONNU)
                return texte(401, "Jumelage requis")
            }
            val morceaux = r.chemin.removePrefix("/api/alertes/").split('/')
            val depuis = morceaux.getOrNull(1)?.toLongOrNull()
            if (r.methode != "GET" || morceaux.size != 2 || depuis == null) return texte(404, "Introuvable")
            return json(alertes.attendre(morceaux[0], depuis, ATTENTE_ALERTES).dropLast(1) + ""","arme":${appareil.surveille},"batterie":${appareil.alimentation.first},"secteur":${appareil.alimentation.second},"android":${appareil.apiAndroid},"consultation":${sessions.consultation(jumelages.telephone(r.entetes["x-alertes"]))}}""")
        }
        if (!sessions.valide(r.jeton)) {
            if (r.jeton != null) noter(r, Journal.Acces.INCONNU)
            return texte(401, "Connexion requise")
        }

        if (r.methode == "POST") {
            // Liste de ce qui est permis, et non de ce qui est interdit : une commande ajoutee plus tard sera refusee par defaut.
            val moi = sessions.identifiant(r.jeton)
            if (sessions.consultation(moi) && r.chemin !in CONSULTATION && !(r.chemin == "/api/revoquer" && String(r.corps) == moi))
                return texte(403, "Ce telephone est en consultation")
            when (r.chemin) {
                "/api/armer" -> armer(r, true)
                "/api/desarmer" -> armer(r, false)
                "/api/tourner/arriere", "/api/tourner/zoom", "/api/tourner/avant" -> appareil.tourner(faceDe(r.chemin))
                "/api/capteurs" -> appareil.choisir(Face.lireListe(String(r.corps)) ?: return texte(400, "Requete invalide"))
                "/api/enregistrer" -> appareil.enregistrer()
                "/api/supprimer" -> {
                    val ids = String(r.corps).split('\n')
                    if (!ids.all(Clips.ID::matches)) return texte(400, "Requete invalide")
                    return json("""{"supprimes":${ids.count(clips::supprimer)}}""")
                }
                "/api/archiver", "/api/desarchiver" -> {
                    val ids = String(r.corps).split('\n')
                    if (!ids.all(Clips.ID::matches)) return texte(400, "Requete invalide")
                    if (r.chemin == "/api/desarchiver") return json("""{"faits":${ids.count(clips::desarchiver)}}""")
                    val n = ids.map(clips::archiver)
                    return json("""{"faits":${n.count { it == Clips.Archivage.FAIT }},"plein":${Clips.Archivage.PLEIN in n}}""")
                }
                "/api/vision" -> appareil.voir(Vision.lire(String(r.corps)) ?: return texte(400, "Requete invalide"))
                "/api/tri" -> appareil.trier(Tri.lire(String(r.corps)) ?: return texte(400, "Requete invalide"))
                "/api/coin" -> appareil.horodater(Coin.lire(String(r.corps)) ?: return texte(400, "Requete invalide"))
                "/api/voile/arriere", "/api/voile/zoom", "/api/voile/avant" -> appareil.masquer(
                    Face.entries.first { it.code == r.chemin.substringAfterLast('/') }, Voile.lire(String(r.corps)) ?: return texte(400, "Requete invalide"))
                "/api/cadrage/arriere", "/api/cadrage/zoom", "/api/cadrage/avant" -> appareil.cadrer(
                    faceDe(r.chemin), Cadrage.lire(String(r.corps)) ?: return texte(400, "Requete invalide"))
                "/api/viser/arriere", "/api/viser/zoom", "/api/viser/avant" -> appareil.viser(
                    faceDe(r.chemin), when (String(r.corps)) { "1" -> true; "0" -> false; else -> return texte(400, "Requete invalide") })
                "/api/nettete/arriere", "/api/nettete/zoom", "/api/nettete/avant" -> appareil.focaliser(
                    faceDe(r.chemin), Nettete.lire(String(r.corps)) ?: return texte(400, "Requete invalide"))
                "/api/zones/arriere", "/api/zones/zoom", "/api/zones/avant" -> appareil.delimiter(
                    faceDe(r.chemin),
                    Zones.lire(String(r.corps)) ?: return texte(400, "Requete invalide"))
                "/api/micro" -> appareil.ecouter(Ecoute.lire(String(r.corps)) ?: return texte(400, "Requete invalide"))
                "/api/durees" -> appareil.prolonger(Durees.lire(String(r.corps)) ?: return texte(400, "Requete invalide"))
                "/api/place" -> {
                    val go = String(r.corps).toIntOrNull()
                    if (go == null || go !in Clips.CHOIX) return texte(400, "Requete invalide")
                    // Augmenter au-dela de la place libre ne tiendrait pas ; diminuer est toujours permis.
                    if (go * Clips.GO > maxOf(clips.possibles(), clips.octetsMax)) return texte(400, "Place insuffisante")
                    clips.limiter(go * Clips.GO)
                    appareil.reserver(go)
                }
                "/api/parler" -> { appareil.parler(r.corps); return json("{}") }
                "/api/message" -> {
                    val nom = String(r.corps)
                    if (nom !in MESSAGES || !appareil.message(nom)) return texte(400, "Requete invalide")
                    return json("{}")
                }
                "/api/maj" -> {
                    val refus = appareil.mettreAJour(r.corps) ?: return json("{}")
                    return texte(400, refus)
                }
                "/api/jumeler" -> return json("""{"jeton":"${jumelages.creer(sessions.identifiant(r.jeton))}"}""")
                // Page rouverte : prolonge le cookie, que les navigateurs limitent a 400 jours.
                "/api/reprise" -> { noter(r, Journal.Acces.RECONNU, sessions.identifiant(r.jeton) ?: ""); return Reponse(200, JSON, "{}".toByteArray(), entetes =
                    if (sessions.identifiant(r.jeton) != null) listOf("Set-Cookie: $COOKIE=${r.jeton}; Max-Age=$SOUVENIR; $OPTIONS") else emptyList()) }
                // Un telephone deja relie en invite un autre : « empreinte du secret,cle scellee[,cle Tor publique] ».
                "/api/invitation" -> {
                    val c = String(r.corps).split(',')
                    val cleTor = c.getOrNull(2)
                    val auteur = sessions.identifiant(r.jeton) ?: return texte(403, "Refuse")
                    if (c.size !in 2..3 || !invitations.deposer(c[0], c[1], cleTor, auteur)) return texte(400, "Requete invalide")
                    // Retire pendant cette demande.
                    if (sessions.identifiant(r.jeton) == null || sessions.consultation(auteur)) { invitations.retirer(c[0]); return texte(403, "Refuse") }
                    val a = if (cleTor != null && tor.inscrire(Invitations.provisoire(c[0]), cleTor)) appareil.adresseTor() else null
                    return json("""{"tor":"${a ?: ""}"}""")
                }
                "/api/invitation/etat" -> return json("""{"prise":${invitations.prise(String(r.corps))}}""")
                "/api/invitation/annuler" -> { invitations.retirer(String(r.corps)); return json("{}") }
                // « telephone,consultation » ou « telephone,complet ». Personne ne change ses propres droits : il reste toujours un acces complet.
                "/api/droits" -> {
                    val c = String(r.corps).split(',')
                    if (c.size != 2 || c[1] != "consultation" && c[1] != "complet" || c[0] == moi || !sessions.limiter(c[0], c[1] == "consultation")) return texte(400, "Requete invalide")
                    if (c[1] == "consultation") invitations.retirerDe(c[0])
                    return json("{}")
                }
                "/api/revoquer" -> {
                    val id = String(r.corps)
                    val connu = sessions.revoquer(id)
                    invitations.retirerDe(id)
                    val alerte = jumelages.revoquer(id)
                    // Un telephone deconnecte peut garder les alertes et le chemin Tor : ils sont coupes aussi.
                    if (!tor.retirer(id) && !connu && !alerte) return texte(400, "Requete invalide")
                    return json("{}")
                }
                // Cle publique d'un telephone reconnu : Tor ne laissera passer que les cles inscrites.
                "/api/tor" -> {
                    val id = sessions.identifiant(r.jeton) ?: return texte(403, "Refuse")
                    if (!tor.inscrire(id, String(r.corps))) return texte(400, "Requete invalide")
                    jumelages.lier(r.entetes["x-alertes"], id)
                    return json("""{"adresse":"${appareil.adresseTor() ?: return texte(503, "Tor indisponible")}"}""")
                }
                "/api/deconnexion" -> {
                    sessions.identifiant(r.jeton)?.let(invitations::retirerDe)
                    sessions.fermer(r.jeton)
                    return Reponse(200, JSON, "{}".toByteArray(), entetes = listOf("Set-Cookie: $COOKIE=; Max-Age=0; $OPTIONS"))
                }
                else -> return texte(404, "Introuvable")
            }
            return json(etat(r))
        }
        return when {
            r.chemin == "/api/etat" -> json(etat(r))
            r.chemin == "/api/appareils" -> {
                val actuel = sessions.identifiant(r.jeton)
                val connus = sessions.liste().sortedByDescending { it.vu }
                val seuls = (tor.telephones() + jumelages.telephones()).distinct().filter { t -> !Invitations.estProvisoire(t) && connus.none { it.id == t } }
                json((connus.map {
                    """{"id":"${it.id}","application":${it.application},"cree":${it.cree},"vu":${it.vu},"actuel":${it.id == actuel},"parrain":"${it.parrain}","consultation":${it.consultation},"modele":"${journal.modeleDe(it.id)}"}"""
                } + seuls.map { """{"id":"$it","deconnecte":true}""" }).joinToString(",", "[", "]"))
            }
            r.chemin == "/api/connexions" -> json(journal.json())
            r.chemin == "/api/cle" -> Reponse(200, BINAIRE, coffre.clePriveeChiffree)
            r.chemin.startsWith("/api/image/") -> Face.entries.firstOrNull { r.chemin == "/api/image/${it.code}" }?.let(appareil::image)?.let { Reponse(200, "image/jpeg", it) } ?: texte(503, "Pas d'image")
            // « /api/direct/arriere », ou « /api/direct/arriere/son ».
            r.chemin.startsWith("/api/direct/") && r.methode == "GET" -> {
                val m = r.chemin.removePrefix("/api/direct/").split('/')
                val face = Face.entries.firstOrNull { it.code == m[0] }
                if (face == null || m.size > 2 || m.size == 2 && m[1] != "son") return texte(404, "Introuvable")
                if (spectateurs.incrementAndGet() > Direct.MAXIMUM) { spectateurs.decrementAndGet(); return texte(503, "Trop de spectateurs") }
                val d = try { appareil.direct(face, m.size == 2) } catch (e: Exception) { null }
                if (d == null) { spectateurs.decrementAndGet(); return texte(503, "Pas d'image") }
                Reponse(200, BINAIRE, direct = d)
            }
            // Reserve aux sessions, comme les autres images. « instance/numero ».
            r.chemin.startsWith("/api/miniature/") -> r.chemin.removePrefix("/api/miniature/").split('/')
                .takeIf { it.size == 2 }?.let { alertes.image(it[0], it[1].toLongOrNull() ?: 0) }
                ?.let { Reponse(200, "image/jpeg", it) } ?: texte(404, "Introuvable")
            r.chemin == "/api/clips" -> json(clips.liste()
                .joinToString(",", "[", "]") { """{"id":"${it.id}","octets":${it.octets},"archive":${it.archive},"mini":${it.mini},"traces":${it.traces},"photo":${it.photo}}""" })
            r.chemin.startsWith("/api/mini/") ->
                clips.miniature(r.chemin.removePrefix("/api/mini/"))?.let { Reponse(200, BINAIRE, fichier = it) } ?: texte(404, "Introuvable")
            r.chemin.startsWith("/api/photo/") ->
                clips.photo(r.chemin.removePrefix("/api/photo/"))?.let { Reponse(200, BINAIRE, fichier = it) } ?: texte(404, "Introuvable")
            r.chemin.startsWith("/api/traces/") ->
                clips.traces(r.chemin.removePrefix("/api/traces/"))?.let { Reponse(200, BINAIRE, fichier = it) } ?: texte(404, "Introuvable")
            r.chemin.startsWith("/api/clip/") ->
                clips.fichier(r.chemin.removePrefix("/api/clip/"))?.let { suite(it, r.entetes["range"]) } ?: texte(404, "Introuvable")
            else -> texte(404, "Introuvable")
        }
    }

    /** Reprise d'un envoi (« bytes=N- ») ou fin du fichier (« bytes=-N ») ; toute autre demande rend le fichier entier. */
    private fun suite(f: File, demande: String?): Reponse {
        val total = f.length()
        val (a, b) = Regex("bytes=(\\d{0,12})-(\\d{0,12})").matchEntire(demande ?: "")?.destructured?.let { (a, b) -> a to b } ?: ("" to "")
        val n = if (a.isNotEmpty() && b.isEmpty()) a.toLong() else if (a.isEmpty() && b.isNotEmpty()) maxOf(0, total - b.toLong()) else 0
        return if (n !in 1 until total) Reponse(200, BINAIRE, fichier = f)
        else Reponse(206, BINAIRE, fichier = f, entetes = listOf("Content-Range: bytes $n-${total - 1}/$total"), debut = n)
    }

    private fun noter(r: Requete, acces: Journal.Acces, telephone: String = "") = journal.noter(acces, r.origine, telephone, Journal.modele(r.entetes["user-agent"]))

    private fun armer(r: Requete, actif: Boolean) {
        if (appareil.surveille != actif) noter(r, if (actif) Journal.Acces.ACTIVE else Journal.Acces.DESACTIVE, sessions.identifiant(r.jeton) ?: "")
        appareil.armer(actif)
    }

    private fun etat(r: Requete) = appareil.etatJson().dropLast(1) + ""","consultation":${sessions.consultation(sessions.identifiant(r.jeton))},"stockage":${clips.resume().dropLast(1)},"possibles":${clips.possibles()}}}"""

    private fun faceDe(chemin: String) = Face.entries.first { chemin.endsWith("/" + it.code) }

    /** Telephone qui a lu un QR code. Le secret fait 256 bits : le blocage prevu pour la phrase n'a pas lieu d'etre. */
    private fun accepter(r: Requete): Reponse {
        val id = String(r.corps)
        val i = invitations.prendre(id)
        if (i == null) { noter(r, Journal.Acces.QR_REFUSE); return texte(404, "Invitation expiree ou deja utilisee") }
        val jeton = sessions.accorder(application = true, parrain = i.auteur ?: "")
        val telephone = sessions.identifiant(jeton)!!
        // Le telephone qui invite vient d'etre retire : son invitation ne vaut plus rien.
        if (i.auteur != null && (sessions.liste().none { it.id == i.auteur } || sessions.consultation(i.auteur))) {
            sessions.revoquer(telephone)
            tor.retirer(Invitations.provisoire(id))
            noter(r, Journal.Acces.QR_REFUSE)
            return texte(404, "Invitation annulee")
        }
        // Meme cle, nouveau nom : Tor n'est pas relance.
        if (i.tor != null) tor.inscrire(telephone, i.tor)
        noter(r, Journal.Acces.QR, telephone)
        return Reponse(200, JSON, """{"scelle":"${i.scelle}","alertes":"${jumelages.creer(telephone)}"}""".toByteArray(),
            entetes = listOf("Set-Cookie: $COOKIE=$jeton; Max-Age=$SOUVENIR; $OPTIONS"))
    }

    private fun connexion(r: Requete): Reponse {
        val acces = String(r.corps).depuisHex()
        val souvenir = r.entetes["x-souvenir"]
        val bloque = sessions.attente(r.origine) > 0
        val jeton = sessions.ouvrir(souvenir != null, souvenir == "application", r.origine) { acces != null && acces.size == 32 && coffre.accesValide(acces) }
        if (jeton != null) noter(r, Journal.Acces.PHRASE, sessions.identifiant(jeton) ?: "")
        if (jeton != null) return Reponse(200, JSON, "{}".toByteArray(),
            entetes = listOf("Set-Cookie: $COOKIE=$jeton; Max-Age=${if (souvenir != null) SOUVENIR else Sessions.DUREE / 1000}; $OPTIONS"))
        val attente = sessions.attente(r.origine)
        noter(r, if (bloque) Journal.Acces.BLOQUE else Journal.Acces.PHRASE_REFUSEE)
        return if (attente > 0) json("""{"attente":${attente / 1000 + 1}}""", 429) else json("{}", 401)
    }

    /** Pages compressees une fois pour toutes : elles pesent trois fois moins, ce qui compte par Tor. */
    private val compressees = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()

    private fun fichierWeb(r: Requete, nom: String, type: String): Reponse {
        if (r.entetes["accept-encoding"]?.split(',')?.any { it.trim() == "gzip" } != true) return page(nom)?.let { Reponse(200, type, it) } ?: texte(404, "Introuvable")
        val o = compressees[nom] ?: page(nom)?.let { p ->
            java.io.ByteArrayOutputStream().also { s -> java.util.zip.GZIPOutputStream(s).use { it.write(p) } }.toByteArray().also { compressees[nom] = it }
        } ?: return texte(404, "Introuvable")
        return Reponse(200, type, o, entetes = listOf("Content-Encoding: gzip"))
    }
    private fun json(t: String, code: Int = 200) = Reponse(code, JSON, t.toByteArray())
    private fun texte(code: Int, t: String) = Reponse(code, "text/plain; charset=utf-8", t.toByteArray())

    private val spectateurs = java.util.concurrent.atomic.AtomicInteger()

    /** Morceaux precedes de leur taille. Une taille nulle : la liaison est trop lente. La fermeture de la liaison marque la fin. */
    private fun diffuser(s: Socket, d: Direct, jeton: String?) {
        try {
            val sortie = s.getOutputStream()
            sortie.write(tete(200, BINAIRE, null, listOf("Connection: close")))
            sortie.flush()
            // Un telephone retire ne doit plus rien voir, meme si sa page est restee ouverte.
            while (actif && sessions.valide(jeton)) {
                val o = d.prendre(SILENCE_DIRECT) ?: break
                // Spectateur parti sans prevenir : l'envoi resterait bloque.
                val garde = couper(s, BLOCAGE_DIRECT)
                try { sortie.write(taille(o.size) + o); sortie.flush() } finally { garde?.cancel(false) }
            }
            if (d.lent) { val garde = couper(s, BLOCAGE_DIRECT); try { sortie.write(taille(0)); sortie.flush() } finally { garde?.cancel(false) } }
        } finally { d.fermer(); spectateurs.decrementAndGet() }
    }

    private fun taille(n: Int) = byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte())

    /** [taille] : null si elle n'est pas connue. */
    private fun tete(code: Int, type: String, taille: Long?, entetes: List<String>) =
        buildString {
            append("HTTP/1.1 $code ${if (code < 400) "OK" else "Erreur"}\r\n")
            append("Content-Type: $type\r\n")
            if (taille != null) append("Content-Length: $taille\r\n")
            append("Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\n")
            append("X-Frame-Options: DENY\r\nCross-Origin-Resource-Policy: same-origin\r\n")
            append("Content-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; ")
            append("img-src 'self' blob:; media-src blob:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'\r\n")
            entetes.forEach { append(it).append("\r\n") }
            if (code == 400) append("Connection: close\r\n")
            append("\r\n")
        }.toByteArray()

    private fun envoyer(s: Socket, r: Reponse, sansCorps: Boolean) {
        val sortie = s.getOutputStream()
        val debut = tete(r.code, r.type, r.fichier?.length()?.minus(r.debut) ?: r.corps.size.toLong(), r.entetes)
        if (sansCorps) sortie.write(debut)
        else if (r.fichier != null) { sortie.write(debut); r.fichier.inputStream().use { it.channel.position(r.debut); it.copyTo(sortie, 65536) } }
        else sortie.write(debut + r.corps)
        sortie.flush()
    }

    companion object {
        const val COOKIE = "sentinelle"
        private const val SOUVENIR = 400L * 24 * 3600
        /** Un telephone en utilise sept au plus : six pour la page, une pour les alertes. */
        const val PAR_ADRESSE = 24
        /** Liaisons sans jeton valable, tous appareils confondus. Le reste des fils sert aux telephones reconnus. */
        const val ANONYMES = 24
        /** Seules commandes d'un telephone en consultation : rouvrir la page, garder son acces par Tor, se deconnecter. */
        private val CONSULTATION = setOf("/api/reprise", "/api/tor", "/api/deconnexion")
        private const val ANONYME_MAX = 300_000L
        private const val ENVOI_MAX = 3_600_000L
        /** Direct sans aucune image pendant ce temps : la camera ne filme plus. */
        private const val SILENCE_DIRECT = 8_000L
        private const val BLOCAGE_DIRECT = 15_000L
        private const val TAILLE_VOIX = 64_000
        private const val TAILLE_MAJ = 30_000_000

        private fun jeton(entetes: Map<String, String>) = entetes["cookie"]?.split(';')?.map { it.trim() }
            ?.firstOrNull { it.startsWith("$COOKIE=") }?.substringAfter('=')

        val MESSAGES = setOf("filme", "police", "sirene")
        const val ATTENTE_ALERTES = 50_000L
        private const val OPTIONS = "Path=/; HttpOnly; Secure; SameSite=Strict"
        private const val JSON = "application/json"
        private const val BINAIRE = "application/octet-stream"

        /** Reseau local, tunnel VPN prive ou machine elle-meme ; tout le reste est refuse. */
        /** Adresse locale reservee aux connexions livrees par Tor. */
        const val PORTE_TOR = "127.0.0.2"

        fun adressePrivee(a: InetAddress): Boolean =
            a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress ||
                // 100.64.0.0/10 : plage de Tailscale.
                (a.address.size == 4 && a.address[0].toInt() == 100 && (a.address[1].toInt() and 0xc0) == 0x40) ||
                (a.address.size == 16 && (a.address[0].toInt() and 0xfe) == 0xfc)
    }
}
