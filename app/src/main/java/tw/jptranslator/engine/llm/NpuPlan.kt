package tw.jptranslator.engine.llm

import kotlin.math.ceil

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/**
 * 一個模型檔要怎麼放上 NPU。
 *
 * Hexagon NPU 的一個工作區（session）只有 32 位元的位址，llama.cpp 最多用到約 3.36 GB。更大的模型有兩種放法：
 *  - 只用一個工作區：能跑，但每產生一個字都要把整個模型輪流對映進來、再移出去，很慢。
 *  - 分成幾個工作區，每個固定放幾層（[devices]）：不用換來換去。GenieX 接受「HTP0,HTP1,…」這種裝置清單。
 *
 * 分區只是讓大模型放得下，不會變快：NPU 還是同一顆，各區輪流算。
 */
object NpuPlan {
    /** 登記幾個工作區。用到才會真的開，小模型還是只用第一個；一個 NPU 最多同時開四個左右。 */
    const val MAX_SESSIONS = 4

    /** 這麼大以內的只用一個工作區（4B 的 2.8 GB 實測過）。其餘空間要留給內容和計算用的暫存。 */
    const val ONE_SESSION_BYTES = 3_000_000_000L

    /** 分區時，平均每區放這麼多：最後一區還要多放輸出層，所以不能抓太滿。 */
    private const val PER_SESSION_BYTES = 2_400_000_000.0

    /** 內容（KV）和暫存大約再多這麼多。 */
    private const val EXTRA_BYTES = 700_000_000L

    fun isBig(bytes: Long): Boolean = bytes > ONE_SESSION_BYTES

    /** 照順序試的裝置清單：先分成剛好夠的區數；開不了那麼多（例如文字辨識也佔了一個）就少分一區，最後只用一區。 */
    fun devices(bytes: Long): List<String> {
        if (!isBig(bytes)) return listOf(SINGLE)
        val n = ceil((bytes + EXTRA_BYTES) / PER_SESSION_BYTES).toInt().coerceIn(2, MAX_SESSIONS)
        return listOfNotNull(n, (n - 1).takeIf { it >= 2 }).map(::list) + SINGLE
    }

    private fun list(n: Int) = (0 until n).joinToString(",") { "HTP$it" }

    /** 這份清單用了幾個工作區。 */
    fun sessions(device: String): Int = device.count { it == ',' } + 1

    /** 載入最久等多久：小模型正常 2～10 秒；大的每多 1 GB 多等 20 秒。 */
    fun loadMs(bytes: Long): Long = 30_000L + (bytes - ONE_SESSION_BYTES).coerceAtLeast(0) / 1_000_000 * 20

    /** 第一個字最久等多久、兩個字之間最久多久。 */
    fun firstMs(bytes: Long): Long = if (isBig(bytes)) 60_000 else 15_000
    fun nextMs(bytes: Long): Long = if (isBig(bytes)) 20_000 else 8_000

    /** 一次讀入幾個 token：越大讀得越快，但暫存也越大；大模型省一點。 */
    fun microBatch(bytes: Long): Int = if (isBig(bytes)) 256 else 512

    /** 記在當機紀錄裡：模型載入之後翻到第幾次。 */
    fun runLabel(count: Int): String = "・載入後第 $count 次"

    private val RUNS = Regex("載入後第 (\\d+) 次")

    /** 載入後順利翻過這麼多次才出事的，算是偶發。 */
    const val STEADY_RUNS = 30

    /**
     * 上次用 NPU 時 App 被關掉（[steps] 是當時正在做的事，[mark] 是 NPU 的記號），這次 [name] 要不要先用 CPU。
     * 是大模型（[bigNames]）出的事就只避開它，不用連累其他模型。
     * 避開是為了不要一打開就又閃退；已經順利翻了很多次（[STEADY_RUNS]）才出事的不會這樣，照樣用 NPU，
     * 不然翻到一半的長片會變成用 CPU 接著翻，又慢又燙。
     */
    fun avoid(steps: List<String>, mark: String, name: String, bigNames: List<String>): Boolean =
        steps.filter { mark in it }
            .filter { step -> (RUNS.find(step)?.groupValues?.get(1)?.toIntOrNull() ?: 0) <= STEADY_RUNS }
            .any { step -> name in step || bigNames.none { it in step } }

    /**
     * 要用 [bytes] 這麼大的模型處理影片之前，要不要先重新開啟 App（見 App.needsRestart）。
     * [hung]：NPU 這次沒有回應過；[usedByOcr]：文字辨識這次用過 NPU；[loaded]：這個模型已經在 NPU 上了。
     */
    fun freshStart(onNpu: Boolean, hung: Boolean, usedByOcr: Boolean, bytes: Long, loaded: Boolean): Boolean =
        onNpu && (hung || (usedByOcr && isBig(bytes) && !loaded))

    /**
     * 大模型放上 NPU 之後，記憶體不能像 CPU 那樣被系統先丟掉再讀回來，不夠時整個 App 會被關掉。
     * 可用的記憶體明顯不夠時回傳說明，夠就是 null。（可用量是系統估的，還能關掉別的 App 騰一點，所以容許少 15%。）
     */
    fun memoryTrouble(bytes: Long, availableBytes: Long): String? {
        if (!isBig(bytes) || availableBytes >= (bytes + EXTRA_BYTES) * 0.85) return null
        return "記憶體不夠：放上 NPU 大約要 ${gb(bytes + EXTRA_BYTES)} GB，現在可用的只有 ${gb(availableBytes)} GB。關掉其他 App 再試，或改用 CPU"
    }

    private fun gb(b: Long) = "%.1f".format(b / 1e9)

    private val IQ = Regex("""iq\d_?[a-z0-9]+""")

    /** NPU 的 llama.cpp 不會算的壓縮格式（從檔名看，例如「IQ4_XS」）；可以的是 null。硬放上去幾乎每一步都會退回 CPU。 */
    fun unsupportedFormat(fileName: String): String? =
        IQ.find(fileName.lowercase())?.value?.takeIf { !it.startsWith("iq4_nl") && !it.startsWith("iq4nl") }?.uppercase()

    private const val SINGLE = "npu"
}
