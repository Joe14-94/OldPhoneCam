package local.sentinelle.commun

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** Dessine et lit les QR codes sur ce telephone, avec la bibliotheque ZXing. Rien n'est envoye. */
object QrCode {
    /** Toujours noir sur blanc : beaucoup de lecteurs refusent les couleurs inversees. */
    fun dessiner(texte: String, cote: Int): Bitmap {
        val m = QRCodeWriter().encode(texte, BarcodeFormat.QR_CODE, cote, cote, mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 4))
        val points = IntArray(m.width * m.height) { if (m[it % m.width, it / m.width]) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(points, m.width, m.height, Bitmap.Config.ARGB_8888)
    }

    /** [y] : luminance de l'image. Null si aucun QR code n'est lisible. */
    fun lire(y: ByteArray, l: Int, h: Int): String? = try {
        QRCodeReader().decode(BinaryBitmap(HybridBinarizer(PlanarYUVLuminanceSource(y, l, h, 0, 0, l, h, false))), mapOf(DecodeHintType.TRY_HARDER to true)).text
    } catch (_: ReaderException) { null }
}
