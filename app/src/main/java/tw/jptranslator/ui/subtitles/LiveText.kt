package tw.jptranslator.ui.subtitles

import tw.jptranslator.models.Hardware
import tw.jptranslator.models.ModelFacts
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.service.SubtitleLine
import tw.jptranslator.service.SubtitleOverlay
import tw.jptranslator.service.SubtitleService
import tw.jptranslator.ui.components.PermissionState

/*
 * 即時字幕頁的文字和不碰畫面的判斷（單元測試直接測）：
 * 設計規格 S5 的 Netflix 說明、S12 各項權限的原因、缺語音辨識模型時怎麼說、最近的字幕要顯示哪幾句。
 */

internal object LiveText {
    /** 設計規格 §8「字幕的 Netflix 說明」，照抄。第一句當標題。 */
    const val NETFLIX_TITLE = "Netflix、Disney+ 收不到聲音？"
    const val NETFLIX_BODY = "有版權保護的 App 不讓別的 App 擷取聲音。請改選「麥克風」，把聲音從手機喇叭放出來（戴耳機會聽不到）。"

    /** 執行中連續 10 秒沒有聲音時的提醒（浮動字幕上是同一句）。 */
    const val SILENT_TITLE = SubtitleOverlay.SILENT_HINT
    const val SILENT_BODY = "Netflix、Disney+ 這類有版權保護的 App 要改用麥克風，把聲音從手機喇叭放出來（戴耳機會聽不到）。"
    const val USE_MIC = SubtitleOverlay.USE_MIC

    const val PERMISSION_LEAD = "允許下面幾項，就能把聲音變成浮在畫面上的字幕。"
    const val PERMISSION_FOOTER = "聲音只在這支手機裡辨識和翻譯，不會存成檔案；只有你自己開了雲端服務時才會送出去。" +
        "這個 App 不會要位置、通訊錄、電話的權限。"

    const val AFTER_START = "開始後可以切到別的 App，字幕會浮在最上面。"
    const val WHILE_RUNNING = "可以切到別的 App，字幕會浮在最上面。字幕可以拖曳移動，點一下切換顯示原文。"
}

/** 即時字幕要的權限（設計規格 S12 的表，原因照抄）。 */
internal enum class LivePermission(val title: String, val why: String) {
    MIC(
        "麥克風",
        "聽現場的聲音；Android 把「聽手機播放的聲音」也歸在這一項。Netflix 這類不讓擷取聲音的 App，要靠麥克風聽喇叭放出來的聲音。",
    ),
    OVERLAY("顯示在其他 App 上層", "字幕要浮在影片上面。"),
    NOTIFY("通知", "背景執行時 Android 規定要有通知，也用它停止。"),

    /** 沒辦法事先允許：選「手機播放的聲音」按開始時，系統才會問。 */
    CAPTURE("擷取螢幕", "Android 把取得播放中的聲音和螢幕擷取綁在一起；只取聲音。"),
}

/** 三項要事先允許的權限現在給了沒。 */
internal data class LivePerms(val mic: Boolean = true, val overlay: Boolean = true, val notify: Boolean = true) {
    /** 都給了，可以顯示操作畫面。 */
    val allGranted: Boolean get() = mic && overlay && notify

    fun state(p: LivePermission): PermissionState = when (p) {
        LivePermission.MIC -> granted(mic)
        LivePermission.OVERLAY -> granted(overlay)
        LivePermission.NOTIFY -> granted(notify)
        LivePermission.CAPTURE -> PermissionState.ASK_AT_START
    }

    private fun granted(ok: Boolean) = if (ok) PermissionState.GRANTED else PermissionState.NEEDED
}

/**
 * 模型還沒齊、不能開始時，貼底的主要按鈕改成「先處理這件事」（缺什麼由上面的準備卡說明，這顆只是讓人不用找）。
 */
internal enum class LiveFix(val label: String) {
    /** 建議的模型還沒下載：按了就在原地下載。 */
    DOWNLOAD("下載需要的模型"),

    /** 正在下載：等它好。 */
    DOWNLOADING("正在下載模型…"),

    /** 翻譯來源是「只用雲端」，但雲端還沒設定。 */
    CLOUD("設定雲端服務"),

    /** 不是「下載建議的就好」（例如指定的模型不會這個語言）：到下載內容看。 */
    MANAGE("看下載內容"),
}

/**
 * 不能開始時要先做什麼；可以開始是 null。
 * [cloudBlocked]：只用雲端而雲端還沒設定。[missing]：建議的模型還有沒下載的。[downloading]：其中有正在下載的。
 */
internal fun liveFix(ready: Boolean, cloudBlocked: Boolean, missing: Boolean, downloading: Boolean): LiveFix? = when {
    ready -> null
    downloading -> LiveFix.DOWNLOADING
    cloudBlocked -> LiveFix.CLOUD
    missing -> LiveFix.DOWNLOAD
    else -> LiveFix.MANAGE
}

/** 服務留下來的狀態文字是不是「出了什麼事」（正常聆聽中的那一句不算）。 */
internal fun isLiveProblem(status: String): Boolean = status.isNotBlank() && !status.startsWith(SubtitleService.LISTENING)

/** 「最近的字幕」要顯示哪幾句：預設只有最近兩句（設計規格 S5），展開才是全部。 */
internal fun recentLines(lines: List<SubtitleLine>, all: Boolean): List<SubtitleLine> = if (all) lines else lines.takeLast(RECENT_LINES)

internal const val RECENT_LINES = 2

/**
 * 缺語音辨識模型時怎麼說（設計規格「缺東西時怎麼說」）。
 * 簡易：只說種類和大小，不出現模型名稱。專業：說是哪一個模型，加上出品者、大小、速度、一句特點。
 * [missing]：這個功能建議的語音辨識模型裡還沒下載的；空的代表不是「下載就好」的情況。
 */
internal fun asrMissingText(missing: List<ModelSpec>, pro: Boolean): String {
    if (missing.isEmpty()) return "目前沒有可以用的語音辨識模型，聽不懂聲音。"
    val size = ModelManager.formatBytes(missing.sumOf { it.totalBytes })
    if (!pro) return "還缺語音辨識模型（$size）。下載後不用網路也聽得懂聲音。"
    return buildString {
        append("還缺語音辨識模型：").append(missing.joinToString("、") { it.shortName }).append("。")
        missing.forEach { spec ->
            append('\n')
            if (missing.size > 1) append(spec.shortName).append("：")
            append(asrFacts(spec))
        }
    }
}

/** 專業模式的一行：「日本 Third Intelligence・0.69 GB・10 秒語音約 0.47 秒。日文最準…。」資料都來自模型目錄，不另外寫。 */
private fun asrFacts(spec: ModelSpec): String {
    val phone = ModelFacts.phoneSec(spec, Hardware.CPU)
    val head = listOfNotNull(
        spec.publisher.ifBlank { null },
        ModelManager.formatBytes(spec.totalBytes),
        if (phone != null) "10 秒語音約 $phone 秒" else spec.speed.ifBlank { null },
    ).joinToString("・")
    val limits = buildList {
        if (spec.languages.size == 1) add("只辨識${spec.languages.first().label}")
        if (!spec.autoDetect) add("不會自動判斷語言")
    }
    return listOf(head, ModelFacts.tagline(spec), limits.joinToString("、"))
        .filter { it.isNotBlank() }
        .joinToString("。", postfix = "。")
}
