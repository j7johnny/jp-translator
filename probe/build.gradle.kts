// 推論探測 App（技術探測工具，不是翻譯 App 的另一個版本）。
// applicationId 和正式版不同，可以同時裝在手機上。
//
// 建置選項（加在 ./gradlew -p probe ... 後面，預設全部開啟）：
//   -PprobeOpencl=false    不編 llama.cpp 的 OpenCL 後端
//   -PprobeVulkan=false    不編 llama.cpp 的 Vulkan 後端（編著色器要比較久）
//   -PprobeKleidiai=false  不另外編 KleidiAI 版的 CPU 後端
//   -PprobeGeniex=false    不打包 Qualcomm GenieX（llama.cpp＋Hexagon NPU 預編譯版、AI Hub 模型執行環境）
//   -PprobeOrtQnn=false    不打包 ONNX Runtime（QNN 版）
//   -PprobeQnn=false       不打包任何 QNN 函式庫（GenieX、ONNX Runtime QNN 也會一起關掉）

import java.nio.ByteBuffer
import java.nio.ByteOrder

plugins {
    id("com.android.application") version "8.13.2"
    id("org.jetbrains.kotlin.android") version "2.3.0"
}

fun flag(name: String) = providers.gradleProperty(name).orNull != "false"

val withOpencl = flag("probeOpencl")
val withVulkan = flag("probeVulkan")
val withKleidiai = flag("probeKleidiai")
val withQnn = flag("probeQnn")
val withGeniex = withQnn && flag("probeGeniex")
val withOrtQnn = withQnn && flag("probeOrtQnn")

// GenieX 自帶 QNN 2.51 的 HTP 函式庫；不打包 GenieX 時才改用 qnn-runtime 2.53
val geniexVersion = "0.12.0"
val ortVersion = "1.29.0"
val qnnRuntimeVersion = "2.53.0"
val qnnDescription = if (withGeniex) "GenieX $geniexVersion 內附的 QNN（HTP）＋ qnn-runtime $qnnRuntimeVersion 的 libQnnGpu.so" else "qnn-runtime $qnnRuntimeVersion"

// sherpa-onnx 的 Kotlin 介面和原生函式庫必須是同一個版本：直接用正式版那一份（不修改 ../app）
val sherpaKotlinDir = layout.buildDirectory.dir("generated/sherpa-kotlin")
val copySherpaKotlin by tasks.registering(Sync::class) {
    from(rootProject.file("../app/src/main/java")) { include("com/k2fsa/**/*.kt") }
    into(sherpaKotlinDir)
}

// sherpa-onnx 的 .so 由 ../scripts/fetch-native-deps.sh 下載到正式版的資料夾，這裡複製一份。
// 打包 ONNX Runtime（QNN 版）時，兩邊都有 libonnxruntime.so：只留 QNN 版那份（1.29），sherpa 也改用它。
// sherpa 的函式庫要求符號版本 VERS_1.28.2，1.29 的只提供 VERS_1.29.0，Android 的載入器會拒絕：
// 把 sherpa 函式庫裡的版本需求改寫成 VERS_1.29.0（ONNX Runtime 的 C API 向下相容，用的是同一組函式）。
val sherpaJniDir = layout.buildDirectory.dir("generated/sherpa-jni")
val ortSymbolVersion = "VERS_$ortVersion"

/** 改寫 ELF 的 .gnu.version_r 裡對 libonnxruntime.so 的版本需求（字串長度必須相同）。回傳改了幾個。 */
fun patchVerneed(file: File, lib: String, to: String): Int {
    val b = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
    fun str(off: Int): String {
        var e = off
        while (b.get(e).toInt() != 0) e++
        return String(b.array(), off, e - off, Charsets.US_ASCII)
    }
    fun elfHash(s: String): Int {
        var h = 0L
        for (c in s) {
            h = (h shl 4) + c.code
            val g = h and 0xf0000000L
            if (g != 0L) h = h xor (g ushr 24)
            h = h and g.inv() and 0xffffffffL
        }
        return h.toInt()
    }
    require(b.getInt(0) == 0x464c457f && b.get(4).toInt() == 2) { "${file.name} 不是 64 位元 ELF" }
    val shoff = b.getLong(0x28).toInt()
    val shentsize = b.getShort(0x3a).toInt()
    val shnum = b.getShort(0x3c).toInt()
    fun sh(i: Int) = shoff + i * shentsize
    var patched = 0
    for (i in 0 until shnum) {
        if (b.getInt(sh(i) + 4) != 0x6ffffffe) continue // SHT_GNU_verneed
        val off = b.getLong(sh(i) + 0x18).toInt()
        val strtab = b.getLong(sh(b.getInt(sh(i) + 0x28)) + 0x18).toInt()
        var vn = off
        while (true) {
            val cnt = b.getShort(vn + 2).toInt()
            val fileName = str(strtab + b.getInt(vn + 4))
            var aux = vn + b.getInt(vn + 8)
            repeat(cnt) {
                val nameOff = strtab + b.getInt(aux + 8)
                val name = str(nameOff)
                if (fileName == lib && name != to) {
                    require(name.length == to.length) { "${file.name}：$name 和 $to 長度不同，無法改寫" }
                    to.toByteArray(Charsets.US_ASCII).forEachIndexed { k, v -> b.put(nameOff + k, v) }
                    b.putInt(aux, elfHash(to))
                    patched++
                }
                aux += b.getInt(aux + 12)
            }
            val next = b.getInt(vn + 12)
            if (next == 0) break
            vn += next
        }
    }
    file.writeBytes(b.array())
    return patched
}

val copySherpaJni by tasks.registering(Sync::class) {
    from(rootProject.file("../app/src/main/jniLibs")) {
        if (withOrtQnn) exclude("**/libonnxruntime.so")
    }
    into(sherpaJniDir)
    if (withOrtQnn) doLast {
        val f = sherpaJniDir.get().file("arm64-v8a/libsherpa-onnx-jni.so").asFile
        val n = patchVerneed(f, "libonnxruntime.so", ortSymbolVersion)
        logger.lifecycle("libsherpa-onnx-jni.so：改寫 $n 個 libonnxruntime.so 的版本需求為 $ortSymbolVersion")
    }
}

// GenieX 沒有 QNN 的 GPU 後端：從 qnn-runtime 只拿 libQnnGpu.so
val qnnExtra by configurations.creating { isTransitive = false }
val qnnExtraDir = layout.buildDirectory.dir("generated/qnn-extra-jni")
val extractQnnExtra by tasks.registering(Sync::class) {
    from({ qnnExtra.map { zipTree(it) } }) {
        include("jni/arm64-v8a/libQnnGpu.so")
        eachFile { path = "arm64-v8a/$name" }
    }
    includeEmptyDirs = false
    into(qnnExtraDir)
}

android {
    namespace = "tw.jptranslator.probe"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "tw.jptranslator.probe"
        minSdk = 33
        targetSdk = 35
        versionCode = 11
        versionName = "probe-0.9.0"

        ndk { abiFilters += listOf("arm64-v8a") }
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DCMAKE_BUILD_TYPE=Release",
                    "-DANDROID_STL=c++_shared",
                    "-DPROBE_OPENCL=" + if (withOpencl) "ON" else "OFF",
                    "-DPROBE_VULKAN=" + if (withVulkan) "ON" else "OFF",
                    "-DPROBE_KLEIDIAI=" + if (withKleidiai) "ON" else "OFF",
                )
                cppFlags += listOf("-O3", "-fexceptions", "-frtti")
            }
        }
        buildConfigField("boolean", "WITH_OPENCL", withOpencl.toString())
        buildConfigField("boolean", "WITH_VULKAN", withVulkan.toString())
        buildConfigField("boolean", "WITH_KLEIDIAI", withKleidiai.toString())
        buildConfigField("boolean", "WITH_QNN", withQnn.toString())
        buildConfigField("boolean", "WITH_GENIEX", withGeniex.toString())
        buildConfigField("boolean", "WITH_ORT_QNN", withOrtQnn.toString())
        buildConfigField("String", "QNN_VERSION", "\"$qnnDescription\"")
        buildConfigField("String", "GENIEX_VERSION", "\"$geniexVersion\"")
        buildConfigField("String", "ORT_VERSION", "\"$ortVersion\"")
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    // 0.8.1：CI 用 repo secrets 裡正式版的金鑰簽章（環境變數 PROBE_STORE_FILE 等）。之前用 debug 金鑰，
    // CI 每次建置都是新的金鑰，簽章不同就不能覆蓋安裝，只能先移除（模型和設定也一起被刪）。
    // 本機沒有設定時照舊用 debug 金鑰。
    val probeStore = System.getenv("PROBE_STORE_FILE")?.takeIf { it.isNotBlank() && file(it).exists() }
    signingConfigs {
        if (probeStore != null) create("probe") {
            storeFile = file(probeStore)
            storePassword = System.getenv("PROBE_STORE_PASSWORD")
            keyAlias = System.getenv("PROBE_KEY_ALIAS")
            keyPassword = System.getenv("PROBE_KEY_PASSWORD")
        }
    }
    val probeSigning = signingConfigs.findByName("probe") ?: signingConfigs.getByName("debug")

    buildTypes {
        debug {
            externalNativeBuild { cmake { arguments += "-DCMAKE_BUILD_TYPE=Release" } }
            signingConfig = probeSigning
        }
        release {
            isMinifyEnabled = false
            signingConfig = probeSigning
        }
    }

    sourceSets["main"].apply {
        java.srcDir(sherpaKotlinDir)
        jniLibs.srcDir(sherpaJniDir)
        if (withGeniex) jniLibs.srcDir(qnnExtraDir)
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { buildConfig = true }

    packaging {
        jniLibs {
            // ggml 在執行時從 nativeLibraryDir 載入 CPU / OpenCL / Vulkan 後端；QNN 的 HTP skel 也要從檔案系統讀，
            // 所以原生函式庫一律解壓出來
            useLegacyPackaging = true
            excludes += listOf(
                // 只在編譯時連結用的 OpenCL ICD loader；執行時要用手機內建的 libOpenCL.so
                "**/libOpenCL.so",
                // QNN：ROG Phone 9（Snapdragon 8 Elite）的 NPU 是 Hexagon V79，其他世代的不需要
                "**/libQnnDsp*.so",
                "**/libQnnHtpV6*.so",
                "**/libQnnHtpV73*.so",
                "**/libQnnHtpV75*.so",
                "**/libQnnHtpV81*.so",
                "**/libQnnHtpV85*.so",
                "**/libQnnNetRunDirectV81*.so",
                "**/libggml-htp-v73.so",
                "**/libggml-htp-v75.so",
                "**/libggml-htp-v81.so",
                "**/libggml-htp-v85.so",
                // GenieX 附的、這裡用不到的：舊款 HTA、效能分析讀取器、平台驗證工具
                "**/libQnnHta*.so",
                "**/libhta_hexagon_runtime_*.so",
                "**/libQnn*ProfilingReader.so",
                "**/libQnnSaver.so",
                "**/libPlatformValidatorShared.so",
                "**/libCalculator_skel.so",
                "**/libcalculator.so",
                "**/libQnnHtpV79CalculatorStub.so",
            )
            if (!withOrtQnn) {
                // 只有 ONNX Runtime 的 QNN 執行方式需要在手機上編譯圖（88 MB）
                excludes += "**/libQnnHtpPrepare.so"
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

tasks.named("preBuild") { dependsOn(copySherpaKotlin, copySherpaJni, extractQnnExtra) }

dependencies {
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    // v0.8：Google ML Kit GenAI（裝置上的語音辨識、語音翻譯、Gemini Nano；靠手機的 AICore／Google 語音服務）
    implementation("com.google.mlkit:genai-speech-recognition:1.0.0-beta1")
    implementation("com.google.mlkit:genai-speech-translation:1.0.0-alpha1")
    implementation("com.google.mlkit:genai-prompt:1.0.0")
    // v0.9：經典版 ML Kit 翻譯（裝置上的翻譯模型）
    implementation("com.google.mlkit:translate:17.0.3")
    if (withGeniex) {
        // Qualcomm GenieX（BSD-3-Clause＋Qualcomm 使用條款）：預編譯的 llama.cpp（含 Hexagon NPU 後端）、
        // AI Hub 預編譯模型執行環境，以及 QNN 2.51 的 HTP 函式庫
        implementation("com.qualcomm.qti:geniex-android:$geniexVersion")
        qnnExtra("com.qualcomm.qti:qnn-runtime:$qnnRuntimeVersion@aar")
    } else if (withQnn) {
        // Qualcomm 在 Maven Central 發佈的 QNN 執行函式庫（libQnnHtp.so、libQnnHtpV79Skel.so…），不需要 QNN SDK
        implementation("com.qualcomm.qti:qnn-runtime:$qnnRuntimeVersion")
    }
    if (withOrtQnn) {
        // ONNX Runtime 的 QNN 版（含 QNN、NNAPI、XNNPACK 執行方式）。它依賴的 qnn-runtime 2.42 不要，
        // 用上面那一份 QNN 函式庫
        implementation("com.microsoft.onnxruntime:onnxruntime-android-qnn:$ortVersion") {
            exclude(group = "com.qualcomm.qti", module = "qnn-runtime")
        }
    }
}
