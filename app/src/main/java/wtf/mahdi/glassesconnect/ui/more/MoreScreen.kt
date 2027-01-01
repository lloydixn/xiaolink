package wtf.mahdi.glassesconnect.ui.more

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.StateFlow
import wtf.mahdi.glassesconnect.BuildConfig
import wtf.mahdi.glassesconnect.CropSpec
import wtf.mahdi.glassesconnect.ui.gallery.CropSheet
import wtf.mahdi.glassesconnect.GlassesController
import wtf.mahdi.glassesconnect.R
import wtf.mahdi.glassesconnect.ui.CollectMessages
import wtf.mahdi.glassesconnect.ui.ControllerViewModel
import wtf.mahdi.glassesconnect.ui.LocalController
import wtf.mahdi.glassesconnect.ui.LocalNav
import wtf.mahdi.glassesconnect.ui.Route
import wtf.mahdi.glassesconnect.ui.components.AppBar
import wtf.mahdi.glassesconnect.ui.components.ListGroup
import wtf.mahdi.glassesconnect.ui.components.ListRow
import wtf.mahdi.glassesconnect.ui.components.SectionLabel
import wtf.mahdi.glassesconnect.ui.theme.Xiao

data class MoreState(val ready: Boolean, val connecting: Boolean, val state: String, val signedIn: Boolean, val user: String,
                     val hasKey: Boolean, val logLines: Int, val hasToken: Boolean, val cropOnSync: CropSpec?,
                     val deleteAfterSync: Boolean)

class MoreViewModel(c: GlassesController) : ControllerViewModel(c) {
    val state: StateFlow<MoreState> = derive {
        MoreState(it.ready, it.connecting, it.state, it.cloud.signedIn, it.cloud.user, it.aiSettings.key.isNotBlank(), it.log.size, it.token.isNotBlank(), it.cropOnSync, it.deleteAfterSync)
    }
    fun setCropOnSync(spec: CropSpec?) {
        c.setCropOnSync(spec)
        message(if (spec == null) "同步时裁剪已关闭" else "新同步的媒体会保存一份 ${spec.label} 副本")
    }
    fun toggleDeleteAfterSync() {
        val on = !c.ui.value.deleteAfterSync
        c.setDeleteAfterSync(on)
        message(if (on) "同步成功后会删除眼镜端原文件（不可恢复）" else "同步后删除已关闭")
    }
    fun toggleConnection() = if (state.value.ready || state.value.connecting) { c.disconnect(); message("已断开连接") } else c.connect()
}

@Composable
fun MoreScreen() {
    val controller = LocalController.current
    val vm = viewModel { MoreViewModel(controller) }
    CollectMessages(vm)
    val st by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNav.current
    var cropSheet by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        AppBar("更多")
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionLabel("眼镜")
            ListGroup {
                row { ListRow("眼镜设置", "相机、AI、音频、指示灯", R.drawable.ic_tune, onClick = { nav.go(Route.Settings) }) }
                row { ListRow("直播推流", "RTMP 推流、手机预览、Wi‑Fi", R.drawable.ic_sensors, onClick = { nav.go(Route.Stream) }) }
            }
            SectionLabel("应用")
            ListGroup {
                row {
                    ListRow("连接", if (st.signedIn) "小米账号 ${st.user}" else if (st.hasToken) "密钥已保存" else "未设置",
                        R.drawable.ic_link, onClick = { nav.go(Route.Onboarding()) })
                }
                row {
                    ListRow(if (st.ready || st.connecting) "断开连接" else "连接", st.state, R.drawable.ic_bluetooth,
                        enabled = st.hasToken, onClick = vm::toggleConnection, trailing = {})
                }
                row {
                    ListRow("同步时裁剪", "为新同步的照片和视频保存裁剪副本", R.drawable.ic_crop,
                        value = st.cropOnSync?.label ?: "关闭", onClick = { cropSheet = true })
                }
                row {
                    ListRow("同步后删除眼镜文件", "同步成功即删除眼镜端原文件，不可恢复", R.drawable.ic_delete_sweep,
                        value = if (st.deleteAfterSync) "开启" else "关闭", onClick = vm::toggleDeleteAfterSync)
                }
                row { ListRow("Gemini", if (st.hasKey) "密钥、模型、语音、指令" else "未设置 API 密钥", R.drawable.ic_auto_awesome, onClick = { nav.go(Route.AiSettings) }) }
            }
            SectionLabel("开发者")
            ListGroup {
                row { ListRow("日志", "${st.logLines} 行 · 复制或清空", R.drawable.ic_receipt_long, onClick = { nav.go(Route.Developer(0)) }) }
                row { ListRow("命令", "原始协议命令", R.drawable.ic_terminal, onClick = { nav.go(Route.Developer(1)) }) }
                row { ListRow("路线图", "已完成、未测试和待办事项", R.drawable.ic_checklist, onClick = { nav.go(Route.Developer(2)) }) }
            }
            Text("XiaoLink ${BuildConfig.VERSION_NAME} · GPL-3.0", Modifier.fillMaxWidth().padding(top = 8.dp),
                style = MaterialTheme.typography.bodySmall, color = Xiao.colors.muted, textAlign = TextAlign.Center)
        }
    }
    if (cropSheet) CropSheet(
        "同步时裁剪", initial = st.cropOnSync, action = "保存",
        onApply = { vm.setCropOnSync(it); cropSheet = false }, onDismiss = { cropSheet = false },
        note = "眼镜相机没有变焦设置。每次同步后在手机上裁剪，并保留原文件。",
        toggle = "裁剪新同步的媒体",
    )
}
