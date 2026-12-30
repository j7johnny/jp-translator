package tw.jptranslator.engine.video

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import java.io.File
import java.io.IOException

/**
 * 把字幕檔放到使用者看得到的地方（不需要任何儲存權限，全部透過 MediaStore）。
 *
 * 先試著放在影片旁邊，播放器才會自動載入同名的 .srt；
 * 影片的位置看不出來、或系統不允許 App 在那個資料夾建立檔案時，改放到「下載/翻譯飯糰字幕」。
 *
 * 系統對沒有儲存權限的 App 能在哪些資料夾建立非媒體檔有限制（各版本不同，大致是
 * Download、Documents，字幕檔另外可以放 Movies、Music；DCIM、Pictures、自訂的最上層資料夾不行），
 * 這裡不自己判斷，直接試：insert 被拒絕就改用下載資料夾。
 */
class SubtitleExporter(private val context: Context) {

    /**
     * @param nextToVideo 存在影片所在的資料夾（false = 下載資料夾）
     * @param renamed 那裡已經有別的同名檔，系統把檔名改成「檔名 (1).srt」之類的（播放器不會自動載入）
     */
    class Exported(val uri: Uri, val displayPath: String, val nextToVideo: Boolean, val renamed: Boolean)

    private val resolver get() = context.contentResolver

    /** 檔案選擇器給的名稱；查不到時回傳 null。 */
    fun displayName(uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /** 影片在共用儲存空間的哪個資料夾；看不出來（雲端硬碟、其他 App 提供的檔案…）時回傳 null。 */
    fun locateVideo(uri: Uri): VideoLocation? = runCatching {
        when {
            uri.scheme == "file" -> uri.path?.let { SubtitlePaths.fromFilePath(it) }
            DocumentsContract.isDocumentUri(context, uri) -> {
                val id = DocumentsContract.getDocumentId(uri)
                when (uri.authority) {
                    AUTHORITY_EXTERNAL_STORAGE -> SubtitlePaths.fromExternalStorageDocumentId(id)
                    AUTHORITY_DOWNLOADS -> SubtitlePaths.fromDownloadsDocumentId(id)
                    AUTHORITY_MEDIA_DOCUMENTS -> MediaStore.getMediaUri(context, uri)?.let { queryLocation(it) }
                    else -> null
                }
            }
            uri.authority == MediaStore.AUTHORITY -> queryLocation(uri)
            else -> null
        }
    }.onFailure { Log.w(TAG, "看不出影片的位置：${it.message}") }.getOrNull()

    private fun queryLocation(mediaUri: Uri): VideoLocation? {
        val columns = arrayOf(
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.VOLUME_NAME,
        )
        return resolver.query(mediaUri, columns, null, null, null)?.use { c ->
            if (!c.moveToFirst() || c.isNull(0) || c.isNull(1)) return@use null
            val volume = if (c.isNull(2)) MediaStore.VOLUME_EXTERNAL_PRIMARY else c.getString(2)
            VideoLocation(
                volume = if (volume == MediaStore.VOLUME_EXTERNAL_PRIMARY) SubtitlePaths.PRIMARY else volume.lowercase(),
                relativeDir = SubtitlePaths.normalizeDir(c.getString(0)),
                fileName = c.getString(1),
            )
        }
    }

    /**
     * 匯出一個字幕檔。
     * @param location 影片的位置（[locateVideo]）；null = 直接放下載資料夾
     * @param previous 這個工作上次匯出同一個檔的 Uri；還在的話直接覆蓋，不會多出「檔名 (1).srt」
     * @return 存到哪裡；兩個地方都存不進去時回傳 null（私有空間那一份還在）
     */
    fun export(
        file: File,
        fileName: String,
        location: VideoLocation?,
        previous: Uri? = null,
        fallbackDir: String = SubtitlePaths.FALLBACK_DIR,
    ): Exported? {
        if (location != null && location.relativeDir.isNotEmpty()) {
            val volume = mediaVolume(location.volume)
            if (volume != null) {
                val collection = MediaStore.Files.getContentUri(volume)
                // 影片旁邊已經有自己之前產生的同名字幕：同一部影片重做，覆蓋它
                val existing = findOwn(collection, location.relativeDir, fileName)
                save(file, fileName, collection, location.relativeDir, existing)?.let { uri ->
                    return describe(uri, location.volume, location.relativeDir, fileName, nextToVideo = true)
                }
            }
        }
        val downloads = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        // 下載資料夾裡同名的檔可能是另一部同名影片的字幕，只有確定是這個工作上次存的才覆蓋
        val reusable = previous?.takeIf { it.authority == MediaStore.AUTHORITY && sameName(it, fileName) }
        return save(file, fileName, downloads, fallbackDir, reusable)?.let { uri ->
            describe(uri, SubtitlePaths.PRIMARY, fallbackDir, fileName, nextToVideo = false)
        }
    }

    /** 把字幕檔的內容寫到使用者用「另存新檔」選的位置。 */
    fun copyTo(file: File, destination: Uri) {
        val stream = try {
            resolver.openOutputStream(destination, "wt")
        } catch (e: Exception) {
            // 有些檔案供應者不認得 "wt"（覆寫並截斷）
            resolver.openOutputStream(destination, "w")
        } ?: throw IOException("無法寫入選擇的位置")
        stream.use { out -> file.inputStream().use { it.copyTo(out) } }
    }

    /** 刪掉之前匯出的檔（只刪得掉自己建立的）。 */
    fun delete(uri: Uri) {
        runCatching { resolver.delete(uri, null, null) }
    }

    private fun mediaVolume(volume: String): String? {
        if (volume == SubtitlePaths.PRIMARY) return MediaStore.VOLUME_EXTERNAL_PRIMARY
        val names = runCatching { MediaStore.getExternalVolumeNames(context) }.getOrDefault(emptySet())
        return names.firstOrNull { it.equals(volume, ignoreCase = true) }
    }

    /** 沒有儲存權限的 App 在「檔案」集合裡只查得到自己建立的檔案。 */
    private fun findOwn(collection: Uri, relativeDir: String, fileName: String): Uri? = runCatching {
        resolver.query(
            collection,
            arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
            arrayOf(relativeDir, fileName),
            null,
        )?.use { c -> if (c.moveToFirst()) ContentUris.withAppendedId(collection, c.getLong(0)) else null }
    }.getOrNull()

    private fun sameName(uri: Uri, fileName: String): Boolean = runCatching {
        resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            c.moveToFirst() && c.getString(0) == fileName
        } ?: false
    }.getOrDefault(false)

    /** 覆蓋 [existing]，或在 [collection] 的 [relativeDir] 建立新檔。失敗回傳 null。 */
    private fun save(file: File, fileName: String, collection: Uri, relativeDir: String, existing: Uri?): Uri? {
        if (existing != null) {
            try {
                write(file, existing, "wt")
                return existing
            } catch (e: Exception) {
                Log.w(TAG, "無法覆蓋之前的字幕檔，改成建立新檔：${e.message}")
                delete(existing)
            }
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, JobImport.mime(fileName))
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir)
            // 寫完之前先標成處理中，其他 App 不會讀到寫到一半的檔
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = try {
            resolver.insert(collection, values)
        } catch (e: Exception) {
            // 這個資料夾不允許 App 建立檔案（IllegalArgumentException）等
            Log.w(TAG, "無法在 $relativeDir 建立字幕檔：${e.message}")
            null
        } ?: return null
        return try {
            write(file, uri, "w")
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            uri
        } catch (e: Exception) {
            Log.w(TAG, "寫入字幕檔失敗：${e.message}")
            delete(uri)
            null
        }
    }

    private fun write(file: File, uri: Uri, mode: String) {
        val stream = resolver.openOutputStream(uri, mode) ?: throw IOException("無法開啟 $uri")
        stream.use { out -> file.inputStream().use { it.copyTo(out) } }
    }

    /** 系統可能改過檔名（已經有別人的同名檔時會變成「檔名 (1).srt」），以實際存成的為準。 */
    private fun describe(uri: Uri, volume: String, relativeDir: String, fileName: String, nextToVideo: Boolean): Exported {
        var name = fileName
        var dir = relativeDir
        runCatching {
            resolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH),
                null, null, null,
            )?.use { c ->
                if (c.moveToFirst()) {
                    if (!c.isNull(0)) name = c.getString(0)
                    if (!c.isNull(1)) dir = SubtitlePaths.normalizeDir(c.getString(1))
                }
            }
        }
        return Exported(uri, SubtitlePaths.describe(volume, dir, name), nextToVideo, renamed = name != fileName)
    }

    companion object {
        private const val TAG = "SubtitleExporter"
        private const val AUTHORITY_EXTERNAL_STORAGE = "com.android.externalstorage.documents"
        private const val AUTHORITY_DOWNLOADS = "com.android.providers.downloads.documents"
        private const val AUTHORITY_MEDIA_DOCUMENTS = "com.android.providers.media.documents"
    }
}
