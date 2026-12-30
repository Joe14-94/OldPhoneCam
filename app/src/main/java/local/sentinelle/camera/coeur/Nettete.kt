package local.sentinelle.camera.coeur

import kotlin.math.abs

/**
 * Mise au point d'une camera. Derriere une vitre, l'autofocus peut s'accrocher aux gouttes ou aux reflets : l'objectif reste alors
 * a une distance choisie. [dioptries] : inverse de la distance en metres, 0 pour l'infini, ou null pour l'autofocus.
 */
enum class Nettete(val code: String, val dioptries: Float?) {
    AUTO("auto", null), LOIN("loin", 0f), DIX("10m", 0.1f), CINQ("5m", 0.2f), DEUX("2m", 0.5f);

    companion object {
        val DEFAUT = AUTO
        fun lire(t: String?) = entries.firstOrNull { it.code == t }

        /** [min] : distance la plus courte de l'objectif, en dioptries ; 0 ou null si l'objectif est fixe. */
        fun etat(min: Float?, manuel: Boolean) = if ((min ?: 0f) <= 0f) Etat.FIXE else if (manuel) Etat.REGLABLE else Etat.IMPOSSIBLE

        /** Les objectifs arrondissent leur position. */
        fun tenue(voulue: Float, obtenue: Float) = abs(voulue - obtenue) <= 0.15f
    }

    enum class Etat(val code: String) { REGLABLE("reglable"), FIXE("fixe"), IMPOSSIBLE("impossible"), IGNOREE("ignoree") }
}
