package dev.droidlab.app.device

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A short, readable version of the [UiTreeBuilder] hierarchy: what a person would read on the screen and what
 * they could tap, one line each, in screen order. A fraction of the size of the full tree, so it is quicker for
 * the agent to read; the full tree is still there when it needs ids or bounds.
 *
 *     Welcome back
 *     [field] Email @540,812
 *     [button] Sign in @540,1203
 *     [button, checked] Remember me @180,1340
 */
object ScreenSummary {

    const val EMPTY = "(nothing readable on screen)"

    fun of(tree: JsonObject, maxLines: Int = MAX_LINES): String {
        val lines = mutableListOf<String>()
        fun walk(node: JsonObject, insideTarget: Boolean) {
            val a = node["attributes"] as? JsonObject ?: JsonObject(emptyMap())
            val label = a.s("text") ?: a.s("accessibilityText") ?: a.s("hintText")
            val field = a.s("class")?.endsWith("EditText") == true
            val target = a.s("clickable") == "true" || field
            val children = (node["children"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            if (target) {
                // A clickable row usually holds its text in a child: name the target after it, once.
                val name = label ?: children.firstNotNullOfOrNull(::firstLabel) ?: a.s("resource-id")?.substringAfter(":id/")
                if (name != null) {
                    val flags = buildList {
                        add(if (field) "field" else "button")
                        if (a.s("checked") == "true") add("checked")
                        if (a.s("enabled") == "false") add("disabled")
                    }.joinToString(", ")
                    lines += "[$flags] ${clip(name)}${center(a.s("bounds"))}"
                }
            } else if (label != null && !insideTarget) {
                lines += clip(label)
            }
            children.forEach { walk(it, insideTarget || target) }
        }
        walk(tree, insideTarget = false)
        val deduped = lines.filterIndexed { i, line -> i == 0 || line != lines[i - 1] }
        if (deduped.isEmpty()) return EMPTY
        val shown = deduped.take(maxLines)
        val more = deduped.size - shown.size
        return (shown + listOfNotNull(if (more > 0) "… $more more lines; use the full hierarchy" else null)).joinToString("\n")
    }

    private fun firstLabel(node: JsonObject): String? {
        val a = node["attributes"] as? JsonObject
        a?.let { (it.s("text") ?: it.s("accessibilityText"))?.let { label -> return label } }
        return (node["children"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().firstNotNullOfOrNull(::firstLabel)
    }

    /** "[l,t][r,b]" → " @x,y", the point a tap would use. */
    private fun center(bounds: String?): String {
        val n = bounds?.let { BOUNDS.matchEntire(it) }?.groupValues?.drop(1)?.map(String::toInt) ?: return ""
        return " @${(n[0] + n[2]) / 2},${(n[1] + n[3]) / 2}"
    }

    private fun clip(s: String) = s.replace(Regex("\\s+"), " ").trim().let { if (it.length > MAX_LABEL) it.take(MAX_LABEL - 1) + "…" else it }

    private fun JsonObject.s(name: String) = (this[name] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }

    private val BOUNDS = Regex("\\[(-?\\d+),(-?\\d+)]\\[(-?\\d+),(-?\\d+)]")
    private const val MAX_LINES = 120
    private const val MAX_LABEL = 80
}
