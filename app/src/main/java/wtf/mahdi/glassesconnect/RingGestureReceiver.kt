package wtf.mahdi.glassesconnect

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import wtf.mahdi.glassesconnect.protocol.GlassesCommands

/**
 * 接收 xLeaptic「通知自动化应用」的包名定向广播，在手机息屏时驱动眼镜：
 *   SINGLE_TAP -> 拍照
 *   DOUBLE_TAP -> 开始录像（幂等）
 *   LONG_PRESS -> 停止录像（仅录像中）
 *   TRIPLE_TAP -> 唤醒 XiaoLink 的 AI 助手（Aivs WakeUpEvent cmd 5）
 * 由 GlassesService 动态注册，随后台眼镜会话常驻。
 */
class RingGestureReceiver : BroadcastReceiver() {
    private var lastGesture: String? = null
    private var lastAt = 0L
    private var videoBusyUntil = 0L
    private val main = Handler(Looper.getMainLooper())

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != ACTION_XLEAPTIC && action != ACTION_YET_ANOTHER) return
        if (intent.getPackage() != context.packageName) return
        val gesture = intent.getStringExtra(EXTRA_GESTURE) ?: return
        val c = GlassesController.get(context)
        val s = c.ui.value
        val now = SystemClock.elapsedRealtime()
        if (!s.ready) {
            c.log("Ring gesture $gesture ignored: glasses not ready")
            return beep(false)
        }
        if (gesture == lastGesture && now - lastAt < DEBOUNCE_MS) return
        lastGesture = gesture
        lastAt = now
        when (gesture) {
            "SINGLE_TAP" -> photo(c, s)
            "DOUBLE_TAP" -> startVideo(c, s, now)
            "LONG_PRESS" -> stopVideo(c, s, now)
            "TRIPLE_TAP" -> wakeAssistant(c)
            else -> c.log("Ring gesture $gesture: no binding")
        }
    }

    private fun photo(c: GlassesController, s: UiState) {
        if (s.recordingSince != null || cameraBusyForPhoto(s.cameraStatus)) {
            c.log("Ring photo ignored: already recording or camera busy")
            return beep(false)
        }
        if (!hasMisDid(c)) return beep(false)
        c.send(command("take_photo"))
        c.log("Ring gesture -> take_photo")
        beep(true)
    }

    private fun startVideo(c: GlassesController, s: UiState, now: Long) {
        if (s.recordingSince != null || cameraBusyForVideo(s.cameraStatus)) {
            c.log("Ring start video ignored: already recording or camera busy")
            return beep(false)
        }
        if (now < videoBusyUntil) return
        if (!hasMisDid(c)) return beep(false)
        videoBusyUntil = now + VIDEO_LOCK_MS
        c.send(command("toggle_record"))
        c.log("Ring gesture -> toggle_record (start)")
        beep(true)
    }

    private fun stopVideo(c: GlassesController, s: UiState, now: Long) {
        if (s.recordingSince == null && s.cameraStatus != 5L) {
            c.log("Ring stop video ignored: not recording")
            return beep(false)
        }
        if (now < videoBusyUntil) return
        videoBusyUntil = now + VIDEO_LOCK_MS
        c.send(command("toggle_record"))
        c.log("Ring gesture -> toggle_record (stop)")
        beep(true)
    }

    private fun wakeAssistant(c: GlassesController) {
        c.send(command("ai_wake"))
        c.log("Ring gesture -> ai_wake")
        beep(true)
    }

    private fun cameraBusyForPhoto(status: Long?): Boolean = status != null && status != 0L

    private fun cameraBusyForVideo(status: Long?): Boolean = status != null && status != 0L

    private fun hasMisDid(c: GlassesController): Boolean {
        if (GlassesCommands.misDid.isEmpty()) {
            c.log("Ring gesture ignored: MIS did unknown; press the glasses camera button once")
            return false
        }
        return true
    }

    private fun command(key: String) = GlassesCommands.catalog.first { it.key == key }

    private fun beep(ok: Boolean) {
        try {
            val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70)
            tone.startTone(if (ok) ToneGenerator.TONE_PROP_BEEP else ToneGenerator.TONE_PROP_NACK, 120)
            main.postDelayed({ tone.release() }, 250)
        } catch (_: RuntimeException) {
        }
    }

    companion object {
        const val ACTION_XLEAPTIC = "io.github.xleaptic.action.RING_GESTURE"
        const val ACTION_YET_ANOTHER = "yet.another.xleaptic.action.RING_GESTURE"
        const val EXTRA_GESTURE = "gesture"
        const val ACTION_SESSION_STATE = "wtf.mahdi.glassesconnect.action.SESSION_STATE"
        const val EXTRA_READY = "ready"
        const val EXTRA_ADDRESS = "address"
        const val XLEAPTIC_PACKAGE = "io.github.xleaptic"
        private const val DEBOUNCE_MS = 1_200L
        private const val VIDEO_LOCK_MS = 3_000L
    }
}