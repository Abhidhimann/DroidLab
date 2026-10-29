package dev.droidlab.app.device

import dev.droidlab.app.core.LabException

/**
 * Finds elements the way Maestro does: [text] must equal, or full-match as a regex, the node's
 * text, content description or hint; [id] full-matches the resource id. [index] picks among
 * several matches, in on-screen order (top window first, then tree order).
 */
data class Selector(
    val text: String? = null,
    val id: String? = null,
    val index: Int = 0,
) {
    init {
        require(text != null || id != null) { "selector needs text or id" }
        require(index >= 0) { "index must be >= 0" }
    }

    private val textRegex = text?.let(::toRegex)
    private val idRegex = id?.let(::toRegex)

    fun matches(nodeText: String?, description: String?, hint: String?, resourceId: String?): Boolean {
        if (text != null && listOf(nodeText, description, hint).none { matchesValue(text, textRegex, it) }) return false
        if (id != null && !matchesValue(id, idRegex, resourceId)) return false
        return true
    }

    override fun toString(): String = buildString {
        text?.let { append("text=\"$it\"") }
        id?.let { if (isNotEmpty()) append(", "); append("id=\"$it\"") }
        if (index > 0) append(", index=$index")
    }

    private companion object {
        const val MATCH_BUDGET_NS = 100_000_000L // 100 ms per value

        /** Invalid regexes (e.g. "Save (draft") still work as plain text. */
        fun toRegex(pattern: String): Regex? =
            runCatching { Regex(pattern, setOf(RegexOption.DOT_MATCHES_ALL)) }.getOrNull()

        fun matchesValue(pattern: String, regex: Regex?, value: String?): Boolean {
            if (value.isNullOrEmpty()) return false
            if (value == pattern || regex == null) return value == pattern
            return matchesWithin(regex, value, MATCH_BUDGET_NS)
        }
    }
}

/**
 * Full-matches [regex] against [value], failing with 400 after [budgetNs]. Selector regexes come
 * from the caller and matching can't be cancelled, so a catastrophic pattern would otherwise hold
 * the device lock forever.
 */
internal fun matchesWithin(regex: Regex, value: String, budgetNs: Long): Boolean = try {
    regex.matches(DeadlineCharSequence(value, System.nanoTime() + budgetNs))
} catch (e: RegexTimeout) {
    throw LabException.badRequest("selector regex \"${regex.pattern}\" is too slow (catastrophic backtracking?)")
}

private class RegexTimeout : RuntimeException()

/** The regex engine reads every char through [get], so checking the clock there bounds its run time. */
private class DeadlineCharSequence(private val inner: CharSequence, private val deadline: Long) : CharSequence {
    override val length get() = inner.length

    override fun get(index: Int): Char {
        if (System.nanoTime() > deadline) throw RegexTimeout()
        return inner[index]
    }

    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
        DeadlineCharSequence(inner.subSequence(startIndex, endIndex), deadline)

    override fun toString() = inner.toString()
}
