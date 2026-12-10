package tw.jptranslator.probe

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import java.io.File

/** 從 /proc、/sys 和 Android API 讀的系統狀態（讀不到就寫「讀不到」，不丟例外）。 */
object SysInfo {

    fun read(path: String): String? = runCatching { File(path).readText().trim() }.getOrNull()

    fun cpuCount(): Int {
        val present = read("/sys/devices/system/cpu/present") ?: return Runtime.getRuntime().availableProcessors()
        // 例如 "0-7"
        return present.split(',').sumOf { part ->
            val ab = part.split('-').map { it.trim().toInt() }
            if (ab.size == 2) ab[1] - ab[0] + 1 else 1
        }
    }

    fun maxFreqKHz(cpu: Int): Long =
        read("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq")?.toLongOrNull() ?: -1

    fun curFreqKHz(cpu: Int): Long =
        read("/sys/devices/system/cpu/cpu$cpu/cpufreq/scaling_cur_freq")?.toLongOrNull() ?: -1

    /** 依最高頻率由高到低排列的核心編號（綁定核心時，n 條執行緒用前 n 個）。 */
    fun coresFastestFirst(): List<Int> {
        val n = cpuCount()
        return (0 until n).sortedWith(compareByDescending<Int> { maxFreqKHz(it) }.thenByDescending { it })
    }

    /** 每一群核心（共用頻率的）各取一個代表：cpu 編號 → 頻率群內的所有核心。 */
    fun clusters(): List<List<Int>> {
        val seen = mutableSetOf<Int>()
        val out = mutableListOf<List<Int>>()
        for (cpu in 0 until cpuCount()) {
            if (cpu in seen) continue
            val related = read("/sys/devices/system/cpu/cpu$cpu/cpufreq/related_cpus")
                ?.split(' ')?.mapNotNull { it.trim().toIntOrNull() }?.takeIf { it.isNotEmpty() } ?: listOf(cpu)
            seen += related
            out += related
        }
        return out
    }

    fun cpuReport(): String = buildString {
        val n = cpuCount()
        appendLine("核心數：$n（availableProcessors=${Runtime.getRuntime().availableProcessors()}）")
        for (cpu in 0 until n) {
            val base = "/sys/devices/system/cpu/cpu$cpu"
            val max = maxFreqKHz(cpu)
            val min = read("$base/cpufreq/cpuinfo_min_freq")?.toLongOrNull() ?: -1
            val cur = curFreqKHz(cpu)
            val gov = read("$base/cpufreq/scaling_governor") ?: "讀不到"
            val cap = read("$base/cpu_capacity") ?: "?"
            val online = read("$base/online") ?: "1"
            appendLine(
                "  cpu$cpu：最高 ${mhz(max)}，最低 ${mhz(min)}，目前 ${mhz(cur)}，governor $gov，capacity $cap，online $online"
            )
        }
        appendLine("頻率群：" + clusters().joinToString("  ") { c -> "[${c.joinToString(",")}] 最高 ${mhz(maxFreqKHz(c.first()))}" })
        val cpuinfo = read("/proc/cpuinfo")
        if (cpuinfo == null) {
            appendLine("/proc/cpuinfo：讀不到")
        } else {
            // 每個核心的型號（implementer / part）和 Features 只列不重複的
            val perCore = mutableListOf<String>()
            val features = linkedSetOf<String>()
            var impl = ""
            var part = ""
            var variant = ""
            var proc = ""
            for (line in cpuinfo.lines() + "") {
                val k = line.substringBefore(':').trim()
                val v = line.substringAfter(':', "").trim()
                when (k) {
                    "processor" -> proc = v
                    "CPU implementer" -> impl = v
                    "CPU variant" -> variant = v
                    "CPU part" -> part = v
                    "Features" -> features += v
                    "" -> if (proc.isNotEmpty()) {
                        perCore += "cpu$proc=$impl/$part/$variant"
                        proc = ""
                    }
                }
                if (k == "Hardware") appendLine("/proc/cpuinfo Hardware：$v")
            }
            appendLine("核心型號（implementer/part/variant）：" + perCore.joinToString(" "))
            features.forEachIndexed { i, f -> appendLine("/proc/cpuinfo Features${if (features.size > 1) " ($i)" else ""}：$f") }
        }
    }

    fun memoryReport(context: Context): String = buildString {
        val am = context.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        appendLine("總記憶體：${mib(mi.totalMem)}，目前可用：${mib(mi.availMem)}，低記憶體門檻：${mib(mi.threshold)}，低記憶體狀態：${mi.lowMemory}")
        appendLine("App 記憶體上限（memoryClass / largeMemoryClass）：${am.memoryClass} / ${am.largeMemoryClass} MiB")
        val meminfo = read("/proc/meminfo")
        if (meminfo == null) appendLine("/proc/meminfo：讀不到")
        else meminfo.lines().filter {
            it.startsWith("MemTotal") || it.startsWith("MemFree") || it.startsWith("MemAvailable") ||
                it.startsWith("Cached") || it.startsWith("SwapTotal") || it.startsWith("SwapFree")
        }.forEach { appendLine("  $it") }
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        appendLine("儲存空間（模型資料夾）：剩 ${mib(dir.usableSpace)} / 共 ${mib(dir.totalSpace)}")
    }

    fun deviceReport(): String = buildString {
        appendLine("裝置：${Build.MANUFACTURER} ${Build.MODEL}（${Build.DEVICE}，${Build.PRODUCT}）")
        appendLine("SoC：${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}，主機板 ${Build.BOARD}，hardware ${Build.HARDWARE}")
        appendLine("Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}），安全性修補 ${Build.VERSION.SECURITY_PATCH}")
        appendLine("系統版本：${Build.DISPLAY}")
        appendLine("核心：${System.getProperty("os.version")}")
        appendLine("ABI：${Build.SUPPORTED_ABIS.joinToString()}")
    }

    /** 一行的溫度／降頻狀態，測速時每一筆都附上。 */
    fun thermalLine(context: Context): String {
        val pm = context.getSystemService(PowerManager::class.java)
        val status = when (pm.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "正常"
            PowerManager.THERMAL_STATUS_LIGHT -> "輕微"
            PowerManager.THERMAL_STATUS_MODERATE -> "中等"
            PowerManager.THERMAL_STATUS_SEVERE -> "嚴重"
            PowerManager.THERMAL_STATUS_CRITICAL -> "危急"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "緊急"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "即將關機"
            else -> "?"
        }
        val headroom = runCatching { pm.getThermalHeadroom(0) }.getOrDefault(Float.NaN)
        return "溫控 $status，headroom ${if (headroom.isNaN()) "-" else "%.2f".format(headroom)}，電池 ${batteryTemp(context)}，${batteryLine(context)}"
    }

    /** 電量、是否在充電、是否在省電模式（v2 低電量進省電模式，數字被影響卻看不出來）。 */
    fun batteryLine(context: Context): String {
        val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = i?.let {
            val l = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val sc = it.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (l >= 0 && sc > 0) "${l * 100 / sc}%" else "?"
        } ?: "?"
        val plugged = when (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) {
            0 -> "未充電"
            BatteryManager.BATTERY_PLUGGED_AC -> "充電中(AC)"
            BatteryManager.BATTERY_PLUGGED_USB -> "充電中(USB)"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "充電中(無線)"
            else -> "充電中"
        }
        val save = if (context.getSystemService(PowerManager::class.java).isPowerSaveMode) "，!!省電模式" else ""
        return "電量 $level $plugged$save"
    }

    /** 測試中有沒有出過不正常的狀態（省電模式、沒插電、電量太低），回傳警告；正常回傳 null。 */
    fun powerWarning(context: Context): String? {
        val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val plugged = (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val l = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val sc = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (l >= 0 && sc > 0) l * 100 / sc else -1
        val w = mutableListOf<String>()
        if (context.getSystemService(PowerManager::class.java).isPowerSaveMode) w += "省電模式開著"
        if (!plugged) w += "沒有接電源"
        if (pct in 0..19) w += "電量只剩 $pct%"
        return if (w.isEmpty()) null else w.joinToString("、")
    }

    fun batteryTempC(context: Context): Double? {
        val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val t = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        return if (t == Int.MIN_VALUE) null else t / 10.0
    }

    fun batteryTemp(context: Context): String {
        val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return "?"
        val t = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        return if (t == Int.MIN_VALUE) "?" else "%.1f°C".format(t / 10.0)
    }

    /** 每個頻率群目前的頻率，例如「0-5:3.53 6-7:4.32 GHz」。 */
    fun clusterFreqLine(): String = clusters().joinToString(" ") { c ->
        val f = c.maxOf { curFreqKHz(it) }
        "${c.first()}-${c.last()}:" + if (f > 0) "%.2f".format(f / 1e6) else "?"
    } + " GHz"

    fun powerReport(context: Context): String {
        val pm = context.getSystemService(PowerManager::class.java)
        return "省電模式：${pm.isPowerSaveMode}，持續效能模式支援：${pm.isSustainedPerformanceModeSupported}，" +
            thermalLine(context)
    }

    /** 這個行程在系統眼中的地位：重要性、cgroup、cpuset（決定能用哪些核心）。 */
    fun processReport(context: Context): String = buildString {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        appendLine("行程：pid ${android.os.Process.myPid()}，${Application.getProcessName()}，" +
            "重要性 ${importanceName(info.importance)}（${info.importance}），原因 ${info.importanceReasonCode}")
        val status = read("/proc/self/status").orEmpty().lines()
        status.filter { it.startsWith("Cpus_allowed_list") }.forEach { appendLine(it.replace("\t", " ")) }
        val cgroups = read("/proc/self/cgroup").orEmpty().lines().filter { it.isNotBlank() }
        appendLine("cgroup：" + cgroups.joinToString("；"))
        // cgroup v1 的 cpuset 掛在 /dev/cpuset，cpu 控制器（uclamp）在 /dev/cpuctl
        for (line in cgroups) {
            val parts = line.split(':', limit = 3)
            if (parts.size < 3) continue
            val path = parts[2].trimEnd('/')
            when {
                parts[1] == "cpuset" -> appendLine("  這個行程的 cpuset（/dev/cpuset$path/cpus）：${read("/dev/cpuset$path/cpus") ?: "讀不到"}")
                parts[1] == "cpu" -> appendLine(
                    "  這個行程的 cpu 群組 $path：uclamp.min ${read("/dev/cpuctl$path/cpu.uclamp.min") ?: "讀不到"}，" +
                        "uclamp.max ${read("/dev/cpuctl$path/cpu.uclamp.max") ?: "讀不到"}"
                )
            }
        }
        val sets = listOf("top-app", "foreground", "background", "system-background", "restricted")
            .joinToString("，") { "$it=${read("/dev/cpuset/$it/cpus") ?: "?"}" }
        appendLine("各 cpuset 的核心（參考）：$sets")
    }

    private fun importanceName(i: Int) = when (i) {
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND -> "前景（畫面最上層或被它綁定）"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE -> "前景服務"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE -> "看得到"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE -> "可察覺"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE -> "服務"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED -> "快取（背景）"
        else -> "其他"
    }

    fun mhz(khz: Long) = if (khz > 0) "${khz / 1000} MHz" else "讀不到"
    fun mib(bytes: Long) = "%.0f MiB".format(bytes / 1048576.0)
}
