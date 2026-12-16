package com.amigos.bingobot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent

/** Servicio de accesibilidad: lo único que hace es pulsar donde se le dice. */
class TapService : AccessibilityService() {

    companion object {
        @Volatile var instance: TapService? = null
        @Volatile var busy = false
        @Volatile var busySince = 0L

        /** Ocupado de verdad (con un seguro por si Android no avisa del final del gesto). */
        fun isBusy(now: Long): Boolean = busy && now - busySince < 400
    }

    override fun onServiceConnected() {
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        busy = false
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    fun tap(x: Float, y: Float, durationMs: Long) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        busy = true
        busySince = SystemClock.uptimeMillis()
        val ok = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { busy = false }
            override fun onCancelled(gestureDescription: GestureDescription?) { busy = false }
        }, null)
        if (!ok) busy = false
    }
}
