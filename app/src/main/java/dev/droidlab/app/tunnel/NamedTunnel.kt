package dev.droidlab.app.tunnel

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Base64

/**
 * A Cloudflare named tunnel: a fixed [hostname] on the owner's own domain, run with the connector
 * [token] from the Cloudflare dashboard. Unlike a quick tunnel, the URL survives restarts.
 */
data class NamedTunnel(val hostname: String, val token: String) {

    val url get() = "https://$hostname"

    /** Never print the token. */
    override fun toString() = "NamedTunnel($hostname)"

    companion object {
        private const val MAX_TOKEN = 4096
        private val LABEL = Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")
        private val UUID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

        /** "https://Lab.Example.com/" → "lab.example.com"; null if it isn't a DNS name with a dot. */
        fun parseHostname(input: String): String? {
            val host = input.trim().lowercase().removePrefix("https://").removePrefix("http://").trimEnd('/').removeSuffix(".")
            if (host.length > 253) return null
            val labels = host.split('.')
            return host.takeIf { labels.size >= 2 && labels.all(LABEL::matches) && labels.last().any(Char::isLetter) }
        }

        /**
         * The token, also when the dashboard's whole install command was pasted (its last word).
         * It is base64 JSON {"a": account, "t": tunnel id, "s": secret}, as cloudflared reads it.
         */
        fun parseToken(input: String): String? {
            val token = input.trim().split(Regex("\\s+")).last()
            if (token.length > MAX_TOKEN) return null
            val json = runCatching {
                Json.parseToJsonElement(String(Base64.getDecoder().decode(token))) as JsonObject
            }.getOrNull() ?: return null
            fun field(name: String) = (json[name] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            val ok = field("a").isNotEmpty() && UUID.matches(field("t")) && field("s").isNotEmpty()
            return token.takeIf { ok }
        }
    }
}
