package tw.jptranslator.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * 桌面入口（AndroidManifest.xml 的七個 activity-alias）打開的畫面：什麼都不畫，馬上轉給 [HomeActivity] 就結束。
 *
 * 為什麼要轉一手：換口味會停用原本的入口，系統會把從那個入口打開的畫面、和用它開的那一格工作（最近使用的 App
 * 裡的一格）整個關掉，打開的對話、錄音都會不見（Android 14～16 的模擬器上都是）。所以主畫面要在自己的一格工作裡，
 * 直接用 HomeActivity 打開，和入口無關；這個畫面自己用另一格（manifest 的 taskAffinity=""），開完就消失。
 */
class LauncherActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val home = if (intent.action == Intent.ACTION_MAIN) {
            // 一般打開。App 已經開著時，系統會把原本那一格直接帶到前面，停在原本的樣子
            Intent(Intent.ACTION_MAIN)
        } else {
            // 1.x 釘在桌面的捷徑也是指到這裡：要做什麼（開哪個分頁）一起轉過去
            Intent(intent).setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(home.setClass(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}
