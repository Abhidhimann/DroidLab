package dev.droidlab.app.presentation

import android.content.Intent
import dev.droidlab.app.core.CallLog
import dev.droidlab.app.server.ServerState
import dev.droidlab.app.tunnel.TunnelManager

data class LabState(
    val server: ServerState = ServerState.Stopped,
    val portInput: String = "",
    val portError: String? = null,
    val token: String = "",
    val viewToken: String = "",
    val tokenVisible: Boolean = false,
    val accessibilityOn: Boolean = false,
    val canInstallPackages: Boolean = false,
    val batteryUnrestricted: Boolean = false,
    val notificationsAllowed: Boolean = false,
    val autoConfirmInstall: Boolean = true,
    val allowlist: List<String> = emptyList(),
    val fullControl: Boolean = false,
    val confirmFullControl: Boolean = false,
    val newPackage: String = "",
    val newPackageError: String? = null,
    val log: List<CallLog.Entry> = emptyList(),
    val rejected: CallLog.Rejected = CallLog.Rejected(0, 0),
    val tunnel: TunnelManager.State = TunnelManager.State.Off,
    val tunnelAvailable: Boolean = false,
    val builtInTunnel: Boolean = true,
    val tunnelLog: List<String> = emptyList(),
    /** Set named tunnel's hostname; null: quick tunnel. */
    val namedHost: String? = null,
    val editingNamed: Boolean = false,
    val namedHostInput: String = "",
    val namedTokenInput: String = "",
    val namedError: String? = null,
) {
    val isRunning get() = server is ServerState.Running || server is ServerState.Starting
    val tunnelCommand get() = "cloudflared tunnel --url http://localhost:${portInput.ifBlank { "8000" }}"
}

sealed interface LabIntent {
    data object StartServer : LabIntent
    data object StopServer : LabIntent
    data class PortChanged(val value: String) : LabIntent
    data object ToggleTokenVisible : LabIntent
    data object CopyToken : LabIntent
    data object RotateToken : LabIntent
    data object CopyTunnelCommand : LabIntent
    data object CopyTunnelUrl : LabIntent
    data object CopyEnv : LabIntent
    data object CopyMcpCommand : LabIntent
    data object CopyMcpJson : LabIntent
    data object CopyConnectorUrl : LabIntent
    data object CopyLiveView : LabIntent
    data object ShareLiveView : LabIntent
    data object CopyViewToken : LabIntent
    data class SetBuiltInTunnel(val enabled: Boolean) : LabIntent
    data object EditNamedTunnel : LabIntent
    data class NamedHostChanged(val value: String) : LabIntent
    data class NamedTokenChanged(val value: String) : LabIntent
    data object SaveNamedTunnel : LabIntent
    data object CancelNamedTunnel : LabIntent
    data object RemoveNamedTunnel : LabIntent
    data class NewPackageChanged(val value: String) : LabIntent
    data object AddPackage : LabIntent
    data class RemovePackage(val pkg: String) : LabIntent
    /** Turning it on asks first ([ConfirmFullControl] / [DismissFullControl]); turning it off is immediate. */
    data class SetFullControl(val enabled: Boolean) : LabIntent
    data object ConfirmFullControl : LabIntent
    data object DismissFullControl : LabIntent
    data class SetAutoConfirmInstall(val enabled: Boolean) : LabIntent
    data object ClearLog : LabIntent
    data object RefreshPermissions : LabIntent
    data object OpenAccessibilitySettings : LabIntent
    data object OpenAppInfo : LabIntent
    data object OpenInstallSources : LabIntent
    data object RequestBatteryExemption : LabIntent
    data object RequestNotifications : LabIntent
    data object OpenSource : LabIntent
}

sealed interface LabEffect {
    data class Toast(val message: String) : LabEffect
    data class Launch(val intent: Intent) : LabEffect
    data object RequestNotificationPermission : LabEffect
}
