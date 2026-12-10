# 推論探測 App 的原生程式：llama.cpp（CPU 各指令集版本＋可選的 OpenCL／Vulkan 後端＋KleidiAI 版 CPU 後端）
# 與探測用的 JNI 層。所有 llama.cpp／ggml 函式庫都改名成 libp*.so（見 probe_rename.cmake）。
cmake_minimum_required(VERSION 3.22.1)
project("probe-jni" C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

option(PROBE_OPENCL "編 llama.cpp 的 OpenCL 後端" ON)
option(PROBE_VULKAN "編 llama.cpp 的 Vulkan 後端" ON)
option(PROBE_KLEIDIAI "另外編一份開啟 KleidiAI 的 CPU 後端" ON)

include("${CMAKE_CURRENT_LIST_DIR}/probe_rename.cmake")

set(THIRD_PARTY "${CMAKE_CURRENT_LIST_DIR}/../../../../third_party")
get_filename_component(THIRD_PARTY "${THIRD_PARTY}" ABSOLUTE)
set(LLAMA_CPP_DIR "${THIRD_PARTY}/llama.cpp")
set(OPENCL_HEADERS_DIR "${THIRD_PARTY}/OpenCL-Headers")
set(OPENCL_LOADER_DIR "${THIRD_PARTY}/OpenCL-ICD-Loader")
set(VULKAN_HEADERS_DIR "${THIRD_PARTY}/Vulkan-Headers")
set(SPIRV_HEADERS_DIR "${THIRD_PARTY}/SPIRV-Headers")

foreach(dir "${LLAMA_CPP_DIR}" "${OPENCL_HEADERS_DIR}")
    if(NOT EXISTS "${dir}/CMakeLists.txt")
        message(FATAL_ERROR "找不到 ${dir}。請先在專案根目錄執行 ./probe/scripts/fetch-probe-deps.sh")
    endif()
endforeach()

if(NOT ANDROID_ABI STREQUAL "arm64-v8a")
    message(FATAL_ERROR "只支援 arm64-v8a。目前 ABI：${ANDROID_ABI}")
endif()

# ── OpenCL：只用來「連結」，執行時用手機內建的 libOpenCL.so（APK 打包時排除）──
if(PROBE_OPENCL)
    if(NOT EXISTS "${OPENCL_LOADER_DIR}/CMakeLists.txt")
        message(FATAL_ERROR "找不到 ${OPENCL_LOADER_DIR}。請先執行 ./probe/scripts/fetch-probe-deps.sh")
    endif()
    set(OPENCL_ICD_LOADER_HEADERS_DIR "${OPENCL_HEADERS_DIR}" CACHE PATH "" FORCE)
    set(BUILD_TESTING OFF CACHE BOOL "" FORCE)
    set(OPENCL_ICD_LOADER_BUILD_TESTING OFF CACHE BOOL "" FORCE)
    set(ENABLE_OPENCL_LAYERINFO OFF CACHE BOOL "" FORCE)
    add_subdirectory("${OPENCL_LOADER_DIR}" build-opencl-loader EXCLUDE_FROM_ALL)
    # FindOpenCL 看到這兩個變數就不再搜尋；ggml-opencl 會連結到上面的 OpenCL target
    set(OpenCL_INCLUDE_DIR "${OPENCL_HEADERS_DIR}" CACHE PATH "" FORCE)
    set(OpenCL_LIBRARY OpenCL CACHE STRING "" FORCE)
    set(GGML_OPENCL ON CACHE BOOL "" FORCE)
    set(GGML_OPENCL_EMBED_KERNELS ON CACHE BOOL "" FORCE)
    set(GGML_OPENCL_USE_ADRENO_KERNELS ON CACHE BOOL "" FORCE)
else()
    set(GGML_OPENCL OFF CACHE BOOL "" FORCE)
endif()

# ── Vulkan：標頭檔用 Vulkan-Headers（NDK 沒有 vulkan.hpp），著色器用 NDK 附的 glslc 編譯，
#    執行時用手機內建的 libvulkan.so ──
if(PROBE_VULKAN)
    foreach(f "${VULKAN_HEADERS_DIR}/include/vulkan/vulkan.hpp" "${SPIRV_HEADERS_DIR}/include/spirv/unified1/spirv.hpp")
        if(NOT EXISTS "${f}")
            message(FATAL_ERROR "找不到 ${f}。請先執行 ./probe/scripts/fetch-probe-deps.sh")
        endif()
    endforeach()
    file(GLOB PROBE_GLSLC "${ANDROID_NDK}/shader-tools/*/glslc")
    if(NOT PROBE_GLSLC)
        message(FATAL_ERROR "NDK 裡找不到 glslc（${ANDROID_NDK}/shader-tools）")
    endif()
    list(GET PROBE_GLSLC 0 PROBE_GLSLC)
    set(Vulkan_INCLUDE_DIR "${VULKAN_HEADERS_DIR}/include" CACHE PATH "" FORCE)
    set(Vulkan_GLSLC_EXECUTABLE "${PROBE_GLSLC}" CACHE FILEPATH "" FORCE)
    # ggml-vulkan 用 find_package(SPIRV-Headers CONFIG)：給它一個只有標頭檔路徑的設定檔
    set(PROBE_SPIRV_CFG "${CMAKE_BINARY_DIR}/spirv-headers-config")
    file(WRITE "${PROBE_SPIRV_CFG}/SPIRV-HeadersConfig.cmake"
"if(NOT TARGET SPIRV-Headers::SPIRV-Headers)
    add_library(SPIRV-Headers::SPIRV-Headers INTERFACE IMPORTED)
    set_target_properties(SPIRV-Headers::SPIRV-Headers PROPERTIES INTERFACE_INCLUDE_DIRECTORIES \"${SPIRV_HEADERS_DIR}/include\")
endif()
")
    set(SPIRV-Headers_DIR "${PROBE_SPIRV_CFG}" CACHE PATH "" FORCE)
    set(GGML_VULKAN ON CACHE BOOL "" FORCE)
else()
    set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
endif()

# ── llama.cpp：設定和正式版相同（CPU 各指令集版本各編一份，執行時挑最快的）──
set(GGML_SYSTEM_ARCH "ARM" CACHE STRING "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)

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
probe_rename_libs("${LLAMA_CPP_DIR}" "pggml-cpu")

if(PROBE_OPENCL)
    if(NOT TARGET ggml-opencl)
        message(FATAL_ERROR "llama.cpp 沒有產生 ggml-opencl target")
    endif()
    add_dependencies(ggml-opencl OpenCL)
endif()

add_library(probe-jni SHARED probe_jni.cpp)

target_include_directories(probe-jni PRIVATE
        "${LLAMA_CPP_DIR}/include"
        "${LLAMA_CPP_DIR}/common"
        "${LLAMA_CPP_DIR}/ggml/include"
        "${OPENCL_HEADERS_DIR}")

target_compile_definitions(probe-jni PRIVATE CL_TARGET_OPENCL_VERSION=300 VK_NO_PROTOTYPES)

# OpenCL、Vulkan、QNN 一律在執行時用 dlopen 載入：手機上沒有或載入失敗都只是回報錯誤，不會讓 App 無法啟動
target_link_libraries(probe-jni
        llama
        llama-common
        ggml
        ggml-base
        neuralnetworks
        android
        log
        dl)

# ── KleidiAI 版 CPU 後端：同一份 ggml 原始碼另外建置一次（GGML_CPU_KLEIDIAI=ON），只取 armv8.6_1 這個版本，
#    檔名 libpkleidi-cpu-android_armv8.6_1.so（不會被一般的 libpggml-cpu-* 掃描挑到），
#    它連結的 libpggml-base.so 和主建置的是同一份原始碼、同樣設定，執行時共用主建置那一份。
#    輸出直接複製到 AGP 的函式庫輸出資料夾，和其他 .so 一起打包。
if(PROBE_KLEIDIAI)
    include(ExternalProject)
    set(PROBE_KLEIDI_VARIANT "android_armv8.6_1")
    set(PROBE_KLEIDI_BIN "${CMAKE_BINARY_DIR}/kleidi-build")
    ExternalProject_Add(probe_kleidi
        SOURCE_DIR "${CMAKE_CURRENT_LIST_DIR}/kleidi"
        BINARY_DIR "${PROBE_KLEIDI_BIN}"
        CMAKE_GENERATOR "${CMAKE_GENERATOR}"
        CMAKE_ARGS
            "-DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE}"
            "-DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM}"
            "-DANDROID_ABI=${ANDROID_ABI}"
            "-DANDROID_PLATFORM=${ANDROID_PLATFORM}"
            "-DANDROID_STL=${ANDROID_STL}"
            "-DCMAKE_BUILD_TYPE=Release"
            "-DCMAKE_CXX_FLAGS=${CMAKE_CXX_FLAGS}"
            "-DCMAKE_C_FLAGS=${CMAKE_C_FLAGS}"
            "-DLLAMA_CPP_DIR=${LLAMA_CPP_DIR}"
            -DBUILD_SHARED_LIBS=ON
            -DGGML_SYSTEM_ARCH=ARM
            -DGGML_NATIVE=OFF
            -DGGML_BACKEND_DL=ON
            -DGGML_CPU_ALL_VARIANTS=ON
            -DGGML_OPENMP=OFF
            -DGGML_LLAMAFILE=OFF
            -DGGML_CPU_KLEIDIAI=ON
            -DGGML_OPENCL=OFF
            -DGGML_VULKAN=OFF
            -DGGML_BUILD_TESTS=OFF
            -DGGML_BUILD_EXAMPLES=OFF
        BUILD_COMMAND "${CMAKE_COMMAND}" --build "${PROBE_KLEIDI_BIN}" --target "ggml-cpu-${PROBE_KLEIDI_VARIANT}"
        INSTALL_COMMAND "${CMAKE_COMMAND}" -E copy
            "${PROBE_KLEIDI_BIN}/bin/libpkleidi-cpu-${PROBE_KLEIDI_VARIANT}.so"
            "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}/"
        BUILD_ALWAYS OFF
    )
    add_dependencies(probe-jni probe_kleidi)
endif()
