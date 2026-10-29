package dev.droidlab.app.device

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import dev.droidlab.app.core.LabException
import dev.droidlab.app.security.PackageAllowlist
import kotlinx.coroutines.delay

/**
 * Force-stop and clear-data by driving Settings → App info, since a normal app can't do either
 * to another app. FRAGILE: button labels and layout are OEM- and language-specific (written
 * against AOSP/Pixel English). Shizuku (`am force-stop`, `pm clear`) is the robust phase-3 path.
 */
class SettingsAutomation(
    private val context: Context,
    private val allowlist: PackageAllowlist,
    private val device: DeviceController,
) {

    /** Returns false when the app wasn't running (Force stop disabled). */
    suspend fun forceStop(pkg: String): Boolean {
        val service = openAppInfo(pkg)
        try {
            val button = awaitNode(service, Selector(text = "(?i)force stop"))
            if (!isActionable(button)) return false
            val bounds = boundsOf(button)
            device.click(service, button, helpers = true)
            device.click(service, awaitNode(service, Selector(text = "(?i)ok|force stop")) { boundsOf(it) != bounds }, helpers = true)
            delay(SETTLE_MS)
            return true
        } finally {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        }
    }

    /** Returns false when there was nothing to clear (Clear storage disabled). */
    suspend fun clearData(pkg: String): Boolean {
        val service = openAppInfo(pkg)
        try {
            device.click(service, awaitNode(service, Selector(text = "(?i)storage( (&|and) cache)?"), scroll = true), helpers = true)
            val clear = awaitNode(service, Selector(text = "(?i)clear (storage|data)"))
            if (!isActionable(clear)) return false
            val bounds = boundsOf(clear)
            device.click(service, clear, helpers = true)
            device.click(service, awaitNode(service, Selector(text = "(?i)ok|delete|clear")) { boundsOf(it) != bounds }, helpers = true)
            delay(SETTLE_MS)
            return true
        } finally {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        }
    }

    private suspend fun openAppInfo(pkg: String): AccessibilityService {
        if (!allowlist.contains(pkg)) throw LabException.notAllowlisted(pkg)
        // No "is it installed" check: package visibility hides allowlisted apps not declared in <queries>.
        val service = device.ready()
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        service.startActivity(intent)
        return service
    }

    /** Waits for a Settings node matching [selector] (and [accept]); with [scroll], scrolls the page while looking. */
    private suspend fun awaitNode(
        service: AccessibilityService,
        selector: Selector,
        scroll: Boolean = false,
        accept: (AccessibilityNodeInfo) -> Boolean = { true },
    ): AccessibilityNodeInfo {
        val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            device.find(service, selector, helpers = true)
                .firstOrNull { it.packageName?.toString() == PackageAllowlist.SETTINGS_PACKAGE && accept(it) }
                ?.let { return it }
            if (scroll) scrollForward(service)
            delay(POLL_MS)
        }
        throw LabException(
            404, "settings_ui_changed",
            "Settings automation could not find $selector: the app may not be installed, or this phone's Settings layout differs",
        )
    }

    private fun scrollForward(service: AccessibilityService) {
        fun firstScrollable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.isScrollable) return node
            for (i in 0 until node.childCount) node.getChild(i)?.let(::firstScrollable)?.let { return it }
            return null
        }
        device.allowedWindowRoots(service, helpers = true)
            .firstOrNull { it.packageName?.toString() == PackageAllowlist.SETTINGS_PACKAGE }
            ?.let(::firstScrollable)
            ?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
    }

    /** The label is often a TextView that stays "enabled" inside a disabled button, so ask the clickable ancestor. */
    private fun isActionable(node: AccessibilityNodeInfo): Boolean {
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) target = target.parent
        return (target ?: node).isEnabled
    }

    private fun boundsOf(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)

    private companion object {
        const val TIMEOUT_MS = 6_000L
        const val POLL_MS = 300L
        const val SETTLE_MS = 500L
    }
}
