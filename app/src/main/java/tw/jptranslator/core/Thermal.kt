package tw.jptranslator.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 手機有多熱（系統回報的溫度狀態和電池溫度，看哪個比較熱）。 */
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

        /**
         * 電池溫度換成這三級，目標是不超過 43°C。系統的狀態來得很晚（實測電池到 42°C 以上都還可能是正常），所以也看電池。
         * [previous] 是上次的：很熱的要降到 [CALM_C]、有點熱的要再低一度才算降下來，不會忽冷忽熱一直切換。
         */
        fun ofBattery(celsius: Float, previous: Heat): Heat = when {
            celsius >= HOT_C || (previous == HOT && celsius > CALM_C) -> HOT
            celsius >= WARM_C || (previous != NORMAL && celsius > WARM_C - 1f) -> WARM
            else -> NORMAL
        }

        const val WARM_C = 40f
        const val HOT_C = 42f
        private const val CALM_C = 40.5f
    }
}

/**
 * 一直聽系統的溫度狀態和電池溫度（整個 App 一份）。即時螢幕翻譯、相機即時翻譯看 [heat] 決定要不要放慢、暫停。
 */
class ThermalWatch(context: Context) {
    private val power = context.getSystemService(PowerManager::class.java)

    // 下面兩個都只在主執行緒上改
    private var system = runCatching { Heat.of(power.currentThermalStatus) }.getOrDefault(Heat.NORMAL)
    private var battery = Heat.NORMAL
    private val _heat = MutableStateFlow(system)
    val heat: StateFlow<Heat> = _heat.asStateFlow()

    init {
        runCatching {
            power.addThermalStatusListener(context.mainExecutor) { status ->
                system = Heat.of(status)
                publish()
            }
        }
        // 電池的溫度一有變化系統就會通知，不用自己定時去問；登記的時候會先拿到現在的
        runCatching {
            onBattery(
                context.registerReceiver(
                    object : BroadcastReceiver() {
                        override fun onReceive(c: Context, intent: Intent) = onBattery(intent)
                    },
                    IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                ),
            )
        }
    }

    private fun onBattery(intent: Intent?) {
        val tenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        if (tenths <= 0) return
        battery = Heat.ofBattery(tenths / 10f, battery)
        publish()
    }

    private fun publish() {
        _heat.value = maxOf(system, battery)
    }
}
