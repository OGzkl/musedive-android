// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.a11y

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import gg.neighbor.musedive.core.command.TextField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Text entry into the focused field: set_text, paste and the accessibility input method (DESIGN.md 6.3). */
class TextEntry(private val service: AccessibilityService) {
    private data class Session(val node: AccessibilityNodeInfo, val service: AccessibilityService, val epoch: Long)
    private val epoch get() = (service as? PilotAccessibilityService)?.inputEpoch ?: 0L

    internal fun current(field: TextField): AccessibilityNodeInfo? {
        val session = field.ref as? Session ?: return null
        val node = session.node
        if (session.service !== service || session.epoch != epoch || !node.refresh() ||
            !node.isEditable || !node.isEnabled || !node.isFocused || node.isPassword != field.password ||
            node.windowId != service.rootInActiveWindow?.windowId ||
            node != service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) || session.epoch != epoch) return null
        return node
    }
    fun focused(): TextField? {
        val node = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return null
        return if (node.isEditable && node.isEnabled && node.windowId == service.rootInActiveWindow?.windowId)
            field(node) else null
    }

    fun reread(field: TextField): TextField? {
        val node = current(field) ?: return null
        return field(node).copy(ref = field.ref)
    }

    fun setText(field: TextField, value: String, caret: Int): Boolean {
        val node = current(field) ?: return false
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        if (current(field) != null) select(node, caret, caret)
        return true
    }

    /**
     * The clip is marked sensitive (Android 13+) so the system does not preview it. A password is taken off the
     * clipboard as soon as it is pasted: the paste reads the clip while the action runs, and below Android 13 the
     * keyboard's clipboard history would otherwise keep it in plain text.
     */
    suspend fun paste(field: TextField, text: String, replaceAll: Boolean): Boolean {
        val node = current(field) ?: return false
        val clip = ClipData.newPlainText("MuseHand", text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        }
        val clipboard = service.getSystemService(ClipboardManager::class.java)
        val set = withContext(Dispatchers.Main) { runCatching { clipboard.setPrimaryClip(clip) }.isSuccess }
        if (!set) return false
        val pasted = current(field) != null && (!replaceAll || select(node, 0, field.text.length)) &&
            current(field) != null && node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        if (field.password || node.isPassword) withContext(Dispatchers.Main) { runCatching { clear(clipboard) } }
        return pasted
    }

    private fun clear(clipboard: ClipboardManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) clipboard.clearPrimaryClip() else clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
    }

    fun imeCommit(field: TextField, text: String, replaceAll: Boolean): Boolean {
        if (current(field) == null) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val connection = service.inputMethod?.currentInputConnection ?: return false
        if (replaceAll) connection.setSelection(0, field.text.length)
        if (current(field) == null) return false
        connection.commitText(text, 1, null)
        return true
    }

    /** The field's own Enter action (Send, Search, Next…), else an Enter key from the input method. */
    fun enter(field: TextField): String? {
        val node = current(field) ?: return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val imeEnter = AccessibilityAction.ACTION_IME_ENTER
            if (node.actionList.any { it.id == imeEnter.id } && node.performAction(imeEnter.id)) return "ime_enter_action"
        }
        return if (current(field) != null && sendKey(KeyEvent.KEYCODE_ENTER)) "ime_key" else null
    }

    fun sendKey(keyCode: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val connection = service.inputMethod?.currentInputConnection ?: return false
        connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        return true
    }

    fun select(node: AccessibilityNodeInfo, start: Int, end: Int): Boolean {
        val args = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args)
    }

    private fun field(node: AccessibilityNodeInfo): TextField {
        val text = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        return TextField(text, node.textSelectionStart, node.textSelectionEnd, node.isPassword, Session(node, service, epoch), node.className?.toString())
    }
}
