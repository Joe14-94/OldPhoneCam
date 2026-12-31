package local.sentinelle.camera

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import local.sentinelle.commun.Installation

/**
 * Ecran vide affiche deux secondes. Android n'autorise camera et micro qu'a une application visible :
 * c'est necessaire apres un redemarrage, une mise a jour ou un arret du service par le systeme.
 */
class Reprise : Activity() {
    private var lancee = false

    override fun onCreate(etat: Bundle?) {
        super.onCreate(etat)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
    }

    override fun onResume() {
        super.onResume()
        if (lancee) return
        lancee = true
        try { Veille.lancer(this) } catch (e: Exception) { Log.e("Sentinelle", "Reprise refusee", e) }
        Handler(Looper.getMainLooper()).postDelayed({ finishAndRemoveTask() }, 2_000)
    }

    companion object {
        private var dernier = -DELAI
        private const val DELAI = 30_000L

        /** Au plus un essai toutes les 30 secondes, pour ne pas boucler en cas de refus persistant. */
        fun lancer(c: Context) {
            val app = c.applicationContext
            val attente = maxOf(0, dernier + DELAI - SystemClock.elapsedRealtime())
            if (attente > DELAI / 2 && dernier > SystemClock.elapsedRealtime()) return
            dernier = SystemClock.elapsedRealtime() + attente
            Handler(Looper.getMainLooper()).postDelayed({
                try {
                    if (!Settings.canDrawOverlays(app)) throw SecurityException("affichage par-dessus non autorise")
                    app.startActivity(Intent(app, Reprise::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Exception) {
                    Log.e("Sentinelle", "Reprise impossible", e)
                    Installation.avertir(app, "arret", "La surveillance est arrêtée", "Touchez pour la reprendre.", Intent(app, Ecran::class.java))
                }
            }, attente)
        }
    }
}
