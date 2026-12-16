package dev.droidlab.app.oauth

import android.util.Log
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Keeps OAuth clients and hashed refresh tokens in the app's private files (excluded from backups), written
 * atomically so a crash mid-write can't lose every sign-in.
 */
class FileOAuthStore(private val file: File) : OAuthStore {

    override fun load(): OAuthState = runCatching {
        if (file.exists()) json.decodeFromString(OAuthState.serializer(), file.readText()) else OAuthState()
    }.getOrElse {
        Log.w(TAG, "unreadable OAuth state, starting empty: ${it.javaClass.simpleName}")
        OAuthState()
    }

    override fun save(state: OAuthState) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(json.encodeToString(OAuthState.serializer(), state))
        if (!tmp.renameTo(file)) Log.w(TAG, "couldn't save OAuth state")
    }

    private companion object {
        const val TAG = "FileOAuthStore"
        val json = Json { ignoreUnknownKeys = true }
    }
}
