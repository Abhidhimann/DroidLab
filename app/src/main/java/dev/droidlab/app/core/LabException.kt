package dev.droidlab.app.core

/**
 * An API-level failure. The server turns it into `{"error": message, "code": code}` with [status].
 * Kept free of Ktor types so the device layer can throw it too.
 */
class LabException(
    val status: Int,
    val code: String,
    override val message: String,
) : RuntimeException(message) {
    companion object {
        fun badRequest(message: String) = LabException(400, "bad_request", message)
        fun notAllowlisted(pkg: String?) =
            LabException(403, "not_allowlisted", "package ${pkg ?: "<unknown>"} is not in the allowlist")
        fun busy() = LabException(409, "busy", "another request is using the device")
        fun timeout(message: String) = LabException(408, "timeout", message)
        fun accessibilityOff() =
            LabException(503, "accessibility_off", "accessibility service not enabled")
        fun screenLocked() = LabException(503, "screen_locked", "screen is off or locked")
    }
}
