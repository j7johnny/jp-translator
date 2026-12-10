# 把 llama.cpp／ggml 產生的共享函式庫改名（加上 p 前綴），
# 避免和 GenieX AAR 內建的 libllama.so、libggml*.so 撞名（兩邊都要放在同一個 APK 的 lib 資料夾）。
# 改的是 OUTPUT_NAME，所以 SONAME 和彼此之間的 NEEDED 也會一起變。
include_guard(GLOBAL)

function(_probe_collect_targets dir out)
    get_property(tgts DIRECTORY "${dir}" PROPERTY BUILDSYSTEM_TARGETS)
    get_property(subs DIRECTORY "${dir}" PROPERTY SUBDIRECTORIES)
    foreach(sub IN LISTS subs)
        _probe_collect_targets("${sub}" sub_tgts)
        list(APPEND tgts ${sub_tgts})
    endforeach()
    set(${out} ${tgts} PARENT_SCOPE)
endfunction()

# cpu_prefix：CPU 各指令集版本的檔名前綴（主建置用 pggml-cpu，KleidiAI 版用 pkleidi-cpu）
function(probe_rename_libs dir cpu_prefix)
    _probe_collect_targets("${dir}" tgts)
    foreach(t IN LISTS tgts)
        get_target_property(type ${t} TYPE)
        if(NOT (type STREQUAL "SHARED_LIBRARY" OR type STREQUAL "MODULE_LIBRARY"))
            continue()
        endif()
        if(t MATCHES "^ggml-cpu-(.+)$")
            set_target_properties(${t} PROPERTIES OUTPUT_NAME "${cpu_prefix}-${CMAKE_MATCH_1}")
        elseif(t MATCHES "^(ggml|llama|mtmd)")
            set_target_properties(${t} PROPERTIES OUTPUT_NAME "p${t}")
        endif()
    endforeach()
endfunction()
