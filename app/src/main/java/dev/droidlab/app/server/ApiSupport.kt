package dev.droidlab.app.server

import dev.droidlab.app.core.LabException
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respondText
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.jvm.javaio.copyTo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.File

val LabJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

suspend fun ApplicationCall.respondJson(element: JsonElement, status: HttpStatusCode = HttpStatusCode.OK) =
    respondText(LabJson.encodeToString(JsonElement.serializer(), element), ContentType.Application.Json, status)

suspend fun ApplicationCall.respondOk(extra: Map<String, Any?> = emptyMap()) = respondJson(
    buildJsonObject {
        put("ok", true)
        extra.forEach { (k, v) ->
            when (v) {
                null -> Unit
                is Number -> put(k, v)
                is Boolean -> put(k, v)
                else -> put(k, v.toString())
            }
        }
    }
)

suspend fun ApplicationCall.respondError(status: Int, code: String, message: String) = respondJson(
    buildJsonObject {
        put("ok", false)
        put("error", message)
        put("code", code)
    },
    HttpStatusCode.fromValue(status),
)

suspend inline fun <reified T> ApplicationCall.receiveJson(): T {
    val text = receiveTextLimited(MAX_JSON_BYTES)
    return try {
        LabJson.decodeFromString<T>(text.ifBlank { "{}" })
    } catch (e: Exception) {
        throw LabException.badRequest("invalid JSON body: ${e.message?.lineSequence()?.firstOrNull()}")
    }
}

const val MAX_JSON_BYTES = 64L * 1024

/** Reads at most [maxBytes] of the body (413 beyond), so a huge body can't exhaust memory. */
suspend fun ApplicationCall.receiveTextLimited(maxBytes: Long): String = receiveChannel().readTextLimited(maxBytes)

suspend fun ByteReadChannel.readTextLimited(maxBytes: Long): String {
    val out = ByteArrayOutputStream()
    if (copyTo(out, limit = maxBytes + 1) > maxBytes) {
        throw LabException(413, "too_large", "body is larger than ${maxBytes / 1024} KB")
    }
    return out.toString(Charsets.UTF_8.name())
}

fun ApplicationCall.requiredQuery(name: String): String =
    request.queryParameters[name]?.takeIf { it.isNotBlank() } ?: throw LabException.badRequest("missing ?$name=")

/** Streams the request body to [file]; 413 when it exceeds [maxBytes]. Never holds the body in memory. */
suspend fun ApplicationCall.receiveToFile(file: File, maxBytes: Long): Long {
    file.parentFile?.mkdirs()
    val written = file.outputStream().use { out -> receiveChannel().copyTo(out, limit = maxBytes + 1) }
    if (written > maxBytes) {
        file.delete()
        throw LabException(413, "too_large", "body is larger than ${maxBytes / (1024 * 1024)} MB")
    }
    if (written == 0L) {
        file.delete()
        throw LabException.badRequest("empty body")
    }
    return written
}
