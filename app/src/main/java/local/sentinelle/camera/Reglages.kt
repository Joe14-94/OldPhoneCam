package local.sentinelle.camera

import android.content.Context
import android.util.Base64
import local.sentinelle.camera.coeur.Coffre
import local.sentinelle.camera.coeur.Coin
import local.sentinelle.camera.coeur.Clips
import local.sentinelle.camera.coeur.Durees
import local.sentinelle.camera.coeur.Ecoute
import local.sentinelle.camera.coeur.Face
import local.sentinelle.camera.coeur.Souvenir
import local.sentinelle.camera.coeur.Tri
import local.sentinelle.camera.coeur.Vision
import local.sentinelle.camera.coeur.Cadrage
import local.sentinelle.camera.coeur.Voile
import local.sentinelle.camera.coeur.Nettete
import local.sentinelle.camera.coeur.Zones

class Reglages(contexte: Context) {
    private val p = contexte.getSharedPreferences("reglages", Context.MODE_PRIVATE)

    var arme: Boolean
        get() = p.getBoolean("arme", false)
        set(v) { p.edit().putBoolean("arme", v).apply() }

    /** Explications d'installation deja parcourues. */
    var etape: Int
        get() = p.getInt("etape", 0)
        set(v) { p.edit().putInt("etape", v).apply() }

    /** « deux » vient de la version 0.1 : avant et arriere. */
    var faces: List<Face>
        get() = when (val t = p.getString("mode", null)) {
            null -> null
            "deux" -> listOf(Face.ARRIERE, Face.AVANT)
            else -> Face.lireListe(t)
        } ?: listOf(Face.ARRIERE)
        set(v) { p.edit().putString("mode", v.joinToString(",") { it.code }).apply() }

    /** Rotation a appliquer a l'image, ou -1 pour suivre le capteur. */
    fun rotation(face: Face) = p.getInt("rotation-${face.code}", -1)
    fun tourner(face: Face, angle: Int) { p.edit().putInt("rotation-${face.code}", angle).apply() }

    var durees: Durees
        get() = Durees.lire(p.getString("durees", "")!!) ?: Durees.DEFAUT
        set(v) { p.edit().putString("durees", "${v.avant},${v.apres}").apply() }

    /** Place reservee aux videos, en Go, ou 0 si elle depend du telephone. */
    var place: Int
        get() = p.getInt("place", 0).takeIf { it in Clips.CHOIX } ?: 0
        set(v) { p.edit().putInt("place", v).apply() }

    var ecoute: Ecoute
        get() = Ecoute.lire(p.getString("ecoute", null)) ?: Ecoute.DEFAUT
        set(v) { p.edit().putString("ecoute", v.texte).apply() }

    var tri: Tri
        get() = Tri.lire(p.getString("tri", null)) ?: Tri.DEFAUT
        set(v) { p.edit().putString("tri", v.code).apply() }

    var vision: Vision
        get() = Vision.lire(p.getString("vision", null)) ?: Vision.DEFAUT
        set(v) { p.edit().putString("vision", v.code).apply() }

    var coin: Coin
        get() = Coin.lire(p.getString("coin", null)) ?: Coin.DEFAUT
        set(v) { p.edit().putString("coin", v.code).apply() }

    fun zones(face: Face) = Zones.lire(p.getString("zones-${face.code}", null)) ?: Zones.TOUT
    fun voile(face: Face) = Voile.lire(p.getString("voile-${face.code}", null)) ?: Voile.AUCUN
    fun cadrage(face: Face) = Cadrage.lire(p.getString("cadrage-${face.code}", null)) ?: Cadrage.ENTIER
    fun cadrer(face: Face, c: Cadrage) { p.edit().putString("cadrage-${face.code}", c.texte).commit() }
    fun nettete(face: Face) = Nettete.lire(p.getString("nettete-${face.code}", null)) ?: Nettete.DEFAUT
    fun focaliser(face: Face, n: Nettete) { p.edit().putString("nettete-${face.code}", n.code).apply() }
    fun masquer(face: Face, v: Voile) { p.edit().putString("voile-${face.code}", v.texte).commit() }
    fun delimiter(face: Face, z: Zones) { p.edit().putString("zones-${face.code}", z.texte).apply() }

    var jumelages: List<String>
        get() = p.getString("jumelages", "")!!.split(',').filter { it.isNotEmpty() }
        set(v) { p.edit().putString("jumelages", v.joinToString(",")).commit() }

    var souvenirs: List<Souvenir>
        get() = p.getString("souvenirs", "")!!.split(',').mapNotNull(Souvenir::lire)
        set(v) { p.edit().putString("souvenirs", v.joinToString(",") { it.texte }).commit() }

    /** Telephones admis par Tor : identifiant et cle publique. */
    var clesTor: List<String>
        get() = p.getString("clesTor", "")!!.split(',').filter { it.isNotEmpty() }
        set(v) { p.edit().putString("clesTor", v.joinToString(",")).commit() }

    fun coffre(): Coffre? {
        fun lire(n: String) = p.getString(n, null)?.let { Base64.decode(it, Base64.NO_WRAP) }
        return Coffre(lire("sel") ?: return null, p.getInt("iterations", 0), lire("acces") ?: return null,
            lire("publique") ?: return null, lire("privee") ?: return null)
    }

    fun enregistrer(c: Coffre): Boolean {
        fun t(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
        return p.edit().putString("sel", t(c.sel)).putInt("iterations", c.iterations)
            .putString("acces", t(c.empreinteAcces)).putString("publique", t(c.clePublique))
            .putString("privee", t(c.clePriveeChiffree)).commit()
    }
}
