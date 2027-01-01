package wtf.mahdi.glassesconnect.ui.gallery

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import wtf.mahdi.glassesconnect.MediaSync
import wtf.mahdi.glassesconnect.R
import wtf.mahdi.glassesconnect.ui.CollectMessages
import wtf.mahdi.glassesconnect.ui.LocalController
import wtf.mahdi.glassesconnect.ui.LocalNav
import wtf.mahdi.glassesconnect.ui.Permissions
import wtf.mahdi.glassesconnect.ui.Route
import wtf.mahdi.glassesconnect.ui.components.AppBar
import wtf.mahdi.glassesconnect.ui.components.ChipRow
import wtf.mahdi.glassesconnect.ui.components.IconBtn
import wtf.mahdi.glassesconnect.ui.components.Segmented
import wtf.mahdi.glassesconnect.ui.components.Tone
import wtf.mahdi.glassesconnect.ui.components.XButton
import wtf.mahdi.glassesconnect.ui.components.XIcon
import wtf.mahdi.glassesconnect.ui.components.XLink
import wtf.mahdi.glassesconnect.ui.components.XSheet
import wtf.mahdi.glassesconnect.ui.theme.Xiao
import coil3.compose.AsyncImage
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Composable
fun GalleryScreen() {
    val controller = LocalController.current
    val context = LocalContext.current
    val vm = viewModel { GalleryViewModel(controller, PhoneGallery.get(context)) }
    CollectMessages(vm)
    val st by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNav.current
    var filter by rememberSaveable { mutableIntStateOf(0) }
    var section by rememberSaveable { mutableIntStateOf(0) } // 0 photos & videos, 1 recordings, 2 remote glasses files
    var confirmClean by rememberSaveable { mutableStateOf(false) }
    var pendingDelete by rememberSaveable { mutableStateOf<String?>(null) }
    var selecting by remember { mutableStateOf(false) }
    var confirmBatch by remember { mutableStateOf(false) }
    val selectedKeys = remember { mutableStateListOf<String>() }
    val player = rememberRecordingPlayer()
    LifecycleResumeEffect(Unit) {
        vm.refresh()
        onPauseOrDispose { player.pause(); vm.closeRemoteFiles() }
    }
    LaunchedEffect(section) {
        if (section == 0) player.pause()
        if (section != 0) { selecting = false; selectedKeys.clear() } // no cross-tab selection residue
        if (section == 2) vm.openRemoteFiles() else vm.closeRemoteFiles()
    }
    val mediaPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.refresh() }
    val needsMediaPermission = remember(st.items.size, st.recordings.size) { Permissions.missing(context, Permissions.media).isNotEmpty() }
    val nothingOnPhone = if (section == 0) st.items.none { it is GalleryItem.Phone } else if (section == 1) st.recordings.isEmpty() else false

    val shown = st.items.filter { filter == 0 || (filter == 1) == !it.isVideo }
    val days = shown.groupBy { dayLabel(it.takenAt) }
    val c = Xiao.colors

    Column(Modifier.fillMaxSize()) {
        AppBar(if (selecting) "已选 ${selectedKeys.size} 项" else "图库") {
            if (selecting) {
                IconBtn(R.drawable.ic_checklist, "全选", {
                    val keys = shown.filterIsInstance<GalleryItem.Phone>().map { it.key }
                    if (keys.isNotEmpty() && selectedKeys.containsAll(keys)) selectedKeys.clear()
                    else { selectedKeys.clear(); selectedKeys.addAll(keys) }
                })
                IconBtn(R.drawable.ic_delete_sweep, "批量删除", { confirmBatch = true }, enabled = selectedKeys.isNotEmpty())
                IconBtn(R.drawable.ic_close, "取消", { selecting = false; selectedKeys.clear() })
            } else {
                IconBtn(R.drawable.ic_delete_sweep, "清理已同步", { confirmClean = true }, enabled = st.ready && !st.syncing && !st.deleting && !st.remoteBusy)
                IconBtn(R.drawable.ic_sync, "同步", vm::sync, enabled = st.ready && !st.syncing && !st.deleting && !st.remoteBusy)
            }
        }
        LazyVerticalGrid(
            GridCells.Fixed(3), Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp), verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Segmented(listOf("照片和视频", "录音", "眼镜文件"), section, { section = it })
                    if (section == 0) ChipRow(listOf("全部", "照片", "视频"), filter) { filter = it }
                    if (section != 2) when {
                        st.syncing -> Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.surface).padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(st.syncStatus.ifEmpty { "开始同步…" }, style = MaterialTheme.typography.bodyMedium)
                            LinearProgressIndicator(Modifier.fillMaxWidth(), color = c.accent, trackColor = c.surface2)
                        }
                        st.deleting -> Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.surface).padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(st.deleteStatus.ifEmpty { "开始清理…" }, style = MaterialTheme.typography.bodyMedium)
                            LinearProgressIndicator(Modifier.fillMaxWidth(), color = c.accent, trackColor = c.surface2)
                        }
                        st.pending > 0 -> Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.accentSoft).padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            XIcon(R.drawable.ic_cloud_download, tint = c.accent)
                            Column(Modifier.weight(1f)) {
                                Text("眼镜上有 ${st.pending} 个新文件", style = MaterialTheme.typography.titleSmall)
                                Text("通过 Wi‑Fi 直连下载到这台手机", style = MaterialTheme.typography.bodySmall, color = c.muted)
                            }
                            XButton("同步", vm::sync, enabled = st.ready && !st.remoteBusy)
                        }
                    }
                    if (needsMediaPermission && nothingOnPhone) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("之前同步过但没有显示？", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = c.muted)
                        XLink("允许访问媒体", { mediaPermission.launch(Permissions.media) })
                    }
                }
            }
            when (section) {
                1 -> recordings(st, player, vm::record) { rec ->
                    val send = Intent(Intent.ACTION_SEND).setType("audio/ogg")
                        .putExtra(Intent.EXTRA_STREAM, rec.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    context.startActivity(Intent.createChooser(send, null))
                }
                2 -> remoteFiles(st, vm) { f -> pendingDelete = f.identifier }
                else -> {
                    if (shown.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { EmptyGallery() }
                    days.forEach { (day, items) ->
                        item(span = { GridItemSpan(maxLineSpan) }, key = "h:$day") {
                            Row(Modifier.padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 8.dp)) {
                                Text(day, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                Text("${items.size} 项", style = MaterialTheme.typography.bodySmall, color = c.muted)
                            }
                        }
                        items(items, key = { it.key }) { item ->
                            MediaThumb(item,
                                onClick = {
                                    if (selecting && item is GalleryItem.Phone) {
                                        if (item.key in selectedKeys) selectedKeys.remove(item.key) else selectedKeys.add(item.key)
                                    } else nav.go(Route.Viewer(item.key))
                                },
                                onLongClick = if (item is GalleryItem.Phone) { {
                                    selecting = true
                                    if (item.key in selectedKeys) selectedKeys.remove(item.key) else selectedKeys.add(item.key)
                                } } else null,
                                selected = selecting && item.key in selectedKeys,
                            )
                        }
                    }
                }
            }
        }
    }
    if (confirmClean) XSheet({ confirmClean = false }, "删除眼镜上已同步的文件？") {
        Text("将删除眼镜里所有已保存到这台手机的图片、视频和录音，不可恢复。", style = MaterialTheme.typography.bodyMedium, color = c.muted)
        XButton("删除眼镜文件", { vm.cleanGlasses(); confirmClean = false }, Modifier.fillMaxWidth(), tone = Tone.Stop, big = true)
    }
    pendingDelete?.let { id ->
        val f = st.remote.firstOrNull { it.identifier == id }
        if (f == null) pendingDelete = null else XSheet({ pendingDelete = null }, "删除眼镜端文件？") {
            Text(
                "「${f.name}」将从眼镜直接删除，不可恢复${if (f.plain) "" else "（多帧/伴生文件整组删除）"}；此操作不会先保存到手机。",
                style = MaterialTheme.typography.bodyMedium, color = c.muted,
            )
            XButton("删除", { vm.deleteRemote(f); pendingDelete = null }, Modifier.fillMaxWidth(), tone = Tone.Stop, big = true)
        }
    }
    if (confirmBatch) XSheet({ confirmBatch = false }, "删除选中的 ${selectedKeys.size} 项？") {
        Text("两个删除均不可恢复：仅本地＝手机相册副本；眼镜端＝直接删除眼镜上的原文件（按文件名匹配）。", style = MaterialTheme.typography.bodyMedium, color = c.muted)
        XButton("仅删除本地文件", {
            val uris = selectedKeys.mapNotNull { k -> (st.items.firstOrNull { it.key == k } as? GalleryItem.Phone)?.uri }
            confirmBatch = false
            vm.deletePhone(uris)
            selecting = false; selectedKeys.clear()
        }, Modifier.fillMaxWidth(), tone = Tone.Stop, big = true)
        XButton("删除眼镜端文件", {
            val names = selectedKeys.mapNotNull { k -> (st.items.firstOrNull { it.key == k } as? GalleryItem.Phone)?.name }
            confirmBatch = false
            vm.deleteGlassesFor(names)
            selecting = false; selectedKeys.clear()
        }, Modifier.fillMaxWidth(), tone = Tone.Stop, big = true)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            XLink("全部删除", {
                val uris = selectedKeys.mapNotNull { k -> (st.items.firstOrNull { it.key == k } as? GalleryItem.Phone)?.uri }
                val names = selectedKeys.mapNotNull { k -> (st.items.firstOrNull { it.key == k } as? GalleryItem.Phone)?.name }
                confirmBatch = false
                vm.deletePhone(uris)
                vm.deleteGlassesFor(names)
                selecting = false; selectedKeys.clear()
            })
        }
    }
}

/** 眼镜文件：held Wi‑Fi Direct listing of every glasses media entry, one confirmed delete per row. */
private fun LazyGridScope.remoteFiles(st: GalleryState, vm: GalleryViewModel, onAskDelete: (MediaSync.RemoteFile) -> Unit) {
    item(span = { GridItemSpan(maxLineSpan) }) {
        val c = Xiao.colors
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("眼镜端全部文件", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                XButton("刷新", vm::openRemoteFiles, enabled = st.ready && !st.remoteBusy && !st.syncing && !st.deleting)
            }
            Text(st.remoteState.ifEmpty { "未连接：点「刷新」建立 Wi‑Fi 直连并列出眼镜上的全部照片、视频和录音" },
                style = MaterialTheme.typography.bodySmall, color = c.muted)
        }
    }
    if (st.remote.isNotEmpty()) {
        items(st.remote, key = { "r:${it.identifier}|${it.url}|${it.fileAdded}" }, span = { GridItemSpan(maxLineSpan) }) { f ->
            val c = Xiao.colors
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp).clip(RoundedCornerShape(14.dp))
                    .background(c.surface).padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(Modifier.size(56.dp).clip(RoundedCornerShape(10.dp)).background(c.surface2), contentAlignment = Alignment.Center) {
                    val thumb = st.thumbs[f.identifier]?.let(::File)
                    if (thumb != null) AsyncImage(thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    else XIcon(
                        when {
                            f.mimeType.startsWith("video") -> R.drawable.ic_videocam
                            f.mimeType.startsWith("audio") -> R.drawable.ic_graphic_eq
                            else -> R.drawable.ic_photo_library
                        },
                        Modifier.size(24.dp), tint = c.muted,
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(f.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(remoteSubtitle(f), style = MaterialTheme.typography.bodySmall, color = c.muted)
                }
                IconBtn(R.drawable.ic_delete_sweep, "删除", { onAskDelete(f) }, enabled = !st.remoteBusy)
            }
        }
    } else if (st.remoteState.startsWith("已连接")) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text("眼镜上没有媒体文件", Modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 32.dp),
                style = MaterialTheme.typography.bodyMedium, color = Xiao.colors.muted, textAlign = TextAlign.Center)
        }
    }
}

private fun remoteSubtitle(f: MediaSync.RemoteFile): String {
    val type = when {
        f.mimeType.startsWith("video") -> "视频"
        f.mimeType.startsWith("audio") -> "录音"
        f.mimeType.startsWith("image") && f.mimeType.endsWith("/folder") -> "照片（多帧）"
        f.mimeType.startsWith("image") -> "照片"
        else -> f.mimeType.ifEmpty { "文件" }
    }
    val size = if (f.size > 0) " · " + "%.1f".format(f.size / 1_000_000f) + " MB" else ""
    val date = if (f.fileAdded > 0) {
        val ms = if (f.fileAdded > 1_000_000_000_000L) f.fileAdded else f.fileAdded * 1000
        " · " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
    } else ""
    return type + size + date
}

@Composable
private fun EmptyGallery() {
    val c = Xiao.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 56.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(22.dp)).background(c.surface2), contentAlignment = Alignment.Center) {
            XIcon(R.drawable.ic_photo_library, tint = c.muted, size = 30.dp)
        }
        Text("还没有照片", style = MaterialTheme.typography.titleMedium)
        Text("用眼镜拍张照片，然后点“同步”复制到这台手机。", style = MaterialTheme.typography.bodyMedium,
            color = c.muted, textAlign = TextAlign.Center)
    }
}

internal fun dayLabel(millis: Long): String {
    val day = Calendar.getInstance().apply { timeInMillis = millis }
    val today = Calendar.getInstance()
    fun same(a: Calendar, b: Calendar) = a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
    return when {
        same(day, today) -> "今天"
        same(day, (today.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }) -> "昨天"
        day.get(Calendar.YEAR) == today.get(Calendar.YEAR) -> SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date(millis))
        else -> SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(millis))
    }
}
