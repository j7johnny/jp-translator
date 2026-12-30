package tw.jptranslator.ui.settings

import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import tw.jptranslator.App
import tw.jptranslator.core.ASR_PRESETS
import tw.jptranslator.core.CloudProvider
import tw.jptranslator.core.EngineMode
import tw.jptranslator.core.Settings
import tw.jptranslator.engine.cloud.cloudConfig
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.ChipChoice
import tw.jptranslator.ui.components.ExpandItem
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.RadioItem
import tw.jptranslator.ui.components.SettingsGroup
import tw.jptranslator.ui.components.SettingsItem
import tw.jptranslator.ui.components.SwitchItem
import tw.jptranslator.ui.components.Tone

/** 「測試連線」「載入模型清單」的結果，顯示成一張橫幅。 */
private data class CloudCheck(val tone: Tone, val title: String, val text: String)

/** 「語音辨識服務」那一列的代號（展開的是哪一列）。 */
internal const val ASR_ROW = "asr"

/** 模型清單超過這麼多個才顯示搜尋（OpenRouter 有幾百個；多數服務只有十幾個）。 */
private const val SEARCH_FROM = 12

/** 某一家雲端服務現在的狀態，寫在那一列的右邊：使用中／已設定／未設定。 */
internal fun cloudStatus(s: Settings, p: CloudProvider): String = when {
    p == s.cloudProvider && s.cloudReady(p) -> "使用中"
    p == s.cloudProvider && s.cloudKey(p).isNotBlank() -> "還沒設定完"
    s.cloudReady(p) -> "已設定"
    else -> "未設定"
}

/**
 * 設定 → 翻譯引擎的「雲端翻譯」：每一家服務一列，收著時就看得到有哪幾家、哪一家在用、選了哪個模型。
 * 各家的金鑰和模型分開保存，換來換去不會不見。[open]：展開的是哪一列（[CloudProvider.name]）。
 */
@Composable
internal fun CloudSection(s: Settings, open: String?, onToggle: (String) -> Unit) {
    SettingsGroup(
        "雲端翻譯",
        footer = "選用。本機翻不出來、或選「雲端優先」時使用；相機的「雲端精翻」也會用它。" +
            "一次用一家，各家的 API 金鑰分開保存，只存在這支手機的 App 私有空間。",
    ) {
        CloudProvider.entries.forEachIndexed { i, p ->
            if (i > 0) HorizontalDivider(Modifier.padding(horizontal = PagePadding), color = MaterialTheme.colorScheme.outlineVariant)
            key(p) {
                val status = cloudStatus(s, p)
                val id = s.cloudModelId(p)
                ExpandItem(
                    // 太長的只寫前半，一家一行；展開後有完整的說明
                    if (p.label.length <= 16) p.label else p.label.substringBefore("（"),
                    expanded = open == p.name,
                    onToggle = { onToggle(p.name) },
                    body = if (s.cloudReady(p)) p.option(id)?.label ?: id else null,
                    value = status,
                    highlight = status == "使用中",
                ) { CloudProviderSettings(s, p) }
            }
        }
    }
}

/** 一家雲端服務展開後的設定：用這一家、網址、金鑰、測試連線、模型（推薦的、自己輸入、向服務查清單）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CloudProviderSettings(s: Settings, p: CloudProvider) {
    val g = App.graph
    val context = LocalContext.current
    val messenger = LocalMessenger.current
    val scope = rememberCoroutineScope()
    var testing by remember { mutableStateOf(false) }
    var check by remember { mutableStateOf<CloudCheck?>(null) }
    var loadingModels by remember { mutableStateOf(false) }
    var modelList by remember { mutableStateOf<List<String>?>(null) }

    // 「其他模型」輸入框裡的字。不能每次都從設定推回來：打到一半剛好和推薦的某個模型同名
    // （想打 xxx-flash-preview，打到 xxx-flash 時），輸入框會被清空。
    var customModel by remember { mutableStateOf(s.cloudModelId(p).takeIf { p.option(it) == null }.orEmpty()) }

    /** 改這一家的設定。正在用的那一家還沒設定好的話，就直接改用這一家：第一次填金鑰的人不用再多按一下。 */
    fun edit(change: (Settings) -> Settings) = g.settings.update { old ->
        val next = change(old)
        if (!next.cloudReady && next.cloudReady(p)) next.copy(cloudProvider = p) else next
    }

    fun setModel(id: String) = edit { it.copy(cloudModels = if (id.isBlank()) it.cloudModels - p else it.cloudModels + (p to id.trim())) }

    fun loadModels() {
        loadingModels = true
        check = null
        scope.launch {
            try {
                val list = g.cloud.listModels(s.cloudConfig(p))
                if (list.isEmpty()) check = CloudCheck(Tone.WARNING, "沒有找到可用的模型", "${p.shortName} 沒有回傳任何模型。") else modelList = list
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                check = CloudCheck(Tone.ERROR, "載入模型清單失敗", e.message ?: e.toString())
            }
            loadingModels = false
        }
    }

    fun test() {
        testing = true
        check = null
        scope.launch {
            check = try {
                val out = g.cloud.test(s.cloudConfig(p))
                CloudCheck(Tone.SUCCESS, "連線成功", "ありがとうございます → ${g.openCC.s2twp(out)}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                CloudCheck(Tone.ERROR, "連線失敗", e.message ?: e.toString())
            }
            testing = false
        }
    }

    val keyReady = s.cloudKey(p).isNotBlank() || p.keyOptional

    HelpText(p.description, Modifier.padding(horizontal = PagePadding))
    if (p == CloudProvider.CUSTOM) {
        SettingField(
            s.cloudCustomBaseUrl,
            { v -> edit { it.copy(cloudCustomBaseUrl = v) } },
            label = "API 網址",
            supportingText = "例如 http://192.168.1.10:11434/v1",
            keyboardType = KeyboardType.Uri,
        )
    }
    SecretField(
        if (p.keyOptional) "API 金鑰（沒有可以留空）" else "${p.shortName} API 金鑰",
        s.cloudKey(p),
        { v -> edit { it.copy(cloudKeys = it.cloudKeys + (p to v)) } },
    )
    if (p.keyUrl.isNotBlank()) {
        TextButton(
            onClick = {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(p.keyUrl))) }
                    .onFailure { messenger.show("找不到可以開網頁的 App") }
            },
            // 按鈕自己左右有 12dp，往外推一點，字才會和上面的輸入框對齊
            Modifier.padding(horizontal = PagePadding - 12.dp),
        ) {
            Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("到 ${p.shortName} 網站建立 API 金鑰")
        }
    }

    Text(
        "模型",
        Modifier.padding(horizontal = PagePadding).padding(top = 8.dp),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val current = s.cloudModelId(p)
    p.models.forEach { m ->
        RadioItem(
            m.label,
            current == m.id,
            {
                customModel = ""
                setModel(m.id)
            },
            body = m.note + if (!m.vision) "・不支援照片" else "",
        )
    }
    SettingField(
        customModel,
        { v ->
            customModel = v
            setModel(v)
        },
        label = if (p.models.isEmpty()) "模型名稱" else "其他模型（輸入名稱）",
    )
    SettingsItem(
        "載入模型清單",
        body = if (keyReady) "向 ${p.shortName} 查詢現在可以用的模型" else "先填 API 金鑰",
        enabled = !loadingModels && keyReady,
        onClick = ::loadModels,
        trailing = if (loadingModels) ({ CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) }) else null,
    )

    Column(Modifier.padding(horizontal = PagePadding, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (p != s.cloudProvider) {
                Button(onClick = { g.settings.update { it.copy(cloudProvider = p) } }, enabled = s.cloudReady(p)) { Text("改用這一家") }
            }
            FilledTonalButton(onClick = ::test, enabled = s.cloudReady(p) && !testing) {
                if (testing) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (testing) "測試中…" else "測試連線")
            }
        }
        missingForCloud(s, p)?.let { HelpText(it) }
        check?.let { Banner(it.text, tone = it.tone, title = it.title) }
    }

    modelList?.takeIf { it.isNotEmpty() }?.let { list ->
        ModalBottomSheet(onDismissRequest = { modelList = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            CloudModelList(p, list, s.cloudModelId(p)) { id ->
                // 從清單選的不在推薦的幾個裡面，就寫進「其他模型」那一格
                customModel = if (p.option(id) == null) id else ""
                setModel(id)
                modelList = null
            }
        }
    }
}

/** 還缺什麼才能用（和 [Settings.cloudReady] 的條件一樣）；都齊了是 null。 */
private fun missingForCloud(s: Settings, p: CloudProvider): String? = when {
    s.cloudBaseUrl(p).isBlank() -> "先填 API 網址"
    s.cloudKey(p).isBlank() && !p.keyOptional -> "先填 API 金鑰"
    s.cloudModelId(p).isBlank() -> "先填模型名稱"
    else -> null
}

/** 向服務查到的模型清單（放在面板裡），點一個就用它。很多個的時候上面有搜尋。 */
@Composable
internal fun CloudModelList(provider: CloudProvider, models: List<String>, current: String, onPick: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val shown = remember(models, query) {
        val q = query.trim()
        if (q.isEmpty()) models else models.filter { it.contains(q, ignoreCase = true) }
    }
    LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Text(
                "${provider.shortName} 可用的模型",
                Modifier.padding(horizontal = PagePadding).padding(bottom = 8.dp),
                style = MaterialTheme.typography.titleLarge,
            )
        }
        if (models.size > SEARCH_FROM) {
            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("搜尋 ${models.size} 個模型") },
                    leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = PagePadding, vertical = 8.dp),
                )
            }
        }
        if (shown.isEmpty()) {
            item { HelpText("沒有名稱裡有「${query.trim()}」的模型", Modifier.padding(PagePadding)) }
        }
        items(shown, key = { it }) { id ->
            RadioItem(id, id == current, { onPick(id) })
        }
    }
}

/** 雲端語音辨識的狀態：關／「OpenAI・gpt-transcribe」。 */
internal fun cloudAsrStatus(s: Settings): String {
    if (!s.cloudAsrEnabled) return "關"
    val url = s.cloudAsrBaseUrl.trimEnd('/')
    return ASR_PRESETS.firstOrNull { it.baseUrl == url }?.label ?: "自訂"
}

/**
 * 設定 → 翻譯引擎的「雲端語音辨識」（選用）：收著時寫開關和用哪一家；展開後打開才顯示常用服務、網址、金鑰、模型。
 */
@Composable
internal fun CloudAsrSection(s: Settings, open: String?, onToggle: (String) -> Unit) {
    val g = App.graph
    val messenger = LocalMessenger.current
    SettingsGroup(
        "雲端語音辨識",
        footer = "選用。本機的語音辨識無法使用、或選「雲端優先」時，改用相容 OpenAI 的語音辨識 API。",
    ) {
        ExpandItem(
            "語音辨識服務",
            expanded = open == ASR_ROW,
            onToggle = { onToggle(ASR_ROW) },
            body = s.cloudAsrModel.takeIf { s.cloudAsrEnabled && it.isNotBlank() },
            value = cloudAsrStatus(s),
            highlight = s.cloudAsrEnabled,
        ) {
            SwitchItem("使用雲端語音辨識", s.cloudAsrEnabled, { v -> g.settings.update { it.copy(cloudAsrEnabled = v) } })
            if (s.cloudAsrEnabled && s.engineMode == EngineMode.LOCAL_ONLY) {
                HelpText("現在是「只用本機」，聲音不會送到雲端；改成別的才會用到這裡的服務。", Modifier.then(GroupContent))
            }
            AnimatedVisibility(s.cloudAsrEnabled) {
                Column {
                    val url = s.cloudAsrBaseUrl.trimEnd('/')
                    Column(Modifier.fillMaxWidth().then(GroupContent), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("常用服務", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        // 點一個就把網址和模型填好；網址改成別的，就沒有一個是選取的
                        ChipChoice(
                            ASR_PRESETS.map { it.baseUrl to it.label },
                            url,
                            { chosen ->
                                ASR_PRESETS.firstOrNull { it.baseUrl == chosen && chosen != url }?.let { preset ->
                                    // 這裡填的金鑰是給原本那一家的，不能跟著送到新的那一家
                                    val before = g.settings.current
                                    g.settings.update { it.copy(cloudAsrBaseUrl = preset.baseUrl, cloudAsrModel = preset.model, cloudAsrApiKey = "") }
                                    if (before.cloudAsrApiKey.isNotBlank()) {
                                        messenger.show("換成 ${preset.label}，原本的金鑰已清掉", "復原") {
                                            g.settings.update {
                                                // 換了之後又改過（例如填了新的金鑰）就不動
                                                val untouched = it.cloudAsrBaseUrl == preset.baseUrl && it.cloudAsrModel == preset.model && it.cloudAsrApiKey.isBlank()
                                                if (!untouched) it else it.copy(
                                                    cloudAsrBaseUrl = before.cloudAsrBaseUrl,
                                                    cloudAsrModel = before.cloudAsrModel,
                                                    cloudAsrApiKey = before.cloudAsrApiKey,
                                                )
                                            }
                                        }
                                    }
                                }
                            },
                        )
                        ASR_PRESETS.firstOrNull { it.baseUrl == url }?.let { HelpText("${it.label}：${it.note}") }
                    }
                    SettingField(
                        s.cloudAsrBaseUrl,
                        { v -> g.settings.update { it.copy(cloudAsrBaseUrl = v) } },
                        label = "API 網址",
                        keyboardType = KeyboardType.Uri,
                    )
                    SecretField(
                        "API 金鑰",
                        s.cloudAsrApiKey,
                        { v -> g.settings.update { it.copy(cloudAsrApiKey = v) } },
                        supportingText = "留空就用「雲端翻譯」裡同一家服務的 API 金鑰",
                    )
                    SettingField(
                        s.cloudAsrModel,
                        { v -> g.settings.update { it.copy(cloudAsrModel = v) } },
                        label = "模型名稱",
                    )
                }
            }
        }
    }
}

/**
 * 直接存進設定的單行輸入框（放在 SettingsGroup 裡，自己帶邊距）。[onChange] 拿到的是去掉頭尾空白的內容。
 *
 * 打字時以輸入框自己的內容為準：設定是存好之後才繞一圈回來的，直接拿它當輸入框的內容，打快一點會跳字、掉字。
 * 設定從別的地方改了（選了常用服務、從清單選了模型）才跟著換。
 */
@Composable
private fun SettingField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    supportingText: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    secret: Boolean = false,
) {
    val context = LocalContext.current
    val messenger = LocalMessenger.current
    var text by remember { mutableStateOf(value) }
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(value) { if (text.trim() != value) text = value }

    fun set(v: String) {
        text = v
        onChange(v.trim())
    }

    OutlinedTextField(
        value = text,
        onValueChange = ::set,
        label = { Text(label) },
        supportingText = supportingText?.let { { Text(it) } },
        singleLine = true,
        visualTransformation = if (secret && !visible) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else keyboardType, autoCorrectEnabled = false),
        trailingIcon = if (!secret) {
            null
        } else {
            {
                // 金鑰很長，幾乎都是從網頁複製過來的：空的時候給「貼上」，有內容之後換成「顯示／隱藏」
                if (text.isEmpty()) {
                    IconButton(onClick = {
                        val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                        val pasted = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty().trim()
                        if (pasted.isEmpty()) messenger.show("剪貼簿裡沒有文字") else set(pasted)
                    }) { Icon(Icons.Outlined.ContentPaste, "貼上") }
                } else {
                    IconButton(onClick = { visible = !visible }) {
                        Icon(if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, if (visible) "隱藏金鑰" else "顯示金鑰")
                    }
                }
            }
        },
        modifier = Modifier.fillMaxWidth().then(GroupContent),
    )
}

/** API 金鑰的輸入框：預設遮起來，可以顯示／隱藏；空的時候可以直接貼上。 */
@Composable
internal fun SecretField(label: String, value: String, onChange: (String) -> Unit, supportingText: String? = null) {
    SettingField(value, onChange, label, supportingText = supportingText, secret = true)
}
