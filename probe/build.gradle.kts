// 推論探測 App（技術探測工具，不是翻譯 App 的另一個版本）。
// applicationId 和正式版不同，可以同時裝在手機上。
//
// 建置選項（加在 ./gradlew -p probe ... 後面）：
//   -PprobeOpencl=false  不編 llama.cpp 的 OpenCL 後端（預設會編）
//   -PprobeQnn=false     不打包 Qualcomm QNN 執行函式庫（預設會打包，APK 會大約多 25 MB）

plugins {
    id("com.android.application") version "8.13.2"
    id("org.jetbrains.kotlin.android") version "2.3.0"
}

val withOpencl = providers.gradleProperty("probeOpencl").orNull != "false"
val withQnn = providers.gradleProperty("probeQnn").orNull != "false"
val qnnVersion = "2.53.0"

// sherpa-onnx 的 Kotlin 介面和原生函式庫必須是同一個版本：直接用正式版那一份（不修改 ../app）
val sherpaKotlinDir = layout.buildDirectory.dir("generated/sherpa-kotlin")
val copySherpaKotlin by tasks.registering(Sync::class) {
    from(rootProject.file("../app/src/main/java")) { include("com/k2fsa/**/*.kt") }
    into(sherpaKotlinDir)
}

android {
    namespace = "tw.jptranslator.probe"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "tw.jptranslator.probe"
        minSdk = 33
        targetSdk = 35
        versionCode = 1
        versionName = "probe-0.1.0"

        ndk { abiFilters += listOf("arm64-v8a") }
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DCMAKE_BUILD_TYPE=Release",
                    "-DANDROID_STL=c++_shared",
                    "-DPROBE_OPENCL=" + if (withOpencl) "ON" else "OFF",
                )
                cppFlags += listOf("-O3", "-fexceptions", "-frtti")
            }
        }
        buildConfigField("boolean", "WITH_OPENCL", withOpencl.toString())
        buildConfigField("boolean", "WITH_QNN", withQnn.toString())
        buildConfigField("String", "QNN_VERSION", "\"$qnnVersion\"")
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    buildTypes {
        debug {
            externalNativeBuild { cmake { arguments += "-DCMAKE_BUILD_TYPE=Release" } }
        }
        release {
            isMinifyEnabled = false
            // 探測工具不需要正式簽章：用 debug 金鑰簽，直接可以安裝
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    sourceSets["main"].apply {
        java.srcDir(sherpaKotlinDir)
        // sherpa-onnx 的 .so 由 ../scripts/fetch-native-deps.sh 下載到正式版的資料夾，這裡共用
        jniLibs.srcDir(rootProject.file("../app/src/main/jniLibs"))
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { buildConfig = true }

    packaging {
        jniLibs {
            // ggml 在執行時從 nativeLibraryDir 載入 CPU / OpenCL 後端；QNN 的 HTP skel 也要從檔案系統讀，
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
                // 線上編譯圖用的（80 MB），只測載入與建立 context 用不到
                "**/libQnnHtpPrepare.so",
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

tasks.named("preBuild") { dependsOn(copySherpaKotlin) }

dependencies {
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    if (withQnn) {
        // Qualcomm 在 Maven Central 發佈的 QNN 執行函式庫（libQnnHtp.so、libQnnHtpV79Skel.so…），不需要 QNN SDK
        implementation("com.qualcomm.qti:qnn-runtime:$qnnVersion")
    }
}
