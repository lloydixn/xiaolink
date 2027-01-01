package wtf.mahdi.glassesconnect

import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import wtf.mahdi.glassesconnect.bluetooth.SppLink
import wtf.mahdi.glassesconnect.ai.AiAssistant
import wtf.mahdi.glassesconnect.cloud.XiaomiCloud
import wtf.mahdi.glassesconnect.protocol.GlassesCommands
import wtf.mahdi.glassesconnect.protocol.GlassesEvents
import wtf.mahdi.glassesconnect.protocol.GlassesSettings
import wtf.mahdi.glassesconnect.protocol.MassFileReceiver
import wtf.mahdi.glassesconnect.protocol.Proto
import wtf.mahdi.glassesconnect.protocol.WearSession
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PairedDevice(val address: String, val name: String)

data class UiState(
    val paired: List<PairedDevice> = emptyList(),
    val address: String = "",
    val token: String = "",
    /** Gemini assistant settings; key default: gemini.apiKey from local.properties (dev builds). */
    val aiSettings: wtf.mahdi.glassesconnect.ai.AiSettings = wtf.mahdi.glassesconnect.ai.AiSettings(),
    val state: String = "已断开连接",
    val ready: Boolean = false,
    val connecting: Boolean = false,
    val battery: Int? = null,
    val lastResponse: String = "",
    val media: List<GlassesEvents.MediaFile> = emptyList(),
    /** Files the glasses reported since the last successful gallery sync (the "new" badge). Saved in prefs. */
    val pending: List<GlassesEvents.MediaFile> = emptyList(),
    /** Phone time when the camera status turned to video recording (5); null when not recording. */
    val recordingSince: Long? = null,
    /** Phone time when the glasses audio recorder started (RecordStatus 0, e.g. two-finger hold); null when idle. */
    val audioSince: Long? = null,
    val events: List<String> = emptyList(),
    val cameraStatus: Long? = null,
    val thumbs: Map<String, String> = emptyMap(),
    val downloading: String? = null,
    val thumbQueue: Int = 0,
    val syncing: Boolean = false,
    val syncStatus: String = "",
    /** Centre crop saved as a copy of each newly synced photo/video; null = off (default). */
    val cropOnSync: CropSpec? = null,
    /** Manual crop (viewer) in progress. */
    val cropping: Boolean = false,
    val cropStatus: String = "",
    /** Delete each successfully synced entry from the glasses (official "download then delete"); default off. */
    val deleteAfterSync: Boolean = false,
    /** Glasses-side cleanup (delete entries already saved on this phone) in progress. */
    val deleting: Boolean = false,
    val deleteStatus: String = "",
    /** Remote glasses file browser (任意单文件删除): held listing + connection status. */
    val remote: List<MediaSync.RemoteFile> = emptyList(),
    val remoteState: String = "",
    /** One user-directed remote deletion in flight. */
    val remoteBusy: Boolean = false,
    val log: List<String> = emptyList(),
    val aiState: String = "Idle",
    val translate: wtf.mahdi.glassesconnect.ai.TranslateState = wtf.mahdi.glassesconnect.ai.TranslateState(),
    val videoChat: wtf.mahdi.glassesconnect.ai.VideoChatState = wtf.mahdi.glassesconnect.ai.VideoChatState(),
    /** SystemSetting bytes as read from the glasses plus local edits. */
    val settings: ByteArray? = null,
    /** Group fields with unsent edits. */
    val settingsDirty: Set<Int> = emptySet(),
    val cloud: CloudState = CloudState(),
    val bind: BindState = BindState(),
    val stream: StreamState = StreamState(),
)

/** Live stream (RTMP pushed by the glasses over their own Wi-Fi). Device-verified 2026-10-16. */
data class StreamState(
    val ssid: String = "",
    val password: String = "",
    val url: String = "",
    /** 1 480p, 2 720p, 3 1080p. */
    val resolution: Int = 2,
    val fps: Int = 30,
    /** 1 auto, 2 frame rate first, 3 quality first. */
    val mode: Int = 1,
    val wifi: String = "",
    val modes: String = "",
    val status: String = "",
    val preview: wtf.mahdi.glassesconnect.stream.PreviewState = wtf.mahdi.glassesconnect.stream.PreviewState(),
    /** Phone IPv4 addresses (interface to address) for the receiver URL. */
    val phoneIps: List<Pair<String, String>> = emptyList(),
)

/** Fresh bind progress. [oob] is the pairing code when the glasses use oobMode 1. */
data class BindState(val running: Boolean = false, val status: String = "", val oob: String? = null)

/** Xiaomi cloud key fetch. [needsCode] is non-null while 2FA waits for a code. */
data class CloudState(
    val user: String = "",
    val busy: Boolean = false,
    val status: String = "",
    val needsCode: XiaomiCloud.LoginResult.NeedsCode? = null,
    val codeSent: Boolean = false,
    val devices: List<XiaomiCloud.Device> = emptyList(),
    val signedIn: Boolean = false,
)

/**
 * App-wide owner of the glasses session, UI state and features. Lives as long as the process;
 * [GlassesService] keeps the process alive while [keepConnected] is set, so the session and the
 * AI assistant work with the app in the background or the screen off.
 */
@SuppressLint("MissingPermission")
class GlassesController private constructor(private val app: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val logFile = app.getExternalFilesDir(null)?.let { java.io.File(it, "log.txt") }
    private val prefs = app.getSharedPreferences("glasses", Context.MODE_PRIVATE)
    private val _ui = MutableStateFlow(UiState(
        address = prefs.getString("address", "").orEmpty(),
        token = prefs.getString("token", "").orEmpty(),
        aiSettings = wtf.mahdi.glassesconnect.ai.AiSettings.load(prefs),
        cloud = CloudState(user = prefs.getString("cloud_user", "").orEmpty()),
        pending = loadPending(prefs),
        cropOnSync = CropSpec.decode(prefs.getString("crop_on_sync", null)),
        deleteAfterSync = prefs.getBoolean("delete_after_sync", false),
        stream = StreamState(
            ssid = prefs.getString("stream_ssid", "").orEmpty(),
            password = prefs.getString("stream_password", "").orEmpty(),
            url = prefs.getString("stream_url", "").orEmpty(),
            resolution = prefs.getInt("stream_resolution", 2),
            fps = prefs.getInt("stream_fps", 30),
            mode = prefs.getInt("stream_mode", 1),
        ),
    ))
    private val cloud = XiaomiCloud(prefs)
    @Volatile private var cloudAuth: XiaomiCloud.Auth? = null
    @Volatile private var binder: wtf.mahdi.glassesconnect.cloud.GlassesBinder? = null
    val ui: StateFlow<UiState> = _ui.asStateFlow()
    var autoThumbnails = true
    init {
        GlassesCommands.misDid = prefs.getString("mis_did", "").orEmpty()
        _ui.update { s -> s.copy(thumbs = thumbDir.listFiles().orEmpty().associate { it.name to it.absolutePath }) }
    }
    private var link: SppLink? = null
    private var session: WearSession? = null
    private val time = SimpleDateFormat("HH:mm:ss", Locale.US)
    /** Gemini conversations for the Gemini tab (files/ai-history.json). */
    val aiHistory = wtf.mahdi.glassesconnect.ai.AiHistory(java.io.File(app.filesDir, "ai-history.json"))
    private val preview = wtf.mahdi.glassesconnect.stream.LivePreview(::log) { st -> _ui.update { it.copy(stream = it.stream.copy(preview = st)) } }
    private val ai = AiAssistant({ _ui.value.aiSettings },
        sendToGlasses = { packet -> session?.send(packet) },
        log = ::log,
        onState = { st -> _ui.update { it.copy(aiState = st) }; updateWakeLock() },
        onTurn = aiHistory::add)
    private val translator: wtf.mahdi.glassesconnect.ai.LiveTranslator = wtf.mahdi.glassesconnect.ai.LiveTranslator({ _ui.value.aiSettings },
        sendToGlasses = { packet -> session?.let { it.send(packet); true } ?: false },
        log = ::log,
        onState = { st -> _ui.update { it.copy(translate = st) }; updateWakeLock() },
        beforeStart = { ai.stop(); videoChat.stop() })
    private val videoChat: wtf.mahdi.glassesconnect.ai.LiveVideoChat = wtf.mahdi.glassesconnect.ai.LiveVideoChat({ _ui.value.aiSettings },
        preview = preview,
        audioManager = app.getSystemService(android.media.AudioManager::class.java),
        sendToGlasses = { packet -> session?.let { it.send(packet); true } ?: false },
        log = ::log,
        onState = { st -> _ui.update { it.copy(videoChat = st) }; updateWakeLock() },
        beforeStart = { ai.stop(); translator.stop() })

    private val wakeLock = app.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GlassesConnect:ai").apply { setReferenceCounted(false) }

    /**
     * Keeps the CPU on during an AI turn, live video chat, or live translation (screen off): decode, WebSocket, playback.
     * Translation can run for hours (glasses limit 6 h), video chat gets 60 min, single AI turn 10 min.
     */
    private fun updateWakeLock() {
        val s = _ui.value
        when {
            s.translate.active -> wakeLock.acquire(6 * 60 * 60_000L)
            s.videoChat.active -> wakeLock.acquire(60 * 60_000L)
            s.aiState != "Idle" -> wakeLock.acquire(10 * 60_000L)
            wakeLock.isHeld -> wakeLock.release()
        }
    }

    /** Ends the current AI turn (Stop on the Gemini tab). */
    fun stopAi() = ai.stop()

    /** Live translation (Gemini tab). Uses the glasses AI Interpreter mic; stops an AI turn first. */
    fun startTranslation() = translator.start()
    fun stopTranslation() = translator.stop()
    /** Saves the translation target language; applies from the next start. */
    fun setTranslateTarget(value: String) = setAiSettings(_ui.value.aiSettings.copy(translateTarget = value.trim()))

    /** Live multimodal video chat (Gemini tab → Live video chat). */
    fun startVideoChat(ip: String? = null) {
        val chosen = ip?.takeIf { it.isNotBlank() }
            ?: _ui.value.stream.phoneIps.firstOrNull()?.second
            ?: wtf.mahdi.glassesconnect.stream.LivePreview.addresses().firstOrNull()?.second.orEmpty()
        videoChat.start(chosen)
    }
    fun stopVideoChat() = videoChat.stop()
    fun sendVideoChatText(text: String) = videoChat.sendText(text)
    fun toggleVideoChatMute() = videoChat.toggleMute()
    fun toggleVideoChatEchoGate() = videoChat.toggleEchoGate()
    fun setVideoChatOutput(output: wtf.mahdi.glassesconnect.ai.PcmPlayer.Output) = videoChat.setOutput(output)

    fun log(line: String) {
        android.util.Log.i("GlassesConnect", line)
        // Debug aid: adb pull /sdcard/Android/data/wtf.mahdi.glassesconnect/files/log.txt
        runCatching { logFile?.appendText("${time.format(Date())} $line\n") }
        _ui.update { it.copy(log = (it.log + "${time.format(Date())} $line").takeLast(300)) }
    }

    fun clearLog() { _ui.update { it.copy(log = emptyList()) }; runCatching { logFile?.writeText("") } }

    fun refreshPaired() {
        val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter
        val devices = runCatching { adapter?.bondedDevices.orEmpty().map { PairedDevice(it.address, it.name ?: it.address) } }
            .getOrElse { log("Cannot list paired devices: ${it.message}"); emptyList() }
        _ui.update { it.copy(paired = devices.sortedBy { d -> d.name }) }
    }

    fun setAddress(value: String) { _ui.update { it.copy(address = value.trim().uppercase()) }; prefs.edit().putString("address", _ui.value.address).apply() }
    /** Saves Gemini settings; an open Gemini session closes so the next wake-up uses them. */
    fun setAiSettings(value: wtf.mahdi.glassesconnect.ai.AiSettings) {
        val clean = value.copy(key = value.key.trim(), liveModel = value.liveModel.trim(), visionModel = value.visionModel.trim(),
            language = value.language.trim(), instructions = value.instructions.trim(), translateTarget = value.translateTarget.trim())
        _ui.update { it.copy(aiSettings = clean) }
        clean.save(prefs)
        ai.resetSession()
    }
    fun setToken(value: String) { _ui.update { it.copy(token = value.trim()) }; prefs.edit().putString("token", _ui.value.token).apply() }

    private fun cloudUpdate(f: (CloudState) -> CloudState) = _ui.update { it.copy(cloud = f(it.cloud)) }

    /** Runs a blocking cloud call on IO; errors go to the cloud status line and the log. */
    private fun cloudCall(label: String, block: () -> Unit) {
        cloudUpdate { it.copy(busy = true, status = label) }
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching(block).onFailure { e ->
                log("Cloud: ${e.message}")
                cloudUpdate { it.copy(status = "错误：${e.message}") }
            }
            cloudUpdate { it.copy(busy = false) }
        }
    }

    /** Signs in (saved session first, then [user]/[password]) and lists bound glasses. */
    fun cloudLogin(user: String, password: String) {
        prefs.edit().putString("cloud_user", user.trim()).apply()
        cloudUpdate { it.copy(user = user.trim(), needsCode = null, codeSent = false, devices = emptyList()) }
        cloudCall("正在登录…") {
            when (val r = cloud.login(user.trim(), password)) {
                is XiaomiCloud.LoginResult.Done -> cloudDevices(r.auth)
                is XiaomiCloud.LoginResult.NeedsCode -> cloudUpdate { it.copy(needsCode = r, status = "需要验证：请发送验证码") }
            }
        }
    }

    fun cloudSendCode(email: Boolean) = cloudCall("正在发送验证码…") {
        cloud.sendCode(email)
        cloudUpdate { it.copy(codeSent = true, status = "验证码已通过${if (email) "邮箱" else "短信"}发送") }
    }

    fun cloudVerify(email: Boolean, code: String) = cloudCall("正在验证…") {
        val auth = cloud.verifyCode(email, code)
        cloudUpdate { it.copy(needsCode = null, codeSent = false) }
        cloudDevices(auth)
    }

    fun cloudLogout() { cloud.logout(); cloudAuth = null; cloudUpdate { CloudState(user = it.user, status = "已退出登录") } }

    private fun cloudDevices(auth: XiaomiCloud.Auth) {
        cloudAuth = auth
        cloudUpdate { it.copy(signedIn = true) }
        cloudUpdate { it.copy(status = "已登录为 ${auth.userId}，正在加载设备…") }
        val devices = cloud.devices(auth)
        log("Cloud: ${devices.size} device(s): " + devices.joinToString { "${it.model} ${it.mac}" })
        cloudUpdate { it.copy(devices = devices, status = "已登录为 ${auth.userId}。" +
            if (devices.isEmpty()) "该账号下没有已绑定的眼镜（请使用下方“配对新的眼镜”）。" else "点按设备以使用其密钥。") }
    }

    /** Uses a cloud device's key and MAC for the next connect. */
    fun useCloudDevice(device: XiaomiCloud.Device) {
        setToken(device.encryptKey)
        if (device.mac.isNotBlank()) setAddress(device.mac)
        log("Using encrypt_key of ${device.name.ifEmpty { device.model }} (${device.mac})")
    }

    /** User connect: keeps the session up in the background (foreground service + auto-reconnect). */
    fun connect() {
        setKeepConnected(true)
        GlassesService.start(app)
        CompanionLink.observe(app, _ui.value.address, ::log)
        reconnectJob?.cancel(); reconnectAttempt = 0
        openWithToken()
    }

    private fun openWithToken() {
        val s = _ui.value
        val token = s.token.replace(" ", "")
        if (!Regex("[0-9a-fA-F]+").matches(token) || token.length % 2 != 0) return log("Token must be the hex encrypt_key")
        val tokenBytes = token.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        open(s.address, tokenBytes)
    }

    /** Set by [connect], cleared by [disconnect]. Survives restarts: the service and boot receiver read it. */
    val keepConnected get() = prefs.getBoolean("keep_connected", false)
    private fun setKeepConnected(on: Boolean) = prefs.edit().putBoolean("keep_connected", on).apply()

    /** Incremented by every [open]/[closeLink]; callbacks of an older link are ignored. */
    private val generation = java.util.concurrent.atomic.AtomicInteger()
    private var reconnectJob: Job? = null
    private var reconnectAttempt = 0

    /** 被踢检测：120 秒窗口内会话被外部抢占 ≥3 次 → 提示冻结官方 App（30 分钟最多一次）。 */
    private val kicks = ArrayDeque<Long>()
    private var lastConflictNotify = 0L

    /**
     * Retries while [keepConnected]. Hold 模式语义：
     * - 会话被踢（session failed / socket closed / connect failed，ACL 仍在）→ 官方 App 抢占，
     *   快速夺回（1/2/3/5/5/5 s），保证后台手势拍照的会话可用性；
     * - ACL 真断（眼镜关机/离开）→ 常规退避（2s..60s），不空耗电。
     */
    private fun scheduleReconnect(reason: String) = scope.launch {
        if (!keepConnected || _ui.value.bind.running) return@launch
        if (reconnectJob?.isActive == true) return@launch
        val kicked = reason.startsWith("session failed") || reason.startsWith("socket closed")
                || reason.startsWith("connect failed")
        if (kicked) {
            val now = System.currentTimeMillis()
            kicks.addLast(now)
            while (kicks.size > 6) kicks.removeFirst()
            val recent = kicks.count { now - it <= 120_000L }
            if (recent >= 3 && now - lastConflictNotify > 30 * 60_000L) {
                lastConflictNotify = now
                notifyConflict()
            }
        }
        val ladder = if (kicked) KICK_LADDER else ACL_LADDER
        val wait = ladder[minOf(reconnectAttempt, ladder.size - 1)]
        reconnectAttempt++
        log("Reconnect in $wait s ($reason)")
        _ui.update { it.copy(state = "等待重连（$wait 秒）") }
        reconnectJob = scope.launch {
            delay(wait * 1000L)
            if (keepConnected && !_ui.value.ready && !_ui.value.connecting) openWithToken()
        }
    }

    /** 冲突提示：两台控制 App 共用独占会话必然互踢，引导冻结官方 App（A2DP 音频不受影响）。 */
    private fun notifyConflict() {
        log("Session repeatedly kicked — advising official app freeze")
        runCatching {
            val nm = app.getSystemService(android.app.NotificationManager::class.java) ?: return
            runCatching {
                nm.createNotificationChannel(android.app.NotificationChannel("connection", "眼镜连接", android.app.NotificationManager.IMPORTANCE_LOW))
            }
            val adb = "adb shell pm disable-user --user 0 $OFFICIAL_PACKAGE"
            nm.notify(CONFLICT_ID, android.app.Notification.Builder(app, "connection")
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle("检测到官方小米眼镜抢占蓝牙会话")
                .setContentText("手势拍照会不稳定。稳定方案：冻结官方 App（命令见详情）")
                .setStyle(android.app.Notification.BigTextStyle().bigText(
                    "两台控制 App 共用眼镜的独占认证会话会互相踢，无法真正同时在线。\n" +
                    "稳定方案（可随时恢复）：\n$adb\n" +
                    "恢复官方 App：adb shell pm enable $OFFICIAL_PACKAGE\n" +
                    "说明：A2DP 音频是系统 profile 不受影响；仅官方 App 的固件升级/绑定功能需要临时恢复。"))
                .setAutoCancel(true)
                .build())
        }
    }

    /** Fast path when the glasses come back (ACL connect, Bluetooth on, CDM presence). */
    fun reconnectNow(reason: String) = scope.launch {
        if (!keepConnected || _ui.value.ready || _ui.value.connecting || _ui.value.bind.running) return@launch
        log("Reconnect now ($reason)")
        reconnectJob?.cancel(); reconnectAttempt = 0
        openWithToken()
    }

    /** ACL 断开：立即丢弃可能半开的 SPP 会话并进入重连退避。 */
    fun onGlassesAclLost() = scope.launch {
        if (!keepConnected || _ui.value.bind.running) return@launch
        if (_ui.value.ready || _ui.value.connecting || link != null) {
            log("Glasses ACL disconnected; dropping stale session")
            reconnectJob?.cancel()
            closeLink()
            scheduleReconnect("ACL disconnected")
        }
    }

    /** ACL 重新连上：旧 RFCOMM 已失效，强制重建会话，避免界面残留“已连接”但指令无响应。 */
    fun onGlassesAclConnected() = scope.launch {
        if (!keepConnected || _ui.value.bind.running) return@launch
        if (_ui.value.ready || _ui.value.connecting || link != null) {
            log("Glasses ACL reconnected; refreshing stale session")
            reconnectJob?.cancel()
            closeLink()
        }
        reconnectAttempt = 0
        reconnectNow("glasses ACL connected")
    }

    /**
     * Opens RFCOMM and a session. [token] null = bind mode: [onUnauth] runs (on a new thread) once L1 is up,
     * and plain packets go to [onPlain].
     */
    private fun open(address: String, token: ByteArray?, onUnauth: ((WearSession) -> Unit)? = null, onPlain: ((ByteArray) -> Unit)? = null) {
        val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter
            ?: return log("No Bluetooth adapter")
        val device = runCatching { adapter.getRemoteDevice(address) }.getOrElse { return log("Bad MAC address") }
        closeLink()
        val gen = generation.incrementAndGet()
        _ui.update { it.copy(connecting = true, state = "正在连接 RFCOMM…") }
        Thread({
            lateinit var newSession: WearSession
            val newLink = SppLink(device,
                onBytes = { newSession.receive(it) },
                onClosed = { e ->
                    log("Socket closed${e?.let { ": ${it.message}" } ?: ""}")
                    binder?.cancel()
                    if (generation.get() == gen) {
                        translator.onDisconnected()
                        videoChat.onDisconnected()
                        _ui.update { it.copy(ready = false, connecting = false, state = "已断开连接") }
                        if (token != null) scheduleReconnect("socket closed")
                    }
                })
            newSession = WearSession(token, Build.MODEL ?: "Android", Build.VERSION.SDK_INT,
                write = { runCatching { newLink.write(it) }.onFailure { e -> log("Write failed: ${e.message}") } },
                listener = object : WearSession.Listener {
                    override fun onState(state: WearSession.State, detail: String) {
                        if (generation.get() != gen) return
                        _ui.update {
                            it.copy(state = "$state: $detail", ready = state == WearSession.State.Ready,
                                connecting = state == WearSession.State.Negotiating || state == WearSession.State.Authenticating)
                        }
                        if (state == WearSession.State.Ready) {
                            reconnectAttempt = 0
                            newSession.send(GlassesCommands.recordStatus()) // an audio recording may be running already
                            // Official app syncs the clock on connect (TimeSyncHandler); else file names drift.
                            GlassesCommands.is12Hours = !android.text.format.DateFormat.is24HourFormat(app)
                            log("Set glasses time to phone time (${java.util.TimeZone.getDefault().id})")
                            newSession.send(GlassesCommands.setSystemTime())
                            // The glasses clock just moved to phone time, so glasses-side fileModified stamps
                            // shift with it; a stale album watermark could then hide new files. Reset it —
                            // the next sync falls back to a full pass (deduplicated by gallery.exists).
                            prefs.edit().putLong("album_sync_watermark", 0L).apply()
                        }
                        if (state == WearSession.State.Unauthenticated && onUnauth != null) Thread({ onUnauth(newSession) }, "bind").start()
                        if (state == WearSession.State.Failed) {
                            binder?.cancel()
                            // Handshake timeout or transport error: drop the socket so the next attempt starts clean.
                            if (token != null) scope.launch {
                                if (generation.get() == gen) { closeLink(); scheduleReconnect("session failed: $detail") }
                            }
                        }
                    }
                    override fun onLog(line: String) = log(line)
                    override fun onPacket(packet: ByteArray, response: Boolean) = handlePacket(packet)
                    override fun onMass(data: ByteArray) = handleMass(data)
                    override fun onVoice(data: ByteArray) = handleVoice(data)
                    override fun onPlain(packet: ByteArray) { onPlain?.invoke(packet) }
                })
            try {
                log("RFCOMM connecting to $address (bond state ${device.bondState}, name ${device.name})")
                newLink.open()
                if (generation.get() != gen) { newLink.close(); newSession.close(); return@Thread }
                link = newLink; session = newSession
                log("RFCOMM connected to $address")
                newSession.start()
            } catch (e: Exception) {
                newLink.close(); newSession.close()
                log("Connect failed: ${e.message}")
                binder?.cancel()
                if (generation.get() == gen) {
                    _ui.update { it.copy(connecting = false, state = "连接失败") }
                    if (token != null) scheduleReconnect("connect failed")
                }
            }
        }, "spp-connect").start()
    }

    private fun bindUpdate(f: (BindState) -> BindState) = _ui.update { it.copy(bind = f(it.bind)) }

    /**
     * Fresh bind (UNTESTED): glasses must be unbound (reset). Needs cloud sign-in and the glasses MAC.
     * On success fetches the new encrypt_key from the cloud and connects normally.
     */
    @SuppressLint("HardwareIds")
    fun bind() {
        val auth = cloudAuth ?: return bindUpdate { it.copy(status = "请先登录小米账号") }
        val address = _ui.value.address
        if (address.isBlank()) return bindUpdate { it.copy(status = "请先选择眼镜 MAC 地址") }
        if (_ui.value.bind.running) return
        val app = app
        val btName = runCatching { app.getSystemService(BluetoothManager::class.java)?.adapter?.getRemoteDevice(address)?.name }.getOrNull()
        val phoneId = android.provider.Settings.Secure.getString(app.contentResolver, android.provider.Settings.Secure.ANDROID_ID).orEmpty()
        val loc = Locale.getDefault()
        val locale = if (loc.country.isEmpty()) loc.language.lowercase() else "${loc.language.lowercase()}_${loc.country.lowercase()}"
        disconnect() // no auto-reconnect during bind
        bindUpdate { BindState(running = true, status = "正在以绑定模式连接…") }
        log("Bind: start for $address")
        open(address, null,
            onUnauth = { s ->
                val b = wtf.mahdi.glassesconnect.cloud.GlassesBinder(cloud, auth, s, address, btName ?: "Xiaomi AI Glasses",
                    phoneId, locale, Build.MODEL ?: "Android", Build.VERSION.SDK_INT, log = { line -> log(line); bindUpdate { it.copy(status = line.removePrefix("Bind: ")) } },
                    onOob = { code -> bindUpdate { it.copy(oob = code) } })
                binder = b
                try {
                    val result = b.run()
                    bindUpdate { it.copy(status = "绑定成功（did ${result.did}），正在获取密钥…") }
                    closeLink()
                    val devices = cloud.devices(auth)
                    log("Cloud: ${devices.size} device(s) after bind: " + devices.joinToString { "${it.model} ${it.mac} did=${it.did}" })
                    cloudUpdate { it.copy(devices = devices) }
                    val device = devices.firstOrNull { it.did == result.did } ?: devices.firstOrNull { it.mac.equals(address, true) }
                    if (device == null || device.encryptKey.isEmpty()) {
                        bindUpdate { it.copy(running = false, status = "已绑定，但设备列表里还没有密钥，请稍后重新获取。") }
                    } else {
                        useCloudDevice(device)
                        bindUpdate { it.copy(running = false, oob = null, status = "绑定成功，正在使用新密钥连接…") }
                        connect()
                    }
                } catch (e: Exception) {
                    log("Bind failed: ${e.message}")
                    bindUpdate { it.copy(running = false, status = "失败：${e.message}") }
                    Thread.sleep(500) // let a queued error report reach the glasses
                    disconnect()
                } finally { binder = null }
            },
            onPlain = { packet -> binder?.onPlain(packet) ?: log("Plain packet before binder ready: ${Proto.hex(packet)}") })
        // The bind thread may never start (RFCOMM or L1 failure); clear running so the button comes back.
        scope.launch {
            kotlinx.coroutines.delay(35_000)
            if (binder == null && _ui.value.bind.running && _ui.value.state.let { !it.startsWith("Unauthenticated") }) {
                bindUpdate { it.copy(running = false, status = "失败：没有绑定模式会话（${_ui.value.state}）") }
            }
        }
    }

    fun cancelBind() { binder?.cancel(); disconnect(); bindUpdate { it.copy(running = false, status = "已取消") } }

    /** User disconnect: stops auto-reconnect and the foreground service. */
    fun disconnect() {
        setKeepConnected(false)
        reconnectJob?.cancel()
        closeLink()
        GlassesService.stop(app)
    }

    /** Closes the current link without changing [keepConnected]. */
    private fun closeLink() {
        generation.incrementAndGet()
        synchronized(thumbQueue) { thumbQueue.clear(); thumbCurrent = null }
        _ui.update { it.copy(downloading = null, thumbQueue = 0) }
        translator.onDisconnected()
        videoChat.onDisconnected()
        // The browse session is useless without the SPP session; free the exclusive P2P group too.
        releaseRemoteBrowse()
        session?.close(); session = null
        link?.close(); link = null
        _ui.update { it.copy(ready = false, connecting = false, state = "已断开连接") }
    }

    fun send(command: GlassesCommands.Command) {
        val s = session ?: return log("未连接")
        if (command.id == 33 && GlassesCommands.misDid.isEmpty()) log("Warning: MIS did unknown; press the glasses button once so a MIS report arrives")
        s.send(command.payload())
    }

    fun readSettings() = session?.send(GlassesSettings.request()) ?: log("未连接")

    fun editSetting(group: GlassesSettings.Group, item: GlassesSettings.Item, value: Long) = _ui.update { s ->
        val current = s.settings ?: return@update s
        s.copy(settings = GlassesSettings.set(current, group, item, value), settingsDirty = s.settingsDirty + group.field)
    }

    /** Sends one edited group, then reads all settings again to show what the glasses accepted. */
    fun applySettings(group: GlassesSettings.Group) {
        val s = session ?: return log("未连接")
        val setting = _ui.value.settings ?: return
        log("Writing ${group.title} settings")
        s.send(GlassesSettings.write(group, setting))
        scope.launch { kotlinx.coroutines.delay(800); readSettings() }
    }

    fun editStream(f: (StreamState) -> StreamState) {
        _ui.update { it.copy(stream = f(it.stream)) }
        val st = _ui.value.stream
        prefs.edit().putString("stream_ssid", st.ssid).putString("stream_password", st.password).putString("stream_url", st.url)
            .putInt("stream_resolution", st.resolution).putInt("stream_fps", st.fps).putInt("stream_mode", st.mode).apply()
    }

    private fun streamStatus(text: String) { log("Stream: $text"); _ui.update { it.copy(stream = it.stream.copy(status = text)) } }

    /** Saves the network on the glasses; they join it and report a Wi-Fi result (id 98). */
    fun streamWifi() {
        val s = session ?: return log("未连接")
        val st = _ui.value.stream
        if (st.ssid.isBlank()) return streamStatus("请输入 Wi‑Fi 名称")
        streamStatus("正在发送 Wi‑Fi ${st.ssid}…")
        s.send(GlassesCommands.addWifi(st.ssid.trim(), st.password))
    }

    fun streamWifiList() = session?.send(GlassesCommands.wifiList()) ?: log("未连接")

    fun streamQuery() = session?.send(GlassesCommands.liveQuery()) ?: log("未连接")

    fun streamStart() {
        val s = session ?: return log("未连接")
        val st = _ui.value.stream
        if (!st.url.trim().let { it.startsWith("rtmp://") || it.startsWith("rtmps://") }) return streamStatus("地址必须以 rtmp:// 或 rtmps:// 开头")
        streamStatus("正在开始推流 ${st.url.trim()}（分辨率 ${st.resolution}，${st.fps} fps，模式 ${st.mode}）…")
        s.send(GlassesCommands.liveStart(st.url.trim(), st.resolution, st.fps, st.mode))
    }

    /** Starts the phone RTMP receiver (port 1935) and lists phone IPs for the URL. */
    fun previewStart() { preview.start(); previewRefreshIps() }
    fun previewStop() = preview.stop()
    fun previewSurface(surface: android.view.Surface?) = preview.setSurface(surface)
    fun previewRefreshIps() = _ui.update { it.copy(stream = it.stream.copy(phoneIps = wtf.mahdi.glassesconnect.stream.LivePreview.addresses())) }
    fun usePhoneUrl(ip: String) = editStream { it.copy(url = "rtmp://$ip:${wtf.mahdi.glassesconnect.stream.LivePreview.PORT}/live/xiaolink") }

    fun streamStop() { val s = session ?: return log("未连接"); streamStatus("正在停止…"); s.send(GlassesCommands.liveStop()) }

    private fun handlePacket(packet: ByteArray) {
        GlassesSettings.parse(packet)?.let { setting -> _ui.update { it.copy(settings = setting, settingsDirty = emptySet()) } }
        GlassesCommands.batteryCapacity(packet)?.let { b -> _ui.update { it.copy(battery = b) } }
        _ui.update { it.copy(lastResponse = GlassesCommands.dump(packet)) }
        val event = GlassesEvents.parse(packet)
            ?: return GlassesCommands.batteryCapacity(packet)?.let { log("Battery $it%") } ?: log("Undecoded:\n" + GlassesCommands.dump(packet).trimEnd())
        log("Event: ${event.summary}")
        val files = when (event) {
            is GlassesEvents.MediaReport -> event.files
            is GlassesEvents.RecordStatus -> if (event.recording) emptyList() else event.files // file is complete only after the recording ends
            else -> emptyList()
        }
        if (event is GlassesEvents.AlertStatus) _ui.update { s ->
            val camera = event.cameraStatus ?: s.cameraStatus
            val since = if (camera == 5L) s.recordingSince ?: System.currentTimeMillis() else null
            s.copy(battery = event.battery ?: s.battery, cameraStatus = camera, recordingSince = since)
        }
        if (event is GlassesEvents.RecordStatus && event.status != null) _ui.update { s ->
            val elapsed = (event.file?.duration ?: 0) * 1000 // MediaFile.duration in s (RecordingListViewModel.recordStartTime)
            s.copy(audioSince = if (event.recording) s.audioSince ?: (System.currentTimeMillis() - elapsed) else null)
        }
        if (files.isNotEmpty()) setPending((files + _ui.value.pending).distinctBy { it.id }.take(200))
        val did = (event as? GlassesEvents.MisProperties)?.did ?: (event as? GlassesEvents.MisActionResponse)?.did
        if (!did.isNullOrEmpty() && did != GlassesCommands.misDid) {
            GlassesCommands.misDid = did; prefs.edit().putString("mis_did", did).apply(); log("MIS did = $did")
        }
        if (event is GlassesEvents.P2pResult) p2pResult?.complete(event)
        when (event) {
            is GlassesEvents.WifiResult -> _ui.update { it.copy(stream = it.stream.copy(wifi = event.summary.removePrefix("Wi-Fi result "))) }
            is GlassesEvents.LiveModes -> _ui.update { it.copy(stream = it.stream.copy(modes = "supported ${event.supported}, current ${event.current}")) }
            is GlassesEvents.LiveStatus -> {
                _ui.update { it.copy(stream = it.stream.copy(status = event.summary)) }
                videoChat.onLiveStatus(event.code, event.summary)
            }
            else -> Unit
        }
        if (event is GlassesEvents.AivsWakeUp || event is GlassesEvents.AivsInstructions) closeVoiceCapture()
        if (event is GlassesEvents.AivsWakeUp) {
            // Untested: the official app blocks XiaoAi wake-up during translation (GlassesDeviceProxy.java:266).
            when {
                translator.active -> { log("AI wake ignored: live translation running"); session?.send(GlassesCommands.aivsStopCapture()) }
                videoChat.active -> { log("AI wake ignored: live video chat running"); session?.send(GlassesCommands.aivsStopCapture()) }
                else -> ai.onWake(event.cmd)
            }
        }
        if (event is GlassesEvents.RecordResponse) translator.onRecordResponse(event.code, event.reason)
        if (event is GlassesEvents.AivsInstructions && 3 in event.resultTypes) ai.onStopCapture()
        if (event is GlassesEvents.MisProperties) event.battery?.let { b -> _ui.update { it.copy(battery = b) } }
        _ui.update { s ->
            s.copy(events = (s.events + "${time.format(Date())} ${event.summary}").takeLast(50),
                media = (files + s.media).distinctBy { it.id }.take(200))
        }
        if (event is GlassesEvents.MediaReport && autoThumbnails) downloadThumbnails(files.map { it.id })
        else if (thumbCurrent != null) nextThumbnail()
    }

    private val thumbDir get() = java.io.File(app.getExternalFilesDir(null), "thumbnails").apply { mkdirs() }
    private val mass = MassFileReceiver()
    private val thumbQueue = ArrayDeque<String>()
    private var thumbCurrent: String? = null
    private var thumbStarted = 0L

    private fun thumbFile(id: String) = java.io.File(thumbDir, id.replace(Regex("[^A-Za-z0-9._-]"), "_").let { if (it.endsWith(".jpg")) it else "$it.jpg" })

    /** Queues thumbnail downloads for files without a saved thumbnail; one request at a time (like the official app). */
    fun downloadThumbnails(ids: List<String> = _ui.value.media.map { it.id }) = synchronized(thumbQueue) {
        ids.filter { !thumbFile(it).exists() && it != thumbCurrent && it !in thumbQueue }.forEach(thumbQueue::addLast)
        _ui.update { it.copy(thumbQueue = thumbQueue.size) }
        nextThumbnail()
    }

    private fun nextThumbnail(): Unit = synchronized(thumbQueue) {
        // Give up on a request with no data after 20 s.
        if (thumbCurrent != null && System.currentTimeMillis() - thumbStarted < 20_000) return
        thumbCurrent?.let { log("Thumbnail timeout: $it") }
        val s = session
        val id = thumbQueue.removeFirstOrNull()
        thumbCurrent = id
        _ui.update { it.copy(downloading = id, thumbQueue = thumbQueue.size) }
        if (id == null || s == null) { thumbCurrent = null; return }
        thumbStarted = System.currentTimeMillis()
        log("Requesting thumbnail $id")
        s.send(GlassesCommands.requestThumbnails(listOf(id)))
    }

    private fun handleMass(data: ByteArray) {
        if (data.size > 1 && (data[1].toInt() and 255) != MassFileReceiver.THUMBNAIL) return log("Mass cmd ${data[1].toInt() and 255} (${data.size} B) ignored")
        thumbStarted = System.currentTimeMillis()
        val file = mass.feed(data)
        if (file == null) {
            val (got, total) = mass.progress
            if (got == 1 || got % 20 == 0) log("Mass slice $got/$total")
            return
        }
        log("Thumbnail ${file.id}: ${file.content.size} B, flag=${file.flag}, crc=${if (file.crcOk) "ok" else "BAD"}")
        val target = thumbFile(file.id)
        runCatching { target.writeBytes(file.content) }
            .onSuccess { _ui.update { it.copy(thumbs = it.thumbs + (file.id to target.absolutePath)) } }
            .onFailure { log("Thumbnail save failed: ${it.message}") }
        session?.send(GlassesCommands.confirmThumbnail(file.id))
        synchronized(thumbQueue) { thumbCurrent = null }
        nextThumbnail()
    }

    private val voiceDir get() = java.io.File(app.getExternalFilesDir(null), "voice").apply { mkdirs() }
    private var voiceRaw: java.io.FileOutputStream? = null
    private var voicePayload: java.io.FileOutputStream? = null
    private var voicePackets = 0
    private var voiceBytes = 0L

    /**
     * Voice channel (L2 ch3) per VoiceMassData: b1 cmd (1 START, 2 DATA, 3 END, 4 QUIT, 65..69 recordings);
     * DATA body from offset 4: u16 massType (1 first voice, 2 follow voice, 3/4 image, 6/7 wake-up voice), u32, u16, payload.
     * Debug only: logs headers and saves files/voice/<time>.raw (length-prefixed packets) and .sbc (payloads).
     */
    private var recordPackets = 0L

    private fun handleVoice(data: ByteArray) {
        if (wtf.mahdi.glassesconnect.protocol.RecordAudio.isRecordAudio(data)) {
            // Recording stream (live translation): ~33 packets/s for hours, so no debug files; log a sample.
            translator.onRecordAudio(data)
            if (++recordPackets % 1000 == 1L) log("Record audio #$recordPackets size=${data.size} head=${Proto.hex(data.copyOfRange(0, minOf(data.size, 8)))}")
            return
        }
        ai.onVoice(data)
        fun u16(o: Int) = ((data[o].toInt() and 255) shl 8) or (data[o + 1].toInt() and 255)
        val cmd = if (data.size > 1) data[1].toInt() and 255 else -1
        val type = if (cmd == 2 && data.size >= 6) u16(4) else -1
        val payload = if (cmd == 2 && data.size > 12) data.copyOfRange(12, data.size) else null
        if (voiceRaw == null) {
            val name = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            voiceRaw = runCatching { java.io.FileOutputStream(java.io.File(voiceDir, "$name.raw")) }.getOrNull()
            voicePayload = runCatching { java.io.FileOutputStream(java.io.File(voiceDir, "$name.sbc")) }.getOrNull()
            voicePackets = 0; voiceBytes = 0
            log("Voice capture started: voice/$name.*")
        }
        runCatching {
            voiceRaw?.write(java.nio.ByteBuffer.allocate(4).putInt(data.size).array()); voiceRaw?.write(data)
            payload?.let { voicePayload?.write(it) }
        }
        voicePackets++; voiceBytes += data.size
        if (type != -1 && type != 1 && type != 2) handleVoiceImage(type, data)
        // Recording streams (0x43 translation, 0x44 speech hub) arrive ~13/s: log them like DATA, not every packet.
        if (voicePackets <= 5 || (cmd != 2 && cmd != 0x43 && cmd != 0x44) || voicePackets % 50 == 0) {
            val head = Proto.hex(data.copyOfRange(0, minOf(data.size, 24)))
            log("Voice #$voicePackets cmd=$cmd type=$type size=${data.size} head=$head")
        }
        if (cmd == 3 || cmd == 4) closeVoiceCapture()
    }

    private val aiImageDir get() = java.io.File(app.getExternalFilesDir(null), "ai-images").apply { mkdirs() }
    private var aiImage: java.io.ByteArrayOutputStream? = null
    private var aiImageType = 0
    private var aiImageTotal = 0

    /**
     * Device-verified: AI images on the voice channel (MiWearVoiceHandler$onReceivedVoiceData$1$result$1.java:165-247,
     * VoiceMassData.j). Types: 3 FIRST_IMAGE (cropped), 4 FOLLOW_IMAGE, 5 IMAGE_OCR, 8/9 small/large picture
     * of conversation record, 11 IMAGE_HD_FOLLOW. Header after type: u32 BE totalLength, u16 BE contentLength.
     * First types (3/5/8/9/10) start a buffer, follow types append; saved to files/ai-images/.
     * A complete type 3 JPEG goes to [AiAssistant.onImage] (take_photo tool).
     */
    private fun handleVoiceImage(type: Int, data: ByteArray) {
        val total = if (data.size >= 12) java.nio.ByteBuffer.wrap(data, 6, 4).int else -1
        val content = if (data.size >= 12) ((data[10].toInt() and 255) shl 8) or (data[11].toInt() and 255) else -1
        val payload = if (data.size > 12) data.copyOfRange(12, data.size) else ByteArray(0)
        if (type != 4 && type != 11) {
            log("AI image type=$type total=$total content=$content")
            saveAiImage()
            aiImage = java.io.ByteArrayOutputStream(); aiImageType = type; aiImageTotal = total
        }
        aiImage?.write(payload)
        if (aiImageTotal > 0 && (aiImage?.size() ?: 0) >= aiImageTotal) saveAiImage()
    }

    private fun saveAiImage() {
        val bytes = aiImage?.toByteArray() ?: return
        aiImage = null
        val ext = when {
            bytes.size > 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "jpg"
            bytes.size > 3 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() -> "png"
            else -> "bin"
        }
        val name = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + "-t$aiImageType.$ext"
        val file = java.io.File(aiImageDir, name)
        runCatching { file.writeBytes(bytes) }
        log("AI image saved: ai-images/$name (${bytes.size} of $aiImageTotal B)")
        if (aiImageType == 3 && ext == "jpg" && bytes.size == aiImageTotal) ai.onImage(bytes, file)
    }

    private fun closeVoiceCapture() {
        saveAiImage()
        if (voiceRaw == null) return
        log("Voice capture ended: $voicePackets packets, $voiceBytes B")
        runCatching { voiceRaw?.close(); voicePayload?.close() }
        voiceRaw = null; voicePayload = null
    }

    private val gallery by lazy { GallerySaver(app) }
    private val cropper by lazy { MediaCropper(app, gallery) }
    @Volatile private var p2pResult: kotlinx.coroutines.CompletableDeferred<GlassesEvents.P2pResult>? = null
    /** Held remote-browse session (glasses file list for per-file deletion); exclusive with sync/cleanup. */
    @Volatile private var albumSession: MediaSync? = null
    @Volatile private var albumIp: String? = null
    /** Bumped on every release so in-flight opens can detect they were superseded. */
    @Volatile private var remoteGen = 0
    /** A closeRemoteFiles arrived while a delete was in flight; release as soon as it finishes. */
    @Volatile private var remoteClosePending = false

    private fun syncStatus(text: String) { log("Sync: $text"); _ui.update { it.copy(syncStatus = text) } }

    /**
     * Opens the Wi-Fi Direct album connection; returns the held session and the glasses' HTTP ip.
     * Shared by one-shot flows (sync, cleanup) and the held remote browser.
     */
    private suspend fun connectAlbum(status: (String) -> Unit = {}): Pair<MediaSync, String> {
        val s = session ?: error("眼镜未连接")
        if (Build.VERSION.SDK_INT < 29) error("需要 Android 10 及以上")
        val sync = runCatching { MediaSync(app) }.getOrElse { error("Wi‑Fi 直连不可用：${it.message}") }
        try {
            status("正在创建 Wi‑Fi 直连群组…")
            val group = sync.createGroup()
            log("P2P group ${group.ssid} @ ${group.frequency} MHz")
            val deferred = kotlinx.coroutines.CompletableDeferred<GlassesEvents.P2pResult>().also { p2pResult = it }
            status("正在请求眼镜加入…")
            s.send(GlassesCommands.enableP2p(group.ssid, group.password, group.frequency))
            val result = kotlinx.coroutines.withTimeoutOrNull(45_000) { deferred.await() } ?: error("眼镜未加入（超时）")
            if (result.code != 0L || result.ip.isEmpty()) error("眼镜拒绝：${GlassesEvents.P2P_CODES[result.code] ?: "代码 ${result.code}"}")
            return sync to result.ip
        } catch (e: Throwable) {
            closeAlbum(sync); throw e
        }
    }

    private fun closeAlbum(sync: MediaSync?) {
        p2pResult = null
        if (sync == null) return
        // removeGroup is suspend; teardown runs on the main scope. Harmless if racing a later
        // createGroup(): it begins with its own removeGroup().
        scope.launch { runCatching { sync.removeGroup() }; sync.close() }
    }

    /** One-shot album flow: connect, run [block] with the glasses' HTTP ip, tear the group down. */
    private suspend fun <T> withAlbumSession(status: (String) -> Unit, block: suspend (ip: String) -> T): T {
        val (sync, ip) = connectAlbum(status)
        try {
            return block(ip)
        } finally {
            closeAlbum(sync)
        }
    }

    /** Frees the held browse session: sync/cleanup need the exclusive P2P group. Invalidates in-flight opens. */
    private fun releaseRemoteBrowse() {
        remoteGen++
        val sync = albumSession
        albumSession = null; albumIp = null
        closeAlbum(sync)
        _ui.update { it.copy(remote = emptyList(), remoteState = "") }
    }

    /**
     * Full-size sync: Wi-Fi Direct group -> EnableWiFiP2PGC -> HTTP list -> download new plain files -> gallery.
     * Incremental per slchy AlbumClient: entries with 0 < fileModified < watermark are skipped; the watermark
     * (prefs album_sync_watermark) only advances after a completed run, pulled below any failed entry so it retries.
     * With deleteAfterSync on, each successfully saved entry is deleted from the glasses (unrecoverable).
     */
    fun syncGallery() {
        if (_ui.value.syncing || _ui.value.deleting || _ui.value.remoteBusy) return log("删除进行中，稍后再同步")
        if (session == null) return log("未连接")
        if (Build.VERSION.SDK_INT < 29) return syncStatus("需要 Android 10 及以上")
        releaseRemoteBrowse()
        _ui.update { it.copy(syncing = true) }
        val pendingAtStart = _ui.value.pending.map { it.id }.toSet()
        val watermark = prefs.getLong("album_sync_watermark", 0L)
        val deleteAfter = _ui.value.deleteAfterSync
        val failed = mutableSetOf<String>()
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                withAlbumSession(::syncStatus) { ip ->
                    syncStatus("正在列出 $ip 上的文件…")
                    val files = MediaSync.listFiles(ip)
                    files.forEach { log("Remote: ${it.name} ${it.mimeType} ${it.size} B id=${it.identifier}") }
                    // Resolve each entry to (file to download, gallery name); skip names already in the gallery.
                    val todo = mutableListOf<Pair<MediaSync.RemoteFile, MediaSync.RemoteFile>>() // (entry, download)
                    val names = mutableMapOf<MediaSync.RemoteFile, String>()
                    var present = 0; var skipped = 0
                    for (f in files) {
                        if (f.fileModified in 1 until watermark) continue // incremental: unchanged since the last completed sync.
                        // No delete here even with deleteAfterSync: entries skipped by the watermark were
                        // not re-verified against this phone this run (an unsupported folder bundle from an
                        // earlier run may never have been saved). Deleting must stay on verified paths only.
                        val pick = if (f.plain) f to f.name
                            else runCatching { MediaSync.pickFromFolder(f, MediaSync.listFolder(ip, f)) }
                                .onFailure { log("Folder list failed ${f.name}: ${it.message}") }.getOrNull()
                        when {
                            pick == null -> skipped++
                            gallery.exists(pick.second) -> {
                                present++
                                if (deleteAfter) runCatching { MediaSync.delete(ip, f.identifier) }
                                    .onFailure { e -> log("Delete failed ${f.name}: ${e.message}") }
                            }
                            else -> { todo += f to pick.first; names[pick.first] = pick.second }
                        }
                    }
                    var saved = 0
                    todo.forEachIndexed { i, (entry, f) ->
                        val name = names.getValue(f)
                        syncStatus("正在下载 ${i + 1}/${todo.size}：$name")
                        val tmp = java.io.File(app.cacheDir, "dl_$name")
                        var last = 0L
                        try {
                            MediaSync.download(ip, f, tmp) { n ->
                                if (n - last > 2_000_000) { last = n; _ui.update { it.copy(syncStatus = "正在下载 ${i + 1}/${todo.size}：$name ${n / 1_000_000}/${f.size / 1_000_000} MB") } }
                            }
                            val added = entry.fileAdded
                            val taken = if (added > 1_000_000_000_000L) added else added.takeIf { it > 0 }?.times(1000)
                            val uri = tmp.inputStream().use { gallery.save(name, taken, it) }
                            saved++
                            log("Saved $name (${tmp.length()} B)")
                            if (deleteAfter) runCatching { MediaSync.delete(ip, entry.identifier) }
                                .onSuccess { log("Deleted from glasses: $name") }
                                .onFailure { e -> failed += entry.identifier; log("Delete failed $name: ${e.message}") }
                            val spec = _ui.value.cropOnSync
                            if (spec != null && !gallery.isAudio(name)) {
                                syncStatus("正在裁剪 ${i + 1}/${todo.size}：$name")
                                runCatching {
                                    cropper.crop(uri, name, taken, gallery.isVideo(name), spec) { p ->
                                        _ui.update { it.copy(syncStatus = "正在裁剪 ${i + 1}/${todo.size}：$name $p%") }
                                    }
                                }.onSuccess { log("Cropped copy of $name (${spec.label})") }.onFailure { log("Crop failed $name: ${it.message}") }
                            }
                        } catch (e: Exception) { failed += entry.identifier; log("Download failed $name: ${e.message}") } finally { tmp.delete() }
                    }
                    // Persist the watermark only if no one reset it mid-run (a reconnect syncs the clock and
                    // resets it; writing a stale-run value back could hide files taken after that reset).
                    val current = prefs.getLong("album_sync_watermark", 0L)
                    if (current >= watermark) prefs.edit().putLong("album_sync_watermark", MediaSync.nextWatermark(files, failed, watermark)).apply()
                    syncStatus("完成：已保存 $saved 个，$present 个已存在" +
                        (if (skipped > 0) "，跳过 $skipped 个不支持的" else "") +
                        (if (failed.isNotEmpty()) "，${failed.size} 个失败将重试" else ""))
                    setPending(_ui.value.pending.filter { it.id !in pendingAtStart })
                }
            } catch (e: Exception) {
                syncStatus("失败：${e.message}")
            } finally {
                _ui.update { it.copy(syncing = false) }
            }
        }
    }

    /**
     * Deletes entries already saved on this phone from the glasses (slchy delete semantics, unrecoverable).
     * Safe by construction: an entry is deleted only when its picked gallery name exists locally, so nothing
     * is removed that is not backed up here. Folder bundles are deleted by their entry identifier.
     */
    fun cleanGlassesFiles() {
        if (_ui.value.syncing || _ui.value.deleting || _ui.value.remoteBusy) return log("删除进行中，稍后再清理")
        if (session == null) return log("未连接")
        if (Build.VERSION.SDK_INT < 29) { _ui.update { it.copy(deleteStatus = "需要 Android 10 及以上") }; return }
        releaseRemoteBrowse()
        _ui.update { it.copy(deleting = true, deleteStatus = "正在创建 Wi‑Fi 直连群组…") }
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            fun status(text: String) = _ui.update { it.copy(deleteStatus = text) }
            try {
                withAlbumSession({ status(it) }) { ip ->
                    status("正在列出 $ip 上的文件…")
                    val files = MediaSync.listFiles(ip)
                    val doomed = mutableListOf<MediaSync.RemoteFile>()
                    for (f in files) {
                        val name = if (f.plain) f.name
                            else runCatching { MediaSync.pickFromFolder(f, MediaSync.listFolder(ip, f))?.second }
                                .onFailure { log("Folder list failed ${f.name}: ${it.message}") }.getOrNull()
                        if (name == null || !gallery.exists(name)) continue
                        // Name match alone is not enough for an unrecoverable delete: plain files must also
                        // match byte size (download was MD5-verified, so they are identical), and folder
                        // bundles (kept frame only, so size differs by design) must match capture time.
                        val local = gallery.metaOf(name)
                        val savedHere = when {
                            f.plain && f.size > 0 -> local?.first == f.size
                            f.fileAdded > 0 && local != null -> {
                                val added = if (f.fileAdded > 1_000_000_000_000L) f.fileAdded else f.fileAdded * 1000
                                kotlin.math.abs(local.second - added) <= 15 * 60_000L
                            }
                            else -> true // no cross-check available; the name embeds the capture timestamp
                        }
                        if (savedHere) doomed += f else log("Cleanup skip (not verified saved): ${f.name}")
                    }
                    if (doomed.isEmpty()) {
                        status("眼镜上没有已保存到本机的文件")
                    } else {
                        var ok = 0
                        doomed.forEachIndexed { i, f ->
                            status("正在删除 ${i + 1}/${doomed.size}：${f.name}")
                            runCatching { MediaSync.delete(ip, f.identifier) }
                                .onSuccess { ok++; log("Deleted from glasses: ${f.name}") }
                                .onFailure { e -> log("Delete failed ${f.name}: ${e.message}") }
                        }
                        val kept = doomed.size - ok
                        status("清理完成：删除 $ok 个" + if (kept > 0) "，$kept 个失败" else "")
                    }
                }
            } catch (e: Exception) {
                _ui.update { it.copy(deleteStatus = "失败：${e.message}") }
            } finally {
                _ui.update { it.copy(deleting = false) }
            }
        }
    }

    /**
     * Opens (or refreshes) the held remote listing of ALL glasses media — photos, videos and recordings,
     * including files never synced to this phone. The connection stays open for per-file deletion until
     * [closeRemoteFiles] or a sync/cleanup frees it (one P2P group app-wide).
     */
    fun openRemoteFiles() {
        if (_ui.value.syncing || _ui.value.deleting || _ui.value.remoteBusy) {
            _ui.update { it.copy(remoteState = if (_ui.value.syncing || _ui.value.deleting) "同步/清理进行中，请稍候" else "操作进行中，请稍候") }
            return
        }
        if (session == null) return log("未连接")
        if (Build.VERSION.SDK_INT < 29) { _ui.update { it.copy(remoteState = "需要 Android 10 及以上") }; return }
        releaseRemoteBrowse()
        _ui.update { it.copy(remoteState = "正在连接…", remoteBusy = true) }
        remoteGen++
        val gen = remoteGen
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            fun status(text: String) = _ui.update { it.copy(remoteState = text) }
            var held: MediaSync? = null
            try {
                val (sync, ip) = connectAlbum { status(it) }
                held = sync
                if (gen != remoteGen || remoteClosePending) { closeAlbum(sync); return@launch }
                albumSession = sync; albumIp = ip
                status("正在列出 $ip 上的文件…")
                val files = MediaSync.listFiles(ip)
                if (gen != remoteGen || remoteClosePending) { closeAlbum(sync); return@launch }
                _ui.update {
                    it.copy(remote = files, remoteState = "已连接：${files.size} 个文件（删除不可恢复，点行尾图标逐个删除）")
                }
                // Identify entries by picture: the mass-channel thumbnail keyed by identifier (same id
                // space as the album listing — device-verify; rows fall back to type icons).
                if (autoThumbnails) downloadThumbnails(files.map { it.identifier })
            } catch (e: Exception) {
                releaseRemoteBrowse()
                _ui.update { it.copy(remoteState = "失败：${e.message}") }
            } finally {
                held?.let { s -> if (albumSession !== s) closeAlbum(s) }
                val deferred = remoteClosePending
                remoteClosePending = false
                _ui.update { it.copy(remoteBusy = false) }
                if (deferred) releaseRemoteBrowse()
            }
        }
    }

    /** Closes the held remote listing (leaving the 眼镜文件 section). Defers while a delete is in flight. */
    fun closeRemoteFiles() {
        if (_ui.value.remoteBusy) { remoteClosePending = true; return }
        val had = albumSession != null
        releaseRemoteBrowse()
        if (had) log("Remote listing closed")
    }

    /**
     * Deletes glasses-side entries matching the given local gallery names — user-directed from the batch
     * sheet, unrecoverable. Matching mirrors the sync naming: [GallerySaver.fileName]-sanitized stems must
     * be equal, so folder bundles match without any per-folder child listing. Reports (matched, missed).
     */
    fun deleteRemoteFor(names: List<String>, onDone: (Int, Int) -> Unit) {
        if (_ui.value.syncing || _ui.value.deleting || _ui.value.remoteBusy) return onDone(0, names.size)
        if (session == null) return onDone(0, names.size)
        if (Build.VERSION.SDK_INT < 29) return onDone(0, names.size)
        releaseRemoteBrowse()
        val wanted = names.map { GallerySaver.fileName(it).substringBeforeLast('.') }.toHashSet()
        val gen = remoteGen
        _ui.update { it.copy(remoteBusy = true) }
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            var ok = 0
            val hitStems = mutableSetOf<String>()
            var held: MediaSync? = null
            try {
                val (sync, ip) = connectAlbum { log(it) }
                held = sync
                if (gen != remoteGen || remoteClosePending) { closeAlbum(sync); return@launch }
                albumSession = sync; albumIp = ip
                val doomed = MediaSync.listFiles(ip).mapNotNull { f ->
                    val stem = GallerySaver.fileName(f.name).substringBeforeLast('.')
                    if (stem in wanted) f to stem else null
                }
                for ((f, stem) in doomed) {
                    if (gen != remoteGen || remoteClosePending) break
                    runCatching { MediaSync.delete(ip, f.identifier) }
                        .onSuccess { ok++; hitStems += stem; log("Deleted from glasses: ${f.name}") }
                        .onFailure { e -> log("Delete failed ${f.name}: ${e.message}") }
                }
            } catch (e: Exception) {
                log("Remote delete failed: ${e.message}")
            } finally {
                val s = held
                albumSession = null; albumIp = null
                closeAlbum(s)
                val deferred = remoteClosePending
                remoteClosePending = false
                _ui.update { it.copy(remoteBusy = false) }
                if (deferred) releaseRemoteBrowse()
            }
            onDone(hitStems.size, (names.size - hitStems.size).coerceAtLeast(0))
        }
    }

    /**
     * Deletes one arbitrary entry from the glasses — user-directed and unrecoverable, confirmed per file
     * in the UI. No local-backup cross-check here by requirement: the user may delete files never synced.
     */
    fun deleteRemoteFile(f: MediaSync.RemoteFile) {
        if (_ui.value.remoteBusy || _ui.value.syncing || _ui.value.deleting) return
        val ip = albumIp ?: return log("Remote listing closed")
        _ui.update { it.copy(remoteBusy = true) }
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                MediaSync.delete(ip, f.identifier)
                log("Deleted from glasses: ${f.name}")
                _ui.update { s ->
                    s.copy(remote = s.remote.filterNot { it.identifier == f.identifier }, remoteState = "已删除：${f.name}")
                }
            } catch (e: Exception) {
                log("Delete failed ${f.name}: ${e.message}")
                _ui.update { it.copy(remoteState = "删除失败：${f.name}（${e.message}）") }
            } finally {
                val deferred = remoteClosePending
                remoteClosePending = false
                _ui.update { it.copy(remoteBusy = false) }
                if (deferred) releaseRemoteBrowse()
            }
        }
    }

    fun setCropOnSync(spec: CropSpec?) {
        val value = spec?.takeUnless { it.isNone }
        prefs.edit().putString("crop_on_sync", value?.encode()).apply()
        _ui.update { it.copy(cropOnSync = value) }
    }

    fun setDeleteAfterSync(on: Boolean) {
        prefs.edit().putBoolean("delete_after_sync", on).apply()
        _ui.update { it.copy(deleteAfterSync = on) }
    }

    /** Saves a cropped copy of a phone gallery item. Runs in the app scope, so it goes on after the viewer closes. */
    fun cropMedia(uri: android.net.Uri, name: String, takenAt: Long?, isVideo: Boolean, spec: CropSpec) {
        if (_ui.value.cropping) return
        fun status(text: String) = _ui.update { it.copy(cropStatus = text) }
        _ui.update { it.copy(cropping = true, cropStatus = "正在裁剪 $name…") }
        scope.launch {
            runCatching { cropper.crop(uri, name, takenAt, isVideo, spec) { p -> status("正在裁剪视频 $p%") } }
                .onSuccess { log("Cropped copy of $name (${spec.label})"); status("已保存裁剪副本（${spec.label}）") }
                .onFailure { log("Crop failed $name: ${it.message}"); status("裁剪失败：${it.message}") }
            _ui.update { it.copy(cropping = false) }
        }
    }

    private fun setPending(files: List<GlassesEvents.MediaFile>) {
        _ui.update { it.copy(pending = files) }
        prefs.edit().putStringSet("pending_media", files.map { f ->
            listOf(f.id, f.type, f.size, f.timestamp, f.duration ?: "").joinToString("|")
        }.toSet()).apply()
    }

    /** One-shot photo question (Gemini vision model), for photos already in the gallery. Blocking: call off the main thread. */
    fun askAboutPhoto(jpeg: ByteArray, question: String): String {
        val s = _ui.value.aiSettings
        if (s.key.isBlank()) error("请先设置 Gemini API 密钥")
        return wtf.mahdi.glassesconnect.ai.GeminiVision().ask(s.key, s.vision, jpeg, question)
    }

    /** Copies an AI photo (files/ai-images) into the phone gallery. Blocking: call off the main thread. */
    fun saveAiPhoto(path: String) {
        val file = java.io.File(path)
        file.inputStream().use { gallery.save("AI_${file.name}", file.lastModified(), it) }
    }

    companion object {
        /** 官方小米眼镜 App（CDM 自动自启并抢占 SPP 会话的来源）。 */
        const val OFFICIAL_PACKAGE = "com.xiaomi.superhexa"
        /** 会话被踢（官方抢占）：快速夺回节拍。 */
        private val KICK_LADDER = listOf(1, 2, 3, 5, 5, 5)
        /** ACL 真断（眼镜关机/离开）：常规退避。 */
        private val ACL_LADDER = listOf(2, 5, 10, 20, 30, 60)
        private const val CONFLICT_ID = 2001

        private fun loadPending(prefs: android.content.SharedPreferences) = prefs.getStringSet("pending_media", emptySet()).orEmpty()
            .mapNotNull { line ->
                val p = line.split("|")
                runCatching { GlassesEvents.MediaFile(p[0], p[1].toInt(), p[2].toLong(), p[3].toLong(), p[4].toLongOrNull()) }.getOrNull()
            }.sortedByDescending { it.timestamp }

        @Volatile private var instance: GlassesController? = null
        fun get(context: Context): GlassesController = instance ?: synchronized(this) {
            instance ?: GlassesController(context.applicationContext as Application).also { instance = it }
        }
    }
}
