package dev.droidlab.app.device

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** dispatchGesture helpers. Each call suspends until the system reports the gesture finished. */
object Gestures {

    suspend fun tap(service: AccessibilityService, x: Float, y: Float): Boolean =
        stroke(service, Path().apply { moveTo(x, y) }, TAP_MS)

    suspend fun swipe(service: AccessibilityService, fromX: Float, fromY: Float, toX: Float, toY: Float, durationMs: Long): Boolean =
        stroke(service, Path().apply { moveTo(fromX, fromY); lineTo(toX, toY) }, durationMs.coerceIn(1, MAX_MS))

    private suspend fun stroke(service: AccessibilityService, path: Path, durationMs: Long): Boolean {
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        // If the service is unbound mid-gesture the callback may never come; don't hold the device lock forever.
        return withTimeoutOrNull(durationMs + CALLBACK_GRACE_MS) { dispatch(service, gesture) } ?: false
    }

    private suspend fun dispatch(service: AccessibilityService, gesture: GestureDescription): Boolean =
        suspendCancellableCoroutine { cont ->
            val callback = object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            }
            if (!service.dispatchGesture(gesture, callback, null) && cont.isActive) cont.resume(false)
        }

    private const val TAP_MS = 50L
    private const val CALLBACK_GRACE_MS = 3_000L
    private val MAX_MS = GestureDescription.getMaxGestureDuration()
}
