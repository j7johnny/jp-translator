package tw.jptranslator.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * 桌面入口（AndroidManifest.xml 的七個 activity-alias）打開的畫面：什麼都不畫，馬上轉給 [HomeActivity] 就結束。
 *
 * 為什麼要轉一手：換口味會停用原本的入口，系統會把「從那個入口打開的畫面」強制關掉
 * （wm_finish_activity … disabled-package，Android 14～16 都是），打開的對話、錄音都會不見。
 * 轉一手之後，主畫面是直接用 HomeActivity 打開的，和入口無關，換口味時就留著。
 */
class LauncherActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val plain = intent.action == Intent.ACTION_MAIN || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        // App 已經開著、只是從桌面再點一次：下面就是原本的畫面，自己結束就會露出來
        if (!plain || isTaskRoot) {
            // 1.x 釘在桌面的捷徑也是指到這裡：要做什麼（開哪個分頁）一起轉過去
            val home = if (plain) Intent(Intent.ACTION_MAIN) else Intent(intent)
            home.setClass(this, HomeActivity::class.java)
            home.flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION
            startActivity(home)
        }
        finish()
    }
}
