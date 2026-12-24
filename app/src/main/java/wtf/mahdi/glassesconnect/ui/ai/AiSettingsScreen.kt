package wtf.mahdi.glassesconnect.ui.ai

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import wtf.mahdi.glassesconnect.BuildConfig
import wtf.mahdi.glassesconnect.GlassesController
import wtf.mahdi.glassesconnect.R
import wtf.mahdi.glassesconnect.ai.AiSettings
import wtf.mahdi.glassesconnect.ui.CollectMessages
import wtf.mahdi.glassesconnect.ui.ControllerViewModel
import wtf.mahdi.glassesconnect.ui.LocalController
import wtf.mahdi.glassesconnect.ui.LocalNav
import wtf.mahdi.glassesconnect.ui.components.AppBar
import wtf.mahdi.glassesconnect.ui.components.ListGroup
import wtf.mahdi.glassesconnect.ui.components.ListRow
import wtf.mahdi.glassesconnect.ui.components.SectionLabel
import wtf.mahdi.glassesconnect.ui.components.Tone
import wtf.mahdi.glassesconnect.ui.components.XButton
import wtf.mahdi.glassesconnect.ui.components.XIcon
import wtf.mahdi.glassesconnect.ui.components.XSheet
import wtf.mahdi.glassesconnect.ui.components.XTextField
import wtf.mahdi.glassesconnect.ui.theme.Xiao

class AiSettingsViewModel(c: GlassesController) : ControllerViewModel(c) {
    val settings: StateFlow<AiSettings> = derive { it.aiSettings }
    val turns: StateFlow<Int> = c.aiHistory.turns.map { it.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), c.aiHistory.turns.value.size)

    fun save(s: AiSettings) { c.setAiSettings(s); message("已保存，下次唤醒时生效") }
    fun clearHistory() { c.aiHistory.clear(); message("历史记录已清空") }
}

@Composable
fun AiSettingsScreen() {
    val controller = LocalController.current
    val vm = viewModel { AiSettingsViewModel(controller) }
    CollectMessages(vm)
    val saved by vm.settings.collectAsStateWithLifecycle()
    val turns by vm.turns.collectAsStateWithLifecycle()
    val nav = LocalNav.current
    val c = Xiao.colors

    var key by rememberSaveable { mutableStateOf(saved.key) }
    var live by rememberSaveable { mutableStateOf(saved.liveModel) }
    var vision by rememberSaveable { mutableStateOf(saved.visionModel) }
    var voice by rememberSaveable { mutableStateOf(saved.voice) }
    var language by rememberSaveable { mutableStateOf(saved.language) }
    var instructions by rememberSaveable { mutableStateOf(saved.instructions) }
    var pickVoice by rememberSaveable { mutableStateOf(false) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    val draft = AiSettings(key, live, vision, voice, language, instructions)

    Column(Modifier.fillMaxSize()) {
        AppBar("Gemini 设置", onBack = nav::back)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).imePadding().padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionLabel("账号")
            XTextField(key, { key = it }, "API 密钥", mono = true, password = true)
            Text("来自 aistudio.google.com。仅保存在这台手机上，只会发送给 Google。",
                Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.bodySmall, color = c.muted)

            SectionLabel("模型")
            XTextField(live, { live = it }, "Live 模型（语音）", mono = true, placeholder = BuildConfig.GEMINI_MODEL)
            XTextField(vision, { vision = it }, "拍照模型", mono = true, placeholder = BuildConfig.GEMINI_VISION_MODEL)
            Text("留空使用默认值。拍照模型负责回答眼镜相机看到的内容。",
                Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.bodySmall, color = c.muted)

            SectionLabel("回答")
            ListGroup {
                row { ListRow("语音", null, R.drawable.ic_record_voice_over, value = voice.ifBlank { "默认" }, onClick = { pickVoice = true }) }
            }
            XTextField(language, { language = it }, "回答语言", placeholder = "与提问语言相同")
            XTextField(instructions, { instructions = it }, "自定义指令", minLines = 4,
                placeholder = "例如：回答保持一句话。我是素食者。")
            Text("会追加到内置指令之后，内置指令负责相机工具调用。",
                Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.bodySmall, color = c.muted)

            XButton("保存", { vm.save(draft) }, Modifier.fillMaxWidth().padding(top = 4.dp), enabled = draft != saved, big = true)

            SectionLabel("历史记录")
            ListGroup {
                row { ListRow("清空历史记录", "本机已保存 $turns / ${wtf.mahdi.glassesconnect.ai.AiHistory.MAX} 轮对话",
                    R.drawable.ic_delete_sweep, enabled = turns > 0, onClick = { confirmClear = true }) }
            }
        }
    }
    if (pickVoice) VoiceSheet(voice, onPick = { voice = it; pickVoice = false }, onDismiss = { pickVoice = false })
    if (confirmClear) XSheet({ confirmClear = false }, "清空历史记录？") {
        Text("将删除本机上的全部 $turns 轮对话及其照片。", style = MaterialTheme.typography.bodyMedium, color = c.muted)
        XButton("清空历史记录", { vm.clearHistory(); confirmClear = false }, Modifier.fillMaxWidth(), tone = Tone.Stop, big = true)
    }
}

@Composable
private fun VoiceSheet(selected: String, onPick: (String) -> Unit, onDismiss: () -> Unit) = XSheet(onDismiss, "语音") {
    val c = Xiao.colors
    LazyColumn(Modifier.heightIn(max = 480.dp)) {
        items(listOf("") + AiSettings.VOICES) { v ->
            val on = v == selected
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role = Role.RadioButton) { onPick(v) }.padding(vertical = 12.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                XIcon(if (on) R.drawable.ic_radio_button_checked_fill else R.drawable.ic_radio_button_unchecked, tint = if (on) c.accent else c.muted)
                Text(v.ifBlank { "默认" }, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}
