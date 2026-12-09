package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * sherpa-onnx 的原生函式庫和 Kotlin 設定類別必須是同一個版本，
 * 否則 JNI 讀不到欄位，App 載入語音模型時會被直接關掉（v1.0.0、v1.0.1 的閃退）。
 */
class SherpaVersionTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "scripts/fetch-native-deps.sh").exists() }

    private fun pinned(name: String): String =
        Regex("""(?m)^$name="([^"]+)"""")
            .find(File(root, "scripts/fetch-native-deps.sh").readText())
            ?.groupValues?.get(1) ?: error("fetch-native-deps.sh 沒有 $name")

    @Test
    fun kotlinApiMatchesPinnedCommit() {
        val readme = File(root, "app/src/main/java/com/k2fsa/sherpa/onnx/README.md").readText()
        val sha = pinned("SHERPA_GIT_SHA")
        assertTrue("Kotlin API 說明裡的 commit 不是 $sha", readme.contains("commit：$sha"))
        assertTrue(readme.contains("版本：v${pinned("SHERPA_VERSION")}"))
    }

    @Test
    fun nativeLibraryMatchesPinnedCommit() {
        val so = File(root, "app/src/main/jniLibs/arm64-v8a/libsherpa-onnx-jni.so")
        assumeTrue("還沒執行 scripts/fetch-native-deps.sh", so.exists())
        val sha = pinned("SHERPA_GIT_SHA")
        val text = String(so.readBytes(), Charsets.ISO_8859_1)
        assertTrue("libsherpa-onnx-jni.so 不是 commit $sha 編譯的", text.contains(sha))
        // 新版才有、v2.0.3 的 Kotlin API 沒有的設定類別；出現代表函式庫比 Kotlin 新
        for (newer in listOf("OfflineW2vBertCtcModelConfig", "KaldiModelConfig")) {
            assertEquals("函式庫會讀取 Kotlin 沒有的 $newer", -1, text.indexOf("com/k2fsa/sherpa/onnx/$newer;"))
        }
    }
}
