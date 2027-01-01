import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// 畫面截圖檢查（選用，開發介面時用）：
//   ./gradlew :app:testDebugUnitTest -PvisualCheck --tests '*VisualCheck*'
// 會把各個畫面畫成 PNG 放在 app/build/visual/。平常建置與 CI 不會用到這些相依套件。
val visualCheck = providers.gradleProperty("visualCheck").isPresent

// 測試版（-PbetaApp=true，beta/ 分支的 CI 會加）：名稱加上「測試版」、換成綠色 β 圖示。
// 和正式版是同一個 App（見下面的 applicationId），直接蓋過去，模型和設定都留著。
val betaApp = providers.gradleProperty("betaApp").orNull == "true"

// NPU（Snapdragon Hexagon）上的翻譯：Qualcomm GenieX（預編譯的 llama.cpp＋Hexagon 後端）。預設打包；
// -Pnpu=false 不打包（APK 小一些，只剩 CPU）。
val withNpu = providers.gradleProperty("npu").orNull != "false"
val geniexVersion = "0.12.0"

// NPU／GPU 上的語音辨識（SenseVoice）：ONNX Runtime 的 QNN 版。和 NPU 翻譯一起打包（-Pnpu=false 時都不打包）。
// QNN 的 HTP（NPU）函式庫用 GenieX 附的那一份（2.51，探測時實測過），GPU 的 libQnnGpu.so 從 qnn-runtime 拿。
val ortVersion = "1.29.0"
val qnnRuntimeVersion = "2.53.0"

// ONNX Runtime 只能有一份 libonnxruntime.so：打包 QNN 版（1.29）時，sherpa-onnx 帶的那份（1.28.2）不打包，
// sherpa-onnx 也改用 1.29 的。sherpa 的函式庫要求符號版本 VERS_1.28.2，1.29 的只提供 VERS_1.29.0，
// Android 的載入器會拒絕：把 sherpa 函式庫裡的版本需求改寫成 VERS_1.29.0（C API 向下相容，用的是同一組函式）。
// 探測 App 用同樣的做法跑過 sherpa-onnx 的語音辨識。
val ortJniDir = layout.buildDirectory.dir("generated/ort-jni")

/** 改寫 ELF 的 .gnu.version_r 裡對 [lib] 的版本需求（字串長度必須相同）。回傳改了幾個。 */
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

val copyOrtJni by tasks.registering(Sync::class) {
    from("src/main/jniLibs") { exclude("**/libonnxruntime.so") }
    into(ortJniDir)
    doLast {
        val f = ortJniDir.get().file("arm64-v8a/libsherpa-onnx-jni.so").asFile
        val n = patchVerneed(f, "libonnxruntime.so", "VERS_$ortVersion")
        logger.lifecycle("libsherpa-onnx-jni.so：改寫 $n 個 libonnxruntime.so 的版本需求為 VERS_$ortVersion")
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

// Material 圖示：完整的圖示庫有一萬多個圖示，App 只用到一百多個，沒有 R8 的話會整包進 APK。
// 發行版只打包原始碼裡有 import 的那些（自動掃描，新增圖示不用改這裡）；圖示的內容不變，其他程式庫也完全不動。
// debug 版用完整的，Android Studio 才找得到還沒用過的圖示。漏掉的話發行版會編譯失敗，不會到手機上才出錯。
val iconsVersion = "1.7.8"
val iconsFull by configurations.creating { isTransitive = false }
val usedIcons = provider {
    val import = Regex("""^import androidx\.compose\.material\.icons\.([a-z.]+)\.([A-Z0-9_]\w*)""", RegexOption.MULTILINE)
    fileTree("src") { include("**/*.kt") }.files
        .flatMap { f -> import.findAll(f.readText()).map { "${it.groupValues[1].replace('.', '/')}/${it.groupValues[2]}Kt.class" } }
        .toSortedSet()
}
val trimIcons by tasks.registering(Jar::class) {
    archiveFileName = "material-icons-used.jar"
    destinationDirectory = layout.buildDirectory.dir("generated/icons")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    inputs.property("usedIcons", usedIcons)
    from({ iconsFull.map { aar -> zipTree(zipTree(aar).matching { include("classes.jar") }.singleFile) } })
    val base = "androidx/compose/material/icons/"
    // 只掃一次原始碼：provider 每次 get() 都會重算，放在下面的條件裡會變成每個圖示（一萬多個）都重讀全部原始碼
    val used by lazy { usedIcons.get() }
    // META-INF 的 kotlin_module 要留著：Kotlin 編譯器靠它找到 Icons.Outlined.Xxx 這種擴充屬性
    include { it.isDirectory || it.path.startsWith("META-INF/") || it.path.removePrefix(base) in used }
    includeEmptyDirs = false
}

// 發行版簽章（選用）：在專案根目錄的 keystore.properties 填 storeFile、storePassword、keyAlias、keyPassword
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "tw.jptranslator"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        // 1.9.2 起正式版改用原本測試版的套件名稱：Android 靠它認 App，沿用才能保留手機上已經下載好的模型。
        // 不要改回 tw.jptranslator（1.9.1 以前的正式版），改了就會變成另一個 App，模型全部要重新下載。
        applicationId = "tw.jptranslator.beta"
        // App 本身和預設口味（櫻粉梅子）的名稱與圖示；測試版加上「測試版」和 β，才分得出來。
        // 其他口味的名稱、圖示固定寫在 AndroidManifest.xml 的 activity-alias
        manifestPlaceholders["appLabel"] = if (betaApp) "翻譯飯糰 測試版" else "@string/app_name"
        manifestPlaceholders["appIcon"] = if (betaApp) "@mipmap/ic_launcher_beta" else "@mipmap/bento_plum"
        manifestPlaceholders["appIconRound"] = if (betaApp) "@mipmap/ic_launcher_beta" else "@mipmap/bento_plum_round"
        manifestPlaceholders["tileScreenLabel"] = if (betaApp) "螢幕翻譯（測試版）" else "@string/tile_screen"
        manifestPlaceholders["tileSubtitlesLabel"] = if (betaApp) "即時字幕（測試版）" else "@string/tile_subtitles"
        buildConfigField("boolean", "BETA_APP", betaApp.toString())
        // ROG Phone 9 出廠是 Android 15
        minSdk = 33
        targetSdk = 35
        versionCode = 62
        versionName = "2.0.1-beta1"
        // 只有一個檢查：螢幕翻譯的疊圖在真的 Android 上看不看得到原文（scripts/overlay-test.sh）
        testInstrumentationRunner = "tw.jptranslator.OverlayCheck"

        buildConfigField("boolean", "WITH_NPU", withNpu.toString())

        ndk {
            // ROG Phone 9（Snapdragon 8 Elite）只需要 64 位元 ARM
            abiFilters += listOf("arm64-v8a")
        }
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DCMAKE_BUILD_TYPE=Release",
                    "-DANDROID_STL=c++_shared",
                    "-DGGML_CPU_KLEIDIAI=" + if (project.findProperty("llamaKleidiai") == "true") "ON" else "OFF",
                )
                cppFlags += listOf("-O3", "-fexceptions", "-frtti")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    signingConfigs {
        if (keystoreProps.isNotEmpty()) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            // 原生程式一律用 Release 最佳化編譯，debug 版的翻譯速度才不會差太多
            externalNativeBuild { cmake { arguments += "-DCMAKE_BUILD_TYPE=Release" } }
        }
        release {
            // Anthropic SDK 依賴 Jackson + Kotlin 反射，R8 縮減後容易在執行時才出錯；
            // 先不縮減（APK 較大但穩定）。要試縮減可用 -PenableR8=true，規則在 proguard-rules.pro。
            val r8 = project.findProperty("enableR8") == "true"
            isMinifyEnabled = r8
            isShrinkResources = r8
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        dex {
            // minSdk 28 以上預設把 dex 原封不動放進 APK（不壓縮）；這個 App 的 dex 超過 100 MB，壓縮後約三分之一。
            // 只是包裝方式不同：安裝時系統會解出同樣的 dex 再編譯，執行的程式碼完全一樣。
            useLegacyPackaging = true
        }
        jniLibs {
            // ggml 會在執行時從 nativeLibraryDir 載入最適合這顆 CPU 的後端 .so，
            // 所以原生函式庫要解壓到檔案系統，不能留在 APK 裡
            useLegacyPackaging = true
            // GenieX 附的東西。注意：GenieXSdk.init() 固定要找到 llama_cpp 和 qairt 兩個外掛，少一個就整個初始化失敗
            // （beta1～beta7 就是排除了 qairt，NPU 翻譯從來沒有啟動過）。所以 libgeniex*.so 和它們要的函式庫都要留著，
            // 排除的清單和實測過的探測 App 相同；scripts/check-apk-libs.py 會在 CI 檢查。
            excludes += listOf(
                // QNN：只留 HTP（V79＝Snapdragon 8 Elite）、GPU、System、在手機上編譯圖用的 HtpPrepare 與 NetRun；
                // 其他世代、舊款 HTA、DSP、效能分析、除錯工具都不需要
                "**/libQnnDsp*.so",
                "**/libQnnHtpV6*.so",
                "**/libQnnHtpV73*.so",
                "**/libQnnHtpV75*.so",
                "**/libQnnHtpV81*.so",
                "**/libQnnHtpV85*.so",
                "**/libQnnNetRunDirectV81*.so",
                "**/libQnnHta*.so",
                "**/libQnn*ProfilingReader.so",
                "**/libQnnSaver.so",
                "**/libQnnHtpV79CalculatorStub.so",
                "**/libhta_hexagon_runtime_*.so",
                "**/libPlatformValidatorShared.so",
                "**/libCalculator_skel.so",
                "**/libcalculator.so",
            )
        }
        resources {
            excludes += listOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/DEPENDENCIES",
                "/META-INF/LICENSE*",
                "/META-INF/NOTICE*",
                "/META-INF/INDEX.LIST",
                // GraalVM 用的反射設定，Android 用不到
                "/META-INF/native-image/**",
                // BouncyCastle（pdfbox 帶進來的）裡 Picnic、SIKE 兩種後量子密碼的參數表，共 4 MB。
                // 只有用這兩種演算法時才會讀，PDF 不會用到（PackagingTest 會檢查）；程式碼都留著
                "/org/bouncycastle/pqc/crypto/picnic/*.properties",
                "/org/bouncycastle/pqc/crypto/sike/*.properties",
            )
        }
    }

    androidResources {
        // 模型與字典不要再壓縮，讀取比較快
        noCompress += listOf("onnx", "txt")
    }

    // NPU 後端只在打包 GenieX 時編譯（src/npu）；不打包時換成回傳 null 的版本（src/noNpu）
    sourceSets["main"].java.srcDir(if (withNpu) "src/npu/java" else "src/noNpu/java")
    if (withNpu) {
        // 原生函式庫：sherpa-onnx 改寫過的那一份（不含 1.28.2 的 libonnxruntime.so）＋ libQnnGpu.so
        sourceSets["main"].jniLibs.setSrcDirs(listOf(ortJniDir, qnnExtraDir))
    }

    if (visualCheck) {
        sourceSets["test"].java.srcDir("src/visualTest/java")
        testOptions.unitTests.isIncludeAndroidResources = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// SherpaVersionTest 會檢查原生函式庫的版本；函式庫或下載腳本改了就要重跑
if (withNpu) tasks.named("preBuild") { dependsOn(copyOrtJni, extractQnnExtra) }

tasks.withType<Test>().configureEach {
    inputs.files(fileTree("src/main/jniLibs"), rootProject.file("scripts/fetch-native-deps.sh"))
        .withPropertyName("nativeLibs")
    // 文字辨識（PP-OCR）的實機模型測試（選用）：-PocrLab=<資料夾>，裡面放模型、電腦版的 JNI 函式庫和測試影像。
    // 沒給就只跑不需要模型的測試。
    providers.gradleProperty("ocrLab").orNull?.let {
        systemProperty("ocrLab", it)
        jvmArgs("-Xcheck:jni")
        testLogging.showStandardStreams = true
    }
    // 翻譯引擎的實機模型測試（選用）：-PllmLab=<資料夾>，裡面是電腦版編好的 libllama-jni.so（build/）與後端（build/bin/）。
    providers.gradleProperty("llmLab").orNull?.let { lab ->
        systemProperty("llmLab", lab)
        providers.gradleProperty("llmModels").orNull?.let { systemProperty("llmModels", it) }
        jvmArgs("-Djava.library.path=$lab/build")
        environment("LD_LIBRARY_PATH", "$lab/build/bin:$lab/build")
        testLogging.showStandardStreams = true
    }
    if (visualCheck) {
        systemProperty("roborazzi.test.record", "true")
        // 用哪一種包裝畫：-PvisualSkin=MANGA（AIZOME、SUMI、TILE）；不給是原味
        providers.gradleProperty("visualSkin").orNull?.let { systemProperty("visualSkin", it) }
        providers.gradleProperty("visualFontScale").orNull?.let { systemProperty("visualFontScale", it) }
        // 一百多張整頁截圖在同一個 JVM 裡畫，預設的 512 MB 不夠
        maxHeapSize = "3g"
        // 截圖測試彼此獨立，分給三個 JVM 同時跑
        maxParallelForks = 3
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.12.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core:$iconsVersion")
    // 完整的圖示庫只給 debug 版；發行版用挑過的（見上面的 trimIcons）
    debugImplementation("androidx.compose.material:material-icons-extended:$iconsVersion")
    iconsFull("androidx.compose.material:material-icons-extended-android:$iconsVersion@aar")
    releaseImplementation(files(trimIcons))
    debugImplementation("androidx.compose.ui:ui-tooling")
    if (visualCheck) {
        testImplementation("org.robolectric:robolectric:4.18.1")
        testImplementation("io.github.takahirom.roborazzi:roborazzi:1.81.0")
        testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.81.0")
        testImplementation(composeBom)
        testImplementation("androidx.compose.ui:ui-test-junit4")
        debugImplementation("androidx.compose.ui:ui-test-manifest")
    }

    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.12.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-service:2.10.0")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")

    // 相機與照片文字辨識（ML Kit 內建模型，離線可用）
    val camerax = "1.5.2"
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    implementation("com.google.mlkit:text-recognition-japanese:16.0.1")
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")

    // 語音辨識的備用方式：Google ML Kit 的裝置上語音辨識（基本模式，靠 Google Play 服務）
    implementation("com.google.mlkit:genai-speech-recognition:1.0.0-beta1")

    // 模型下載
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // 文件翻譯：PDF 直接讀裡面的文字（不是把頁面當圖片辨識）；EPUB 的內文是 HTML
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation("org.jsoup:jsoup:1.18.3")

    // 雲端備援：Claude API
    implementation("com.anthropic:anthropic-java:3.17.0")

    if (withNpu) {
        // ONNX Runtime 的 QNN 版（MIT）：NPU／GPU 上的 SenseVoice。它依賴的 qnn-runtime 2.42 不要，用 GenieX 附的 QNN
        implementation("com.microsoft.onnxruntime:onnxruntime-android-qnn:$ortVersion") {
            exclude(group = "com.qualcomm.qti", module = "qnn-runtime")
        }
        qnnExtra("com.qualcomm.qti:qnn-runtime:$qnnRuntimeVersion@aar")
        // Qualcomm GenieX（BSD-3-Clause＋Qualcomm 條款）：NPU 上跑同一個 GGUF。見 engine/llm/GenieXLlmBackend.kt
        implementation("com.qualcomm.qti:geniex-android:$geniexVersion")
    }

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}
