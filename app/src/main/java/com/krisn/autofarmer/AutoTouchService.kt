package com.krisn.autofarmer

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.random.Random

class AutoTouchService : AccessibilityService() {

    companion object {
        var instance: AutoTouchService? = null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    suspend fun tap(x: Float, y: Float) {
        val jx = (x + Random.nextInt(-5, 6)).coerceAtLeast(1f)
        val jy = (y + Random.nextInt(-5, 6)).coerceAtLeast(1f)
        val path = Path().apply { moveTo(jx, jy) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 45L)
        dispatchAsync(GestureDescription.Builder().addStroke(stroke).build())
    }

    suspend fun hold(x: Float, y: Float, durationMs: Long) {
        val jx = (x + Random.nextInt(-4, 5)).coerceAtLeast(1f)
        val jy = (y + Random.nextInt(-4, 5)).coerceAtLeast(1f)
        val path = Path().apply {
            moveTo(jx, jy)
            lineTo(jx + 1f, jy)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        dispatchAsync(GestureDescription.Builder().addStroke(stroke).build())
    }

    suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) {
        val path = Path().apply {
            moveTo(x1.coerceAtLeast(1f), y1.coerceAtLeast(1f))
            lineTo(x2.coerceAtLeast(1f), y2.coerceAtLeast(1f))
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        dispatchAsync(GestureDescription.Builder().addStroke(stroke).build())
    }

    private suspend fun dispatchAsync(gesture: GestureDescription): Boolean =
        suspendCancellableCoroutine { cont ->
            val ok = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }
                override fun onCancelled(g: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            }, null)
            if (!ok && cont.isActive) cont.resume(false)
        }
}
