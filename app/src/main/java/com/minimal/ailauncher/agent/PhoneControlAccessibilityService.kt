package com.minimal.ailauncher.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * Android AccessibilityService providing "phone-use eyes & hands" for the AI agent:
 * - Reads the active window's UI tree into numbered elements
 * - Taps elements or coordinates, types into fields, scrolls, and navigates (Back/Home)
 */
class PhoneControlAccessibilityService : AccessibilityService() {

    private val lastNodeSnapshot = ConcurrentHashMap<Int, Rect>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // On-demand screen inspection is performed when the agent calls dumpScreenTree()
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        lastNodeSnapshot.clear()
        super.onDestroy()
    }

    fun dumpScreenTree(maxNodes: Int = 80): String {
        if (isKilled) return "Phone-Use Hands kill switch is active."
        val root = rootInActiveWindow ?: return "No active window available."
        lastNodeSnapshot.clear()

        val sb = StringBuilder()
        val pkg = root.packageName?.toString() ?: "unknown"
        val metrics = resources.displayMetrics
        sb.appendLine("Active app: $pkg (screen ${metrics.widthPixels}x${metrics.heightPixels})")

        var nextId = 1
        fun traverse(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || nextId > maxNodes) return

            val text = node.text?.toString()?.trim()?.take(80).orEmpty()
            val desc = node.contentDescription?.toString()?.trim()?.take(80).orEmpty()
            val isInteractive = node.isClickable || node.isEditable || node.isScrollable || node.isCheckable
            val hasContent = text.isNotEmpty() || desc.isNotEmpty()

            if (node.isVisibleToUser && (isInteractive || hasContent)) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (rect.width() > 0 && rect.height() > 0) {
                    val id = nextId++
                    lastNodeSnapshot[id] = rect

                    val cls = node.className?.toString()?.substringAfterLast('.') ?: "View"
                    val flags = buildList {
                        if (node.isClickable) add("clickable")
                        if (node.isEditable) add("editable")
                        if (node.isScrollable) add("scrollable")
                        if (node.isChecked) add("checked")
                    }.joinToString(",")

                    val label = when {
                        text.isNotEmpty() && desc.isNotEmpty() && text != desc -> "\"$text\" ($desc)"
                        text.isNotEmpty() -> "\"$text\""
                        desc.isNotEmpty() -> "($desc)"
                        else -> ""
                    }
                    sb.appendLine("[$id] $cls $label [$flags] (${rect.centerX()},${rect.centerY()})")
                }
            }

            for (i in 0 until node.childCount) {
                if (nextId > maxNodes) break
                val child = node.getChild(i)
                traverse(child, depth + 1)
            }
        }

        traverse(root, 0)
        return sb.toString().trim()
    }

    suspend fun tapElement(elementId: Int): String {
        if (isKilled) return "Phone-Use Hands kill switch is active."
        val rect = lastNodeSnapshot[elementId]
            ?: return "Element [$elementId] not found. Call get_screen_elements first."

        // Try direct AccessibilityNode click first if we can match bounds, else gesture tap
        val root = rootInActiveWindow
        if (root != null) {
            val matched = findNodeByBounds(root, rect)
            if (matched != null) {
                var target: AccessibilityNodeInfo? = matched
                while (target != null && !target.isClickable) {
                    target = target.parent
                }
                if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return "Tapped [$elementId] at (${rect.centerX()}, ${rect.centerY()})."
                }
            }
        }

        val ok = dispatchTapGesture(rect.centerX().toFloat(), rect.centerY().toFloat())
        return if (ok) {
            "Tapped [$elementId] via gesture at (${rect.centerX()}, ${rect.centerY()})."
        } else {
            "Failed to tap [$elementId]."
        }
    }

    suspend fun tapCoordinates(x: Float, y: Float): String {
        if (isKilled) return "Phone-Use Hands kill switch is active."
        val ok = dispatchTapGesture(x, y)
        return if (ok) "Tapped (${x.toInt()}, ${y.toInt()})." else "Tap failed."
    }

    suspend fun typeText(elementId: Int, text: String): String {
        if (isKilled) return "Phone-Use Hands kill switch is active."
        val rect = lastNodeSnapshot[elementId]
            ?: return "Element [$elementId] not found. Call get_screen_elements first."
        val root = rootInActiveWindow ?: return "No active window."
        val node = findNodeByBounds(root, rect)

        // Focus/tap first so input field activates
        dispatchTapGesture(rect.centerX().toFloat(), rect.centerY().toFloat())

        var editable: AccessibilityNodeInfo? = node
        while (editable != null && !editable.isEditable) {
            editable = editable.parent
        }

        val target = editable ?: node
        if (target != null) {
            target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                return "Typed \"$text\" into [$elementId]."
            }
        }
        return "Could not set text on [$elementId]. Try tapping it first."
    }

    suspend fun scrollScreen(direction: String): String {
        if (isKilled) return "Phone-Use Hands kill switch is active."
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels.toFloat()
        val h = metrics.heightPixels.toFloat()

        val (startX, startY, endX, endY) = when (direction.lowercase()) {
            "up" -> listOf(w * 0.5f, h * 0.30f, w * 0.5f, h * 0.78f)
            "left" -> listOf(w * 0.20f, h * 0.5f, w * 0.85f, h * 0.5f)
            "right" -> listOf(w * 0.85f, h * 0.5f, w * 0.20f, h * 0.5f)
            else -> listOf(w * 0.5f, h * 0.78f, w * 0.5f, h * 0.28f) // down
        }

        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val ok = dispatchStrokeGesture(path, durationMs = 320L)
        return if (ok) "Scrolled $direction." else "Scroll $direction failed."
    }

    fun pressBack(): String {
        if (isKilled) return "Phone-Use Hands kill switch is active."
        val ok = performGlobalAction(GLOBAL_ACTION_BACK)
        return if (ok) "Pressed Back." else "Failed to press Back."
    }

    fun pressHome(): String {
        if (isKilled) return "Phone-Use Hands kill switch is active."
        val ok = performGlobalAction(GLOBAL_ACTION_HOME)
        return if (ok) "Pressed Home." else "Failed to press Home."
    }

    private fun findNodeByBounds(root: AccessibilityNodeInfo, targetRect: Rect): AccessibilityNodeInfo? {
        val rect = Rect()
        root.getBoundsInScreen(rect)
        if (rect == targetRect) return root

        for (i in 0 until root.childCount) {
            val found = root.getChild(i)?.let { findNodeByBounds(it, targetRect) }
            if (found != null) return found
        }
        return null
    }

    private suspend fun dispatchTapGesture(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        return dispatchStrokeGesture(path, durationMs = 60L)
    }

    private suspend fun dispatchStrokeGesture(path: Path, durationMs: Long): Boolean =
        suspendCancellableCoroutine { cont ->
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val dispatched = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null
            )
            if (!dispatched && cont.isActive) {
                cont.resume(false)
            }
        }

    companion object {
        @Volatile
        var instance: PhoneControlAccessibilityService? = null
            private set

        @Volatile
        var isKilled: Boolean = false

        fun isEnabled(): Boolean = instance != null && !isKilled

        fun isServiceConnected(): Boolean = instance != null
    }
}
