package tw.jptranslator.engine.ocr.paddle

import java.io.ByteArrayOutputStream
import java.io.File

/**
 * 把讀字模型（ONNX 檔）的輸出改成「每一格選哪個字、機率多少」。
 *
 * 原本的輸出是每一格對一萬八千多個字各給一個分數（一行好幾 MB），我們只要最大的那個。
 * 在 NPU 上直接選好再傳回來，不用搬那麼多資料。選出來的和原本完全一樣。
 *
 * 只改檔案裡「輸出」那一小段：拿掉原本的輸出，加上 ArgMax、ReduceMax 兩個節點；權重原封不動照抄。
 */
object BestOnly {
    const val INDEX = "best_index"
    const val PROB = "best_prob"

    /** 改好存到 [to]。[from] 不是預期的樣子（輸出不只一個、太新的 ONNX 版本）時丟例外，不會留下寫到一半的檔案。 */
    fun convert(from: File, to: File) {
        val b = from.readBytes()
        val top = fields(b, 0, b.size)
        // ReduceMax 從第 18 版起換了寫法
        val opset = top.filter { it.number == OPSET }.maxOf { o ->
            val f = fields(b, o.from, o.to)
            if (f.any { it.number == 1 && it.to > it.from }) 0 else f.firstOrNull { it.number == 2 }?.let { varint(b, it.from).first.toInt() } ?: 0
        }
        require(opset in 13..17) { "ONNX opset $opset 沒有試過" }
        val graph = top.single { it.number == GRAPH }
        val out = fields(b, graph.from, graph.to).filter { it.number == OUTPUT }.also { require(it.size == 1) { "輸出有 ${it.size} 個" } }[0]
        val name = fields(b, out.from, out.to).first { it.number == 1 }.let { b.copyOfRange(it.from, it.to) }

        val last = attr("axis", 2)
        val tail = node(name, INDEX, "ArgMax", last + attr("keepdims", 0)) +
            // axes 是一串整數（只有一個：2）
            node(name, PROB, "ReduceMax", bytes(5, text(1, "axes") + number(8, 2) + number(20, 7)) + attr("keepdims", 0)) +
            output(INDEX, INT64) + output(PROB, FLOAT)
        val size = (graph.to - graph.from) - (out.to - out.start) + tail.size

        val tmp = File(to.path + ".tmp")
        try {
            tmp.outputStream().buffered().use { o ->
                o.write(b, 0, graph.start)
                o.write(varint((GRAPH shl 3 or 2).toLong()) + varint(size.toLong()))
                o.write(b, graph.from, out.start - graph.from)
                o.write(b, out.to, graph.to - out.to)
                o.write(tail)
                o.write(b, graph.to, b.size - graph.to)
            }
            check(tmp.renameTo(to)) { "存不了 $to" }
        } finally {
            tmp.delete()
        }
    }

    // ── protobuf（ONNX 的檔案格式）只用得到的這一點點 ──

    private const val GRAPH = 7
    private const val OPSET = 8
    private const val OUTPUT = 12
    private const val FLOAT = 1L
    private const val INT64 = 7L

    /** 一個欄位：從 [start]（含編號）開始，內容是 [from, to)。 */
    private class Field(val number: Int, val start: Int, val from: Int, val to: Int)

    private fun fields(b: ByteArray, from: Int, to: Int): List<Field> {
        val out = ArrayList<Field>()
        var i = from
        while (i < to) {
            val start = i
            val (tag, body) = varint(b, i)
            val (a, z) = when ((tag and 7).toInt()) {
                0 -> body to varint(b, body).second
                1 -> body to body + 8
                2 -> varint(b, body).let { (n, p) -> p to Math.addExact(p, Math.toIntExact(n)) }
                5 -> body to body + 4
                else -> error("不是 ONNX 檔")
            }
            check(z in a..to) { "ONNX 檔不完整" }
            out += Field((tag shr 3).toInt(), start, a, z)
            i = z
        }
        return out
    }

    private fun varint(b: ByteArray, at: Int): Pair<Long, Int> {
        var v = 0L
        var i = at
        var shift = 0
        while (true) {
            val c = b[i++].toLong()
            v = v or ((c and 127) shl shift)
            if (c >= 0) return v to i
            shift += 7
        }
    }

    private fun varint(value: Long): ByteArray {
        val o = ByteArrayOutputStream()
        var v = value
        while (v > 127) {
            o.write((v and 127 or 128).toInt())
            v = v shr 7
        }
        o.write(v.toInt())
        return o.toByteArray()
    }

    private fun bytes(field: Int, b: ByteArray) = varint((field shl 3 or 2).toLong()) + varint(b.size.toLong()) + b
    private fun text(field: Int, s: String) = bytes(field, s.toByteArray())
    private fun number(field: Int, v: Long) = varint((field shl 3).toLong()) + varint(v)
    private fun attr(name: String, v: Long) = bytes(5, text(1, name) + number(3, v) + number(20, 2))
    private fun node(input: ByteArray, output: String, op: String, attrs: ByteArray) =
        bytes(1, bytes(1, input) + text(2, output) + text(3, "${output}_node") + text(4, op) + attrs)
    private fun output(name: String, type: Long) = bytes(OUTPUT, text(1, name) + bytes(2, bytes(1, number(1, type))))
}
