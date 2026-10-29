package dev.droidlab.app.flow

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** Flow artifacts under cache/runs/<id>/, served at /runs/<id>/<file>. Keeps the newest [KEEP] runs. */
class RunStore(context: Context) {

    private val root = File(context.cacheDir, "runs")

    fun newRun(): Pair<String, File> {
        prune()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val id = "$stamp-${UUID.randomUUID().toString().take(6)}"
        return id to File(root, id).apply { mkdirs() }
    }

    /** Null unless both parts are plain names, so `..` and slashes can't escape the runs folder. */
    fun file(runId: String, name: String): File? {
        if (!SAFE_NAME.matches(runId) || !SAFE_NAME.matches(name)) return null
        return File(File(root, runId), name).takeIf { it.isFile }
    }

    private fun prune() {
        root.listFiles()?.sortedByDescending { it.name }?.drop(KEEP - 1)?.forEach { it.deleteRecursively() }
    }

    companion object {
        private const val KEEP = 20
        val SAFE_NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,99}")

        /** A screenshot name → a safe file name. */
        fun fileName(name: String?, number: Int): String {
            val base = name?.substringAfterLast('/')?.removeSuffix(".png")
                ?.replace(Regex("[^A-Za-z0-9._-]"), "_")?.trim('_', '.')
                ?.take(80)
            return if (base.isNullOrEmpty()) "$number.png" else "$number-$base.png"
        }
    }
}
