package dev.droidlab.app.flow

import dev.droidlab.app.device.Selector

/** A point given in pixels or as a percentage of the screen ("50%,80%"). */
data class FlowPoint(val x: Float, val y: Float, val percent: Boolean) {
    override fun toString(): String = if (percent) "${x.fmt()}%,${y.fmt()}%" else "${x.fmt()},${y.fmt()}"

    private fun Float.fmt() = if (this % 1f == 0f) toInt().toString() else toString()
}

data class Flow(val appId: String?, val steps: List<FlowStep>)

/** The supported Maestro subset (brief §6.4). */
sealed interface FlowStep {
    data class LaunchApp(val appId: String, val clearState: Boolean, val stopApp: Boolean) : FlowStep
    data class StopApp(val appId: String) : FlowStep
    data class ClearState(val appId: String) : FlowStep
    data class TapOn(val selector: Selector?, val point: FlowPoint?, val optional: Boolean) : FlowStep
    data class InputText(val text: String) : FlowStep
    data class EraseText(val characters: Int) : FlowStep
    data object HideKeyboard : FlowStep
    data class PressKey(val key: String) : FlowStep
    data class AssertVisible(val selector: Selector, val visible: Boolean, val timeoutMs: Long, val optional: Boolean) : FlowStep
    data class Swipe(val from: FlowPoint, val to: FlowPoint, val durationMs: Long) : FlowStep
    data class TakeScreenshot(val name: String?) : FlowStep
    data class WaitForAnimationToEnd(val timeoutMs: Long) : FlowStep
}
