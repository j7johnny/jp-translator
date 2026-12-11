# KleidiAI 版 CPU 後端的獨立建置（由上一層的 CMakeLists.txt 用 ExternalProject 呼叫）。
# 包一層而不是直接建置 ggml 資料夾：ggml 單獨建置時需要的 ggml.pc.in 沒有隨 llama.cpp 一起下載。
cmake_minimum_required(VERSION 3.22.1)
project(probe-kleidi C CXX)
include("${CMAKE_CURRENT_LIST_DIR}/../probe_rename.cmake")
add_subdirectory("${LLAMA_CPP_DIR}/ggml" ggml)
probe_rename_libs("${LLAMA_CPP_DIR}/ggml" "pkleidi-cpu")
