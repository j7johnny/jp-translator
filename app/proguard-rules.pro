# ── sherpa-onnx：JNI 用欄位名稱讀取設定物件，不能混淆或移除 ─────────
-keep class com.k2fsa.sherpa.onnx.** { *; }

# ── llama.cpp JNI ───────────────────────────────────────────
-keep class tw.jptranslator.engine.llm.LlamaNative { *; }
# 原生程式用名稱找回呼的方法（next / onToken / onDone）
-keep interface tw.jptranslator.engine.llm.LlamaNative$* { *; }
-keep class * implements tw.jptranslator.engine.llm.LlamaNative$RunCallback { *; }
-keepclasseswithmembernames class * { native <methods>; }

# ── 文字辨識（PP-OCR）的 ONNX Runtime JNI ─────────────────────
-keep class tw.jptranslator.engine.ocr.OrtNative { *; }
-keep class tw.jptranslator.engine.asr.OrtAsrNative { *; }

# ── Anthropic Java SDK（用 Jackson 反射序列化）──────────────────
-keep class com.anthropic.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-keep class kotlin.Metadata { *; }
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations
-dontwarn com.fasterxml.jackson.databind.ext.**
-dontwarn java.beans.**
-dontwarn org.w3c.dom.bootstrap.**
-dontwarn javax.annotation.**
-dontwarn org.slf4j.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn org.jetbrains.annotations.**
-dontwarn kotlinx.coroutines.reactive.**
-dontwarn reactor.**
-dontwarn io.swagger.**

# ── OkHttp ──────────────────────────────────────────────────
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# ── kotlinx.serialization ───────────────────────────────────
-keepclassmembers @kotlinx.serialization.Serializable class ** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class ** {
    kotlinx.serialization.KSerializer serializer(...);
}
