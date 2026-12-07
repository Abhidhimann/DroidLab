package dev.droidlab.app.server.routes

import android.content.Context
import dev.droidlab.app.AppGraph
import dev.droidlab.app.core.LabException
import dev.droidlab.app.security.UploadTickets
import dev.droidlab.app.server.receiveToFile
import dev.droidlab.app.server.requiredQuery
import dev.droidlab.app.server.respondOk
import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

private const val MB = 1024L * 1024
private const val MAX_APK = 400 * MB
private const val MAX_CHUNK = 16 * MB
private const val MAX_CHUNKS = 100
private const val STALE_MS = 60 * 60 * 1000L
/** Parts waiting to be committed, across all upload ids. */
private const val MAX_PENDING = 2 * MAX_APK
private val UPLOAD_ID = Regex("[A-Za-z0-9-]{1,64}")

/**
 * POST /install takes the whole APK; for builds near the tunnel's ~100 MB request limit, send
 * 8 MB parts to /install/chunk and then call /install/commit. Bodies go to cache files, never memory.
 */
fun Route.installRoutes(context: Context, graph: AppGraph) {
    val uploads = File(context.cacheDir, "uploads")
    val chunks = File(context.cacheDir, "chunks")
    // One body on disk at a time: parallel 400 MB uploads could otherwise fill the phone's storage.
    val uploadLock = Mutex()

    suspend fun <T> oneUpload(block: suspend () -> T): T {
        if (!uploadLock.tryLock()) throw LabException.busy()
        try {
            return block()
        } finally {
            uploadLock.unlock()
        }
    }

    /** Call while holding the device lock. */
    suspend fun installFile(apk: File): Map<String, Any?> {
        val result = graph.installer.install(apk)
        return mapOf("package" to result.packageName, "versionCode" to result.versionCode, "versionName" to result.versionName)
    }

    suspend fun installBody(call: ApplicationCall) {
        // Leftovers from a run killed mid-install (e.g. the app was updated).
        withContext(Dispatchers.IO) { pruneStale(uploads) }
        val apk = File(uploads, "${UUID.randomUUID()}.apk")
        val result = oneUpload {
            try {
                call.receiveToFile(apk, MAX_APK)
                graph.device.exclusive { installFile(apk) }
            } finally {
                apk.delete()
            }
        }
        call.respondOk(result)
    }

    post("/install") { installBody(call) }

    /**
     * The MCP install_apk tool's one-time URL. The bearer check skips this path (LabServer), so the ticket is
     * redeemed here, before a byte of the body is read: a wrong ticket costs the caller nothing but a 401.
     */
    post("/install/upload/{ticket}") {
        val ticket = call.parameters["ticket"].orEmpty()
        if (!UploadTickets.SHAPE.matches(ticket) || !graph.uploadTickets.redeem(ticket)) {
            throw LabException(401, "unauthorized", "unknown, used or expired upload ticket; call install_apk again")
        }
        installBody(call)
    }

    post("/install/chunk") {
        val id = uploadId(call.requiredQuery("id"))
        val index = call.requiredQuery("index").toIntOrNull()?.takeIf { it in 0 until MAX_CHUNKS }
            ?: throw LabException.badRequest("index must be 0..${MAX_CHUNKS - 1}")
        val dir = File(chunks, id)
        val part = File(dir, "$index.part")
        val size = oneUpload {
            withContext(Dispatchers.IO) {
                pruneStale(chunks)
                val inThisUpload = dirSize(dir) - (part.takeIf { it.isFile }?.length() ?: 0)
                chunkAdmission(inThisUpload, dirSize(chunks) - inThisUpload)?.let { throw it }
            }
            call.receiveToFile(part, MAX_CHUNK)
        }
        call.respondOk(mapOf("id" to id, "index" to index, "bytes" to size))
    }

    post("/install/commit") {
        val id = uploadId(call.requiredQuery("id"))
        val dir = File(chunks, id)
        val apk = File(uploads, "$id.apk")
        // Lock first: if the device is busy the caller gets 409 and the chunks stay for a retry.
        val result = graph.device.exclusive {
            try {
                oneUpload { withContext(Dispatchers.IO) { assemble(id, dir, apk) } }
                installFile(apk).also { withContext(Dispatchers.IO) { dir.deleteRecursively() } }
            } finally {
                apk.delete()
            }
        }
        call.respondOk(result)
    }
}

private fun assemble(id: String, dir: File, apk: File) {
    val parts = dir.listFiles()?.mapNotNull { f -> f.name.removeSuffix(".part").toIntOrNull()?.let { it to f } }
        ?.sortedBy { it.first }
        ?: throw LabException(404, "unknown_upload", "no chunks uploaded for id $id")
    val missing = (0 until (parts.lastOrNull()?.first?.plus(1) ?: 0)).toSet() - parts.map { it.first }.toSet()
    if (parts.isEmpty() || missing.isNotEmpty()) {
        throw LabException.badRequest("upload $id is missing chunks ${missing.sorted()}")
    }
    if (parts.sumOf { it.second.length() } > MAX_APK) throw LabException(413, "too_large", "assembled APK exceeds limit")
    apk.parentFile?.mkdirs()
    apk.outputStream().use { out -> parts.forEach { (_, f) -> f.inputStream().use { it.copyTo(out) } } }
}

/** Why the next chunk may not be stored, given the bytes already held by this upload and by all others. */
fun chunkAdmission(inThisUpload: Long, pendingElsewhere: Long): LabException? = when {
    inThisUpload + MAX_CHUNK > MAX_APK ->
        LabException(413, "too_large", "this upload already holds ${inThisUpload / MB} MB; the APK limit is ${MAX_APK / MB} MB")
    inThisUpload + pendingElsewhere + MAX_CHUNK > MAX_PENDING ->
        LabException(507, "no_space", "too many uncommitted chunks (${(inThisUpload + pendingElsewhere) / MB} MB); commit or wait an hour")
    else -> null
}

private fun dirSize(dir: File): Long = dir.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

private fun uploadId(raw: String): String =
    raw.takeIf { UPLOAD_ID.matches(it) } ?: throw LabException.badRequest("id must match ${UPLOAD_ID.pattern}")

private fun pruneStale(chunks: File) {
    val cutoff = System.currentTimeMillis() - STALE_MS
    chunks.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.deleteRecursively() }
}
