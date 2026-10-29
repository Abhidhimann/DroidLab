package dev.droidlab.app.core

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Plain (non-secret) settings. */
class LabPrefs(context: Context) {

    private val prefs = context.getSharedPreferences("droidlab_settings", Context.MODE_PRIVATE)

    private val _port = MutableStateFlow(prefs.getInt(KEY_PORT, DEFAULT_PORT))
    val port: StateFlow<Int> = _port.asStateFlow()

    /** Let the accessibility service tap "Install"/"Update" on the system installer for allowlisted APKs. */
    private val _autoConfirmInstall = MutableStateFlow(prefs.getBoolean(KEY_AUTO_CONFIRM, true))
    val autoConfirmInstall: StateFlow<Boolean> = _autoConfirmInstall.asStateFlow()

    /** Run the bundled cloudflared with the server (off: tunnel yourself, e.g. Termux). */
    private val _builtInTunnel = MutableStateFlow(prefs.getBoolean(KEY_TUNNEL, true))
    val builtInTunnel: StateFlow<Boolean> = _builtInTunnel.asStateFlow()

    fun setBuiltInTunnel(enabled: Boolean) {
        _builtInTunnel.value = enabled
        prefs.edit { putBoolean(KEY_TUNNEL, enabled) }
    }

    fun setPort(port: Int) {
        require(port in 1024..65535) { "port must be 1024..65535" }
        _port.value = port
        prefs.edit { putInt(KEY_PORT, port) }
    }

    fun setAutoConfirmInstall(enabled: Boolean) {
        _autoConfirmInstall.value = enabled
        prefs.edit { putBoolean(KEY_AUTO_CONFIRM, enabled) }
    }

    private companion object {
        const val KEY_PORT = "port"
        const val KEY_AUTO_CONFIRM = "auto_confirm_install"
        const val KEY_TUNNEL = "built_in_tunnel"
        const val DEFAULT_PORT = 8000
    }
}
