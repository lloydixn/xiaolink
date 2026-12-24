package wtf.mahdi.glassesconnect.ui.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import wtf.mahdi.glassesconnect.R
import wtf.mahdi.glassesconnect.ai.TranslateState
import wtf.mahdi.glassesconnect.ui.components.ListRow
import wtf.mahdi.glassesconnect.ui.components.Tone
import wtf.mahdi.glassesconnect.ui.components.XButton
import wtf.mahdi.glassesconnect.ui.components.XCard
import wtf.mahdi.glassesconnect.ui.components.XIcon
import wtf.mahdi.glassesconnect.ui.components.XSheet
import wtf.mahdi.glassesconnect.ui.theme.Xiao

data class TranslateUi(val state: TranslateState, val target: String, val connected: Boolean, val hasKey: Boolean)

private val LANGUAGES = listOf(
    "英语", "丹麦语", "波斯语", "德语", "法语", "西班牙语", "意大利语", "葡萄牙语", "荷兰语", "瑞典语",
    "挪威语", "阿拉伯语", "土耳其语", "俄语", "乌克兰语", "波兰语", "中文", "日语", "韩语", "印地语",
)

/** Live translation: glasses mic → Gemini interpreter → translation in the glasses speakers. */
@Composable
fun TranslateCard(ui: TranslateUi, onStart: () -> Unit, onStop: () -> Unit, onTarget: (String) -> Unit) {
    val c = Xiao.colors
    val st = ui.state
    var pick by rememberSaveable { mutableStateOf(false) }
    val (title, hint) = when (st.phase) {
        TranslateState.Phase.Starting -> "正在启动" to "正在打开眼镜麦克风和 Gemini"
        TranslateState.Phase.Running -> "翻译中" to "眼镜附近的人声会以${st.target}通过眼镜扬声器播放"
        TranslateState.Phase.Reconnecting -> "重新连接中" to "Gemini 连接中断，正在重连"
        TranslateState.Phase.Idle -> "实时翻译" to when {
            !ui.hasKey -> "请先在设置中添加 Gemini API 密钥。"
            !ui.connected -> "连接眼镜后即可开始。"
            else -> "把周围人说的话翻译成${ui.target}并播放。"
        }
    }
    XCard(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            XIcon(if (st.active) R.drawable.ic_mic_fill else R.drawable.ic_mic, tint = if (st.active) c.accent else c.muted)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(hint, style = MaterialTheme.typography.bodySmall, color = c.muted)
            }
            if (st.active) XButton("停止", onStop, icon = R.drawable.ic_stop_fill, tone = Tone.Stop)
            else XButton("开始", onStart, enabled = ui.connected && ui.hasKey)
        }
        ListRow("翻译为", value = ui.target, enabled = !st.active, onClick = { pick = true })
        st.error?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = c.rec) }
        val lines = (st.lines + listOfNotNull(st.current)).takeLast(8)
        if (lines.isNotEmpty()) Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            lines.forEach { line ->
                if (line.heard.isNotEmpty()) Text(line.heard, style = MaterialTheme.typography.bodySmall, color = c.muted)
                if (line.translation.isNotEmpty()) Text(line.translation,
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surface2).padding(horizontal = 12.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    if (pick) LanguageSheet(ui.target, onPick = { onTarget(it); pick = false }, onDismiss = { pick = false })
}

@Composable
private fun LanguageSheet(selected: String, onPick: (String) -> Unit, onDismiss: () -> Unit) = XSheet(onDismiss, "翻译为") {
    val c = Xiao.colors
    val options = if (selected in LANGUAGES || selected.isBlank()) LANGUAGES else listOf(selected) + LANGUAGES
    LazyColumn(Modifier.heightIn(max = 480.dp)) {
        items(options) { lang ->
            val on = lang == selected
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role = Role.RadioButton) { onPick(lang) }.padding(vertical = 12.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                XIcon(if (on) R.drawable.ic_radio_button_checked_fill else R.drawable.ic_radio_button_unchecked, tint = if (on) c.accent else c.muted)
                Text(lang, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}
