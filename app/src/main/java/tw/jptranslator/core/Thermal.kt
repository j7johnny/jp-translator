package tw.jptranslator.core

import android.content.Context
import android.os.PowerManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 手機有多熱（照系統回報的溫度狀態）。 */
enum class Heat {
    /** 不熱，或只是有點溫（系統還沒開始限制效能）。 */
    NORMAL,

    /** 有點熱：系統開始限制效能。即時翻譯放慢。 */
    WARM,

    /** 很熱：系統大幅限制效能。即時翻譯先暫停，等降溫。 */
    HOT,
    ;

    companion object {
        /** 系統的溫度狀態（PowerManager.THERMAL_STATUS_*）換成這三級。 */
        fun of(status: Int): Heat = when {
            status >= PowerManager.THERMAL_STATUS_SEVERE -> HOT
            status >= PowerManager.THERMAL_STATUS_MODERATE -> WARM
            else -> NORMAL
        }
    }
}

/**
 * 一直聽系統的溫度狀態（整個 App 一份）。即時螢幕翻譯、相機即時翻譯看 [heat] 決定要不要放慢、暫停。
 */
class ThermalWatch(context: Context) {
    private val power = context.getSystemService(PowerManager::class.java)
    private val _heat = MutableStateFlow(
        runCatching { Heat.of(power.currentThermalStatus) }.getOrDefault(Heat.NORMAL),
    )
    val heat: StateFlow<Heat> = _heat.asStateFlow()

    init {
        runCatching {
            power.addThermalStatusListener(context.mainExecutor) { status -> _heat.value = Heat.of(status) }
        }
    }
}
