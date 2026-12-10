package tw.jptranslator.service

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import java.nio.ByteBuffer

/**
 * 用 MediaProjection 擷取螢幕畫面。
 *
 * 系統每次畫面有變化就會送一張新的影像過來；這裡只留最新的一張（不複製像素），
 * 真的要用時才用 [snapshot] 轉成 Bitmap。畫面靜止時不會有新影像，[seq] 也就不會變，
 * 呼叫端可以用它判斷「畫面有沒有動過」。
 */
class ScreenCapture(private val projection: MediaProjection) {

    private val thread = HandlerThread("screen-capture").apply { start() }
    private val handler = Handler(thread.looper)
    private val lock = Any()

    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var latest: Image? = null

    var width = 0
        private set
    var height = 0
        private set

    /** 每收到一張新畫面就加一。 */
    @Volatile
    var seq = 0L
        private set

    /** 收到新畫面時通知（在擷取用的執行緒上呼叫，要很快回傳）。 */
    @Volatile
    var onNewFrame: (() -> Unit)? = null

    /** 開始擷取。一個 MediaProjection 只能呼叫一次（Android 14 起的限制）。 */
    fun start(width: Int, height: Int, densityDpi: Int) {
        this.width = width
        this.height = height
        val r = newReader(width, height)
        reader = r
        display = projection.createVirtualDisplay(
            "jp-translator-screen", width, height, densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler,
        )
    }

    private fun newReader(w: Int, h: Int): ImageReader =
        ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3).apply {
            setOnImageAvailableListener({ r ->
                // 讀取器可能剛好被換掉或關閉，拿不到就算了
                val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                val fresh = synchronized(lock) {
                    if (r !== reader) {
                        img.close()
                        false
                    } else {
                        latest?.close()
                        latest = img
                        seq++
                        true
                    }
                }
                if (fresh) onNewFrame?.invoke()
            }, handler)
        }

    /** 螢幕旋轉或大小改變時，換成新的尺寸繼續擷取。 */
    fun resize(width: Int, height: Int, densityDpi: Int) {
        if (width == this.width && height == this.height) return
        val vd = display ?: return
        val old: ImageReader?
        val next = newReader(width, height)
        synchronized(lock) {
            latest?.close()
            latest = null
            old = reader
            reader = next
            this.width = width
            this.height = height
            seq++
        }
        runCatching {
            vd.resize(width, height, densityDpi)
            vd.surface = next.surface
        }.onFailure { Log.w(TAG, "調整擷取大小失敗", it) }
        old?.close()
    }

    /** 目前螢幕畫面的複本（可以修改）。還沒收到任何畫面時回傳 null。 */
    fun snapshot(): Bitmap? = synchronized(lock) {
        val img = latest ?: return null
        runCatching { toBitmap(img) }
            .onFailure { Log.w(TAG, "轉換螢幕畫面失敗", it) }
            .getOrNull()
    }

    fun close() {
        runCatching { display?.release() }
        display = null
        synchronized(lock) {
            latest?.close()
            latest = null
            reader?.close()
            reader = null
        }
        thread.quitSafely()
    }

    private fun toBitmap(img: Image): Bitmap {
        val plane = img.planes[0]
        val w = img.width
        val h = img.height
        val src = plane.buffer
        // 同一張影像可能被讀第二次，先倒回開頭
        src.rewind()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val tightRow = w * plane.pixelStride
        if (plane.rowStride == tightRow && src.remaining() >= tightRow * h) {
            bmp.copyPixelsFromBuffer(src)
        } else {
            // 每一列後面有補齊用的空白：一列一列複製，把空白去掉
            val tight = ByteBuffer.allocateDirect(tightRow * h)
            val row = ByteArray(tightRow)
            for (y in 0 until h) {
                src.position(y * plane.rowStride)
                src.get(row, 0, minOf(tightRow, src.remaining()))
                tight.put(row)
            }
            tight.rewind()
            bmp.copyPixelsFromBuffer(tight)
        }
        return bmp
    }

    companion object {
        private const val TAG = "ScreenCapture"
    }
}
