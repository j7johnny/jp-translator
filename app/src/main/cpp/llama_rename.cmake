# 把 llama.cpp／ggml 產生的共享函式庫改名（加上 p 前綴：libpllama.so、libpggml-base.so、libpggml-cpu-*.so…），
# 避免和 Qualcomm GenieX（NPU 翻譯）內附的 libllama.so、libggml*.so 撞名——兩邊都放在同一個 APK 的 lib 資料夾。
# 改的是 OUTPUT_NAME，所以 SONAME 和彼此之間的 NEEDED 也會一起變。
# 改名之後 ggml_backend_load_all_from_path() 找不到 CPU 後端（它只認 libggml-*），改由 llama_jni.cpp 自己載入。
include_guard(GLOBAL)

function(_jt_collect_targets dir out)
    get_property(tgts DIRECTORY "${dir}" PROPERTY BUILDSYSTEM_TARGETS)
    get_property(subs DIRECTORY "${dir}" PROPERTY SUBDIRECTORIES)
    foreach(sub IN LISTS subs)
        _jt_collect_targets("${sub}" sub_tgts)
        list(APPEND tgts ${sub_tgts})
    endforeach()
    set(${out} ${tgts} PARENT_SCOPE)
endfunction()

function(rename_llama_libs dir)
    _jt_collect_targets("${dir}" tgts)
    foreach(t IN LISTS tgts)
        get_target_property(type ${t} TYPE)
        if(NOT (type STREQUAL "SHARED_LIBRARY" OR type STREQUAL "MODULE_LIBRARY"))
            continue()
        endif()
        if(t MATCHES "^(ggml|llama|mtmd)")
            set_target_properties(${t} PROPERTIES OUTPUT_NAME "p${t}")
        endif()
    endforeach()
endfunction()
