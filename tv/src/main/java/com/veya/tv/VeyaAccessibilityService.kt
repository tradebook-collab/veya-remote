package com.veya.tv

import android.accessibilityservice.AccessibilityService
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.util.Base64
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
                "UP" -> dpad(AccessibilityService.GLOBAL_ACTION_DPAD_UP)
                "DOWN" -> dpad(AccessibilityService.GLOBAL_ACTION_DPAD_DOWN)
                "LEFT" -> dpad(AccessibilityService.GLOBAL_ACTION_DPAD_LEFT)
                "RIGHT" -> dpad(AccessibilityService.GLOBAL_ACTION_DPAD_RIGHT)
                "OK" -> dpad(AccessibilityService.GLOBAL_ACTION_DPAD_CENTER)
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

    private fun dpad(actionId: Int): String {
        if (Build.VERSION.SDK_INT < 33) return "DPAD_REQUIRES_ANDROID_13_OR_NEWER"
        return action(actionId)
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
            val foundNode = findEditable(child)
            if (foundNode != null) return foundNode
        }
        return null
    }

    override fun onDestroy() {
        if (active === this) active = null
        super.onDestroy()
    }
}
