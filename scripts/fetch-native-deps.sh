#!/usr/bin/env bash
# 下載編譯 App 需要、但不放進版本控制的原生元件：
#   1. llama.cpp 原始碼（本地 LLM 翻譯引擎，由 CMake 一起編譯）
#   2. sherpa-onnx 預編譯 Android 函式庫（本地語音辨識 / VAD）
#   3. silero VAD 模型（約 1.8 MB，打包進 APK）
#   4. OpenCC 簡繁轉換字典（台灣正體 s2twp，打包進 APK）
#   5. ONNX Runtime 的標頭檔（文字辨識 PP-OCR 的 JNI 用；函式庫本身用 sherpa-onnx 帶的那一份）
#
# 用法：在 android/ 目錄執行  ./scripts/fetch-native-deps.sh
# 已存在的項目會跳過；加 --force 重新下載。
set -euo pipefail

LLAMA_TAG="b13044"
OPENCC_TAG="ver.1.4.2"

# sherpa-onnx：原生函式庫和 app/src/main/java/com/k2fsa/sherpa/onnx/*.kt 必須來自
# 同一個版本。JNI 會依欄位名稱讀取 Kotlin 設定物件，少一個欄位，App 就會在載入
# 語音模型時直接被 Android 關掉（JNI DETECTED ERROR: fid == null）。
#   - 只從 GitHub 官方 Release 下載（以 tag 編譯、不會被覆蓋），並核對 SHA-256。
#   - SHERPA_GIT_SHA 是這版函式庫內嵌的 commit；已存在的檔案不符就重新下載。
#   - 升級時三者一起改，並把 Kotlin 檔換成同一個 tag 的 sherpa-onnx/kotlin-api/。
SHERPA_VERSION="2.0.3"
SHERPA_GIT_SHA="38016c6e"
SHERPA_SHA256="2a30b222abae6d5cf544df4a1c27944279449c25dbb9c755097189cb45db1df0"

# ONNX Runtime：只需要標頭檔，版本要和 sherpa-onnx 帶的 libonnxruntime.so 相同。
# 升級 sherpa-onnx 之後用 `strings libonnxruntime.so | grep VERS_` 看版本，這裡一起改。
ORT_VERSION="1.28.2"
ORT_SHA256="d7209b8751b27b862b0c76332c2e20e203396edb5dab700ecf4bb485cf147415"

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
THIRD_PARTY="$ROOT/third_party"
APP="$ROOT/app/src/main"
FORCE="${1:-}"

mkdir -p "$THIRD_PARTY" "$APP/jniLibs/arm64-v8a" "$APP/assets/opencc"

# ── 1. llama.cpp ─────────────────────────────────────────────
if [[ "$FORCE" == "--force" ]]; then rm -rf "$THIRD_PARTY/llama.cpp"; fi
if [[ ! -f "$THIRD_PARTY/llama.cpp/CMakeLists.txt" ]]; then
  echo "▶ 下載 llama.cpp $LLAMA_TAG"
  git clone --depth 1 --branch "$LLAMA_TAG" https://github.com/ggml-org/llama.cpp "$THIRD_PARTY/llama.cpp"
else
  echo "✓ llama.cpp 已存在"
fi

# ── 2. sherpa-onnx（只需要 arm64-v8a，ROG Phone 9 是 64 位元 ARM）────────
SHERPA_SO="$APP/jniLibs/arm64-v8a/libsherpa-onnx-jni.so"
sherpa_matches() {
  [[ -f "$SHERPA_SO" && -f "$APP/jniLibs/arm64-v8a/libonnxruntime.so" ]] \
    && LC_ALL=C grep -qa "$SHERPA_GIT_SHA" "$SHERPA_SO"
}
if [[ "$FORCE" == "--force" ]] || ! sherpa_matches; then
  echo "▶ 下載 sherpa-onnx v$SHERPA_VERSION Android 函式庫（GitHub Release）"
  TMP="$(mktemp -d)"
  curl -fL --retry 3 -o "$TMP/sherpa.tar.bz2" \
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/v${SHERPA_VERSION}/sherpa-onnx-v${SHERPA_VERSION}-android.tar.bz2"
  if ! echo "$SHERPA_SHA256  $TMP/sherpa.tar.bz2" | sha256sum -c --quiet -; then
    echo "✗ sherpa-onnx 檔案的 SHA-256 不符，可能被重新上傳過；不使用。" >&2
    rm -rf "$TMP"; exit 1
  fi
  tar -xjf "$TMP/sherpa.tar.bz2" -C "$TMP" ./jniLibs/arm64-v8a
  cp "$TMP/jniLibs/arm64-v8a/libsherpa-onnx-jni.so" "$TMP/jniLibs/arm64-v8a/libonnxruntime.so" \
    "$APP/jniLibs/arm64-v8a/"
  rm -rf "$TMP"
  if ! sherpa_matches; then
    echo "✗ sherpa-onnx 函式庫不是預期的 commit $SHERPA_GIT_SHA" >&2; exit 1
  fi
else
  echo "✓ sherpa-onnx v$SHERPA_VERSION（$SHERPA_GIT_SHA）已存在"
fi

# ── 3. silero VAD ────────────────────────────────────────────
if [[ "$FORCE" == "--force" || ! -f "$APP/assets/silero_vad.onnx" ]]; then
  echo "▶ 下載 silero_vad.onnx"
  curl -fL --retry 3 -o "$APP/assets/silero_vad.onnx" \
    "https://huggingface.co/csukuangfj/vad/resolve/main/silero_vad.onnx"
else
  echo "✓ silero_vad.onnx 已存在"
fi

# ── 4. OpenCC 字典（Apache-2.0）──────────────────────────────
if [[ "$FORCE" == "--force" || ! -f "$APP/assets/opencc/STPhrases.txt" ]]; then
  echo "▶ 下載 OpenCC 字典 $OPENCC_TAG"
  TMP="$(mktemp -d)"
  git clone --depth 1 --branch "$OPENCC_TAG" https://github.com/BYVoid/OpenCC "$TMP/OpenCC" \
    || git clone --depth 1 https://github.com/BYVoid/OpenCC "$TMP/OpenCC"
  for f in STCharacters STPhrases TWPhrases TWVariants TWVariantsPhrases; do
    cp "$TMP/OpenCC/data/dictionary/$f.txt" "$APP/assets/opencc/"
  done
  cp "$TMP/OpenCC/LICENSE" "$APP/assets/opencc/LICENSE"
  rm -rf "$TMP"
else
  echo "✓ OpenCC 字典已存在"
fi

# ── 5. ONNX Runtime 標頭檔（MIT）──────────────────────────────
ORT_DIR="$THIRD_PARTY/onnxruntime"
if [[ "$FORCE" == "--force" || "$(cat "$ORT_DIR/VERSION_NUMBER" 2>/dev/null)" != "$ORT_VERSION" ]]; then
  echo "▶ 下載 ONNX Runtime $ORT_VERSION 的標頭檔"
  TMP="$(mktemp -d)"
  curl -fL --retry 3 -o "$TMP/ort.tgz" \
    "https://github.com/microsoft/onnxruntime/releases/download/v${ORT_VERSION}/onnxruntime-linux-x64-${ORT_VERSION}.tgz"
  if ! echo "$ORT_SHA256  $TMP/ort.tgz" | sha256sum -c --quiet -; then
    echo "✗ ONNX Runtime 檔案的 SHA-256 不符；不使用。" >&2
    rm -rf "$TMP"; exit 1
  fi
  rm -rf "$ORT_DIR"; mkdir -p "$ORT_DIR"
  tar -xzf "$TMP/ort.tgz" -C "$TMP"
  cp -r "$TMP/onnxruntime-linux-x64-${ORT_VERSION}/include" "$ORT_DIR/include"
  cp "$TMP/onnxruntime-linux-x64-${ORT_VERSION}/LICENSE" "$TMP/onnxruntime-linux-x64-${ORT_VERSION}/VERSION_NUMBER" "$ORT_DIR/"
  rm -rf "$TMP"
else
  echo "✓ ONNX Runtime $ORT_VERSION 標頭檔已存在"
fi
# 標頭檔和 APK 裡的函式庫要是同一版
if ! LC_ALL=C grep -qa "VERS_${ORT_VERSION}" "$APP/jniLibs/arm64-v8a/libonnxruntime.so"; then
  echo "✗ jniLibs 裡的 libonnxruntime.so 不是 $ORT_VERSION；請把 ORT_VERSION 改成和它相同的版本。" >&2; exit 1
fi

echo "完成。接著可以執行 ./gradlew assembleDebug"
