// 推論探測 App 的原生層。
//
// 每個函式都回傳一段可以直接寫進結果檔的文字；失敗時把錯誤訊息寫進文字，不丟例外。
// OpenCL、Vulkan、QNN 一律用 dlopen 在執行時載入，手機上沒有也只是回報「載入失敗：原因」。
// 會讓整個行程掛掉的錯誤（SIGSEGV、ggml 的 abort）由 Kotlin 那邊處理：每個測試都在獨立的子行程裡跑。

#include <jni.h>
#include <android/log.h>
#include <dirent.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <sched.h>
#include <sys/auxv.h>
#include <sys/resource.h>
#include <sys/syscall.h>
#include <asm/hwcap.h>
#include <unistd.h>

#include <algorithm>
#include <chrono>
#include <cerrno>
#include <cmath>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <atomic>
#include <map>
#include <mutex>
#include <thread>
#include <string>
#include <vector>

#include <CL/cl.h>
#include <vulkan/vulkan.h>
#include <android/NeuralNetworks.h>

#include "common.h"
#include "ggml.h"
#include "ggml-backend.h"
#include "ggml-cpu.h"
#include "llama.h"
#include "gen.h"

#define TAG "ProbeJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)

namespace {

// ── 共用工具 ─────────────────────────────────────────────────

std::string fmt(const char * f, ...) {
    char buf[2048];
    va_list ap;
    va_start(ap, f);
    vsnprintf(buf, sizeof(buf), f, ap);
    va_end(ap);
    return buf;
}

std::string jstr(JNIEnv * env, jstring s) {
    if (!s) return {};
    const char * c = env->GetStringUTFChars(s, nullptr);
    std::string out(c ? c : "");
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

// 字串一律用 byte[]（標準 UTF-8）傳回 Kotlin
jbyteArray jbytes(JNIEnv * env, const std::string & s) {
    jbyteArray arr = env->NewByteArray((jsize) s.size());
    if (arr && !s.empty()) env->SetByteArrayRegion(arr, 0, (jsize) s.size(), (const jbyte *) s.data());
    return arr;
}

double now_s() {
    return std::chrono::duration<double>(std::chrono::steady_clock::now().time_since_epoch()).count();
}

std::string dl_error() {
    const char * e = dlerror();
    return e ? e : "(dlerror 沒有訊息)";
}

// ggml / llama.cpp 的記錄：存起來，由 Kotlin 取走寫進結果檔
std::mutex g_log_mutex;
std::string g_log;

void append_log(const std::string & s) {
    std::lock_guard<std::mutex> lock(g_log_mutex);
    if (g_log.size() < 512 * 1024) g_log += s;
}

void ggml_log(ggml_log_level level, const char * text, void *) {
    if (!text) return;
    __android_log_write(level == GGML_LOG_LEVEL_ERROR ? ANDROID_LOG_ERROR : ANDROID_LOG_INFO, "llama.cpp", text);
    if (level == GGML_LOG_LEVEL_DEBUG) return;
    const char * tag = level == GGML_LOG_LEVEL_ERROR ? "[E] " : level == GGML_LOG_LEVEL_WARN ? "[W] " : "";
    // 一行一行加上等級標記（續行沒有等級，直接接上）
    append_log(level == GGML_LOG_LEVEL_CONT ? std::string(text) : std::string(tag) + text);
}

// ggml 中止（GGML_ASSERT 等）時，先把原因寫進結果檔再讓行程結束
char g_abort_path[1024] = {0};

void on_ggml_abort(const char * message) {
    __android_log_write(ANDROID_LOG_FATAL, "llama.cpp", message ? message : "(null)");
    if (!message || !g_abort_path[0]) return;
    int fd = open(g_abort_path, O_WRONLY | O_CREAT | O_APPEND, 0600);
    if (fd < 0) return;
    const char * head = "\n!! ggml 中止：";
    ssize_t ignored = write(fd, head, strlen(head));
    ignored = write(fd, message, strlen(message));
    ignored = write(fd, "\n", 1);
    (void) ignored;
    close(fd);
}

// ── 1. CPU 指令集 ─────────────────────────────────────────────

std::string cpu_features() {
    const unsigned long hw = getauxval(AT_HWCAP);
    const unsigned long hw2 = getauxval(AT_HWCAP2);
    std::string out = fmt("AT_HWCAP=0x%lx AT_HWCAP2=0x%lx\n", hw, hw2);
    struct Flag { const char * name; bool on; const char * note; };
    const Flag flags[] = {
        {"asimd (NEON)", (hw & HWCAP_ASIMD) != 0, ""},
        {"fp16 運算 (fphp)", (hw & HWCAP_FPHP) != 0, ""},
        {"fp16 向量 (asimdhp)", (hw & HWCAP_ASIMDHP) != 0, "llama.cpp FP16_VECTOR_ARITHMETIC"},
        {"dotprod (asimddp)", (hw & HWCAP_ASIMDDP) != 0, "llama.cpp DOTPROD"},
        {"fhm (asimdfhm)", (hw & HWCAP_ASIMDFHM) != 0, ""},
        {"atomics (LSE)", (hw & HWCAP_ATOMICS) != 0, ""},
        {"SVE", (hw & HWCAP_SVE) != 0, ""},
#ifdef HWCAP2_SVE2
        {"SVE2", (hw2 & HWCAP2_SVE2) != 0, ""},
#endif
#ifdef HWCAP2_I8MM
        {"i8mm", (hw2 & HWCAP2_I8MM) != 0, "llama.cpp MATMUL_INT8"},
#endif
#ifdef HWCAP2_BF16
        {"bf16", (hw2 & HWCAP2_BF16) != 0, ""},
#endif
#ifdef HWCAP2_SVEI8MM
        {"SVE i8mm", (hw2 & HWCAP2_SVEI8MM) != 0, ""},
#endif
#ifdef HWCAP2_SVEBF16
        {"SVE bf16", (hw2 & HWCAP2_SVEBF16) != 0, ""},
#endif
#ifdef HWCAP2_SME
        {"SME", (hw2 & HWCAP2_SME) != 0, ""},
#endif
#ifdef HWCAP2_SME2
        {"SME2", (hw2 & HWCAP2_SME2) != 0, ""},
#endif
    };
    for (const Flag & f : flags) {
        out += fmt("  %-22s %s%s%s\n", f.name, f.on ? "有" : "沒有", f.note[0] ? "    ← " : "", f.note);
    }
    return out;
}

// ── 2a. OpenCL ───────────────────────────────────────────────

struct ClApi {
    decltype(&clGetPlatformIDs) GetPlatformIDs = nullptr;
    decltype(&clGetPlatformInfo) GetPlatformInfo = nullptr;
    decltype(&clGetDeviceIDs) GetDeviceIDs = nullptr;
    decltype(&clGetDeviceInfo) GetDeviceInfo = nullptr;
    decltype(&clCreateContext) CreateContext = nullptr;
    decltype(&clCreateCommandQueue) CreateCommandQueue = nullptr;
    decltype(&clCreateProgramWithSource) CreateProgramWithSource = nullptr;
    decltype(&clBuildProgram) BuildProgram = nullptr;
    decltype(&clGetProgramBuildInfo) GetProgramBuildInfo = nullptr;
    decltype(&clCreateKernel) CreateKernel = nullptr;
    decltype(&clCreateBuffer) CreateBuffer = nullptr;
    decltype(&clSetKernelArg) SetKernelArg = nullptr;
    decltype(&clEnqueueNDRangeKernel) EnqueueNDRangeKernel = nullptr;
    decltype(&clEnqueueReadBuffer) EnqueueReadBuffer = nullptr;
    decltype(&clFinish) Finish = nullptr;
    decltype(&clReleaseMemObject) ReleaseMemObject = nullptr;
    decltype(&clReleaseKernel) ReleaseKernel = nullptr;
    decltype(&clReleaseProgram) ReleaseProgram = nullptr;
    decltype(&clReleaseCommandQueue) ReleaseCommandQueue = nullptr;
    decltype(&clReleaseContext) ReleaseContext = nullptr;
};

template <typename F>
bool load_sym(void * h, const char * name, F & out, std::string & missing) {
    out = (F) dlsym(h, name);
    if (!out) missing += std::string(" ") + name;
    return out != nullptr;
}

std::string cl_platform_str(const ClApi & cl, cl_platform_id p, cl_platform_info what) {
    size_t n = 0;
    if (cl.GetPlatformInfo(p, what, 0, nullptr, &n) != CL_SUCCESS || n == 0) return "?";
    std::string s(n, '\0');
    cl.GetPlatformInfo(p, what, n, &s[0], nullptr);
    while (!s.empty() && s.back() == '\0') s.pop_back();
    return s;
}

std::string cl_device_str(const ClApi & cl, cl_device_id d, cl_device_info what) {
    size_t n = 0;
    if (cl.GetDeviceInfo(d, what, 0, nullptr, &n) != CL_SUCCESS || n == 0) return "?";
    std::string s(n, '\0');
    cl.GetDeviceInfo(d, what, n, &s[0], nullptr);
    while (!s.empty() && s.back() == '\0') s.pop_back();
    return s;
}

template <typename T>
T cl_device_val(const ClApi & cl, cl_device_id d, cl_device_info what) {
    T v{};
    cl.GetDeviceInfo(d, what, sizeof(T), &v, nullptr);
    return v;
}

std::string wrap_list(const std::string & items, const char * indent) {
    // 擴充功能清單一行一個，比較好找
    std::string out;
    size_t i = 0;
    while (i < items.size()) {
        while (i < items.size() && items[i] == ' ') i++;
        size_t j = items.find(' ', i);
        if (j == std::string::npos) j = items.size();
        if (j > i) out += std::string(indent) + items.substr(i, j - i) + "\n";
        i = j;
    }
    return out;
}

std::string cl_kernel_test(const ClApi & cl, cl_platform_id plat, cl_device_id dev) {
    cl_int err = 0;
    cl_context_properties props[] = {CL_CONTEXT_PLATFORM, (cl_context_properties) plat, 0};
    cl_context ctx = cl.CreateContext(props, 1, &dev, nullptr, nullptr, &err);
    if (!ctx) return fmt("    實際執行測試：clCreateContext 失敗（%d）\n", err);
    std::string out;
    cl_command_queue q = cl.CreateCommandQueue(ctx, dev, 0, &err);
    const char * src =
        "__kernel void add(__global const float* a, __global const float* b, __global float* c) {"
        "  int i = get_global_id(0); c[i] = a[i] + b[i] * 2.0f; }";
    const double t0 = now_s();
    cl_program prog = q ? cl.CreateProgramWithSource(ctx, 1, &src, nullptr, &err) : nullptr;
    cl_int build = prog ? cl.BuildProgram(prog, 1, &dev, "", nullptr, nullptr) : -9999;
    const double t_build = now_s() - t0;
    if (!q) {
        out = fmt("    實際執行測試：clCreateCommandQueue 失敗（%d）\n", err);
    } else if (build != CL_SUCCESS) {
        std::string log;
        if (prog) {
            size_t n = 0;
            cl.GetProgramBuildInfo(prog, dev, CL_PROGRAM_BUILD_LOG, 0, nullptr, &n);
            log.resize(n);
            if (n) cl.GetProgramBuildInfo(prog, dev, CL_PROGRAM_BUILD_LOG, n, &log[0], nullptr);
        }
        out = fmt("    實際執行測試：編譯 kernel 失敗（%d）%s\n", build, log.c_str());
    } else {
        const int N = 1024;
        std::vector<float> a(N), b(N), c(N, 0.f);
        for (int i = 0; i < N; i++) { a[i] = (float) i; b[i] = 0.5f * (float) i; }
        cl_mem ba = cl.CreateBuffer(ctx, CL_MEM_READ_ONLY | CL_MEM_COPY_HOST_PTR, N * 4, a.data(), &err);
        cl_mem bb = cl.CreateBuffer(ctx, CL_MEM_READ_ONLY | CL_MEM_COPY_HOST_PTR, N * 4, b.data(), &err);
        cl_mem bc = cl.CreateBuffer(ctx, CL_MEM_WRITE_ONLY, N * 4, nullptr, &err);
        cl_kernel k = cl.CreateKernel(prog, "add", &err);
        cl_int rc = k ? CL_SUCCESS : err;
        if (k) {
            cl.SetKernelArg(k, 0, sizeof(cl_mem), &ba);
            cl.SetKernelArg(k, 1, sizeof(cl_mem), &bb);
            cl.SetKernelArg(k, 2, sizeof(cl_mem), &bc);
            size_t gsz = N;
            rc = cl.EnqueueNDRangeKernel(q, k, 1, nullptr, &gsz, nullptr, 0, nullptr, nullptr);
            if (rc == CL_SUCCESS) rc = cl.EnqueueReadBuffer(q, bc, CL_TRUE, 0, N * 4, c.data(), 0, nullptr, nullptr);
            cl.Finish(q);
        }
        int wrong = 0;
        for (int i = 0; i < N; i++) if (std::fabs(c[i] - (a[i] + b[i] * 2.f)) > 1e-3f) wrong++;
        if (rc != CL_SUCCESS) out = fmt("    實際執行測試：執行 kernel 失敗（%d）\n", rc);
        else out = fmt("    實際執行測試：編譯 %.0f ms，執行結果 %s\n", t_build * 1000,
                       wrong == 0 ? "正確" : fmt("有 %d 個值錯誤", wrong).c_str());
        if (k) cl.ReleaseKernel(k);
        if (ba) cl.ReleaseMemObject(ba);
        if (bb) cl.ReleaseMemObject(bb);
        if (bc) cl.ReleaseMemObject(bc);
    }
    if (prog) cl.ReleaseProgram(prog);
    if (q) cl.ReleaseCommandQueue(q);
    cl.ReleaseContext(ctx);
    return out;
}

std::string opencl_info() {
    std::string out;
    const char * candidates[] = {"libOpenCL.so", "/vendor/lib64/libOpenCL.so", "/system/vendor/lib64/libOpenCL.so",
                                 "/vendor/lib64/libOpenCL_adreno.so", "libOpenCL_adreno.so"};
    void * h = nullptr;
    for (const char * c : candidates) {
        h = dlopen(c, RTLD_NOW | RTLD_LOCAL);
        if (h) {
            out += fmt("載入 %s：成功\n", c);
            break;
        }
        out += fmt("載入 %s：失敗：%s\n", c, dl_error().c_str());
    }
    if (!h) return out + "結論：OpenCL 不能用（找不到可以載入的 libOpenCL.so）\n";

    ClApi cl;
    std::string missing;
    load_sym(h, "clGetPlatformIDs", cl.GetPlatformIDs, missing);
    load_sym(h, "clGetPlatformInfo", cl.GetPlatformInfo, missing);
    load_sym(h, "clGetDeviceIDs", cl.GetDeviceIDs, missing);
    load_sym(h, "clGetDeviceInfo", cl.GetDeviceInfo, missing);
    load_sym(h, "clCreateContext", cl.CreateContext, missing);
    load_sym(h, "clCreateCommandQueue", cl.CreateCommandQueue, missing);
    load_sym(h, "clCreateProgramWithSource", cl.CreateProgramWithSource, missing);
    load_sym(h, "clBuildProgram", cl.BuildProgram, missing);
    load_sym(h, "clGetProgramBuildInfo", cl.GetProgramBuildInfo, missing);
    load_sym(h, "clCreateKernel", cl.CreateKernel, missing);
    load_sym(h, "clCreateBuffer", cl.CreateBuffer, missing);
    load_sym(h, "clSetKernelArg", cl.SetKernelArg, missing);
    load_sym(h, "clEnqueueNDRangeKernel", cl.EnqueueNDRangeKernel, missing);
    load_sym(h, "clEnqueueReadBuffer", cl.EnqueueReadBuffer, missing);
    load_sym(h, "clFinish", cl.Finish, missing);
    load_sym(h, "clReleaseMemObject", cl.ReleaseMemObject, missing);
    load_sym(h, "clReleaseKernel", cl.ReleaseKernel, missing);
    load_sym(h, "clReleaseProgram", cl.ReleaseProgram, missing);
    load_sym(h, "clReleaseCommandQueue", cl.ReleaseCommandQueue, missing);
    load_sym(h, "clReleaseContext", cl.ReleaseContext, missing);
    if (!missing.empty()) return out + "缺少函式：" + missing + "\n結論：OpenCL 不能用\n";

    cl_uint np = 0;
    cl_int rc = cl.GetPlatformIDs(0, nullptr, &np);
    if (rc != CL_SUCCESS || np == 0) return out + fmt("clGetPlatformIDs 失敗（%d，平台數 %u）\n結論：OpenCL 不能用\n", rc, np);
    std::vector<cl_platform_id> plats(np);
    cl.GetPlatformIDs(np, plats.data(), nullptr);
    int working = 0;
    for (cl_uint i = 0; i < np; i++) {
        out += fmt("平台 %u：%s\n", i, cl_platform_str(cl, plats[i], CL_PLATFORM_NAME).c_str());
        out += "  廠商：" + cl_platform_str(cl, plats[i], CL_PLATFORM_VENDOR) + "\n";
        out += "  版本：" + cl_platform_str(cl, plats[i], CL_PLATFORM_VERSION) + "\n";
        out += "  Profile：" + cl_platform_str(cl, plats[i], CL_PLATFORM_PROFILE) + "\n";
        cl_uint nd = 0;
        rc = cl.GetDeviceIDs(plats[i], CL_DEVICE_TYPE_ALL, 0, nullptr, &nd);
        if (rc != CL_SUCCESS || nd == 0) {
            out += fmt("  clGetDeviceIDs 失敗（%d）\n", rc);
            continue;
        }
        std::vector<cl_device_id> devs(nd);
        cl.GetDeviceIDs(plats[i], CL_DEVICE_TYPE_ALL, nd, devs.data(), nullptr);
        for (cl_uint j = 0; j < nd; j++) {
            cl_device_id d = devs[j];
            out += fmt("  裝置 %u：%s\n", j, cl_device_str(cl, d, CL_DEVICE_NAME).c_str());
            out += "    廠商：" + cl_device_str(cl, d, CL_DEVICE_VENDOR) + "\n";
            out += "    裝置版本：" + cl_device_str(cl, d, CL_DEVICE_VERSION) + "\n";
            out += "    驅動版本：" + cl_device_str(cl, d, CL_DRIVER_VERSION) + "\n";
            out += "    OpenCL C 版本：" + cl_device_str(cl, d, CL_DEVICE_OPENCL_C_VERSION) + "\n";
            out += fmt("    運算單元：%u，最高頻率：%u MHz\n", cl_device_val<cl_uint>(cl, d, CL_DEVICE_MAX_COMPUTE_UNITS),
                       cl_device_val<cl_uint>(cl, d, CL_DEVICE_MAX_CLOCK_FREQUENCY));
            out += fmt("    全域記憶體：%.0f MiB，單次配置上限：%.0f MiB，區域記憶體：%.0f KiB\n",
                       cl_device_val<cl_ulong>(cl, d, CL_DEVICE_GLOBAL_MEM_SIZE) / 1048576.0,
                       cl_device_val<cl_ulong>(cl, d, CL_DEVICE_MAX_MEM_ALLOC_SIZE) / 1048576.0,
                       cl_device_val<cl_ulong>(cl, d, CL_DEVICE_LOCAL_MEM_SIZE) / 1024.0);
            out += fmt("    最大 work-group：%zu\n", cl_device_val<size_t>(cl, d, CL_DEVICE_MAX_WORK_GROUP_SIZE));
            const std::string ext = cl_device_str(cl, d, CL_DEVICE_EXTENSIONS);
            const bool has_subgroups = ext.find("cl_khr_subgroups") != std::string::npos ||
                                       ext.find("cl_qcom_reqd_sub_group_size") != std::string::npos;
            const bool has_fp16 = ext.find("cl_khr_fp16") != std::string::npos;
            out += fmt("    llama.cpp OpenCL 後端需要的：cl_khr_fp16 %s、subgroup 擴充 %s\n", has_fp16 ? "有" : "沒有",
                       has_subgroups ? "有" : "沒有");
            out += "    擴充功能：\n" + wrap_list(ext, "      ");
            const std::string test = cl_kernel_test(cl, plats[i], d);
            out += test;
            if (test.find("正確") != std::string::npos) working++;
        }
    }
    out += working > 0 ? "結論：OpenCL 可以用（實際執行 kernel 結果正確）\n" : "結論：OpenCL 載入成功，但實際執行測試沒有通過\n";
    // 不 dlclose：有些驅動卸載時會出問題
    return out;
}

// ── 2b. Vulkan ───────────────────────────────────────────────

std::string vk_version(uint32_t v) {
    return fmt("%u.%u.%u", VK_API_VERSION_MAJOR(v), VK_API_VERSION_MINOR(v), VK_API_VERSION_PATCH(v));
}

std::string vulkan_info() {
    std::string out;
    void * h = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (!h) return "載入 libvulkan.so 失敗：" + dl_error() + "\n結論：Vulkan 不能用\n";
    auto gipa = (PFN_vkGetInstanceProcAddr) dlsym(h, "vkGetInstanceProcAddr");
    if (!gipa) return "libvulkan.so 沒有 vkGetInstanceProcAddr\n結論：Vulkan 不能用\n";

    auto enumVersion = (PFN_vkEnumerateInstanceVersion) gipa(nullptr, "vkEnumerateInstanceVersion");
    auto enumInstExt = (PFN_vkEnumerateInstanceExtensionProperties) gipa(nullptr, "vkEnumerateInstanceExtensionProperties");
    auto createInstance = (PFN_vkCreateInstance) gipa(nullptr, "vkCreateInstance");
    uint32_t loader = VK_API_VERSION_1_0;
    if (enumVersion) enumVersion(&loader);
    out += "Vulkan loader（instance）版本：" + vk_version(loader) + "\n";
    if (enumInstExt) {
        uint32_t n = 0;
        enumInstExt(nullptr, &n, nullptr);
        std::vector<VkExtensionProperties> e(n);
        enumInstExt(nullptr, &n, e.data());
        out += fmt("Instance 擴充功能（%u 個）：\n", n);
        for (auto & x : e) out += fmt("  %s (rev %u)\n", x.extensionName, x.specVersion);
    }
    if (!createInstance) return out + "沒有 vkCreateInstance\n結論：Vulkan 不能用\n";

    const uint32_t api = std::min<uint32_t>(loader, VK_API_VERSION_1_3);
    VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
    app.pApplicationName = "jp-translator-probe";
    app.apiVersion = api;
    VkInstanceCreateInfo ci{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
    ci.pApplicationInfo = &app;
    VkInstance inst = VK_NULL_HANDLE;
    VkResult r = createInstance(&ci, nullptr, &inst);
    if (r != VK_SUCCESS) return out + fmt("vkCreateInstance 失敗（%d）\n結論：Vulkan 不能用\n", r);

    auto enumDevices = (PFN_vkEnumeratePhysicalDevices) gipa(inst, "vkEnumeratePhysicalDevices");
    auto getProps = (PFN_vkGetPhysicalDeviceProperties) gipa(inst, "vkGetPhysicalDeviceProperties");
    auto getProps2 = (PFN_vkGetPhysicalDeviceProperties2) gipa(inst, "vkGetPhysicalDeviceProperties2");
    auto getFeat2 = (PFN_vkGetPhysicalDeviceFeatures2) gipa(inst, "vkGetPhysicalDeviceFeatures2");
    auto getMem = (PFN_vkGetPhysicalDeviceMemoryProperties) gipa(inst, "vkGetPhysicalDeviceMemoryProperties");
    auto enumDevExt = (PFN_vkEnumerateDeviceExtensionProperties) gipa(inst, "vkEnumerateDeviceExtensionProperties");
    auto destroy = (PFN_vkDestroyInstance) gipa(inst, "vkDestroyInstance");

    uint32_t nd = 0;
    if (enumDevices) enumDevices(inst, &nd, nullptr);
    std::vector<VkPhysicalDevice> devs(nd);
    if (nd) enumDevices(inst, &nd, devs.data());
    out += fmt("實體裝置：%u 個\n", nd);
    for (uint32_t i = 0; i < nd; i++) {
        VkPhysicalDeviceProperties p{};
        getProps(devs[i], &p);
        out += fmt("裝置 %u：%s\n", i, p.deviceName);
        out += "  支援的 Vulkan 版本：" + vk_version(p.apiVersion) + "\n";
        out += fmt("  driverVersion：0x%08x（以 Vulkan 版本格式解讀：%s）\n", p.driverVersion,
                   vk_version(p.driverVersion).c_str());
        out += fmt("  vendorID 0x%04x，deviceID 0x%08x，類型 %d\n", p.vendorID, p.deviceID, (int) p.deviceType);
        if (getProps2 && api >= VK_API_VERSION_1_1) {
            VkPhysicalDeviceDriverProperties drv{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DRIVER_PROPERTIES};
            VkPhysicalDeviceSubgroupProperties sg{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SUBGROUP_PROPERTIES};
            sg.pNext = &drv;
            VkPhysicalDeviceProperties2 p2{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2};
            p2.pNext = &sg;
            getProps2(devs[i], &p2);
            out += fmt("  驅動：%s／%s\n", drv.driverName, drv.driverInfo);
            out += fmt("  conformance：%u.%u.%u.%u\n", drv.conformanceVersion.major, drv.conformanceVersion.minor,
                       drv.conformanceVersion.subminor, drv.conformanceVersion.patch);
            out += fmt("  subgroup 大小：%u\n", sg.subgroupSize);
        }
        if (getFeat2 && api >= VK_API_VERSION_1_1) {
            VkPhysicalDeviceShaderFloat16Int8Features f16{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SHADER_FLOAT16_INT8_FEATURES};
            VkPhysicalDevice16BitStorageFeatures s16{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_16BIT_STORAGE_FEATURES};
            s16.pNext = &f16;
            VkPhysicalDeviceFeatures2 f2{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2};
            f2.pNext = &s16;
            getFeat2(devs[i], &f2);
            out += fmt("  shaderFloat16 %u，shaderInt8 %u，storageBuffer16BitAccess %u，shaderInt64 %u\n",
                       f16.shaderFloat16, f16.shaderInt8, s16.storageBuffer16BitAccess, f2.features.shaderInt64);
        }
        if (getMem) {
            VkPhysicalDeviceMemoryProperties m{};
            getMem(devs[i], &m);
            for (uint32_t k = 0; k < m.memoryHeapCount; k++) {
                out += fmt("  記憶體 heap %u：%.0f MiB%s\n", k, m.memoryHeaps[k].size / 1048576.0,
                           (m.memoryHeaps[k].flags & VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) ? "（device local）" : "");
            }
        }
        out += fmt("  maxComputeSharedMemorySize %u，maxComputeWorkGroupInvocations %u\n",
                   p.limits.maxComputeSharedMemorySize, p.limits.maxComputeWorkGroupInvocations);
        if (enumDevExt) {
            uint32_t n = 0;
            enumDevExt(devs[i], nullptr, &n, nullptr);
            std::vector<VkExtensionProperties> e(n);
            enumDevExt(devs[i], nullptr, &n, e.data());
            const char * key[] = {"VK_KHR_cooperative_matrix", "VK_KHR_shader_integer_dot_product",
                                  "VK_KHR_shader_float16_int8", "VK_KHR_16bit_storage", "VK_KHR_8bit_storage",
                                  "VK_EXT_subgroup_size_control", "VK_KHR_shader_subgroup_extended_types",
                                  "VK_KHR_maintenance4", "VK_EXT_shader_float8", "VK_KHR_shader_bfloat16"};
            out += "  llama.cpp Vulkan 後端常用的擴充：\n";
            for (const char * k : key) {
                bool has = false;
                for (auto & x : e) has = has || strcmp(x.extensionName, k) == 0;
                out += fmt("    %-40s %s\n", k, has ? "有" : "沒有");
            }
            out += fmt("  裝置擴充功能（%u 個）：\n", n);
            for (auto & x : e) out += fmt("    %s (rev %u)\n", x.extensionName, x.specVersion);
        }
    }
    if (destroy) destroy(inst, nullptr);
    out += nd > 0 ? "結論：Vulkan 可以用（已建立 instance 並列出裝置）\n" : "結論：Vulkan 載入成功但沒有裝置\n";
    return out;
}

// ── 5a. NNAPI 裝置 ───────────────────────────────────────────

std::string nnapi_info() {
    std::string out;
    out += fmt("NNAPI runtime feature level：%lld\n", (long long) ANeuralNetworks_getRuntimeFeatureLevel());
    uint32_t n = 0;
    int rc = ANeuralNetworks_getDeviceCount(&n);
    if (rc != ANEURALNETWORKS_NO_ERROR) return out + fmt("ANeuralNetworks_getDeviceCount 失敗（%d）\n", rc);
    out += fmt("NNAPI 裝置：%u 個\n", n);
    const char * types[] = {"未知", "其他", "CPU", "GPU", "加速器（NPU/DSP）"};
    for (uint32_t i = 0; i < n; i++) {
        ANeuralNetworksDevice * d = nullptr;
        if (ANeuralNetworks_getDevice(i, &d) != ANEURALNETWORKS_NO_ERROR || !d) continue;
        const char * name = "?";
        const char * ver = "?";
        int32_t type = 0;
        int64_t level = 0;
        ANeuralNetworksDevice_getName(d, &name);
        ANeuralNetworksDevice_getVersion(d, &ver);
        ANeuralNetworksDevice_getType(d, &type);
        ANeuralNetworksDevice_getFeatureLevel(d, &level);
        out += fmt("  %s：類型 %s，版本 %s，feature level %lld\n", name, (type >= 0 && type <= 4) ? types[type] : "?",
                   ver, (long long) level);
    }
    if (n <= 1) out += "  （只有 nnapi-reference 代表沒有硬體加速的 NNAPI 驅動，NNAPI 會在 CPU 上跑）\n";
    return out;
}

// ── 6. QNN ───────────────────────────────────────────────────

typedef uint64_t QnnErr;
typedef void * QnnHandle;
struct QnnVersion { uint32_t major, minor, patch; };
struct QnnApiVersion { QnnVersion core, backend; };
struct QnnInterface {
    uint32_t backendId;
    const char * providerName;
    QnnApiVersion apiVersion;
    void * fn[80];  // QNN_INTERFACE_VER_TYPE：函式指標表（順序見 QnnInterface.h）
};
// 函式表裡的位置（QnnInterface.h，QAIRT 2.x）
enum {
    kBackendCreate = 1, kBackendGetBuildId = 4, kBackendFree = 8,
    kContextCreate = 9, kContextFree = 14,
    kLogCreate = 25, kLogFree = 27,
    kDeviceCreate = 40, kDeviceFree = 43,
    kErrorGetMessage = 48,
};

std::string g_qnn_log;

// QnnCommon.h／QnnDevice.h 裡的錯誤碼（只列和載入有關的）
std::string qnn_err(QnnErr e) {
    const unsigned code = (unsigned) (e & 0xFFFF);
    const char * name = "";
    switch (code) {
        case 1000: name = "NOT_SUPPORTED"; break;
        case 14000: name = "DEVICE_ERROR_INVALID_HANDLE"; break;
        case 14001: name = "DEVICE_ERROR_INVALID_CONFIG"; break;
        case 14002: name = "DEVICE_ERROR_HARDWARE_UNAVAILABLE"; break;
        case 14003: name = "DEVICE_ERROR_ASSOCIATED_TO_CONTEXT"; break;
        case 14004: name = "DEVICE_ERROR_ACCESS_DENIED"; break;
        default: break;
    }
    return fmt("失敗，錯誤碼 %u%s%s", code, name[0] ? " " : "", name);
}

void qnn_log_cb(const char * f, int level, uint64_t /*ts*/, va_list args) {
    char buf[1024];
    vsnprintf(buf, sizeof(buf), f, args);
    __android_log_print(ANDROID_LOG_INFO, "QNN", "%s", buf);
    if (g_qnn_log.size() < 64 * 1024) {
        const char * lv[] = {"?", "E", "W", "I", "V", "D"};
        g_qnn_log += fmt("    [QNN %s] %s", (level >= 0 && level <= 5) ? lv[level] : "?", buf);
        if (g_qnn_log.back() != '\n') g_qnn_log += "\n";
    }
}

std::string qnn_probe(const std::string & lib, const std::string & adsp_path) {
    std::string out;
    g_qnn_log.clear();
    if (!adsp_path.empty()) {
        setenv("ADSP_LIBRARY_PATH", adsp_path.c_str(), 1);
        out += "ADSP_LIBRARY_PATH=" + adsp_path + "\n";
    }
    void * h = dlopen(lib.c_str(), RTLD_NOW | RTLD_LOCAL);
    if (!h) return out + "載入 " + lib + " 失敗：" + dl_error() + "\n結論：不能用（載入失敗）\n";
    out += "載入 " + lib + "：成功\n";
    typedef QnnErr (*GetProviders)(const QnnInterface *** list, uint32_t * n);
    auto getProviders = (GetProviders) dlsym(h, "QnnInterface_getProviders");
    if (!getProviders) return out + "找不到 QnnInterface_getProviders\n結論：不能用\n";
    const QnnInterface ** list = nullptr;
    uint32_t n = 0;
    QnnErr e = getProviders(&list, &n);
    if (e != 0 || n == 0 || !list) return out + fmt("QnnInterface_getProviders 失敗（%llu，%u 個）\n結論：不能用\n", (unsigned long long) e, n);
    const QnnInterface * itf = list[0];
    out += fmt("介面：backendId %u，provider %s，core API %u.%u.%u，backend API %u.%u.%u\n", itf->backendId,
               itf->providerName ? itf->providerName : "(null)", itf->apiVersion.core.major, itf->apiVersion.core.minor,
               itf->apiVersion.core.patch, itf->apiVersion.backend.major, itf->apiVersion.backend.minor,
               itf->apiVersion.backend.patch);
    if (itf->apiVersion.core.major != 2) {
        return out + "core API 不是 2.x，函式表位置可能不同，停止測試\n結論：無法判斷\n";
    }
    auto F = [&](int i) { return itf->fn[i]; };
    auto errMsg = [&](QnnErr err) -> std::string {
        auto get = (QnnErr (*)(QnnErr, const char **)) F(kErrorGetMessage);
        const char * m = nullptr;
        if (get && get(err, &m) == 0 && m) return m;
        return "";
    };
    const char * build = nullptr;
    if (F(kBackendGetBuildId) && ((QnnErr (*)(const char **)) F(kBackendGetBuildId))(&build) == 0 && build) {
        out += std::string("build id：") + build + "\n";
    }

    QnnHandle logger = nullptr;
    if (F(kLogCreate)) {
        e = ((QnnErr (*)(void *, int, QnnHandle *)) F(kLogCreate))((void *) qnn_log_cb, 3 /*INFO*/, &logger);
        if (e != 0) out += fmt("logCreate 失敗（%llu）\n", (unsigned long long) e);
    }
    QnnHandle backend = nullptr, device = nullptr, context = nullptr;
    bool ok = false;
    double t0 = now_s();
    e = ((QnnErr (*)(QnnHandle, const void **, QnnHandle *)) F(kBackendCreate))(logger, nullptr, &backend);
    out += fmt("backendCreate：%s（%.0f ms）%s\n", e == 0 ? "成功" : qnn_err(e).c_str(),
               (now_s() - t0) * 1000, e ? errMsg(e).c_str() : "");
    if (e == 0) {
        if (F(kDeviceCreate)) {
            t0 = now_s();
            e = ((QnnErr (*)(QnnHandle, const void **, QnnHandle *)) F(kDeviceCreate))(logger, nullptr, &device);
            const QnnErr code = e & 0xFFFF;
            out += fmt("deviceCreate：%s（%.0f ms）%s\n",
                       e == 0 ? "成功" : code == 1000 ? "這個 backend 不支援（不需要 device）" : qnn_err(e).c_str(),
                       (now_s() - t0) * 1000, e ? errMsg(e).c_str() : "");
            if (e != 0) device = nullptr;
        }
        t0 = now_s();
        e = ((QnnErr (*)(QnnHandle, QnnHandle, const void **, QnnHandle *)) F(kContextCreate))(backend, device, nullptr, &context);
        out += fmt("contextCreate（HTP 會在這一步連上 NPU、載入 skel）：%s（%.0f ms）%s\n",
                   e == 0 ? "成功" : qnn_err(e).c_str(), (now_s() - t0) * 1000,
                   e ? errMsg(e).c_str() : "");
        ok = e == 0;
        if (context) ((QnnErr (*)(QnnHandle, QnnHandle)) F(kContextFree))(context, nullptr);
        if (device) ((QnnErr (*)(QnnHandle)) F(kDeviceFree))(device);
        ((QnnErr (*)(QnnHandle)) F(kBackendFree))(backend);
    }
    if (logger && F(kLogFree)) ((QnnErr (*)(QnnHandle)) F(kLogFree))(logger);
    if (!g_qnn_log.empty()) out += "  QNN 記錄：\n" + g_qnn_log;
    out += ok ? "結論：可以載入並建立 context\n" : "結論：不能用（見上面的錯誤）\n";
    return out;
}

// ── 3／4. llama.cpp ──────────────────────────────────────────

bool ends_with(const std::string & s, const std::string & suffix) {
    return s.size() >= suffix.size() && s.compare(s.size() - suffix.size(), suffix.size(), suffix) == 0;
}

// 和 ggml_backend_load_best() 相同的挑法，但把每個版本的分數都記下來。
// cpu_lib 為空：掃描 libpggml-cpu-*.so 挑分數最高的；否則直接載入指定的檔案（例如 KleidiAI 版）。
std::string load_cpu_backend(const std::string & dir, const std::string & cpu_lib) {
    std::string out;
    if (!cpu_lib.empty()) {
        const std::string path = dir + "/" + cpu_lib;
        void * h = dlopen(path.c_str(), RTLD_NOW | RTLD_LOCAL);
        if (!h) return "指定的 CPU 後端 " + cpu_lib + " 載入失敗：" + dl_error() + "\n";
        auto score_fn = (int (*)()) dlsym(h, "ggml_backend_score");
        const int score = score_fn ? score_fn() : -1;
        dlclose(h);
        out += fmt("指定的 CPU 後端：%s（分數 %d%s）\n", cpu_lib.c_str(), score, score == 0 ? "，這支手機不支援" : "");
        if (score == 0) return out;
        ggml_backend_reg_t reg = ggml_backend_load(path.c_str());
        out += reg ? "已載入\n" : "ggml_backend_load 失敗\n";
        return out;
    }
    std::string best;
    int best_score = 0;
    DIR * d = opendir(dir.c_str());
    if (!d) return "無法開啟 " + dir + "\n";
    std::vector<std::string> files;
    while (dirent * ent = readdir(d)) {
        std::string name = ent->d_name;
        if (name.rfind("libpggml-cpu-", 0) == 0 && ends_with(name, ".so")) files.push_back(name);
    }
    closedir(d);
    std::sort(files.begin(), files.end());
    out += "CPU 後端各版本（分數 0 = 這支手機不支援）：\n";
    for (const std::string & name : files) {
        const std::string path = dir + "/" + name;
        void * h = dlopen(path.c_str(), RTLD_NOW | RTLD_LOCAL);
        if (!h) {
            out += "  " + name + "：載入失敗：" + dl_error() + "\n";
            continue;
        }
        auto score_fn = (int (*)()) dlsym(h, "ggml_backend_score");
        const int score = score_fn ? score_fn() : -1;
        out += fmt("  %s：分數 %d\n", name.c_str(), score);
        if (score > best_score) {
            best_score = score;
            best = path;
        }
        dlclose(h);
    }
    if (best.empty()) return out + "沒有可用的 CPU 後端\n";
    ggml_backend_reg_t reg = ggml_backend_load(best.c_str());
    out += "使用：" + best.substr(best.rfind('/') + 1) + (reg ? "" : "（載入失敗）") + "\n";
    return out;
}

// 載入 GPU 後端（libpggml-opencl.so／libpggml-vulkan.so）
std::string load_gpu_backend(const std::string & dir, const std::string & file) {
    const std::string path = dir + "/" + file;
    if (access(path.c_str(), F_OK) != 0) return "APK 裡沒有 " + file + "（建置時關掉了）\n";
    // 先自己 dlopen 一次，失敗時才拿得到 dlerror 的原因
    void * h = dlopen(path.c_str(), RTLD_NOW | RTLD_LOCAL);
    if (!h) return file + " 載入失敗：" + dl_error() + "\n";
    dlclose(h);
    ggml_backend_reg_t reg = ggml_backend_load(path.c_str());
    return reg ? file + " 已載入\n" : file + "：ggml_backend_load 失敗（後端初始化不通過，見記錄）\n";
}

// ── 核心診斷：這個行程能用哪些核心、每顆核心實際跑多快 ─────────

std::string read_small(const char * path) {
    FILE * f = fopen(path, "r");
    if (!f) return "";
    char buf[256] = {0};
    size_t n = fread(buf, 1, sizeof(buf) - 1, f);
    fclose(f);
    std::string s(buf, n);
    while (!s.empty() && (s.back() == '\n' || s.back() == ' ')) s.pop_back();
    return s;
}

long cur_khz(int cpu) {
    const std::string s = read_small(fmt("/sys/devices/system/cpu/cpu%d/cpufreq/scaling_cur_freq", cpu).c_str());
    return s.empty() ? -1 : atol(s.c_str());
}

std::string mask_str(const cpu_set_t & set, int ncpu) {
    std::string out;
    for (int c = 0; c < ncpu; c++) if (CPU_ISSET(c, &set)) out += (out.empty() ? "" : ",") + std::to_string(c);
    return out.empty() ? "(空)" : out;
}

volatile uint64_t g_sink = 0;

// 單執行緒忙迴圈 ms 毫秒，回傳每秒百萬次迭代；途中取樣 cpu 頻率與實際所在核心
struct SpinResult { double mips; long khz; int ran_on; int switches; };

SpinResult spin(int ms, int watch_cpu) {
    SpinResult r{0, -1, -1, 0};
    const double t0 = now_s();
    uint64_t x = 0x9E3779B97F4A7C15ull, iters = 0;
    int last = sched_getcpu();
    r.ran_on = last;
    double next_sample = t0 + ms / 2000.0;
    while (true) {
        for (int i = 0; i < 20000; i++) { x ^= x << 13; x ^= x >> 7; x ^= x << 17; }
        iters += 20000;
        const double t = now_s();
        const int c = sched_getcpu();
        if (c != last) { r.switches++; last = c; }
        if (t >= next_sample && r.khz < 0) r.khz = cur_khz(watch_cpu >= 0 ? watch_cpu : c);
        if (t - t0 >= ms / 1000.0) { r.mips = iters / (t - t0) / 1e6; break; }
    }
    g_sink += x;
    return r;
}

std::string core_diag(int ms_per_core, int par_threads, int par_ms) {
    std::string out;
    const int ncpu = (int) sysconf(_SC_NPROCESSORS_CONF);
    cpu_set_t orig;
    CPU_ZERO(&orig);
    if (sched_getaffinity(0, sizeof(orig), &orig) != 0) {
        out += fmt("sched_getaffinity 失敗：%s\n", strerror(errno));
        CPU_ZERO(&orig);
        for (int c = 0; c < ncpu; c++) CPU_SET(c, &orig);
    }
    out += "sched_getaffinity（這個執行緒目前允許的核心）：" + mask_str(orig, ncpu) + "\n";
    out += fmt("nice 值：%d\n", getpriority(PRIO_PROCESS, 0));
    out += fmt("各核心單執行緒測試（綁定到該核心忙迴圈 %d ms）：\n", ms_per_core);
    for (int c = 0; c < ncpu; c++) {
        cpu_set_t one;
        CPU_ZERO(&one);
        CPU_SET(c, &one);
        if (sched_setaffinity(0, sizeof(one), &one) != 0) {
            out += fmt("  cpu%d：綁定失敗（%s）\n", c, strerror(errno));
            continue;
        }
        sched_yield();
        SpinResult r = spin(ms_per_core, c);
        out += fmt("  cpu%d：綁定成功，實際在 cpu%d 上跑%s，%.0f M 迭代/秒，期間頻率 %ld MHz\n", c, r.ran_on,
                   r.switches ? fmt("（中途換了 %d 次核心）", r.switches).c_str() : "", r.mips, r.khz / 1000);
    }
    sched_setaffinity(0, sizeof(orig), &orig);

    // 不綁定、同時跑 par_threads 條：看排程器把執行緒放到哪些核心
    std::vector<std::thread> ths;
    std::vector<std::vector<int>> hist((size_t) par_threads, std::vector<int>((size_t) ncpu, 0));
    std::vector<double> mips((size_t) par_threads, 0);
    std::atomic<bool> stop{false};
    for (int i = 0; i < par_threads; i++) {
        ths.emplace_back([&, i]() {
            const double t0 = now_s();
            uint64_t x = 0x1234567ull + i, iters = 0;
            while (!stop.load(std::memory_order_relaxed)) {
                for (int k = 0; k < 20000; k++) { x ^= x << 13; x ^= x >> 7; x ^= x << 17; }
                iters += 20000;
                const int c = sched_getcpu();
                if (c >= 0 && c < ncpu) hist[(size_t) i][(size_t) c]++;
            }
            mips[(size_t) i] = iters / (now_s() - t0) / 1e6;
            g_sink += x;
        });
    }
    std::this_thread::sleep_for(std::chrono::milliseconds(par_ms / 2));
    std::string freqs;
    for (int c = 0; c < ncpu; c++) freqs += fmt("%s%ld", c ? "/" : "", cur_khz(c) / 1000);
    std::this_thread::sleep_for(std::chrono::milliseconds(par_ms - par_ms / 2));
    stop = true;
    for (auto & t : ths) t.join();
    out += fmt("不綁定同時跑 %d 條忙迴圈 %d ms（看排程器把執行緒放在哪些核心）：\n", par_threads, par_ms);
    std::vector<long> per_cpu((size_t) ncpu, 0);
    for (int i = 0; i < par_threads; i++) {
        long total = 0;
        for (int c = 0; c < ncpu; c++) total += hist[(size_t) i][(size_t) c];
        std::string where;
        for (int c = 0; c < ncpu; c++) {
            per_cpu[(size_t) c] += hist[(size_t) i][(size_t) c];
            if (total && hist[(size_t) i][(size_t) c] * 100 / total >= 5)
                where += fmt(" cpu%d %ld%%", c, hist[(size_t) i][(size_t) c] * 100 / total);
        }
        out += fmt("  執行緒 %d：%.0f M 迭代/秒，時間分布：%s\n", i, mips[(size_t) i], where.c_str());
    }
    long all = 0;
    for (long v : per_cpu) all += v;
    std::string used;
    for (int c = 0; c < ncpu; c++) used += fmt(" cpu%d %ld%%", c, all ? per_cpu[(size_t) c] * 100 / all : 0);
    out += "  各核心佔總時間：" + used + "\n";
    out += "  中途各核心頻率（MHz，cpu0/1/…）：" + freqs + "\n";
    return out;
}

std::string backends_report() {
    std::string out = "已載入的 ggml 裝置：\n";
    for (size_t i = 0; i < ggml_backend_dev_count(); i++) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        size_t free_mem = 0, total = 0;
        ggml_backend_dev_memory(dev, &free_mem, &total);
        const char * type = "?";
        switch (ggml_backend_dev_type(dev)) {
            case GGML_BACKEND_DEVICE_TYPE_CPU: type = "CPU"; break;
            case GGML_BACKEND_DEVICE_TYPE_GPU: type = "GPU"; break;
            case GGML_BACKEND_DEVICE_TYPE_IGPU: type = "iGPU"; break;
            case GGML_BACKEND_DEVICE_TYPE_ACCEL: type = "ACCEL"; break;
            default: break;
        }
        out += fmt("  %s（%s）：%s，記憶體 %.0f / %.0f MiB\n", ggml_backend_dev_name(dev), type,
                   ggml_backend_dev_description(dev), free_mem / 1048576.0, total / 1048576.0);
    }
    out += std::string("llama_print_system_info：") + llama_print_system_info() + "\n";
    return out;
}

struct Bench {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    int n_batch = 0;
    ggml_threadpool * tp = nullptr;  // benchAttach 建立、一直掛著的 threadpool（ADPF 要知道執行緒 id）
    int tp_threads = 0;
    // 換下來的 threadpool 不能馬上釋放：CPU 後端還記著它，下一次計算換成新的時會先對舊的 pause（鎖它的 mutex）。
    // v2 就是這樣閃退的（pthread_mutex_lock called on a destroyed mutex）。等下一次計算之後再釋放。
    std::vector<ggml_threadpool *> retired;
};

struct TpFns {
    decltype(ggml_threadpool_new) * create = nullptr;
    decltype(ggml_threadpool_free) * destroy = nullptr;
};

TpFns tp_fns();

// 換下 threadpool：先從 context 拿下來，放進 retired，等下一次計算後再釋放
void retire_tp(Bench * b, ggml_threadpool * tp) {
    llama_detach_threadpool(b->ctx);
    if (tp) b->retired.push_back(tp);
}

TpFns tp_fns() {
    TpFns f;
    ggml_backend_dev_t cpu_dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
    ggml_backend_reg_t cpu_reg = cpu_dev ? ggml_backend_dev_backend_reg(cpu_dev) : nullptr;
    if (cpu_reg) {
        f.create = (decltype(ggml_threadpool_new) *) ggml_backend_reg_get_proc_address(cpu_reg, "ggml_threadpool_new");
        f.destroy = (decltype(ggml_threadpool_free) *) ggml_backend_reg_get_proc_address(cpu_reg, "ggml_threadpool_free");
    }
    return f;
}

// v3 發現：綁定（strict cpumask）時 ggml 會把「呼叫的這條執行緒」（threadpool 的 0 號）也綁到那顆核心，
// 高優先權也會套在它身上，而且之後都不會還原。下一組設定新建的 threadpool 執行緒會繼承這個綁定，
// 全部擠在同一顆核心上（不綁定的設定掉到 0.1 t/s，整項逾時）。每一組設定開始前先還原。
void reset_caller_thread() {
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < 64; i++) CPU_SET(i, &set);  // 核心會自動和這個行程能用的核心取交集
    sched_setaffinity(0, sizeof(set), &set);
    setpriority(PRIO_PROCESS, (id_t) gettid(), 0);
}

// 已經做過至少一次計算（CPU 後端已經換成新的 threadpool）之後呼叫
void flush_retired(Bench * b) {
    TpFns f = tp_fns();
    if (!f.destroy) return;
    for (auto * tp : b->retired) f.destroy(tp);
    b->retired.clear();
}

// poll：執行緒等工作時忙等的程度（0 = 不忙等直接睡，ggml 預設 50）；prio：GGML_SCHED_PRIO_*（-1～3）
ggml_threadpool_params tp_params(JNIEnv * env, int n_threads, jintArray jcpus, int poll, int prio) {
    ggml_threadpool_params tpp = ggml_threadpool_params_default(n_threads);
    if (jcpus) {
        const jsize n = env->GetArrayLength(jcpus);
        std::vector<jint> cpus((size_t) n);
        if (n) env->GetIntArrayRegion(jcpus, 0, n, cpus.data());
        for (jint c : cpus) if (c >= 0 && c < GGML_MAX_N_THREADS) tpp.cpumask[c] = true;
        tpp.strict_cpu = n > 0;
    }
    if (poll >= 0) tpp.poll = (uint32_t) poll;
    tpp.prio = (ggml_sched_priority) prio;
    return tpp;
}

std::string g_error;

bool decode_prompt(llama_context * ctx, int n_prompt, int n_batch) {
    const llama_vocab * vocab = llama_model_get_vocab(llama_get_model(ctx));
    const int32_t n_vocab = llama_vocab_n_tokens(vocab);
    std::vector<llama_token> tokens((size_t) n_batch);
    int done = 0;
    while (done < n_prompt) {
        const int n = std::min(n_prompt - done, n_batch);
        tokens[0] = done == 0 && llama_vocab_get_add_bos(vocab) ? llama_vocab_bos(vocab) : std::rand() % n_vocab;
        for (int i = 1; i < n; i++) tokens[(size_t) i] = std::rand() % n_vocab;
        common_batch batch = common_batch_get_one(ctx, tokens.data(), n);
        const int rc = llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get());
        if (rc != 0) {
            g_error = fmt("讀入提示時解碼失敗（%d）", rc);
            return false;
        }
        done += n;
    }
    llama_synchronize(ctx);
    return true;
}

bool decode_gen(llama_context * ctx, int n_gen) {
    const llama_vocab * vocab = llama_model_get_vocab(llama_get_model(ctx));
    const int32_t n_vocab = llama_vocab_n_tokens(vocab);
    llama_token tok = llama_vocab_get_add_bos(vocab) ? llama_vocab_bos(vocab) : std::rand() % n_vocab;
    common_batch batch(ctx);
    llama_pos pos = llama_memory_seq_pos_max(llama_get_memory(ctx), 0) + 1;
    for (int i = 0; i < n_gen; i++) {
        batch.clear();
        batch.add(tok, pos++, 0, true);
        const int rc = llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get());
        if (rc != 0) {
            g_error = fmt("生成時解碼失敗（%d）", rc);
            return false;
        }
        llama_synchronize(ctx);
        tok = std::rand() % n_vocab;
    }
    return true;
}

}  // namespace

// ── JNI ──────────────────────────────────────────────────────

extern "C" {

#define JNI_FN(name) Java_tw_jptranslator_probe_Native_##name

JNIEXPORT jbyteArray JNICALL JNI_FN(cpuFeatures)(JNIEnv * env, jobject) {
    return jbytes(env, cpu_features());
}

JNIEXPORT jbyteArray JNICALL JNI_FN(openclInfo)(JNIEnv * env, jobject) {
    return jbytes(env, opencl_info());
}

JNIEXPORT jbyteArray JNICALL JNI_FN(vulkanInfo)(JNIEnv * env, jobject) {
    return jbytes(env, vulkan_info());
}

JNIEXPORT jbyteArray JNICALL JNI_FN(nnapiInfo)(JNIEnv * env, jobject) {
    return jbytes(env, nnapi_info());
}

JNIEXPORT jbyteArray JNICALL JNI_FN(qnnProbe)(JNIEnv * env, jobject, jstring lib, jstring adsp) {
    return jbytes(env, qnn_probe(jstr(env, lib), jstr(env, adsp)));
}

// 載入 ggml 後端。cpuLib 為空 = 自動挑；gpuLib 為空 = 只載入 CPU（GPU 後端完全不會被碰到）。
JNIEXPORT jbyteArray JNICALL JNI_FN(llamaInit)(JNIEnv * env, jobject, jstring jlib_dir, jstring jcpu_lib, jstring jgpu_lib,
                                               jstring jabort_file, jstring jcache_dir) {
    snprintf(g_abort_path, sizeof(g_abort_path), "%s", jstr(env, jabort_file).c_str());
    ggml_set_abort_callback(on_ggml_abort);
    llama_log_set(ggml_log, nullptr);
    const std::string cache = jstr(env, jcache_dir);
    if (!cache.empty()) setenv("GGML_OPENCL_KERNEL_CACHE_DIR", cache.c_str(), 1);
    const std::string dir = jstr(env, jlib_dir);
    std::string out = load_cpu_backend(dir, jstr(env, jcpu_lib));
    const std::string gpu = jstr(env, jgpu_lib);
    if (!gpu.empty()) out += load_gpu_backend(dir, gpu);
    llama_backend_init();
    out += backends_report();
    return jbytes(env, out);
}

JNIEXPORT jbyteArray JNICALL JNI_FN(coreDiag)(JNIEnv * env, jobject, jint ms_per_core, jint par_threads, jint par_ms) {
    return jbytes(env, core_diag(ms_per_core, par_threads, par_ms));
}

JNIEXPORT jbyteArray JNICALL JNI_FN(takeLog)(JNIEnv * env, jobject) {
    std::string s;
    {
        std::lock_guard<std::mutex> lock(g_log_mutex);
        s.swap(g_log);
    }
    return jbytes(env, s);
}

JNIEXPORT jbyteArray JNICALL JNI_FN(lastError)(JNIEnv * env, jobject) {
    return jbytes(env, g_error);
}

// gpu=true：所有層放到 GPU（OpenCL）；false：只用 CPU。回傳 0 代表失敗，原因在 lastError()。
JNIEXPORT jlong JNICALL JNI_FN(benchLoad)(JNIEnv * env, jobject, jstring jpath, jboolean gpu, jint n_ctx, jint n_batch) {
    g_error.clear();
    const std::string path = jstr(env, jpath);
    std::vector<ggml_backend_dev_t> devs;
    if (gpu) {
        for (size_t i = 0; i < ggml_backend_dev_count(); i++) {
            ggml_backend_dev_t d = ggml_backend_dev_get(i);
            const auto t = ggml_backend_dev_type(d);
            if (t == GGML_BACKEND_DEVICE_TYPE_GPU || t == GGML_BACKEND_DEVICE_TYPE_IGPU) devs.push_back(d);
        }
        if (devs.empty()) {
            g_error = "沒有可用的 GPU 裝置（OpenCL 後端沒有載入或沒有找到 GPU）";
            return 0;
        }
    }
    devs.push_back(nullptr);
    llama_model_params mp = llama_model_default_params();
    mp.devices = devs.data();
    mp.n_gpu_layers = gpu ? 999 : 0;
    const double t0 = now_s();
    llama_model * model = llama_model_load_from_file(path.c_str(), mp);
    if (!model) {
        g_error = "無法載入模型：" + path;
        return 0;
    }
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = (uint32_t) n_ctx;
    cp.n_batch = (uint32_t) n_batch;
    cp.n_ubatch = (uint32_t) n_batch;
    cp.n_seq_max = 1;
    cp.no_perf = true;
    cp.op_offload = gpu;
    llama_context * ctx = llama_init_from_model(model, cp);
    if (!ctx) {
        g_error = "無法建立 context";
        llama_model_free(model);
        return 0;
    }
    auto * b = new Bench();
    b->model = model;
    b->ctx = ctx;
    b->n_batch = n_batch;
    char desc[256] = {0};
    llama_model_desc(model, desc, sizeof(desc));
    g_error = fmt("%s，%.0f MiB，載入 %.1f 秒", desc, llama_model_size(model) / 1048576.0, now_s() - t0);
    return reinterpret_cast<jlong>(b);
}

JNIEXPORT void JNICALL JNI_FN(benchFree)(JNIEnv *, jobject, jlong handle) {
    auto * b = reinterpret_cast<Bench *>(handle);
    if (!b) return;
    if (b->tp) llama_detach_threadpool(b->ctx);
    llama_free(b->ctx);  // 先釋放 context（連同 CPU 後端），之後才能安全釋放 threadpool
    TpFns f = tp_fns();
    if (f.destroy) {
        for (auto * tp : b->retired) f.destroy(tp);
        if (b->tp) f.destroy(b->tp);
    }
    llama_model_free(b->model);
    delete b;
}

// 建立一個一直掛在 context 上的 threadpool（之後的 benchRun 都用它，直到 benchDetach）。
// 執行緒在這裡就建立好了，Kotlin 可以比對 /proc/self/task 找出它們的 id 交給 ADPF。
JNIEXPORT jboolean JNICALL JNI_FN(benchAttach)(JNIEnv * env, jobject, jlong handle, jint n_threads, jintArray jcpus,
                                               jint poll, jint prio) {
    g_error.clear();
    reset_caller_thread();
    auto * b = reinterpret_cast<Bench *>(handle);
    TpFns f = tp_fns();
    if (!b || !f.create) {
        g_error = "沒有模型或 CPU 後端沒有 ggml_threadpool_new";
        return JNI_FALSE;
    }
    if (b->tp) {
        retire_tp(b, b->tp);
        b->tp = nullptr;
    }
    ggml_threadpool_params tpp = tp_params(env, n_threads, jcpus, poll, prio);
    b->tp = f.create(&tpp);
    if (!b->tp) {
        g_error = "建立 threadpool 失敗";
        return JNI_FALSE;
    }
    b->tp_threads = n_threads;
    llama_attach_threadpool(b->ctx, b->tp, nullptr);
    llama_set_n_threads(b->ctx, n_threads, n_threads);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL JNI_FN(benchDetach)(JNIEnv *, jobject, jlong handle) {
    auto * b = reinterpret_cast<Bench *>(handle);
    if (!b || !b->tp) return;
    retire_tp(b, b->tp);
    b->tp = nullptr;
}

// 跑一組設定。cpus：要綁定的核心（null 或空陣列 = 不綁定）；poll／prio 見 tp_params。
// 已經 benchAttach 過時，n_threads／cpus／poll／prio 都不管，直接用掛著的 threadpool。
// 回傳 [讀入提示 t/s 平均, 最低, 最高, 生成 t/s 平均, 最低, 最高]；失敗時回傳 null，原因在 lastError()。
// nPrompt 或 nGen 為 0 時那一項不測（回傳 0）。
JNIEXPORT jdoubleArray JNICALL JNI_FN(benchRun)(JNIEnv * env, jobject, jlong handle, jint n_threads, jintArray jcpus,
                                                jint poll, jint prio, jint n_prompt, jint n_gen, jint reps, jboolean warmup) {
    g_error.clear();
    reset_caller_thread();
    auto * b = reinterpret_cast<Bench *>(handle);
    if (!b) {
        g_error = "沒有載入模型";
        return nullptr;
    }
    ggml_threadpool * tp = b->tp;
    TpFns f = tp_fns();
    if (!tp) {
        if (!f.create || !f.destroy) {
            g_error = "CPU 後端沒有 ggml_threadpool_new";
            return nullptr;
        }
        ggml_threadpool_params tpp = tp_params(env, n_threads, jcpus, poll, prio);
        tp = f.create(&tpp);
        if (!tp) {
            g_error = "建立 threadpool 失敗";
            return nullptr;
        }
        llama_attach_threadpool(b->ctx, tp, nullptr);
        llama_set_n_threads(b->ctx, n_threads, n_threads);
    }
    llama_memory_t mem = llama_get_memory(b->ctx);

    bool ok = true;
    if (warmup) {
        llama_memory_clear(mem, true);
        if (n_prompt > 0) ok = decode_prompt(b->ctx, std::min<int>(n_prompt, 32), b->n_batch);
        if (ok && n_gen > 0) ok = decode_gen(b->ctx, 1);
    }
    bool flushed = false;
    std::vector<double> pp, tg;
    for (int r = 0; ok && r < reps; r++) {
        if (n_prompt > 0) {
            llama_memory_clear(mem, true);
            const double t0 = now_s();
            ok = decode_prompt(b->ctx, n_prompt, b->n_batch);
            if (ok) pp.push_back(n_prompt / (now_s() - t0));
        }
        if (ok && !flushed) { flush_retired(b); flushed = true; }
        if (ok && n_gen > 0) {
            llama_memory_clear(mem, true);
            const double t0 = now_s();
            ok = decode_gen(b->ctx, n_gen);
            if (ok) tg.push_back(n_gen / (now_s() - t0));
        }
        if (ok && !flushed) { flush_retired(b); flushed = true; }
    }
    if (tp != b->tp) retire_tp(b, tp);
    if (!ok) return nullptr;

    auto stats = [](const std::vector<double> & v, double * o) {
        if (v.empty()) { o[0] = o[1] = o[2] = 0; return; }
        double s = 0;
        for (double x : v) s += x;
        o[0] = s / v.size();
        o[1] = *std::min_element(v.begin(), v.end());
        o[2] = *std::max_element(v.begin(), v.end());
    };
    double res[6];
    stats(pp, res);
    stats(tg, res + 3);
    jdoubleArray arr = env->NewDoubleArray(6);
    env->SetDoubleArrayRegion(arr, 0, 6, res);
    return arr;
}

// v0.9：用真正的提示產生文字（翻譯測試）。先 benchLoad（n_ctx 要夠大）、benchAttach（執行緒）。
// params：[maxTokens, temperature, topK, topP, minP, repeatPenalty]；
// stats（長度 ≥ 7）：[提示 tokens, 讀入提示秒, 首字秒, 生成 tokens, 生成秒, 全部秒, 停止原因代碼]
// 停止原因：0 = eog，1 = control，2 = 空一行，3 = 到 maxTokens，4 = context 滿了。失敗回傳 null，原因在 lastError()。
JNIEXPORT jbyteArray JNICALL JNI_FN(genRun)(JNIEnv * env, jobject, jlong handle, jbyteArray jprompt, jfloatArray jparams,
                                            jdoubleArray jstats) {
    g_error.clear();
    reset_caller_thread();
    auto * b = reinterpret_cast<Bench *>(handle);
    if (!b) {
        g_error = "沒有載入模型";
        return nullptr;
    }
    const jsize n = env->GetArrayLength(jprompt);
    std::string prompt((size_t) n, '\0');
    if (n) env->GetByteArrayRegion(jprompt, 0, n, reinterpret_cast<jbyte *>(&prompt[0]));
    float p[6] = {128, 0, 1, 1, 0, 1};
    env->GetFloatArrayRegion(jparams, 0, std::min<jsize>(6, env->GetArrayLength(jparams)), p);
    GenParams gp;
    gp.max_tokens = (int) p[0];
    gp.temp = p[1];
    gp.top_k = (int) p[2];
    gp.top_p = p[3];
    gp.min_p = p[4];
    gp.repeat_penalty = p[5];
    GenResult r = gen_run(b->ctx, b->n_batch, prompt, gp);
    flush_retired(b);
    if (!r.ok) {
        g_error = r.error;
        return nullptr;
    }
    const double code = r.stop == "eog" ? 0 : r.stop == "control" ? 1 : r.stop == "blank_line" ? 2 : r.stop == "max_tokens" ? 3 : 4;
    const double st[7] = {(double) r.prompt_tokens, r.prefill_s, r.ttft_s, (double) r.gen_tokens, r.gen_s, r.total_s, code};
    env->SetDoubleArrayRegion(jstats, 0, std::min<jsize>(7, env->GetArrayLength(jstats)), st);
    return jbytes(env, r.text);
}

// 模型內建的 chat template（GGUF 的 tokenizer.chat_template），沒有就回傳空的
JNIEXPORT jbyteArray JNICALL JNI_FN(chatTemplate)(JNIEnv * env, jobject, jlong handle) {
    auto * b = reinterpret_cast<Bench *>(handle);
    const char * t = b ? llama_model_chat_template(b->model, nullptr) : nullptr;
    return jbytes(env, t ? std::string(t) : std::string());
}

}  // extern "C"

