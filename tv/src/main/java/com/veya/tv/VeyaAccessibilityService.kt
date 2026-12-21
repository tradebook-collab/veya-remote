package com.veya.tv

import android.accessibilityservice.AccessibilityService
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class VeyaAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile var active: VeyaAccessibilityService? = null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        active = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) { }

    override fun onInterrupt() { }

    fun executeRemoteCommand(commandLine: String): String {
        val separator = commandLine.indexOf('|')
        val command = if (separator >= 0) commandLine.substring(0, separator) else commandLine
        val payload = if (separator >= 0) commandLine.substring(separator + 1) else ""
        return try {
            when (command) {
                "UP" -> dpad(AccessibilityService.GLOBAL_ACTION_DPAD_UP, View.FOCUS_UP)
                "DOWN" -> dpad(AccessibilityService.GLOBAL_ACTION_DPAD_DOWN, View.FOCUS_DOWN)
                "LEFT" -> dpad(AccessibilityService.GLOBAL_ACTION_DPAD_LEFT, View.FOCUS_LEFT)
                "RIGHT" -> dpad(AccessibilityService.GLOBAL_ACTION_DPAD_RIGHT, View.FOCUS_RIGHT)
                "OK" -> pressFocusedItem()
                "BACK" -> action(AccessibilityService.GLOBAL_ACTION_BACK)
                "HOME" -> action(AccessibilityService.GLOBAL_ACTION_HOME)
                "POWER_MENU" -> action(AccessibilityService.GLOBAL_ACTION_POWER_DIALOG)
                "VOL_UP" -> volume(AudioManager.ADJUST_RAISE)
                "VOL_DOWN" -> volume(AudioManager.ADJUST_LOWER)
                "MUTE" -> volume(AudioManager.ADJUST_TOGGLE_MUTE)
                "TEXT" -> setFocusedText(payload)
                else -> "UNKNOWN_COMMAND"
            }
        } catch (e: Exception) {
            "ERROR:" + (e.message ?: "command failed")
        }
    }

    private fun dpad(globalAction: Int, focusDirection: Int): String {
        if (Build.VERSION.SDK_INT >= 33) {
            if (performGlobalAction(globalAction)) return "OK"
        }
        return moveAccessibilityFocus(focusDirection)
    }

    /*
     * Android 12 and older do not expose the global DPAD accessibility actions.
     * Use the active accessibility tree as a compatibility fallback: move focus
     * to the next visible focusable node, or scroll a scrollable container.
     */
    private fun moveAccessibilityFocus(direction: Int): String {
        val root = rootInActiveWindow ?: return "NO_ACTIVE_WINDOW"
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
            ?: findFocusedNode(root)
            ?: findFirstFocusable(root)

        val next = focused?.focusSearch(direction)
        if (next != null && next.isVisibleToUser) {
            try { next.performAction(AccessibilityNodeInfo.ACTION_SHOW_ON_SCREEN) } catch (_: Exception) { }
            val moved = next.performAction(AccessibilityNodeInfo.ACTION_FOCUS) ||
                next.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
            if (moved) return "FOCUS_MOVED"
        }

        val scrollable = findScrollableNode(root)
        if (scrollable != null) {
            val scrollAction = if (direction == View.FOCUS_UP || direction == View.FOCUS_LEFT) {
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            } else {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            }
            if (scrollable.performAction(scrollAction)) return "SCROLLED"
        }
        return "NO_DIRECTIONAL_FOCUS_TARGET"
    }

    private fun pressFocusedItem(): String {
        val root = rootInActiveWindow ?: return "NO_ACTIVE_WINDOW"
        var node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
            ?: findFocusedNode(root)
        if (node == null) node = findFirstClickable(root)
        var current = node
        while (current != null) {
            if (current.isClickable && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return "OK"
            }
            current = current.parent
        }
        return "NO_CLICKABLE_FOCUSED_ITEM"
    }

    private fun findFocusedNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isFocused || node.isAccessibilityFocused) return node
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            val found = findFocusedNode(child)
            if (found != null) return found
        }
        return null
    }

    private fun findFirstFocusable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isFocusable && node.isVisibleToUser) return node
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            val found = findFirstFocusable(child)
            if (found != null) return found
        }
        return null
    }

    private fun findFirstClickable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isClickable && node.isVisibleToUser) return node
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            val found = findFirstClickable(child)
            if (found != null) return found
        }
        return null
    }

    private fun findScrollableNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isScrollable && node.isVisibleToUser) return node
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            val found = findScrollableNode(child)
            if (found != null) return found
        }
        return null
    }

    private fun action(actionId: Int): String =
        if (performGlobalAction(actionId)) "OK" else "ACTION_NOT_AVAILABLE_ON_THIS_TV"

    private fun volume(direction: Int): String {
        val audio = getSystemService(AUDIO_SERVICE) as AudioManager
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
        return "OK"
    }

    private fun setFocusedText(encoded: String): String {
        val text = try {
            String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8)
        } catch (_: Exception) {
            return "INVALID_TEXT"
        }
        val root = rootInActiveWindow ?: return "NO_ACTIVE_TEXT_FIELD"
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findEditable(root)
        if (target == null || !target.isEditable) return "NO_ACTIVE_TEXT_FIELD"
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) "OK" else "TEXT_INSERT_NOT_SUPPORTED_BY_THIS_APP"
    }

    private fun findEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable && node.isFocused) return node
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            val found = findEditable(child)
            if (found != null) return found
        }
        return null
    }

    override fun onDestroy() {
        if (active === this) active = null
        super.onDestroy()
    }
}
