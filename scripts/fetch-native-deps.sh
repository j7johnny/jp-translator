#!/usr/bin/env bash
# 下載編譯 App 需要、但不放進版本控制的原生元件：
#   1. llama.cpp 原始碼（本地 LLM 翻譯引擎，由 CMake 一起編譯）
#   2. sherpa-onnx 預編譯 Android 函式庫（本地語音辨識 / VAD）
#   3. silero VAD 模型（約 1.8 MB，打包進 APK）
#   4. OpenCC 簡繁轉換字典（台灣正體 s2twp，打包進 APK）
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

echo "完成。接著可以執行 ./gradlew assembleDebug"
