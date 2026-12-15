package com.aero.lanmessenger

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent

class AeroAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: AeroAccessibilityService? = null
            private set
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Not needed; we only dispatch remote gestures on demand
    }

    override fun onInterrupt() {
        // Required override
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun performTap(normX: Float, normY: Float) {
        val dm = resources.displayMetrics
        val x = (normX.coerceIn(0f, 1f) * dm.widthPixels).coerceIn(1f, (dm.widthPixels - 1).toFloat())
        val y = (normY.coerceIn(0f, 1f) * dm.heightPixels).coerceIn(1f, (dm.heightPixels - 1).toFloat())
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 55L)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun performSwipe(normX1: Float, normY1: Float, normX2: Float, normY2: Float, durationMs: Long = 260L) {
        val dm = resources.displayMetrics
        val x1 = (normX1.coerceIn(0f, 1f) * dm.widthPixels).coerceIn(1f, (dm.widthPixels - 1).toFloat())
        val y1 = (normY1.coerceIn(0f, 1f) * dm.heightPixels).coerceIn(1f, (dm.heightPixels - 1).toFloat())
        val x2 = (normX2.coerceIn(0f, 1f) * dm.widthPixels).coerceIn(1f, (dm.widthPixels - 1).toFloat())
        val y2 = (normY2.coerceIn(0f, 1f) * dm.heightPixels).coerceIn(1f, (dm.heightPixels - 1).toFloat())
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(80L, 1000L))
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun performGlobalNav(action: String) {
        when (action) {
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
        }
    }
}
