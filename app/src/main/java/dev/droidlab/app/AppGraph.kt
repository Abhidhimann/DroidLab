package dev.droidlab.app

import android.content.Context
import dev.droidlab.app.core.CallLog
import dev.droidlab.app.core.LabPrefs
import dev.droidlab.app.device.ApkInstaller
import dev.droidlab.app.device.DeviceController
import dev.droidlab.app.device.SettingsAutomation
import dev.droidlab.app.flow.FlowRunner
import dev.droidlab.app.flow.RunStore
import dev.droidlab.app.oauth.FileOAuthStore
import dev.droidlab.app.oauth.LoginLimiter
import dev.droidlab.app.oauth.OAuthServer
import dev.droidlab.app.security.PackageAllowlist
import dev.droidlab.app.security.TokenStore
import dev.droidlab.app.security.UploadTickets
import dev.droidlab.app.server.ServerState
import dev.droidlab.app.tunnel.TunnelManager
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/** Hand-wired app singletons (no DI framework: the graph is small). */
class AppGraph(context: Context) {
    private val app = context.applicationContext

    val prefs = LabPrefs(app)
    val tokens by lazy { TokenStore(app) }
    val allowlist = PackageAllowlist(app)
    val callLog = CallLog()
    val serverState = MutableStateFlow<ServerState>(ServerState.Stopped)

    val device = DeviceController(app, allowlist)
    val installer = ApkInstaller(app, allowlist, prefs, device)
    val settingsAutomation = SettingsAutomation(app, allowlist, device)
    val runs = RunStore(app)
    val flows = FlowRunner(device, settingsAutomation, runs)
    val tunnel = TunnelManager(app) { tokens.namedTunnel.value }
    val uploadTickets = UploadTickets()
    val oauth by lazy { OAuthServer(FileOAuthStore(File(app.filesDir, "oauth.json"))) }
    val loginLimiter = LoginLimiter()
}
