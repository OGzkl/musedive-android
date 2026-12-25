// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.a11y

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import gg.neighbor.musedive.core.command.ScreenItem
import gg.neighbor.musedive.core.command.ScreenItems
import gg.neighbor.musedive.core.command.ScreenSnapshot

/**
 * Reads the visible windows' accessibility trees into screen texts with their boxes in dp (DESIGN.md 7.2).
 * Password fields are never read; texts under a window that covers them (a dialog, the notification shade) are
 * left out, as they are not visible.
 */
class ScreenTreeReader(private val service: AccessibilityService, private val display: DisplayInfo) {
    fun read(): ScreenSnapshot {
        val size = display.sizeDp()
        val raw = mutableListOf<ScreenItem>()
        val covering = mutableListOf<Rect>()
        val packages = mutableSetOf<String>()
        var keyboard = false
        var incomplete = false
        // Topmost first, so each window knows what lies above it.
        for (window in service.windows.sortedByDescending { it.layer }) {
            when (window.type) {
                AccessibilityWindowInfo.TYPE_INPUT_METHOD -> {
                    // Its keys are not read, but what lies under them is hidden all the same.
                    keyboard = true
                    covering += Rect().also(window::getBoundsInScreen)
                    continue
                }
                AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> continue
            }
            val bounds = Rect().also(window::getBoundsInScreen)
            val root = window.root ?: continue
            val app = root.packageName?.toString()?.also(packages::add)
            val budget = intArrayOf(MAX_NODES)
            collect(root, Scope(bounds, covering.toList(), app), raw, budget)
            if (budget[0] < 0) incomplete = true
            covering += bounds
        }
        val active = service.rootInActiveWindow?.packageName?.toString()
        return ScreenSnapshot(size.x, size.y, ScreenItems.arrange(raw, size.x, size.y, full = true), active, keyboard, packages,
            protectedContent = ScreenItems.protected(raw), incomplete = incomplete)
    }

    /** The window being read: its bounds, the windows above it and its app. */
    private class Scope(val window: Rect, val above: List<Rect>, val app: String?)

    private fun collect(node: AccessibilityNodeInfo, scope: Scope, out: MutableList<ScreenItem>, budget: IntArray,
        parentId: String? = null, row: Int? = null, list: String? = null, path: String = "root", depth: Int = 0) {
        if (depth > 80) { budget[0] = -1; return }
        if (budget[0]-- <= 0) return
        val rowIndex = node.collectionItemInfo?.rowIndex?.takeIf { it >= 0 } ?: row
        val id = node.viewIdResourceName?.takeIf { it.startsWith(scope.app + ":id/") && it.length <= 120 }
        val container = if (node.isScrollable) path else list
        if (node.isVisibleToUser) item(node, scope)?.let {
            out.add(it.copy(within = parentId, row = rowIndex, listKey = list))
        }
        for (i in 0 until node.childCount) {
            if (budget[0] <= 0) { budget[0] = -1; break }
            val child = node.getChild(i) ?: continue
            collect(child, scope, out, budget, id ?: parentId, rowIndex, container, "$path/$i", depth + 1)
        }
    }

    private fun item(node: AccessibilityNodeInfo, scope: Scope): ScreenItem? {
        val window = scope.window
        val above = scope.above
        val password = node.isPassword
        val showingHint = node.isShowingHintText
        val own = if (password) "" else node.text?.toString()?.takeIf { !showingHint }.orEmpty()
        val hintText = node.hintText?.toString().orEmpty()
        val (text, hint) = when {
            password -> ScreenItems.PASSWORD_TEXT to false
            own.isNotBlank() -> own to false
            node.isEditable && (showingHint || hintText.isNotBlank()) -> (hintText.ifBlank { node.text?.toString().orEmpty() }) to true
            else -> node.contentDescription?.toString().orEmpty() to false
        }
        if (text.isBlank() && !node.isEditable && !node.isClickable) return null
        val box = Rect().also(node::getBoundsInScreen)
        if (!box.intersect(window)) return null
        if (above.any { it.contains(box.centerX(), box.centerY()) }) return null
        val d = display.density().toDouble()
        return ScreenItem(
            text = text,
            left = box.left / d,
            top = box.top / d,
            right = box.right / d,
            bottom = box.bottom / d,
            editable = node.isEditable,
            focused = node.isFocused,
            checked = isChecked(node),
            selected = node.isSelected,
            hint = hint,
            password = password,
            windowId = node.windowId,
            role = node.className?.toString()?.substringAfterLast('.')?.take(64),
            enabled = node.isEnabled,
            clickable = node.isClickable,
            scrollable = node.isScrollable,
            description = if (password) null else node.contentDescription?.toString()?.take(160),
            placeholder = if (password) null else hintText.takeIf { it.isNotBlank() }?.take(160),
            row = node.collectionItemInfo?.rowIndex?.takeIf { it >= 0 },
            column = node.collectionItemInfo?.columnIndex?.takeIf { it >= 0 },
            ref = node,
            app = scope.app,
            resourceId = if (password) null else node.viewIdResourceName?.takeIf {
                it.length <= 120 && it.startsWith(scope.app + ":id/")
            },
        )
    }

    private fun isChecked(node: AccessibilityNodeInfo): Boolean =
        if (Build.VERSION.SDK_INT >= 36) node.checked == AccessibilityNodeInfo.CHECKED_STATE_TRUE
        else @Suppress("DEPRECATION") node.isChecked

    private companion object {
        /** Bounds the walk of a pathological tree (a huge list); real screens have a few hundred nodes. */
        const val MAX_NODES = 4_000
    }
}
