package dev.droidlab.app.security

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * One-time upload tickets for the MCP `install` tool. An MCP client can't send a 50 MB APK as a tool
 * argument (the model would have to write it out), so the tool hands back a URL with a ticket in it and
 * the agent uploads the file with curl. A ticket allows one `POST /install/upload/<ticket>` and nothing
 * else, expires after [ttlMillis], and is gone as soon as it is used, whether the install works or not.
 * Kept in memory only: a restart or a token rotation drops them all.
 */
class UploadTickets(
    private val ttlMillis: Long = DEFAULT_TTL_MS,
    private val maxOpen: Int = MAX_OPEN,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val random = SecureRandom()
    private val open = LinkedHashMap<String, Long>() // ticket -> expiry

    /** A new ticket. The oldest open one is dropped when [maxOpen] are outstanding. */
    @Synchronized
    fun issue(): String {
        prune()
        while (open.size >= maxOpen) open.remove(open.keys.first())
        val bytes = ByteArray(32).also { random.nextBytes(it) }
        val ticket = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        open[ticket] = clock() + ttlMillis
        return ticket
    }

    /** True once per valid, unexpired ticket. The comparison doesn't stop early on a partial match. */
    @Synchronized
    fun redeem(candidate: String): Boolean {
        prune()
        val bytes = candidate.toByteArray()
        val match = open.keys.firstOrNull { MessageDigest.isEqual(it.toByteArray(), bytes) } ?: return false
        open.remove(match)
        return true
    }

    @Synchronized
    fun clear() = open.clear()

    private fun prune() {
        val now = clock()
        open.entries.removeAll { it.value <= now }
    }

    companion object {
        const val DEFAULT_TTL_MS = 10 * 60 * 1000L
        const val MAX_OPEN = 8
        val SHAPE = Regex("[A-Za-z0-9_-]{43}")
    }
}
