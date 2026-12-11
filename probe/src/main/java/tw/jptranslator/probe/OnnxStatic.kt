package tw.jptranslator.probe

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 在手機上直接改 ONNX 檔（protobuf），把幾個「長度、語言」之類的輸入改成固定值（initializer）。
 *
 * v2 的 SenseVoice 在 QNN HTP 上失敗：x_length 是執行時才給的輸入，模型裡用它算遮罩（Where、Reshape…），
 * 這些節點的形狀推不出來（Cannot get shape），QNN 圖執行時出錯（6001）。把 x_length、language、text_norm
 * 改成常數後，ONNX Runtime 的常數折疊就能把整串遮罩算掉，剩下的圖形狀全部固定，才有機會整個放上 NPU。
 *
 * 只處理需要的欄位，其餘位元組原封不動地複製（900 MB 的權重用串流複製，不讀進記憶體）。
 */
object OnnxStatic {

    private const val MODEL_GRAPH = 7
    private const val MODEL_METADATA = 14
    private const val GRAPH_INITIALIZER = 5
    private const val GRAPH_INPUT = 11

    /** 讀 ModelProto 的 metadata_props（不讀權重）。 */
    fun metadata(src: File): Map<String, String> {
        val meta = mutableMapOf<String, String>()
        RandomAccessFile(src, "r").use { raf ->
            val r = Reader(raf)
            while (r.pos < raf.length()) {
                val key = r.varint()
                val field = (key ushr 3).toInt()
                val wire = (key and 7).toInt()
                if (field == MODEL_METADATA && wire == 2) {
                    val b = r.bytes(r.varint().toInt())
                    parseKv(b)?.let { (k, v) -> meta[k] = v }
                } else r.skip(wire)
            }
        }
        return meta
    }

    /**
     * 把 consts 裡列的輸入（名稱 → int32 值，形狀 [1]）改成常數，寫到 dst。
     * 回傳被改掉的輸入名稱；模型裡沒有這些輸入時回傳空的。
     */
    fun freezeInputs(src: File, dst: File, consts: Map<String, Int>): List<String> {
        val removed = mutableListOf<String>()
        RandomAccessFile(src, "r").use { raf ->
            val r = Reader(raf)
            // 第一遍：找 graph 欄位的位置與長度，以及要拿掉的 input 佔多少位元組
            var graphStart = -1L
            var graphLen = 0L
            while (r.pos < raf.length()) {
                val key = r.varint()
                val field = (key ushr 3).toInt()
                val wire = (key and 7).toInt()
                if (field == MODEL_GRAPH && wire == 2) {
                    graphLen = r.varint()
                    graphStart = r.pos
                    r.seek(r.pos + graphLen)
                } else r.skip(wire)
            }
            require(graphStart >= 0) { "找不到 graph" }
            var drop = 0L
            r.seek(graphStart)
            while (r.pos < graphStart + graphLen) {
                val at = r.pos
                val key = r.varint()
                val field = (key ushr 3).toInt()
                val wire = (key and 7).toInt()
                if (field == GRAPH_INPUT && wire == 2) {
                    val name = valueInfoName(r.bytes(r.varint().toInt()))
                    if (name in consts) {
                        removed += name!!
                        drop += r.pos - at
                    }
                } else r.skip(wire)
            }
            if (removed.isEmpty()) return removed
            val added = ByteArrayOutputStream()
            for (name in removed) {
                val t = tensorInt32(name, consts.getValue(name))
                writeVarint(added, (GRAPH_INITIALIZER.toLong() shl 3) or 2)
                writeVarint(added, t.size.toLong())
                added.write(t)
            }
            val newGraphLen = graphLen - drop + added.size()

            // 第二遍：照順序寫出
            dst.parentFile?.mkdirs()
            val tmp = File(dst.path + ".tmp")
            BufferedOutputStream(FileOutputStream(tmp), 1 shl 20).use { out ->
                r.seek(0)
                while (r.pos < raf.length()) {
                    val at = r.pos
                    val key = r.varint()
                    val field = (key ushr 3).toInt()
                    val wire = (key and 7).toInt()
                    if (field == MODEL_GRAPH && wire == 2) {
                        val len = r.varint()
                        val start = r.pos
                        writeVarint(out, key)
                        writeVarint(out, newGraphLen)
                        while (r.pos < start + len) {
                            val fAt = r.pos
                            val k = r.varint()
                            val f = (k ushr 3).toInt()
                            val w = (k and 7).toInt()
                            if (f == GRAPH_INPUT && w == 2) {
                                val b = r.bytes(r.varint().toInt())
                                if (valueInfoName(b) in consts) continue
                            } else r.skip(w)
                            r.copy(fAt, r.pos - fAt, out)
                        }
                        added.writeTo(out)
                    } else {
                        r.skip(wire)
                        r.copy(at, r.pos - at, out)
                    }
                }
            }
            if (!tmp.renameTo(dst)) error("無法改名為 ${dst.name}")
        }
        return removed
    }

    // ── protobuf 小工具 ──

    private class Reader(val raf: RandomAccessFile) {
        val pos: Long get() = raf.filePointer
        fun seek(p: Long) = raf.seek(p)
        fun varint(): Long {
            var shift = 0
            var result = 0L
            while (true) {
                val b = raf.read()
                if (b < 0) error("檔案提早結束")
                result = result or ((b and 0x7f).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
            }
        }
        fun bytes(n: Int): ByteArray = ByteArray(n).also { raf.readFully(it) }
        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> raf.seek(pos + 8)
                2 -> { val n = varint(); raf.seek(pos + n) }
                5 -> raf.seek(pos + 4)
                else -> error("不支援的 wire type $wire")
            }
        }
        private val buf = ByteArray(1 shl 20)
        fun copy(from: Long, len: Long, out: OutputStream) {
            val back = pos
            raf.seek(from)
            var left = len
            while (left > 0) {
                val n = raf.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                if (n < 0) error("檔案提早結束")
                out.write(buf, 0, n)
                left -= n
            }
            raf.seek(back)
        }
    }

    /** 在一段已讀進記憶體的 message 裡走過各欄位。 */
    private fun fields(b: ByteArray, each: (field: Int, wire: Int, value: Any) -> Unit) {
        var i = 0
        fun vr(): Long {
            var s = 0
            var r = 0L
            while (true) {
                val x = b[i++].toInt() and 0xff
                r = r or ((x and 0x7f).toLong() shl s)
                if (x and 0x80 == 0) return r
                s += 7
            }
        }
        while (i < b.size) {
            val key = vr()
            val f = (key ushr 3).toInt()
            when (val w = (key and 7).toInt()) {
                0 -> each(f, w, vr())
                1 -> { i += 8 }
                2 -> { val n = vr().toInt(); each(f, w, b.copyOfRange(i, i + n)); i += n }
                5 -> { i += 4 }
                else -> return
            }
        }
    }

    private fun valueInfoName(b: ByteArray): String? {
        var name: String? = null
        fields(b) { f, w, v -> if (f == 1 && w == 2) name = String(v as ByteArray) }
        return name
    }

    private fun parseKv(b: ByteArray): Pair<String, String>? {
        var k: String? = null
        var v: String? = null
        fields(b) { f, w, x ->
            if (w == 2 && f == 1) k = String(x as ByteArray)
            if (w == 2 && f == 2) v = String(x as ByteArray)
        }
        return if (k != null) k!! to (v ?: "") else null
    }

    /** TensorProto：dims=[1]、data_type=INT32(6)、name、raw_data（little endian）。 */
    private fun tensorInt32(name: String, value: Int): ByteArray {
        val o = ByteArrayOutputStream()
        writeVarint(o, (1L shl 3) or 0); writeVarint(o, 1)            // dims
        writeVarint(o, (2L shl 3) or 0); writeVarint(o, 6)            // data_type INT32
        val n = name.toByteArray()
        writeVarint(o, (8L shl 3) or 2); writeVarint(o, n.size.toLong()); o.write(n)
        val raw = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
        writeVarint(o, (9L shl 3) or 2); writeVarint(o, 4); o.write(raw)
        return o.toByteArray()
    }

    private fun writeVarint(out: OutputStream, v: Long) {
        var x = v
        while (true) {
            if (x and 0x7fL.inv() == 0L) { out.write(x.toInt()); return }
            out.write(((x and 0x7f) or 0x80).toInt())
            x = x ushr 7
        }
    }
}
