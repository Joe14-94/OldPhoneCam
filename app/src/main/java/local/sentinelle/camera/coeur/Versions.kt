package local.sentinelle.camera.coeur

/** Compare des noms de version comme « 0.18.0 » ou « v0.18.1 ». */
object Versions {
    private val FORME = Regex("v?([0-9]{1,6}(?:\\.[0-9]{1,6}){0,3})")

    private fun lire(t: String) = FORME.matchEntire(t.trim())?.groupValues?.get(1)?.split('.')?.map { it.toInt() }

    /** Faux si l'un des deux noms est illisible, comme celui d'une version d'essai. */
    fun plusRecente(a: String, b: String): Boolean {
        val x = lire(a) ?: return false
        val y = lire(b) ?: return false
        for (i in 0 until maxOf(x.size, y.size)) { val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }; if (d != 0) return d > 0 }
        return false
    }

    /** Synthese a montrer avant une mise a jour : les listes « Améliorations » et « Corrections » du texte publie, sans mise en forme. */
    fun synthese(publie: String): String {
        val parties = LinkedHashMap<String, ArrayList<String>>()
        var partie: ArrayList<String>? = null
        for (l in publie.take(20_000).lines().map { it.trim() }) {
            if (l.startsWith("#")) partie = l.trimStart('#').trim().takeIf { it in PARTIES }?.let { parties.getOrPut(it) { ArrayList() } }
            else if (l.startsWith("- ")) partie?.add(l.drop(2).replace(LIEN, "$1").replace("**", "").replace("`", "").trim().take(300))
        }
        return parties.filterValues { it.isNotEmpty() }.entries.joinToString("\n\n") { (t, l) -> "$t\n" + l.take(12).joinToString("\n") { "• $it" } }
    }
    private val PARTIES = setOf("Améliorations", "Corrections")
    private val LIEN = Regex("\\[([^\\]]*)\\]\\([^)]*\\)")
}
