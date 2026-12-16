package dev.droidlab.app.device

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.droidlab.app.core.LabException
import dev.droidlab.app.security.PackageAllowlist
import dev.droidlab.app.service.LabAccessibilityService
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.JsonObject

/**
 * Everything the API and the flow runner can do to the screen, with the safety checks in one
 * place: the accessibility service must be on, the screen unlocked, and the foreground app
 * allowlisted before anything is read or touched.
 */
class DeviceController(private val context: Context, private val allowlist: PackageAllowlist) {

    /** One request at a time touches the device; a second gets 409. */
    private val busy = Mutex()

    val isBusy: Boolean get() = busy.isLocked

    suspend fun <T> exclusive(block: suspend () -> T): T {
        if (!busy.tryLock()) throw LabException.busy()
        try {
            return block()
        } finally {
            busy.unlock()
        }
    }

    // region state

    fun serviceOrNull(): LabAccessibilityService? = LabAccessibilityService.instance

    fun service(): LabAccessibilityService = serviceOrNull() ?: throw LabException.accessibilityOff()

    fun foregroundPackage(): String? = serviceOrNull()?.rootInActiveWindow?.packageName?.toString()

    fun isScreenOn(): Boolean = context.getSystemService(PowerManager::class.java).isInteractive

    fun isLocked(): Boolean = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    fun screenSize(): Point {
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        @Suppress("DEPRECATION")
        return Point().also { display.getRealSize(it) }
    }

    /** Service on and screen usable; returns the service. */
    fun ready(): LabAccessibilityService {
        val service = service()
        if (!isScreenOn() || isLocked()) throw LabException.screenLocked()
        return service
    }

    /** [ready] plus an allowlisted foreground app. Waits briefly through window transitions. */
    suspend fun readyForeground(): LabAccessibilityService {
        val service = ready()
        repeat(FOREGROUND_ATTEMPTS) {
            if (allowlist.contains(service.rootInActiveWindow?.packageName?.toString())) return service
            delay(POLL_MS)
        }
        throw notAllowlisted(service)
    }

    /** Other apps stay unnamed (the agent shouldn't learn what the owner has open); system screens are named. */
    private fun notAllowlisted(service: AccessibilityService): LabException {
        val hint = systemScreen(service.rootInActiveWindow?.packageName?.toString())?.let { " ($it is in front)" }.orEmpty()
        return LabException(403, "not_allowlisted", "the foreground app is not in the allowlist$hint")
    }

    // endregion

    // region eyes

    /**
     * Roots of the windows that belong to allowlisted apps, topmost first. [helpers] adds the
     * system helpers, for DroidLab's own Settings / installer automation only.
     */
    fun allowedWindowRoots(service: AccessibilityService, helpers: Boolean = false): List<AccessibilityNodeInfo> =
        service.windows
            .sortedByDescending { it.layer }
            .mapNotNull { it.root }
            .filter { isAllowed(it.packageName?.toString(), helpers) }

    fun isAllowed(pkg: String?) = allowlist.contains(pkg)

    /** A readable name when [pkg] is a system screen that blocks testing (dialogs the owner must handle), else null. */
    fun systemScreen(pkg: String?): String? = when {
        pkg == null -> null
        pkg == homePackage() -> "home screen"
        pkg == "com.android.vending" -> "Play Store / Play Protect dialog"
        pkg == "com.android.systemui" -> "System UI (notification shade, lock screen or system dialog)"
        pkg in PackageAllowlist.INSTALLER_PACKAGES -> "package installer"
        pkg == PackageAllowlist.SETTINGS_PACKAGE -> "Settings"
        pkg in PackageAllowlist.HELPERS -> "permission dialog"
        else -> null
    }

    private fun homePackage(): String? = context.packageManager
        .resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
        ?.activityInfo?.packageName

    private fun isAllowed(pkg: String?, helpers: Boolean) =
        allowlist.contains(pkg) || (helpers && pkg in PackageAllowlist.HELPERS)

    suspend fun hierarchy(): JsonObject {
        val service = readyForeground()
        return UiTreeBuilder.build(allowedWindowRoots(service).reversed())
    }

    /** [hierarchy] as a few readable lines (see [ScreenSummary]). */
    suspend fun summary(): String = ScreenSummary.of(hierarchy())

    /**
     * The screenshot covers the whole display, so other apps' windows are a problem: another app's window
     * (split screen, PiP, bubbles) is refused, and windows that aren't ours to read (a heads-up notification,
     * the status bar with its notification icons, the shade, overlays, the keyboard with its clipboard
     * suggestions) are blacked out.
     */
    suspend fun screenshot(scale: Float): Screenshotter.Shot = capture(readyForeground(), scale)

    /**
     * The owner's live view: same rules as [screenshot], but it doesn't wait through window transitions and
     * the caller holds no device lock, so frames keep coming while the agent runs a flow.
     */
    suspend fun peekScreenshot(scale: Float): Screenshotter.Shot {
        val service = ready()
        if (!allowlist.contains(service.rootInActiveWindow?.packageName?.toString())) throw notAllowlisted(service)
        return capture(service, scale)
    }

    private suspend fun capture(service: AccessibilityService, scale: Float): Screenshotter.Shot {
        val redact = mutableListOf<Rect>()
        for (window in service.windows) {
            if (allowlist.contains(window.root?.packageName?.toString())) continue
            when (window.type) {
                AccessibilityWindowInfo.TYPE_APPLICATION ->
                    throw LabException(403, "other_app_visible", "a non-allowlisted app is also on screen")
                else -> redact += Rect().also(window::getBoundsInScreen)
            }
        }
        return Screenshotter.capture(service, scale, redact)
    }

    /** Visible matching nodes, topmost window first, then tree order. */
    fun find(service: AccessibilityService, selector: Selector, helpers: Boolean = false): List<AccessibilityNodeInfo> {
        val matches = mutableListOf<AccessibilityNodeInfo>()
        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (!node.isVisibleToUser || depth > MAX_DEPTH) return
            if (selector.matches(node.visibleText(), node.contentDescription?.toString(), node.hintText?.toString(), node.viewIdResourceName)) {
                matches += node
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { walk(it, depth + 1) }
        }
        allowedWindowRoots(service, helpers).forEach { walk(it, 0) }
        return matches
    }

    /**
     * Polls every 250 ms until [selector] is (or, with [visible] false, is no longer) on screen.
     * "Gone" only counts while an allowlisted app is in front, so a crash to the launcher doesn't pass it.
     */
    suspend fun waitFor(selector: Selector, visible: Boolean, timeoutMs: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            val service = ready()
            val found = find(service, selector).size > selector.index
            if (visible && found) return true
            if (!visible && !found && allowlist.contains(service.rootInActiveWindow?.packageName?.toString())) return true
            if (SystemClock.elapsedRealtime() >= deadline) return false
            delay(POLL_MS)
        }
    }

    /**
     * A coordinate gesture must start on an allowlisted app's window: not on a split-screen neighbour,
     * a heads-up notification, the status bar, or the keyboard (its toolbar opens the owner's clipboard
     * history and voice typing; /type and the "enter" key cover text entry). [helpers] admits the
     * system helpers, for DroidLab's own Settings automation only.
     */
    private fun requirePointAllowed(service: AccessibilityService, x: Float, y: Float, helpers: Boolean = false) {
        val size = screenSize()
        if (x < 0 || y < 0 || x >= size.x || y >= size.y) throw LabException.badRequest("($x, $y) is off screen (${size.x}x${size.y})")
        val bounds = Rect()
        val window = service.windows
            .sortedByDescending { it.layer }
            .firstOrNull { it.getBoundsInScreen(bounds); bounds.contains(x.toInt(), y.toInt()) }
        if (window == null || !isAllowed(window.root?.packageName?.toString(), helpers)) {
            throw LabException(403, "not_allowlisted", "($x, $y) is not on an allowlisted app's window")
        }
    }

    // endregion

    // region hands

    suspend fun tap(x: Float, y: Float) {
        val service = readyForeground()
        requirePointAllowed(service, x, y)
        if (!Gestures.tap(service, x, y)) throw LabException(500, "gesture_cancelled", "tap gesture was cancelled")
    }

    /**
     * Taps the [Selector.index]th match, waiting up to [timeoutMs] for it. Clicks the node or its
     * nearest clickable ancestor; falls back to a tap at the node's centre.
     */
    suspend fun tap(selector: Selector, timeoutMs: Long): String {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            val service = readyForeground()
            val node = find(service, selector).getOrNull(selector.index)
            if (node != null) return click(service, node)
            if (SystemClock.elapsedRealtime() >= deadline) {
                throw LabException(404, "not_found", "no element matching $selector")
            }
            delay(POLL_MS)
        }
    }

    suspend fun click(service: AccessibilityService, node: AccessibilityNodeInfo, helpers: Boolean = false): String {
        val bounds = Rect().also(node::getBoundsInScreen)
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) target = target.parent
        if (target != null && target.isEnabled && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return UiTreeBuilder.formatBounds(bounds)
        }
        // The fallback is a real touch, so the point must not be covered by another window (heads-up, dialog).
        requirePointAllowed(service, bounds.exactCenterX(), bounds.exactCenterY(), helpers)
        if (!Gestures.tap(service, bounds.exactCenterX(), bounds.exactCenterY())) {
            throw LabException(500, "gesture_cancelled", "tap gesture was cancelled")
        }
        return UiTreeBuilder.formatBounds(bounds)
    }

    suspend fun swipe(fromX: Float, fromY: Float, toX: Float, toY: Float, durationMs: Long) {
        val service = readyForeground()
        requirePointAllowed(service, fromX, fromY)
        if (!Gestures.swipe(service, fromX, fromY, toX, toY, durationMs)) {
            throw LabException(500, "gesture_cancelled", "swipe gesture was cancelled")
        }
    }

    suspend fun type(text: String, erase: Boolean) {
        val service = readyForeground()
        TextInput.type(service, allowedFocusedField(service), text, erase)
    }

    suspend fun erase(characters: Int) {
        val service = readyForeground()
        TextInput.erase(allowedFocusedField(service), characters)
    }

    /** Input focus is global: in split screen it may sit in the other app. */
    private fun allowedFocusedField(service: AccessibilityService): AccessibilityNodeInfo {
        val field = TextInput.focusedField(service)
        if (!allowlist.contains(field.packageName?.toString())) {
            throw LabException(403, "not_allowlisted", "the focused field belongs to a non-allowlisted app")
        }
        return field
    }

    suspend fun key(key: String) {
        if (key in FULL_CONTROL_KEYS && !allowlist.fullControl.value) {
            throw LabException(403, "full_control_off", "\"$key\" needs full phone control, which the owner has not turned on")
        }
        // Home only leaves the current app, so it is allowed from anywhere; the rest act on the foreground app.
        // Full-control keys open system UI, which full control allows anyway.
        val service = if (key == "home" || key in FULL_CONTROL_KEYS) ready() else readyForeground()
        val ok = when (key) {
            "back" -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            "home" -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            "recents" -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
            "hide_keyboard" -> true.also { TextInput.hideKeyboard(service) }
            "enter" -> TextInput.pressEnter(allowedFocusedField(service))
            "notifications" -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            "quick_settings" -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
            else -> throw LabException.badRequest("unknown key \"$key\"; use ${KEYS.joinToString()}")
        }
        if (!ok) throw LabException(500, "key_failed", "global action $key failed")
    }

    /** Starts the app's launcher activity in a fresh task. Bound accessibility services may start activities from the background. */
    fun launch(pkg: String) {
        if (!allowlist.contains(pkg)) throw LabException.notAllowlisted(pkg)
        val service = ready()
        val intent = context.packageManager.getLaunchIntentForPackage(pkg)
            ?: throw LabException(404, "not_installed", "$pkg is not installed or has no launcher activity")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        service.startActivity(intent)
    }

    /**
     * [launch], then waits until [pkg] is in front and has drawn something readable, so the agent's next
     * call doesn't need its own wait. Returns how long that took (ms) and the screen's [summary].
     */
    suspend fun launchAndWait(pkg: String, timeoutMs: Long): Pair<Long, String> {
        val start = SystemClock.elapsedRealtime()
        launch(pkg)
        val deadline = start + timeoutMs
        while (foregroundPackage() != pkg) {
            if (SystemClock.elapsedRealtime() >= deadline) {
                val hint = systemScreen(foregroundPackage())?.let { "; $it is in front" }.orEmpty()
                throw LabException.timeout("$pkg did not come to the front within ${timeoutMs}ms$hint")
            }
            delay(POLL_MS)
        }
        // The first frame is often a splash or an empty container: give it a moment to show text.
        val settleBy = minOf(deadline, SystemClock.elapsedRealtime() + SETTLE_MS)
        var screen = summary()
        while (screen == ScreenSummary.EMPTY && SystemClock.elapsedRealtime() < settleBy) {
            delay(POLL_MS)
            screen = summary()
        }
        return (SystemClock.elapsedRealtime() - start) to screen
    }

    // endregion

    companion object {
        /** Keys that open system UI: only with full control. */
        val FULL_CONTROL_KEYS = listOf("notifications", "quick_settings")
        val KEYS = listOf("back", "home", "recents", "enter", "hide_keyboard") + FULL_CONTROL_KEYS

        private const val POLL_MS = 250L
        private const val FOREGROUND_ATTEMPTS = 4
        private const val SETTLE_MS = 2_000L
        private const val MAX_DEPTH = 200
    }
}
