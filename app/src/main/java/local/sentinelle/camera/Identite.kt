package local.sentinelle.camera

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Binder
import android.os.Bundle

/** Donne l'empreinte du certificat a l'application Alertes installee sur ce meme telephone, et a elle seule (meme signature). */
class Identite : ContentProvider() {
    override fun onCreate() = true
    override fun call(methode: String, arg: String?, extras: Bundle?): Bundle? {
        val c = context ?: return null
        if (c.packageManager.checkSignatures(Binder.getCallingUid(), android.os.Process.myUid()) != PackageManager.SIGNATURE_MATCH) throw SecurityException()
        if (methode != "empreinte" || Reglages(c).coffre() == null) return null
        val jeton = Binder.clearCallingIdentity()
        try {
            return Bundle().apply { putString("empreinte", Certificat.empreinte().replace(":", "").lowercase()); putInt("port", Certificat.PORT) }
        } finally { Binder.restoreCallingIdentity(jeton) }
    }
    override fun query(u: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) = null
    override fun getType(u: Uri) = null
    override fun insert(u: Uri, v: ContentValues?) = null
    override fun delete(u: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
