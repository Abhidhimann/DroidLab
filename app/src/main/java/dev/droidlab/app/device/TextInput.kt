package dev.droidlab.app.device

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.droidlab.app.core.LabException

/** Text entry into the focused field. Mirrors Maestro: inputText appends, eraseText removes from the end. */
object TextInput {

    fun focusedField(service: AccessibilityService): AccessibilityNodeInfo =
        service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: throw LabException(400, "no_focused_field", "no text field has focus; tap one first")

    fun type(service: AccessibilityService, field: AccessibilityNodeInfo, text: String, erase: Boolean) {
        val existing = if (erase) "" else field.visibleText().orEmpty()
        if (setText(field, existing + text)) return
        // Some custom fields ignore ACTION_SET_TEXT; paste works on most of them.
        val clipboard = service.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("droidlab", text))
        try {
            if (!field.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
                throw LabException(500, "type_failed", "field rejected both ACTION_SET_TEXT and ACTION_PASTE")
            }
        } finally {
            clipboard.clearPrimaryClip() // don't leave the agent's text in the owner's clipboard history
        }
    }

    /** The keyboard's action key (Search / Done / Send), without touching the keyboard. */
    fun pressEnter(field: AccessibilityNodeInfo): Boolean =
        field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)

    fun erase(field: AccessibilityNodeInfo, characters: Int) {
        val existing = field.visibleText().orEmpty()
        if (!setText(field, existing.dropLast(characters.coerceAtLeast(0)))) {
            throw LabException(500, "erase_failed", "field rejected ACTION_SET_TEXT")
        }
    }

    fun isKeyboardShowing(service: AccessibilityService): Boolean =
        service.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }

    /** Back closes the IME; only send it when the IME is up, or it would navigate instead. */
    fun hideKeyboard(service: AccessibilityService) {
        if (isKeyboardShowing(service)) service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
    }

    private fun setText(field: AccessibilityNodeInfo, value: String): Boolean {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        val cursor = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, value.length)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, value.length)
        }
        field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, cursor)
        return true
    }
}
