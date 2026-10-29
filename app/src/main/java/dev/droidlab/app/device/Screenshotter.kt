package dev.droidlab.app.device

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Color
import android.os.SystemClock
import android.view.Display
import androidx.core.graphics.get
import androidx.core.graphics.scale
import dev.droidlab.app.core.LabException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/** takeScreenshot → PNG. The system rejects calls closer than ~333 ms apart, so calls are spaced and retried. */
object Screenshotter {

    class Shot(val png: ByteArray, val width: Int, val height: Int, val blank: Boolean, val redacted: Int)

    private val executor = Executors.newSingleThreadExecutor()
    private val lock = Mutex()
    private var lastShotAt = 0L

    /** [redact]: screen-space rectangles to black out (windows the agent may not see) before encoding. */
    suspend fun capture(service: AccessibilityService, scale: Float = 1f, redact: List<Rect> = emptyList()): Shot = lock.withLock {
        val bitmap = takeWithRetry(service)
        try {
            if (redact.isNotEmpty()) {
                val canvas = Canvas(bitmap)
                val paint = Paint().apply { color = Color.BLACK }
                redact.forEach { canvas.drawRect(it, paint) }
            }
            val scaled = if (scale in 0.05f..0.99f) {
                bitmap.scale((bitmap.width * scale).toInt().coerceAtLeast(1), (bitmap.height * scale).toInt().coerceAtLeast(1))
            } else bitmap
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
            val shot = Shot(out.toByteArray(), scaled.width, scaled.height, isBlank(scaled), redact.size)
            if (scaled !== bitmap) scaled.recycle()
            shot
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun takeWithRetry(service: AccessibilityService): Bitmap {
        repeat(MAX_ATTEMPTS) {
            val wait = lastShotAt + MIN_INTERVAL_MS - SystemClock.elapsedRealtime()
            if (wait > 0) delay(wait)
            val result = withTimeoutOrNull(CALLBACK_TIMEOUT_MS) { takeOnce(service) }
                ?: Result.Failed(AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR)
            lastShotAt = SystemClock.elapsedRealtime()
            when (result) {
                is Result.Ok -> return result.bitmap
                is Result.Failed -> when (result.code) {
                    AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> delay(MIN_INTERVAL_MS)
                    AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW ->
                        throw LabException(403, "secure_window", "the screen shows a FLAG_SECURE window")
                    else -> throw LabException(500, "screenshot_failed", "takeScreenshot failed with code ${result.code}")
                }
            }
        }
        throw LabException(500, "screenshot_failed", "takeScreenshot kept failing (rate limit)")
    }

    private sealed interface Result {
        class Ok(val bitmap: Bitmap) : Result
        class Failed(val code: Int) : Result
    }

    private suspend fun takeOnce(service: AccessibilityService): Result = suspendCancellableCoroutine { cont ->
        service.takeScreenshot(Display.DEFAULT_DISPLAY, executor, object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                val buffer = screenshot.hardwareBuffer
                val result = try {
                    val hardware = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                    val software = hardware?.copy(Bitmap.Config.ARGB_8888, true) // mutable: redaction draws on it
                    hardware?.recycle()
                    if (software != null) Result.Ok(software) else Result.Failed(AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR)
                } finally {
                    buffer.close()
                }
                if (cont.isActive) cont.resume(result) else (result as? Result.Ok)?.bitmap?.recycle()
            }

            override fun onFailure(errorCode: Int) {
                if (cont.isActive) cont.resume(Result.Failed(errorCode))
            }
        })
    }

    /** All-black frames usually mean a FLAG_SECURE window on releases that don't report it as an error. */
    private fun isBlank(bitmap: Bitmap): Boolean {
        val steps = 12
        for (i in 1 until steps) for (j in 1 until steps) {
            val pixel = bitmap[bitmap.width * i / steps, bitmap.height * j / steps]
            if (Color.red(pixel) > 8 || Color.green(pixel) > 8 || Color.blue(pixel) > 8) return false
        }
        return true
    }

    private const val MIN_INTERVAL_MS = 350L
    private const val MAX_ATTEMPTS = 5
    private const val CALLBACK_TIMEOUT_MS = 5_000L
}
