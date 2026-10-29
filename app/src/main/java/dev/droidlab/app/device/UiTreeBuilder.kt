package dev.droidlab.app.device

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * AccessibilityNodeInfo → Maestro-style hierarchy JSON (brief §6.3). Booleans are the strings
 * "true"/"false", as in Maestro. Nodes not visible to the user are dropped with their subtree,
 * like `uiautomator dump`.
 *
 * Nodes are not recycled: from API 33 recycle() is a no-op, and before that skipping it only
 * means the nodes aren't returned to the pool.
 */
object UiTreeBuilder {

    /** A root with no attributes whose children are the window roots, as Maestro reports multi-window screens. */
    fun build(windowRoots: List<AccessibilityNodeInfo>): JsonObject = node(
        attributes = JsonObject(emptyMap()),
        children = windowRoots.mapNotNull { toJson(it, depth = 0) },
    )

    private fun toJson(info: AccessibilityNodeInfo, depth: Int): JsonObject? {
        if (!info.isVisibleToUser || depth > MAX_DEPTH) return null
        val bounds = Rect().also(info::getBoundsInScreen)
        val children = (0 until info.childCount).mapNotNull { i -> info.getChild(i)?.let { toJson(it, depth + 1) } }
        return node(attributesOf(info, bounds), children)
    }

    private fun attributesOf(info: AccessibilityNodeInfo, bounds: Rect) = JsonObject(
        linkedMapOf(
            "text" to str(info.visibleText()),
            "accessibilityText" to str(info.contentDescription?.toString()),
            "hintText" to str(info.hintText?.toString()),
            "resource-id" to str(info.viewIdResourceName),
            "class" to str(info.className?.toString()),
            "bounds" to str(formatBounds(bounds)),
            "clickable" to bool(info.isClickable),
            "enabled" to bool(info.isEnabled),
            "focused" to bool(info.isFocused),
            "checked" to bool(info.isChecked),
        )
    )

    fun formatBounds(r: Rect): String = "[${r.left},${r.top}][${r.right},${r.bottom}]"

    private fun node(attributes: JsonObject, children: List<JsonObject>) =
        JsonObject(mapOf("attributes" to attributes, "children" to JsonArray(children)))

    private fun str(value: String?) = JsonPrimitive(value.orEmpty())
    private fun bool(value: Boolean) = JsonPrimitive(value.toString())

    private const val MAX_DEPTH = 200
}

/** The node's text, or null while an empty field is only showing its hint. */
fun AccessibilityNodeInfo.visibleText(): String? =
    if (isShowingHintText) null else text?.toString()
