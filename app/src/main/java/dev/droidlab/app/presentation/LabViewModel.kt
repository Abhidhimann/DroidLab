package dev.droidlab.app.presentation

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.droidlab.app.BuildConfig
import dev.droidlab.app.graph
import dev.droidlab.app.server.ServerState
import dev.droidlab.app.service.LabAccessibilityService
import dev.droidlab.app.service.LabForegroundService
import dev.droidlab.app.tunnel.NamedTunnel
import dev.droidlab.app.tunnel.TunnelManager
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

class LabViewModel(application: Application) : AndroidViewModel(application) {

    private val app get() = getApplication<Application>()
    private val graph = application.graph

    private val _state = MutableStateFlow(LabState(portInput = graph.prefs.port.value.toString()))
    val state: StateFlow<LabState> = _state.asStateFlow()

    private val _effects = Channel<LabEffect>(Channel.BUFFERED)
    val effects: Flow<LabEffect> = _effects.receiveAsFlow()

    init {
        viewModelScope.launch { graph.serverState.collect { s -> _state.update { it.copy(server = s) } } }
        viewModelScope.launch { graph.tokens.token.collect { t -> _state.update { it.copy(token = t) } } }
        viewModelScope.launch { graph.tokens.viewToken.collect { t -> _state.update { it.copy(viewToken = t) } } }
        viewModelScope.launch { graph.allowlist.packages.collect { p -> _state.update { it.copy(allowlist = p.sorted()) } } }
        viewModelScope.launch { graph.allowlist.fullControl.collect { on -> _state.update { it.copy(fullControl = on) } } }
        viewModelScope.launch { graph.callLog.entries.collect { l -> _state.update { it.copy(log = l) } } }
        viewModelScope.launch { graph.callLog.rejected.collect { r -> _state.update { it.copy(rejected = r) } } }
        viewModelScope.launch { LabAccessibilityService.connected.collect { on -> _state.update { it.copy(accessibilityOn = on) } } }
        viewModelScope.launch { graph.prefs.autoConfirmInstall.collect { on -> _state.update { it.copy(autoConfirmInstall = on) } } }
        viewModelScope.launch { graph.tunnel.state.collect { t -> _state.update { it.copy(tunnel = t) } } }
        viewModelScope.launch { graph.tunnel.log.collect { l -> _state.update { it.copy(tunnelLog = l.takeLast(TUNNEL_LOG_LINES)) } } }
        viewModelScope.launch { graph.prefs.builtInTunnel.collect { on -> _state.update { it.copy(builtInTunnel = on) } } }
        viewModelScope.launch { graph.tokens.namedTunnel.collect { t -> _state.update { it.copy(namedHost = t?.hostname) } } }
        _state.update { it.copy(tunnelAvailable = graph.tunnel.isAvailable) }
        refreshPermissions()
    }

    fun onIntent(intent: LabIntent) {
        when (intent) {
            LabIntent.StartServer -> startServer()
            LabIntent.StopServer -> LabForegroundService.stop(app)
            is LabIntent.PortChanged -> _state.update { it.copy(portInput = intent.value.filter(Char::isDigit).take(5), portError = null) }
            LabIntent.ToggleTokenVisible -> _state.update { it.copy(tokenVisible = !it.tokenVisible) }
            LabIntent.CopyToken -> copy("DEVICE_LAB_TOKEN", graph.tokens.token.value, sensitive = true)
            LabIntent.CopyViewToken -> copy("Live view token", graph.tokens.viewToken.value, sensitive = true)
            LabIntent.RotateToken -> {
                graph.tokens.rotate()
                graph.uploadTickets.clear()
                emit(LabEffect.Toast("Both tokens rotated; links and .env lines handed out so far no longer work"))
            }
            LabIntent.CopyTunnelCommand -> copy("Tunnel command", _state.value.tunnelCommand, sensitive = false)
            LabIntent.CopyTunnelUrl -> tunnelUrl()?.let { copy("DEVICE_LAB_URL", it, sensitive = false) }
            LabIntent.CopyEnv -> tunnelUrl()?.let { url ->
                // The .env format the cloud environment's variables box takes.
                copy("DEVICE_LAB_URL and DEVICE_LAB_TOKEN", "DEVICE_LAB_URL=$url\nDEVICE_LAB_TOKEN=${graph.tokens.token.value}", sensitive = true)
            }
            // Registers the phone once for every project (user scope), so no repo needs a skill or script.
            // `claude mcp add` refuses a name that already exists, so drop any older entry first: the command
            // can then be rerun after a restart (new quick-tunnel URL) or a Rotate (new token).
            LabIntent.CopyMcpCommand -> tunnelUrl()?.let { url ->
                val command = "claude mcp remove --scope user droidlab 2>/dev/null; " +
                    "claude mcp add --transport http --scope user droidlab $url/mcp " +
                    "--header \"Authorization: Bearer ${graph.tokens.token.value}\""
                copy("MCP command", command, sensitive = true)
            }
            // The mcpServers shape most MCP clients read (.mcp.json, Cursor, …).
            LabIntent.CopyMcpJson -> tunnelUrl()?.let { url ->
                val json = buildJsonObject {
                    putJsonObject("mcpServers") {
                        putJsonObject("droidlab") {
                            put("type", "http")
                            put("url", "$url/mcp")
                            putJsonObject("headers") { put("Authorization", "Bearer ${graph.tokens.token.value}") }
                        }
                    }
                }
                copy("MCP JSON", prettyJson.encodeToString(JsonObject.serializer(), json), sensitive = true)
            }
            LabIntent.CopyLiveView -> liveViewUrl()?.let { copy("Live view link", it, sensitive = true) }
            LabIntent.ShareLiveView -> liveViewUrl()?.let { url ->
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
                emit(LabEffect.Launch(Intent.createChooser(send, "Share live view link")))
            }
            is LabIntent.SetBuiltInTunnel -> setBuiltInTunnel(intent.enabled)
            LabIntent.EditNamedTunnel -> _state.update { it.copy(editingNamed = true) }
            is LabIntent.NamedHostChanged -> _state.update { it.copy(namedHostInput = intent.value, namedError = null) }
            is LabIntent.NamedTokenChanged -> _state.update { it.copy(namedTokenInput = intent.value, namedError = null) }
            LabIntent.SaveNamedTunnel -> saveNamedTunnel()
            LabIntent.CancelNamedTunnel -> closeNamedEditor()
            LabIntent.RemoveNamedTunnel -> setNamedTunnel(null)
            is LabIntent.NewPackageChanged -> _state.update { it.copy(newPackage = intent.value.trim(), newPackageError = null) }
            LabIntent.AddPackage -> addPackage()
            is LabIntent.RemovePackage -> graph.allowlist.remove(intent.pkg)
            is LabIntent.SetFullControl ->
                if (intent.enabled) _state.update { it.copy(confirmFullControl = true) } else graph.allowlist.setFullControl(false)
            LabIntent.ConfirmFullControl -> {
                graph.allowlist.setFullControl(true)
                _state.update { it.copy(confirmFullControl = false) }
            }
            LabIntent.DismissFullControl -> _state.update { it.copy(confirmFullControl = false) }
            is LabIntent.SetAutoConfirmInstall -> graph.prefs.setAutoConfirmInstall(intent.enabled)
            LabIntent.ClearLog -> graph.callLog.clear()
            LabIntent.RefreshPermissions -> refreshPermissions()
            LabIntent.OpenAccessibilitySettings -> emit(LabEffect.Launch(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)))
            LabIntent.OpenAppInfo -> emit(LabEffect.Launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri())))
            LabIntent.OpenInstallSources -> emit(LabEffect.Launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, packageUri())))
            LabIntent.RequestBatteryExemption -> requestBatteryExemption()
            LabIntent.RequestNotifications -> requestNotifications()
            LabIntent.OpenSource -> emit(LabEffect.Launch(Intent(Intent.ACTION_VIEW, BuildConfig.SOURCE_URL.toUri())))
        }
    }

    private fun startServer() {
        val port = _state.value.portInput.toIntOrNull()
        if (port == null || port !in 1024..65535) {
            _state.update { it.copy(portError = "Use a port from 1024 to 65535") }
            return
        }
        graph.prefs.setPort(port)
        if (!_state.value.notificationsAllowed) requestNotifications()
        LabForegroundService.start(app)
    }

    private fun tunnelUrl(): String? = (_state.value.tunnel as? TunnelManager.State.Running)?.url

    /** The view token travels in the URL fragment: browsers never send it to the server or to Cloudflare. */
    private fun liveViewUrl(): String? = tunnelUrl()?.let { "$it/view#${graph.tokens.viewToken.value}" }

    /** Applies right away when the server is running. */
    private fun setBuiltInTunnel(enabled: Boolean) {
        graph.prefs.setBuiltInTunnel(enabled)
        val running = graph.serverState.value as? ServerState.Running ?: return
        viewModelScope.launch { if (enabled) graph.tunnel.start(running.port) else graph.tunnel.stop() }
    }

    private fun saveNamedTunnel() {
        val host = NamedTunnel.parseHostname(_state.value.namedHostInput)
        val token = NamedTunnel.parseToken(_state.value.namedTokenInput)
        when {
            host == null -> _state.update { it.copy(namedError = "Invalid hostname") }
            token == null -> _state.update { it.copy(namedError = "Invalid token") }
            else -> {
                setNamedTunnel(NamedTunnel(host, token))
                closeNamedEditor()
            }
        }
    }

    private fun closeNamedEditor() =
        _state.update { it.copy(editingNamed = false, namedHostInput = "", namedTokenInput = "", namedError = null) }

    /** Restarts a running tunnel so the change applies right away. */
    private fun setNamedTunnel(tunnel: NamedTunnel?) {
        graph.tokens.setNamedTunnel(tunnel)
        val running = graph.serverState.value as? ServerState.Running ?: return
        if (graph.prefs.builtInTunnel.value) viewModelScope.launch { graph.tunnel.restart(running.port) }
    }

    private fun addPackage() {
        val pkg = _state.value.newPackage
        if (graph.allowlist.add(pkg)) {
            _state.update { it.copy(newPackage = "", newPackageError = null) }
        } else {
            _state.update { it.copy(newPackageError = "Not allowed: invalid name, DroidLab itself, or a system helper (Settings, installer, permissions)") }
        }
    }

    // ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS is fine here: this app must keep a server alive.
    @SuppressLint("BatteryLife")
    private fun requestBatteryExemption() {
        emit(LabEffect.Launch(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri())))
    }

    private fun hasNotificationPermission() = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Asks for the permission; if it's granted but notifications or the server's channel are off, opens Settings. */
    private fun requestNotifications() {
        if (!hasNotificationPermission()) {
            emit(LabEffect.RequestNotificationPermission)
            return
        }
        LabForegroundService.createChannel(app)
        val manager = NotificationManagerCompat.from(app)
        val intent = if (manager.areNotificationsEnabled()) {
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_CHANNEL_ID, LabForegroundService.CHANNEL_ID)
        } else {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        }
        emit(LabEffect.Launch(intent.putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName)))
    }

    private fun refreshPermissions() {
        val manager = NotificationManagerCompat.from(app)
        // The permission alone isn't enough: notifications can be off for the app or for the server's channel.
        val notifications = hasNotificationPermission() && manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(LabForegroundService.CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
        _state.update {
            it.copy(
                canInstallPackages = app.packageManager.canRequestPackageInstalls(),
                batteryUnrestricted = app.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(app.packageName),
                notificationsAllowed = notifications,
            )
        }
    }

    private fun copy(label: String, text: String, sensitive: Boolean) {
        val clip = ClipData.newPlainText(label, text)
        if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Keeps the token out of the clipboard preview overlay.
            clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        }
        app.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        // Android 13+ shows its own "copied" confirmation.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) emit(LabEffect.Toast("$label copied"))
    }

    private fun packageUri() = Uri.fromParts("package", app.packageName, null)

    private fun emit(effect: LabEffect) {
        _effects.trySend(effect)
    }

    private companion object {
        const val TUNNEL_LOG_LINES = 6
        val prettyJson = Json { prettyPrint = true }
    }
}
