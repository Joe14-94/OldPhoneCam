package local.sentinelle.commun

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import java.io.File
import java.io.IOException
import local.sentinelle.camera.coeur.Avis

/** Remplace l'application par une version plus recente d'elle-meme. Android exige la meme signature. */
object Installation {
    const val DROITS = "Après quelques mois sans ouvrir l'application, Android peut lui retirer ses autorisations. Dans la page qui s'ouvre, au besoin sous « Autorisations », désactivez l'option qui suspend l'application, ou supprime ses autorisations, si elle est inutilisée."

    /** Ouvre la page d'Android ou se coupe le retrait automatique des autorisations. */
    fun garderDroits(c: Context) {
        val cible = Uri.parse("package:${c.packageName}")
        try { c.startActivity(Intent(Intent.ACTION_AUTO_REVOKE_PERMISSIONS, cible)) }
        catch (_: Exception) { c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, cible)) }
    }

    fun version(c: Context) = c.packageManager.getPackageInfo(c.packageName, 0).longVersionCode
    fun nom(c: Context) = c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "?"

    /** Leve une IOException lisible si le fichier ne convient pas. */
    @Synchronized
    fun lancer(c: Context, apk: ByteArray) {
        val f = File(c.cacheDir, "maj.apk")
        val infos = try {
            f.writeBytes(apk)
            c.packageManager.getPackageArchiveInfo(f.path, 0)
        } finally { f.delete() }
        if (infos == null) throw IOException("ce fichier n'est pas une application Android")
        if (infos.packageName != c.packageName) throw IOException("ce fichier est une autre application")
        if (infos.longVersionCode <= version(c)) throw IOException("la version ${infos.versionName} n'est pas plus récente")

        val installeur = c.packageManager.packageInstaller
        installeur.mySessions.forEach { try { installeur.abandonSession(it.sessionId) } catch (_: Exception) {} }
        val p = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        p.setAppPackageName(c.packageName)
        p.setSize(apk.size.toLong())
        if (Build.VERSION.SDK_INT >= 31) p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installeur.createSession(p)
        installeur.openSession(id).use { s ->
            s.openWrite("base.apk", 0, apk.size.toLong()).use { it.write(apk); s.fsync(it) }
            // Modifiable : Android y ajoute le resultat. L'intention est explicite, donc limitee a cette application.
            val drapeaux = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            s.commit(PendingIntent.getBroadcast(c, id, Intent(c, SuiviInstallation::class.java), drapeaux).intentSender)
        }
    }

    /** Appele pour chaque notification, avec son [Avis]. Alertes les garde dans son historique. */
    @Volatile var noter: ((Context, String, String) -> Unit)? = null

    fun avertir(c: Context, type: String, titre: String, texte: String, cible: Intent?, version: String = "") {
        noter?.invoke(c, type, version)
        val n = c.getSystemService(NotificationManager::class.java)
        n.createNotificationChannel(NotificationChannel("maj", "Mises à jour", NotificationManager.IMPORTANCE_HIGH))
        val b = Notification.Builder(c, "maj").setSmallIcon(c.resources.getIdentifier("icone", "drawable", c.packageName))
            .setContentTitle(titre).setContentText(texte).setStyle(Notification.BigTextStyle().bigText(texte)).setAutoCancel(true)
        if (cible != null) b.setContentIntent(PendingIntent.getActivity(c, 20, cible, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        n.notify(20, b.build())
    }
}

/** Resultat donne par Android : confirmation a l'ecran, ou refus. En cas de succes, l'application est relancee. */
class SuiviInstallation : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (val etat = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_SUCCESS -> {}
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val demande = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                Installation.avertir(c, Avis.PRETE, "Mise à jour prête", "Touchez pour confirmer l'installation.", demande)
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {}
            else -> {
                Log.w("Sentinelle", "Mise a jour refusee : $etat ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                Installation.avertir(c, Avis.REFUSEE, "Mise à jour refusée", "Fichier incompatible ou signature différente.", null)
            }
        }
    }
}
