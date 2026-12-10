#!/usr/bin/env bash
# 探測 App 需要、但不放進版本控制的原生元件：
#   1. 正式版用的那些（llama.cpp b13044、sherpa-onnx 函式庫）：直接呼叫 scripts/fetch-native-deps.sh
#   2. OpenCL 標頭檔與 ICD loader（只在編譯時用來連結 llama.cpp 的 OpenCL 後端；
#      執行時用的是手機內建的 /vendor/lib64/libOpenCL.so，不會打包進 APK）
# QNN 執行函式庫不用下載：Gradle 會從 Maven Central 取得 com.qualcomm.qti:qnn-runtime。
set -euo pipefail

OPENCL_TAG="v2024.10.24"

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
THIRD_PARTY="$ROOT/third_party"

"$ROOT/scripts/fetch-native-deps.sh" "$@"

for repo in OpenCL-Headers OpenCL-ICD-Loader; do
  if [[ "${1:-}" == "--force" ]]; then rm -rf "$THIRD_PARTY/$repo"; fi
  if [[ ! -f "$THIRD_PARTY/$repo/CMakeLists.txt" ]]; then
    echo "▶ 下載 $repo $OPENCL_TAG"
    git clone -q --depth 1 --branch "$OPENCL_TAG" "https://github.com/KhronosGroup/$repo" "$THIRD_PARTY/$repo"
  else
    echo "✓ $repo 已存在"
  fi
done

echo "完成。接著在專案根目錄執行 ./gradlew -p probe assembleRelease"
