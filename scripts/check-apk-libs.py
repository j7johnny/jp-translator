#!/usr/bin/env python3
"""檢查 APK 裡的原生函式庫是不是齊全（CI 建置之後跑）。用法：check-apk-libs.py <apk>

排除用不到的 .so 來縮小 APK 時，很容易刪到執行時才需要的；刪錯了 App 照樣能裝、能開，只是默默退回 CPU。檢查：
  1. NPU 需要的檔案都在（GenieXSdk.init() 固定要 llama_cpp、qairt 兩個外掛；QNN 用 dlopen 載入，相依關係看不出來）；
  2. 每個 .so 連結（NEEDED）的函式庫，不是在 APK 裡、就是 Android 系統提供的。
"""
import struct, sys, zipfile

REQUIRED = """libgeniex.so libnpu_jni.so libgeniex_plugin_llama_cpp.so libgeniex_plugin_qairt.so libggml-hexagon.so
libggml-htp-v79.so libQnnHtp.so libQnnHtpPrepare.so libQnnHtpV79Stub.so libQnnHtpV79Skel.so libQnnSystem.so
libQnnHtpNetRunExtensions.so libQnnGpu.so libonnxruntime.so libonnxruntime4j_jni.so libsherpa-onnx-jni.so
libocr-jni.so libllama-jni.so libpllama.so libpggml-base.so""".split()
SYSTEM = """libandroid.so libc.so libdl.so libm.so liblog.so libz.so libEGL.so libGLESv2.so libjnigraphics.so
libOpenCL.so libcdsprpc.so libadsprpc.so""".split()
EM_HEXAGON = 164  # 在 DSP 上跑的（*Skel.so、libggml-htp-*.so）：相依的是 DSP 那邊的函式庫


def needed(b):
    """ELF64 的 (machine, NEEDED 清單)。"""
    machine = struct.unpack_from("<H", b, 18)[0]
    if b[4] != 2:
        return machine, []
    phoff, = struct.unpack_from("<Q", b, 32)
    phsize, phnum = struct.unpack_from("<HH", b, 54)
    loads, dyn = [], None
    for i in range(phnum):
        t, _, off, va, _, fsz = struct.unpack_from("<IIQQQQ", b, phoff + i * phsize)
        if t == 1:
            loads.append((va, off, fsz))
        elif t == 2:
            dyn = (off, fsz)
    if not dyn:
        return machine, []
    tags = [struct.unpack_from("<qQ", b, dyn[0] + i) for i in range(0, dyn[1], 16)]
    strtab = next(v for t, v in tags if t == 5)
    base = next(off + strtab - va for va, off, sz in loads if va <= strtab < va + sz)
    return machine, [b[base + v:b.index(0, base + v)].decode() for t, v in tags if t == 1]


apk = zipfile.ZipFile(sys.argv[1])
libs = {n.rsplit("/", 1)[1]: n for n in apk.namelist() if n.startswith("lib/arm64-v8a/")}
errors = [f"少了 {n}" for n in REQUIRED if n not in libs]
for name, path in sorted(libs.items()):
    machine, deps = needed(apk.read(path))
    if machine != EM_HEXAGON:
        errors += [f"{name} 需要 {d}，APK 裡沒有" for d in deps if d not in libs and d not in SYSTEM]
print("\n".join(errors) if errors else f"原生函式庫齊全（{len(libs)} 個）")
sys.exit(1 if errors else 0)
