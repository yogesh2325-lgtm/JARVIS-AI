package com.yogesh.jarvis.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class JarvisHandsService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var autoScrollRunnable: Runnable? = null
    private var lastVolDownTime = 0L

    companion object {
        var instance: JarvisHandsService? = null
        var isConnected by mutableStateOf(false)
        var isAutoScrolling by mutableStateOf(false)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        isConnected = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event != null && event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && event.action == KeyEvent.ACTION_DOWN) {
            val now = System.currentTimeMillis()
            if (now - lastVolDownTime in 80L..450L) {
                lastVolDownTime = 0L
                val svc = Intent(this, JarvisOverlayService::class.java).apply {
                    action = JarvisOverlayService.ACTION_OPEN_MIC
                }
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc)
                    else startService(svc)
                } catch (_: Exception) {}
                return true
            }
            lastVolDownTime = now
        }
        return super.onKeyEvent(event)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        stopAutoScroll()
        isConnected = false
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        stopAutoScroll()
        isConnected = false
        instance = null
        super.onDestroy()
    }

    private fun performSwipe(startYRatio: Float, endYRatio: Float) {
        val dm = resources.displayMetrics
        val x = dm.widthPixels / 2f
        val startY = dm.heightPixels * startYRatio
        val endY = dm.heightPixels * endYRatio
        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 280L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }

    fun scrollNextReel() = performSwipe(0.78f, 0.22f)
    fun scrollPrevReel() = performSwipe(0.25f, 0.78f)

    fun startAutoScroll(intervalSeconds: Int = 12) {
        stopAutoScroll()
        val safeInterval = intervalSeconds.coerceIn(4, 60) * 1000L
        isAutoScrolling = true
        val runnable = object : Runnable {
            override fun run() {
                if (!isAutoScrolling) return
                scrollNextReel()
                handler.postDelayed(this, safeInterval)
            }
        }
        autoScrollRunnable = runnable
        handler.postDelayed(runnable, 2500L)
    }

    fun stopAutoScroll() {
        isAutoScrolling = false
        autoScrollRunnable?.let { handler.removeCallbacks(it) }
        autoScrollRunnable = null
    }

    private fun findNodeByTextRecursive(
        node: AccessibilityNodeInfo?,
        queryLower: String,
        skipEditText: Boolean = false
    ): AccessibilityNodeInfo? {
        if (node == null) return null
        val isEdit = node.isEditable || node.className?.toString()?.contains("EditText") == true
        if (!(skipEditText && isEdit)) {
            val text = node.text?.toString()?.lowercase() ?: ""
            val desc = node.contentDescription?.toString()?.lowercase() ?: ""
            if ((text.isNotBlank() && text.contains(queryLower)) ||
                (desc.isNotBlank() && desc.contains(queryLower))
            ) {
                return node
            }
        }
        for (i in 0 until node.childCount) {
            val found = findNodeByTextRecursive(node.getChild(i), queryLower, skipEditText)
            if (found != null) return found
        }
        return null
    }

    private fun findEditableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable || node.className?.toString()?.contains("EditText") == true) {
            return node
        }
        for (i in 0 until node.childCount) {
            val found = findEditableNode(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo?): Boolean {
        var cur = node
        while (cur != null) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            cur = cur.parent
        }
        return false
    }

    fun tapByText(targetText: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val targetLower = targetText.lowercase().trim()
        if (targetLower.isBlank()) return false
        val match = findNodeByTextRecursive(root, targetLower, skipEditText = false) ?: return false
        return clickNodeOrParent(match)
    }

    /**
     * Works directly on open WhatsApp screens (including Locked / Hidden chats where number isn't in Contacts).
     */
    fun openChatAndTypeOnScreen(
        targetName: String,
        message: String,
        onDone: (Boolean, String) -> Unit
    ) {
        handler.post {
            val root = rootInActiveWindow
            val queryLower = targetName.lowercase().trim()
            if (root == null || queryLower.isBlank()) {
                onDone(false, "")
                return@post
            }

            val existingEdit = findEditableNode(root)
            val nameNode = findNodeByTextRecursive(root, queryLower, skipEditText = true)

            // Case 1: Already inside the target chat
            if (existingEdit != null && nameNode != null) {
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, message)
                }
                existingEdit.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                val ok = existingEdit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                if (ok) {
                    onDone(true, "$targetName ki chat mein message type kar diya hai, Send dabao.")
                    return@post
                }
            }

            // Case 2: Chat list / Hidden chats screen is open -> tap the chat row then type message
            if (nameNode != null && clickNodeOrParent(nameNode)) {
                handler.postDelayed({
                    val newRoot = rootInActiveWindow
                    val editBox = findEditableNode(newRoot)
                    if (editBox != null) {
                        val args = Bundle().apply {
                            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, message)
                        }
                        editBox.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                        editBox.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                        onDone(true, "$targetName ki chat kholkar message type kar diya hai, Send dabao.")
                    } else {
                        onDone(true, "$targetName ki chat khol di hai.")
                    }
                }, 850L)
            } else {
                onDone(false, "")
            }
        }
    }

    fun pressBack() = performGlobalAction(GLOBAL_ACTION_BACK)
    fun pressHome() = performGlobalAction(GLOBAL_ACTION_HOME)
    fun openNotifications() = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    fun openRecents() = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun lockScreen() = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
}
