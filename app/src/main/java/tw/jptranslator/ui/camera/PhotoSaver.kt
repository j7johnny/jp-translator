package tw.jptranslator.ui.camera

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.IOException

/**
 * 把一張圖存進相簿（相機的「存成圖片」）。
 * 用 MediaStore 寫到「Pictures／[album]」：Android 10 以後 App 往自己的相簿資料夾寫圖不需要任何權限，
 * 所以不會為了存圖多要一項權限。要在背景執行緒呼叫。
 */
internal object PhotoSaver {
    private const val MIME = "image/jpeg"

    /** 照片存成 JPEG 的品質：譯文的字邊緣要清楚，所以比一般的照片高一點。 */
    private const val QUALITY = 92

    /** 存好回傳那張圖的位址（給「查看」用）；失敗丟例外，寫到一半的檔案會刪掉。 */
    fun save(context: Context, image: Bitmap, name: String, album: String): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, MIME)
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$album")
            // 寫完之前別的 App（相簿）先不要看到半張圖
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IOException("相簿沒有回應")
        try {
            val out = resolver.openOutputStream(uri) ?: throw IOException("相簿打不開要寫的檔案")
            out.use { if (!image.compress(Bitmap.CompressFormat.JPEG, QUALITY, it)) throw IOException("圖片寫不進去") }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    /** 用手機上看圖的 App 打開剛存的那張圖。沒有 App 能開就回傳 false。 */
    fun view(context: Context, uri: Uri): Boolean = runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }.isSuccess
}
