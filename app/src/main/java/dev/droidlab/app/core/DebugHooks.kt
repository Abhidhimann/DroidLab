package dev.droidlab.app.core

import android.content.Context
import android.content.Intent
import dev.droidlab.app.BuildConfig
import dev.droidlab.app.graph
import dev.droidlab.app.service.LabForegroundService
import java.io.File

/**
 * Debug builds only: launch extras that let an emulator test harness (CI, scripts/security-check.sh) start
 * the server and read the tokens without driving the UI. With a debuggable app, `adb run-as` can read the
 * app's files anyway, so this adds no access that adb doesn't already have. Inert in release builds.
 *
 *   am start -n dev.droidlab.app/.MainActivity --ez droidlab.debug.start_server true --ez droidlab.debug.export_token true
 *   run-as dev.droidlab.app cat files/debug-token.txt   # line 1: bearer token, line 2: view token
 */
object DebugHooks {
    private const val EXTRA_START_SERVER = "droidlab.debug.start_server"
    private const val EXTRA_EXPORT_TOKEN = "droidlab.debug.export_token"

    fun handle(context: Context, intent: Intent?) {
        if (!BuildConfig.DEBUG || intent == null) return
        if (intent.getBooleanExtra(EXTRA_EXPORT_TOKEN, false)) {
            val tokens = context.graph.tokens
            File(context.filesDir, "debug-token.txt").writeText(tokens.token.value + "\n" + tokens.viewToken.value + "\n")
        }
        if (intent.getBooleanExtra(EXTRA_START_SERVER, false)) LabForegroundService.start(context)
    }
}
