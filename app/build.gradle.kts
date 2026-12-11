import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// 畫面截圖檢查（選用，開發介面時用）：
//   ./gradlew :app:testDebugUnitTest -PvisualCheck [-PvisualStyle=STATION] --tests '*VisualCheck*'
// 會把各個畫面畫成 PNG 放在 app/build/visual/。平常建置與 CI 不會用到這些相依套件。
val visualCheck = providers.gradleProperty("visualCheck").isPresent

// NPU（Snapdragon Hexagon）上的翻譯：Qualcomm GenieX（預編譯的 llama.cpp＋Hexagon 後端）。預設打包；
// -Pnpu=false 不打包（APK 小一些，只剩 CPU）。
val withNpu = providers.gradleProperty("npu").orNull != "false"
val geniexVersion = "0.12.0"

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
        applicationId = "tw.jptranslator"
        // ROG Phone 9 出廠是 Android 15
        minSdk = 33
        targetSdk = 35
        versionCode = 16
        versionName = "1.8.0-beta1"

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
        jniLibs {
            // ggml 會在執行時從 nativeLibraryDir 載入最適合這顆 CPU 的後端 .so，
            // 所以原生函式庫要解壓到檔案系統，不能留在 APK 裡
            useLegacyPackaging = true
            // GenieX 附的東西，這裡只用到 llama.cpp（含 Hexagon NPU 後端）和它的 JNI：
            excludes += listOf(
                // QAIRT（AI Hub 預編譯模型）執行環境：實測沒有適合的翻譯模型，不用
                "**/libgeniex_plugin_qairt.so",
                "**/libgeniex_vlm.so",
                "**/libgeniex_core.so",
                "**/libgeniex-proc.so",
                "**/libgeniex-proc-vision.so",
                // QNN 執行函式庫（QAIRT 用；llama.cpp 的 Hexagon 後端不需要）
                "**/libQnn*.so",
                "**/libhta_hexagon_runtime_*.so",
                "**/libPlatformValidatorShared.so",
                "**/libCalculator_skel.so",
                "**/libcalculator.so",
                // 沒有人用的 OpenMP（GenieX 的 llama.cpp 不連結它）。
                // Hexagon 後端各代（libggml-htp-v73～v85，各約 1 MB）都留著，其他 Snapdragon 手機才能用
                "**/libomp.so",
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
            )
        }
    }

    androidResources {
        // 模型與字典不要再壓縮，讀取比較快
        noCompress += listOf("onnx", "txt")
    }

    // NPU 後端只在打包 GenieX 時編譯（src/npu）；不打包時換成回傳 null 的版本（src/noNpu）
    sourceSets["main"].java.srcDir(if (withNpu) "src/npu/java" else "src/noNpu/java")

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
        // 要畫哪一種介面風格（WAFU、STATION、HUD、MAGAZINE），沒指定就是和風
        providers.gradleProperty("visualStyle").orNull?.let { systemProperty("visualStyle", it) }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.12.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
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

    // 雲端備援：Claude API
    implementation("com.anthropic:anthropic-java:3.17.0")

    if (withNpu) {
        // Qualcomm GenieX（BSD-3-Clause＋Qualcomm 條款）：NPU 上跑同一個 GGUF。見 engine/llm/GenieXLlmBackend.kt
        implementation("com.qualcomm.qti:geniex-android:$geniexVersion")
    }

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}
