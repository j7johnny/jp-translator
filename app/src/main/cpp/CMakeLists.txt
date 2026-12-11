# 本地 LLM 翻譯引擎：把 llama.cpp 和 JNI 橋接層編成 libllama-jni.so
cmake_minimum_required(VERSION 3.22.1)
project("llama-jni" C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(LLAMA_CPP_DIR "${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/llama.cpp" CACHE PATH "llama.cpp source directory")
get_filename_component(LLAMA_CPP_DIR "${LLAMA_CPP_DIR}" ABSOLUTE)
if(NOT EXISTS "${LLAMA_CPP_DIR}/CMakeLists.txt")
    message(FATAL_ERROR "找不到 llama.cpp（${LLAMA_CPP_DIR}）。請先在 android/ 目錄執行 ./scripts/fetch-native-deps.sh")
endif()

if(NOT ANDROID_ABI STREQUAL "arm64-v8a")
    message(FATAL_ERROR "只支援 arm64-v8a（ROG Phone 9）。目前 ABI：${ANDROID_ABI}")
endif()

# CPU 後端：每種 ARMv8/v9 指令集各編一份，執行時挑手機支援的最快版本
# （Snapdragon 8 Elite 會用到 dotprod / i8mm 的版本）
set(GGML_SYSTEM_ARCH "ARM" CACHE STRING "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)
# 不用 OpenMP：llama.cpp 官方 Android 文件與 Snapdragon 建置都關閉它，
# 改用 ggml 自己的執行緒池（大小核手機上比較穩定，也不會在 token 之間忙等耗電）
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
# KleidiAI 需要在編譯時從 GitHub 下載原始碼，預設關閉；可用 -PllamaKleidiai=true 開啟
if(NOT DEFINED GGML_CPU_KLEIDIAI)
    set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
endif()

set(LLAMA_BUILD_COMMON ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(LLAMA_SUBPROCESS OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)

add_subdirectory("${LLAMA_CPP_DIR}" build-llama)
# 改名成 libp*.so，才能和 GenieX 內附的 llama.cpp 放在同一個 APK（見 llama_rename.cmake）
include("${CMAKE_CURRENT_LIST_DIR}/llama_rename.cmake")
rename_llama_libs("${LLAMA_CPP_DIR}")

add_library(llama-jni SHARED llama_jni.cpp)

target_include_directories(llama-jni PRIVATE
        "${LLAMA_CPP_DIR}/include"
        "${LLAMA_CPP_DIR}/common"
        "${LLAMA_CPP_DIR}/ggml/include")

target_link_libraries(llama-jni
        llama
        llama-common
        android
        log)

# ── 文字辨識（PP-OCR）的 ONNX 推論橋接層：libocr-jni.so ─────────────
# 連到 sherpa-onnx 帶進 APK 的同一份 libonnxruntime.so，不另外打包一份。
# 標頭檔由 scripts/fetch-native-deps.sh 下載到 third_party/onnxruntime/include。
set(ORT_INCLUDE_DIR "${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/onnxruntime/include")
get_filename_component(ORT_INCLUDE_DIR "${ORT_INCLUDE_DIR}" ABSOLUTE)
set(ORT_LIBRARY "${CMAKE_CURRENT_LIST_DIR}/../jniLibs/${ANDROID_ABI}/libonnxruntime.so")
if(NOT EXISTS "${ORT_INCLUDE_DIR}/onnxruntime_c_api.h" OR NOT EXISTS "${ORT_LIBRARY}")
    message(FATAL_ERROR "找不到 ONNX Runtime 的標頭檔或函式庫。請先執行 ./scripts/fetch-native-deps.sh")
endif()

add_library(onnxruntime SHARED IMPORTED)
set_target_properties(onnxruntime PROPERTIES IMPORTED_LOCATION "${ORT_LIBRARY}")

add_library(ocr-jni SHARED ocr_jni.cpp)
target_include_directories(ocr-jni PRIVATE "${ORT_INCLUDE_DIR}")
target_compile_options(ocr-jni PRIVATE -Wall -Wextra)
target_link_libraries(ocr-jni onnxruntime log)
