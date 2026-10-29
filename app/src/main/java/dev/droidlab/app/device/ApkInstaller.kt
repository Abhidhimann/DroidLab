package dev.droidlab.app.device

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.IntentCompat
import android.view.accessibility.AccessibilityNodeInfo
import dev.droidlab.app.core.LabException
import dev.droidlab.app.core.LabPrefs
import dev.droidlab.app.security.PackageAllowlist
import dev.droidlab.app.service.LabAccessibilityService
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Installs an APK file through PackageInstaller. The first install of a package shows Android's
 * confirmation once; after that DroidLab is the installer of record and updates are silent
 * (USER_ACTION_NOT_REQUIRED + update ownership). When confirmation is needed and auto-confirm is
 * on, the accessibility service taps "Install"/"Update" on the system installer.
 */
class ApkInstaller(
    private val context: Context,
    private val allowlist: PackageAllowlist,
    private val prefs: LabPrefs,
    private val device: DeviceController,
) {

    data class Result(val packageName: String, val versionCode: Long, val versionName: String?)

    suspend fun install(apk: File): Result {
        val pm = context.packageManager
        val archive = pm.getPackageArchiveInfo(apk.path, 0)
            ?: throw LabException(400, "invalid_apk", "upload is not a valid APK (${apk.length()} bytes)")
        val pkg = archive.packageName
        if (!allowlist.contains(pkg)) throw LabException.notAllowlisted(pkg)
        if (!pm.canRequestPackageInstalls()) {
            throw LabException(503, "install_not_allowed", "allow \"Install unknown apps\" for DroidLab in Settings")
        }

        val installer = pm.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(pkg)
            setSize(apk.length())
            setInstallReason(PackageManager.INSTALL_REASON_USER)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) setRequestUpdateOwnership(true)
        }
        // Auto-confirm is for updates only: a first install keeps the owner's tap as the human gate, so a token
        // holder can't put an arbitrary APK named like an allowlisted app on a phone that doesn't have it yet.
        val confirmLabel = if (prefs.autoConfirmInstall.value && isInstalled(pkg)) archiveLabel(archive, apk) else null
        val sessionId = installer.createSession(params)
        val events = Channel<Intent>(Channel.UNLIMITED)
        pending[sessionId] = events
        try {
            installer.openSession(sessionId).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite("base.apk", 0, apk.length()).use { out ->
                        input.copyTo(out, BUFFER)
                        session.fsync(out)
                    }
                }
                session.commit(resultSender(sessionId))
            }
            awaitResult(events, pkg, confirmLabel)
            // What was just installed is the archive itself (and package visibility may hide the installed app).
            return Result(pkg, archive.longVersionCode, archive.versionName)
        } catch (e: Exception) {
            runCatching { installer.abandonSession(sessionId) }
            throw e
        } finally {
            pending.remove(sessionId)
        }
    }

    private fun isInstalled(pkg: String): Boolean = runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess

    /** The label the installer dialog shows for this APK, so auto-confirm only taps the dialog for this app. */
    private fun archiveLabel(archive: PackageInfo, apk: File): String? {
        val info = archive.applicationInfo ?: return null
        info.sourceDir = apk.path
        info.publicSourceDir = apk.path
        return runCatching { info.loadLabel(context.packageManager).toString() }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private suspend fun awaitResult(events: Channel<Intent>, pkg: String, confirmLabel: String?) = coroutineScope {
        // Launched on this outer scope: a child of withTimeoutOrNull's scope would keep it open until the timeout.
        val scope = this
        var autoConfirm: Job? = null
        try {
            val finished = withTimeoutOrNull(TIMEOUT_MS) {
                while (true) {
                    val intent = events.receive()
                    val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                    when (status) {
                        PackageInstaller.STATUS_SUCCESS -> break
                        PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                            askUser(intent)
                            if (confirmLabel != null && autoConfirm == null) autoConfirm = scope.launch { autoConfirm(confirmLabel) }
                        }
                        else -> throw failure(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
                    }
                }
                true
            }
            if (finished == null) {
                throw LabException.timeout("install of $pkg did not finish within ${TIMEOUT_MS / 1000}s (confirmation not tapped?)")
            }
        } finally {
            autoConfirm?.cancel()
        }
    }

    private fun askUser(statusIntent: Intent) {
        val confirm = IntentCompat.getParcelableExtra(statusIntent, Intent.EXTRA_INTENT, Intent::class.java) ?: return
        // It comes from the system's PackageInstaller through our own PendingIntent, but a nested intent is
        // still checked before launch: only the installer's confirmation, and never with URI grants attached.
        if (confirm.action != ACTION_CONFIRM_INSTALL) {
            Log.w(TAG, "ignoring unexpected confirmation intent ${confirm.action}")
            return
        }
        confirm.flags = confirm.flags and URI_GRANT_FLAGS.inv()
        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Only the accessibility service may start activities while DroidLab is in the background.
        (LabAccessibilityService.instance ?: context).startActivity(confirm)
    }

    /** Taps the system installer's confirm button, only while the installer shows a dialog naming [label]. */
    private suspend fun autoConfirm(label: String) = coroutineScope {
        val button = Selector(text = CONFIRM_BUTTON)
        val appName = Selector(text = Regex.escape(label))
        while (isActive) {
            val service = device.serviceOrNull()
            val foreground = service?.rootInActiveWindow?.packageName?.toString()
            val dialogForThisApp = service != null && foreground in PackageAllowlist.INSTALLER_PACKAGES &&
                device.find(service, appName, helpers = true).any { it.packageName?.toString() == foreground }
            if (dialogForThisApp) {
                device.find(service!!, button, helpers = true).firstOrNull { it.isEnabled && it.packageName?.toString() == foreground }
                    ?.let { node ->
                        var target: AccessibilityNodeInfo? = node
                        while (target != null && !target.isClickable) target = target.parent
                        target?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    }
            }
            delay(CONFIRM_POLL_MS)
        }
    }

    private fun failure(status: Int, message: String?): LabException {
        val text = message ?: "status $status"
        return if (text.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE") || text.contains("signatures do not match", ignoreCase = true)) {
            LabException(
                422, "signature_mismatch",
                "INSTALL_FAILED_UPDATE_INCOMPATIBLE: the installed app is signed with a different key. " +
                    "Build with the same (stable) debug keystore, or uninstall the app on the phone first. ($text)",
            )
        } else {
            LabException(422, "install_failed", "PackageInstaller status $status: $text")
        }
    }

    private fun resultSender(sessionId: Int) = PendingIntent.getBroadcast(
        context,
        sessionId,
        Intent(context, InstallResultReceiver::class.java).setAction(ACTION_RESULT).putExtra(EXTRA_SESSION, sessionId),
        // Mutable: the installer adds the status extras.
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    ).intentSender

    companion object {
        private const val TAG = "ApkInstaller"
        const val ACTION_RESULT = "dev.droidlab.app.INSTALL_RESULT"
        const val EXTRA_SESSION = "droidlab_session"
        private const val BUFFER = 1 shl 16
        private const val TIMEOUT_MS = 180_000L
        private const val CONFIRM_POLL_MS = 500L
        private const val CONFIRM_BUTTON = "(?i)install|update|reinstall"
        /** PackageInstaller's confirmation action (not a public constant); seen on API 30–37. */
        private const val ACTION_CONFIRM_INSTALL = "android.content.pm.action.CONFIRM_INSTALL"
        private const val URI_GRANT_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION

        private val pending = ConcurrentHashMap<Int, Channel<Intent>>()

        fun deliver(intent: Intent) {
            val sessionId = intent.getIntExtra(EXTRA_SESSION, -1)
            val channel = pending[sessionId]
            if (channel == null) Log.w(TAG, "install result for unknown session $sessionId") else channel.trySend(intent)
        }
    }
}

class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ApkInstaller.ACTION_RESULT) ApkInstaller.deliver(intent)
    }
}
