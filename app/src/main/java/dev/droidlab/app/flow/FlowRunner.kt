package dev.droidlab.app.flow

import android.os.SystemClock
import dev.droidlab.app.core.LabException
import dev.droidlab.app.device.DeviceController
import dev.droidlab.app.device.SettingsAutomation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File

/** Runs a flow step by step and reports in the device-lab shape (brief §6.1). The caller holds the device lock. */
class FlowRunner(
    private val device: DeviceController,
    private val settings: SettingsAutomation,
    private val runs: RunStore,
) {

    @Serializable
    data class Report(
        val passed: Boolean,
        val seconds: Double,
        @SerialName("run_id") val runId: String,
        val output: String,
        val artifacts: List<String>,
    )

    private class Run(val id: String, val dir: File) {
        val log = StringBuilder()
        val artifacts = mutableListOf<String>()
        var shots = 0
        fun log(line: String) {
            log.append(line).append('\n')
        }
    }

    suspend fun run(source: String): Report {
        val started = SystemClock.elapsedRealtime()
        val (id, dir) = runs.newRun()
        val run = Run(id, dir)
        val passed = try {
            val flow = FlowParser.parse(source)
            run.log("flow: ${flow.steps.size} steps${flow.appId?.let { ", appId $it" }.orEmpty()}")
            withTimeout(FLOW_TIMEOUT_MS) {
                flow.steps.forEachIndexed { i, step ->
                    run.log("[${i + 1}] ${describe(step)}")
                    execute(run, step)
                }
            }
            true
        } catch (e: FlowParseException) {
            run.log("FAILED: ${e.message}")
            false
        } catch (e: TimeoutCancellationException) {
            run.log("FAILED: flow timed out after ${FLOW_TIMEOUT_MS / 1000} s")
            screenshotQuietly(run)
            false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            run.log("FAILED: ${(e as? LabException)?.code?.let { "[$it] " }.orEmpty()}${e.message}")
            screenshotQuietly(run)
            false
        }
        run.log(if (passed) "PASSED" else "FAILED")
        val seconds = (SystemClock.elapsedRealtime() - started) / 100 / 10.0
        return Report(passed, seconds, id, run.log.toString(), run.artifacts)
    }

    private suspend fun execute(run: Run, step: FlowStep) {
        when (step) {
            is FlowStep.LaunchApp -> {
                if (step.clearState) settings.clearData(step.appId) else if (step.stopApp) settings.forceStop(step.appId)
                device.launch(step.appId)
                delay(LAUNCH_SETTLE_MS)
            }
            is FlowStep.StopApp -> if (!settings.forceStop(step.appId)) run.log("    (was not running)")
            is FlowStep.ClearState -> if (!settings.clearData(step.appId)) run.log("    (nothing to clear)")
            is FlowStep.TapOn -> {
                if (step.point != null) {
                    val (x, y) = toPixels(step.point)
                    device.tap(x, y)
                } else {
                    try {
                        run.log("    tapped ${device.tap(step.selector!!, TAP_TIMEOUT_MS)}")
                    } catch (e: LabException) {
                        if (step.optional && e.code == "not_found") run.log("    (optional, not found)") else throw e
                    }
                }
                delay(ACTION_SETTLE_MS)
            }
            is FlowStep.InputText -> device.type(step.text, erase = false).also { delay(ACTION_SETTLE_MS) }
            is FlowStep.EraseText -> device.erase(step.characters).also { delay(ACTION_SETTLE_MS) }
            FlowStep.HideKeyboard -> device.key("hide_keyboard").also { delay(ACTION_SETTLE_MS) }
            is FlowStep.PressKey -> device.key(step.key).also { delay(ACTION_SETTLE_MS) }
            is FlowStep.AssertVisible -> if (!device.waitFor(step.selector, step.visible, step.timeoutMs)) {
                val what = when {
                    step.visible -> "not visible"
                    !device.isAllowed(device.foregroundPackage()) -> "can't be confirmed gone (foreground app not allowlisted)"
                    else -> "still visible"
                }
                if (step.optional) {
                    run.log("    (optional) ${step.selector} $what")
                } else {
                    throw LabException(408, "assertion_failed", "${step.selector} $what after ${step.timeoutMs} ms")
                }
            }
            is FlowStep.Swipe -> {
                val (fx, fy) = toPixels(step.from)
                val (tx, ty) = toPixels(step.to)
                device.swipe(fx, fy, tx, ty, step.durationMs)
                delay(ACTION_SETTLE_MS)
            }
            is FlowStep.TakeScreenshot -> screenshot(run, step.name)
            is FlowStep.WaitForAnimationToEnd -> waitForStableTree(step.timeoutMs)
        }
    }

    private suspend fun screenshot(run: Run, name: String?) {
        val shot = device.screenshot(1f)
        run.shots++
        val file = File(run.dir, RunStore.fileName(name, run.shots))
        file.writeBytes(shot.png)
        run.artifacts += "/runs/${run.id}/${file.name}"
        val notes = buildList {
            if (shot.redacted > 0) add("${shot.redacted} system window(s) blacked out")
            if (shot.blank) add("all black: secure window?")
        }
        run.log("    saved ${file.name}${if (notes.isEmpty()) "" else " (${notes.joinToString("; ")})"}")
    }

    private suspend fun screenshotQuietly(run: Run) {
        runCatching { screenshot(run, "failure") }
            .onFailure { if (it is CancellationException) throw it else run.log("    (no failure screenshot: ${it.message})") }
    }

    /** Waits until two consecutive UI trees are identical, or [timeoutMs]. */
    private suspend fun waitForStableTree(timeoutMs: Long) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var previous: String? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            val current = runCatching { device.hierarchy().toString() }.getOrNull()
            if (current != null && current == previous) return
            previous = current
            delay(STABLE_POLL_MS)
        }
    }

    private fun toPixels(point: FlowPoint): Pair<Float, Float> {
        if (!point.percent) return point.x to point.y
        val size = device.screenSize()
        return (size.x * point.x / 100f).coerceAtMost(size.x - 1f) to (size.y * point.y / 100f).coerceAtMost(size.y - 1f)
    }

    private fun describe(step: FlowStep): String = when (step) {
        is FlowStep.LaunchApp -> "launchApp ${step.appId}${if (step.clearState) " (clearState)" else ""}"
        is FlowStep.StopApp -> "stopApp ${step.appId}"
        is FlowStep.ClearState -> "clearState ${step.appId}"
        is FlowStep.TapOn -> "tapOn ${step.selector ?: step.point}"
        is FlowStep.InputText -> "inputText \"${step.text}\""
        is FlowStep.EraseText -> "eraseText ${step.characters}"
        FlowStep.HideKeyboard -> "hideKeyboard"
        is FlowStep.PressKey -> "pressKey ${step.key}"
        is FlowStep.AssertVisible -> "${if (step.visible) "assertVisible" else "assertNotVisible"} ${step.selector}"
        is FlowStep.Swipe -> "swipe ${step.from} → ${step.to}"
        is FlowStep.TakeScreenshot -> "takeScreenshot ${step.name.orEmpty()}"
        is FlowStep.WaitForAnimationToEnd -> "waitForAnimationToEnd"
    }

    private companion object {
        const val FLOW_TIMEOUT_MS = 600_000L
        const val TAP_TIMEOUT_MS = 10_000L
        const val ACTION_SETTLE_MS = 300L
        const val LAUNCH_SETTLE_MS = 500L
        const val STABLE_POLL_MS = 300L
    }
}
