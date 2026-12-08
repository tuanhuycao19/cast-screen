package dev.screenmirror.sender

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import dev.screenmirror.common.Protocol
import dev.screenmirror.common.TouchEvent
import kotlin.math.hypot

/**
 * Nhận toạ độ chạm (chuẩn hoá 0..1) từ tablet và phát lại trên điện thoại bằng dispatchGesture.
 * Bản MVP gom cả cử chỉ (chạm → kéo → nhả) rồi phát một lần khi nhả tay:
 * hỗ trợ chạm, chạm giữ, vuốt; chưa hỗ trợ kéo theo thời gian thực và đa điểm.
 */
class ControlAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: ControlAccessibilityService? = null
            private set
        private const val MOVE_THRESHOLD_PX = 8f
    }

    private val main = Handler(Looper.getMainLooper())
    private var path: Path? = null
    private var downTime = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var moved = false

    override fun onServiceConnected() {
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    fun onRemoteTouch(event: TouchEvent) {
        main.post { handle(event) }
    }

    private fun handle(event: TouchEvent) {
        val metrics = realScreenMetrics()
        val x = event.x.coerceIn(0f, 1f) * (metrics.widthPixels - 1)
        val y = event.y.coerceIn(0f, 1f) * (metrics.heightPixels - 1)

        when (event.action) {
            Protocol.TOUCH_DOWN -> {
                path = Path().apply { moveTo(x, y) }
                downTime = SystemClock.uptimeMillis()
                lastX = x; lastY = y; moved = false
            }
            Protocol.TOUCH_MOVE -> addPoint(x, y)
            Protocol.TOUCH_UP -> {
                val p = path ?: return
                addPoint(x, y)
                path = null
                val duration = (SystemClock.uptimeMillis() - downTime)
                    .coerceIn(1L, GestureDescription.getMaxGestureDuration())
                val gesture = GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(p, 0, duration))
                    .build()
                dispatchGesture(gesture, null, null)
            }
        }
    }

    private fun addPoint(x: Float, y: Float) {
        val p = path ?: return
        if (hypot(x - lastX, y - lastY) < MOVE_THRESHOLD_PX && !moved) return
        p.lineTo(x, y)
        lastX = x; lastY = y; moved = true
    }
}
