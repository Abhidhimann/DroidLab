package dev.droidlab.app.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Recent API calls, shown on screen so the owner sees what the agent did. Never holds the token. */
class CallLog {

    data class Entry(val timeMillis: Long, val method: String, val path: String, val status: Int, val durationMs: Long)

    /** Calls without a valid token, counted rather than listed: anyone with the URL could otherwise flood the list. */
    data class Rejected(val count: Int, val lastMillis: Long)

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    private val _rejected = MutableStateFlow(Rejected(0, 0))
    val rejected: StateFlow<Rejected> = _rejected.asStateFlow()

    fun add(entry: Entry) = _entries.update { (listOf(entry) + it).take(MAX) }

    fun addRejected(timeMillis: Long) = _rejected.update { Rejected(it.count + 1, timeMillis) }

    fun clear() {
        _entries.value = emptyList()
        _rejected.value = Rejected(0, 0)
    }

    private companion object {
        const val MAX = 200
    }
}
