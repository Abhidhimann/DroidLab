package dev.droidlab.app.security

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Apps the agent may see, control, install and launch. Everything else (chats, banking,
 * notifications, Settings) is refused with 403. DroidLab itself can never be added: its screen
 * shows the token.
 *
 * System helpers (Settings, package installer, permission controller) are deliberately not in
 * this list: only DroidLab's own automation touches them (force-stop / clear / install confirm),
 * never the public routes. Otherwise a token holder could browse Settings, or install an APK
 * named like an absent helper package and grant it permissions.
 *
 * [fullControl] is the owner's opt-out of all of that: every app and system screen (Settings, permission
 * dialogs, the notification shade, the keyboard) counts as allowlisted. DroidLab itself still never does.
 * Only the owner can switch it, on the phone; no route or tool changes it.
 */
class PackageAllowlist(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val ownPackage = context.packageName
    private val _packages = MutableStateFlow(prefs.getStringSet(KEY, null)?.toSet() ?: DEFAULTS)
    val packages: StateFlow<Set<String>> = _packages.asStateFlow()

    private val _fullControl = MutableStateFlow(prefs.getBoolean(KEY_FULL_CONTROL, false))
    val fullControl: StateFlow<Boolean> = _fullControl.asStateFlow()

    fun contains(pkg: String?): Boolean =
        pkg != null && pkg != ownPackage && (_fullControl.value || pkg in _packages.value)

    fun setFullControl(enabled: Boolean) {
        _fullControl.value = enabled
        prefs.edit { putBoolean(KEY_FULL_CONTROL, enabled) }
    }

    /** Returns false when [pkg] isn't a valid package name, is DroidLab itself, or is a system helper. */
    fun add(pkg: String): Boolean {
        val name = pkg.trim()
        if (name == ownPackage || name in HELPERS || !PACKAGE_NAME.matches(name)) return false
        save(_packages.value + name)
        return true
    }

    fun remove(pkg: String) = save(_packages.value - pkg)

    private fun save(set: Set<String>) {
        _packages.value = set
        prefs.edit { putStringSet(KEY, set) }
    }

    companion object {
        private const val PREFS = "droidlab_allowlist"
        private const val KEY = "user_packages"
        private const val KEY_FULL_CONTROL = "full_control"
        private val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

        val INSTALLER_PACKAGES = setOf("com.google.android.packageinstaller", "com.android.packageinstaller")
        const val SETTINGS_PACKAGE = "com.android.settings"
        val HELPERS = INSTALLER_PACKAGES + SETTINGS_PACKAGE +
            setOf("com.google.android.permissioncontroller", "com.android.permissioncontroller")
        /** Empty until the owner adds the app under test: nothing is controllable out of the box. */
        val DEFAULTS = emptySet<String>()
    }
}
