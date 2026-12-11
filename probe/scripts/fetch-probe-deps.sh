#!/usr/bin/env bash
# 探測 App 需要、但不放進版本控制的原生元件：
#   1. 正式版用的那些（llama.cpp b13044、sherpa-onnx 函式庫）：直接呼叫 scripts/fetch-native-deps.sh
#   2. OpenCL 標頭檔與 ICD loader（只在編譯時用來連結 llama.cpp 的 OpenCL 後端；
#      執行時用的是手機內建的 /vendor/lib64/libOpenCL.so，不會打包進 APK）
#   3. Vulkan 標頭檔（含 vulkan.hpp）與 SPIR-V 標頭檔：編 llama.cpp 的 Vulkan 後端用
#      （執行時用手機內建的 libvulkan.so）
# QNN、GenieX、ONNX Runtime（QNN 版）不用下載：Gradle 會從 Maven Central 取得。
# KleidiAI 原始碼由 llama.cpp 的 CMake 在建置時自己下載（GitHub release，固定 MD5）。
set -euo pipefail

OPENCL_TAG="v2024.10.24"
VULKAN_TAG="vulkan-sdk-1.4.357.0"

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
THIRD_PARTY="$ROOT/third_party"

"$ROOT/scripts/fetch-native-deps.sh" "$@"

clone() {  # clone <repo> <tag> <檢查用的檔案>
  local repo="$1" tag="$2" check="$3"
  if [[ "${FORCE:-}" == "1" ]]; then rm -rf "$THIRD_PARTY/$repo"; fi
  if [[ ! -f "$THIRD_PARTY/$repo/$check" ]]; then
    echo "▶ 下載 $repo $tag"
    rm -rf "$THIRD_PARTY/$repo"
    git clone -q --depth 1 --branch "$tag" "https://github.com/KhronosGroup/$repo" "$THIRD_PARTY/$repo"
  else
    echo "✓ $repo 已存在"
  fi
}

if [[ "${1:-}" == "--force" ]]; then FORCE=1; fi
clone OpenCL-Headers "$OPENCL_TAG" CMakeLists.txt
clone OpenCL-ICD-Loader "$OPENCL_TAG" CMakeLists.txt
clone Vulkan-Headers "$VULKAN_TAG" include/vulkan/vulkan.hpp
clone SPIRV-Headers "$VULKAN_TAG" include/spirv/unified1/spirv.hpp

echo "完成。接著在專案根目錄執行 ./gradlew -p probe assembleRelease"
