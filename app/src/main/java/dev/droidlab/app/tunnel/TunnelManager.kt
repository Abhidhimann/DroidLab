package dev.droidlab.app.tunnel

import android.content.Context
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * Runs the bundled cloudflared (lib/arm64-v8a/libcloudflared.so) as a Cloudflare tunnel to the
 * local server, so no Termux is needed: a quick tunnel (random trycloudflare.com URL), or the
 * owner's [NamedTunnel] when one is set.
 *
 * The official binary is a static Go build whose DNS resolver reads /etc/resolv.conf, which
 * Android doesn't have, so every lookup fails. DroidLab does the two lookups that matter with
 * Android's resolver instead: the edge servers (passed as --edge IPs) and the quick-tunnel API
 * call (cloudflared's --quick-service points at [QuickTunnelRelay]). Its remaining lookups are
 * optional features and fail harmlessly. A named tunnel needs no API call, only the edges.
 */
class TunnelManager(private val context: Context, private val namedTunnel: () -> NamedTunnel?) {

    sealed interface State {
        data object Off : State
        data object Starting : State
        data class Running(val url: String) : State
        data class Failed(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _log = MutableStateFlow<List<String>>(emptyList())
    /** Recent cloudflared output, for the settings screen. */
    val log: StateFlow<List<String>> = _log.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var job: Job? = null

    private val binary get() = File(context.applicationInfo.nativeLibraryDir, BINARY)

    /** False on non-arm64 devices, where the binary isn't packaged. */
    val isAvailable: Boolean get() = binary.canExecute()

    fun start(localPort: Int) {
        scope.launch {
            lock.withLock {
                if (job?.isActive == true) return@withLock
                job = scope.launch { superviseTunnel(localPort) }
            }
        }
    }

    /** Picks up a changed tunnel setting. */
    suspend fun restart(localPort: Int) {
        stop()
        start(localPort)
    }

    suspend fun stop() = lock.withLock {
        job?.let { withContext(NonCancellable) { it.cancel(); it.join() } }
        job = null
        _state.value = State.Off
    }

    /** Restarts cloudflared if it dies (network loss, OEM process killer), with growing back-off. */
    private suspend fun superviseTunnel(localPort: Int) {
        var failures = 0
        while (scope.isActive) {
            val started = SystemClock.elapsedRealtime()
            val error = runCatching { runOnce(localPort) }.exceptionOrNull()
            if (error is CancellationException) throw error
            val message = error?.message ?: "cloudflared exited"
            Log.w(TAG, "tunnel stopped: $message")
            // A run that stayed up a while counts as healthy: reset the back-off.
            failures = if (SystemClock.elapsedRealtime() - started > HEALTHY_MS) 1 else failures + 1
            if (failures > MAX_FAILURES) {
                _state.value = State.Failed(message)
                return
            }
            _state.value = State.Failed("$message (retry ${failures}/$MAX_FAILURES)")
            delay(BACKOFF_MS * failures)
        }
    }

    private suspend fun runOnce(localPort: Int) {
        check(isAvailable) { "built-in tunnel isn't available on this device (needs arm64)" }
        _state.value = State.Starting
        val edges = resolveEdges()
        namedTunnel()?.let { return runNamed(it, edges) }
        // The relay is only needed for cloudflared's one quick-tunnel request; it closes once the URL is printed
        // (and in any case when the process ends), so the unauthenticated local port isn't open for the whole run.
        val relay = QuickTunnelRelay()
        try {
            val relayPort = relay.start()
            val command = buildList {
                add(binary.path)
                add("tunnel")
                add("--no-autoupdate")
                add("--quick-service"); add("http://127.0.0.1:$relayPort")
                edges.forEach { add("--edge"); add(it) }
                add("--url"); add("http://127.0.0.1:$localPort")
            }
            runProcess(command, env = emptyMap(), fixedUrl = null, onUrl = relay::close)
        } finally {
            relay.close()
        }
    }

    /** The hostname's ingress (service http://127.0.0.1:<port>) is set in the Cloudflare dashboard. */
    private suspend fun runNamed(tunnel: NamedTunnel, edges: List<String>) {
        val command = buildList {
            add(binary.path)
            add("tunnel")
            add("--no-autoupdate")
            edges.forEach { add("--edge"); add(it) }
            add("run")
        }
        // In the environment, not argv: other apps can't read it, and cloudflared doesn't log it.
        runProcess(command, env = mapOf("TUNNEL_TOKEN" to tunnel.token), fixedUrl = tunnel.url, onUrl = {}, secret = tunnel.token)
    }

    private suspend fun runProcess(
        command: List<String>,
        env: Map<String, String>,
        fixedUrl: String?,
        onUrl: () -> Unit,
        secret: String? = null,
    ) {
        val process = ProcessBuilder(command)
            .redirectErrorStream(true)
            .directory(context.filesDir)
            .apply {
                // cloudflared looks for ~/.cloudflared; give it a home it can write to.
                environment()["HOME"] = context.filesDir.path
                environment()["TMPDIR"] = context.cacheDir.path
                environment().putAll(env)
            }
            .start()
        coroutineScope {
            // Blocking reads ignore cancellation; destroying the process ends them.
            val reader = async(Dispatchers.IO) { readOutput(process, fixedUrl, secret, onUrl) }
            try {
                reader.await()
            } finally {
                withContext(NonCancellable) { destroy(process) }
            }
        }
    }

    /** Follows cloudflared's output until it exits; publishes the URL once a connection is registered. */
    private fun readOutput(process: Process, fixedUrl: String?, secret: String?, onUrl: () -> Unit) {
        var url: String? = fixedUrl
        process.inputStream.bufferedReader().useLines { lines ->
            for (line in lines) {
                appendLog(if (secret != null) line.replace(secret, "***") else line)
                if (fixedUrl == null) URL_PATTERN.find(line)?.let {
                    if (url == null) onUrl()
                    url = it.value
                }
                if (url != null && line.contains("Registered tunnel connection")) _state.value = State.Running(url!!)
            }
        }
        val code = process.waitFor()
        // 128+n: killed by signal n (e.g. 137 = SIGKILL from a process killer).
        val how = if (code > 128) "was killed (signal ${code - 128})" else "exited with code $code"
        error("cloudflared $how${lastError()?.let { ": $it" }.orEmpty()}")
    }

    private fun resolveEdges(): List<String> {
        val addresses = EDGE_HOSTS.flatMap { host ->
            runCatching { InetAddress.getAllByName(host).toList() }.getOrDefault(emptyList())
        }
        if (addresses.isEmpty()) error("can't resolve Cloudflare's edge servers (no network?)")
        // IPv4 first: more networks route it. A few addresses per region are plenty.
        return addresses.sortedBy { it is Inet6Address }.distinct().take(MAX_EDGES).map {
            if (it is Inet6Address) "[${it.hostAddress}]:$EDGE_PORT" else "${it.hostAddress}:$EDGE_PORT"
        }
    }

    private fun destroy(process: Process) {
        process.destroy()
        if (!process.waitFor(STOP_GRACE_S, TimeUnit.SECONDS)) process.destroyForcibly()
    }

    private fun appendLog(line: String) = _log.update { (it + line.take(MAX_LINE)).takeLast(MAX_LOG_LINES) }

    /** The last real error, skipping the expected failures of cloudflared's own DNS resolver (see class doc). */
    private fun lastError(): String? = _log.value
        .lastOrNull { (" ERR " in it || "failed" in it) && "[::1]:53" !in it }
        ?.substringAfter(" ERR ")

    private companion object {
        const val TAG = "TunnelManager"
        const val BINARY = "libcloudflared.so"
        val EDGE_HOSTS = listOf("region1.v2.argotunnel.com", "region2.v2.argotunnel.com")
        const val EDGE_PORT = 7844
        const val MAX_EDGES = 6
        val URL_PATTERN = Regex("https://[a-z0-9-]+\\.trycloudflare\\.com")
        const val MAX_FAILURES = 5
        const val BACKOFF_MS = 5_000L
        const val HEALTHY_MS = 5 * 60_000L
        const val STOP_GRACE_S = 3L
        const val MAX_LOG_LINES = 200
        const val MAX_LINE = 300
    }
}
