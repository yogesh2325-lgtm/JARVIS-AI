package com.yogesh.jarvis.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.media.AudioManager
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
    private var volKeyDown = false
    private var singleVolRunnable: Runnable? = null
    private var holdVolRunnable: Runnable? = null

    companion object {
        var instance: JarvisHandsService? = null
        var isConnected by mutableStateOf(false)
        var isAutoScrolling by mutableStateOf(false)
        var onAutoScrollChanged: ((Boolean) -> Unit)? = null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        isConnected = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    private fun lowerVolumeOneStep() {
        try {
            val audio = getSystemService(AUDIO_SERVICE) as AudioManager
            audio.adjustSuggestedStreamVolume(
                AudioManager.ADJUST_LOWER,
                AudioManager.USE_DEFAULT_STREAM_TYPE,
                AudioManager.FLAG_SHOW_UI
            )
        } catch (_: Exception) {}
    }

    private fun clearVolumeCallbacks() {
        singleVolRunnable?.let { handler.removeCallbacks(it) }
        holdVolRunnable?.let { handler.removeCallbacks(it) }
        singleVolRunnable = null
        holdVolRunnable = null
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event != null && event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    if (event.repeatCount > 0) return true
                    volKeyDown = true
                    val now = System.currentTimeMillis()
                    if (now - lastVolDownTime in 40L..340L) {
                        lastVolDownTime = 0L
                        clearVolumeCallbacks()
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
                    clearVolumeCallbacks()

                    val single = Runnable {
                        lowerVolumeOneStep()
                        singleVolRunnable = null
                    }
                    singleVolRunnable = single
                    handler.postDelayed(single, 340L)

                    val hold = object : Runnable {
                        override fun run() {
                            if (volKeyDown) {
                                lowerVolumeOneStep()
                                handler.postDelayed(this, 130L)
                            }
                        }
                    }
                    holdVolRunnable = hold
                    handler.postDelayed(hold, 450L)
                    return true
                }
                KeyEvent.ACTION_UP -> {
                    volKeyDown = false
                    holdVolRunnable?.let { handler.removeCallbacks(it) }
                    holdVolRunnable = null
                    return true
                }
            }
        }
        return super.onKeyEvent(event)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        stopAutoScroll()
        clearVolumeCallbacks()
        isConnected = false
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        stopAutoScroll()
        clearVolumeCallbacks()
        isConnected = false
        instance = null
        super.onDestroy()
    }

    private fun performSwipe(startYRatio: Float, endYRatio: Float) {
        handler.post {
            try {
                val dm = resources.displayMetrics
                val x = dm.widthPixels * 0.52f
                val startY = dm.heightPixels * startYRatio
                val endY = dm.heightPixels * endYRatio
                val path = Path().apply {
                    moveTo(x, startY)
                    lineTo(x, endY)
                }
                val stroke = GestureDescription.StrokeDescription(path, 0L, 260L)
                val gesture = GestureDescription.Builder().addStroke(stroke).build()
                dispatchGesture(gesture, null, null)
            } catch (_: Exception) {}
        }
    }

    fun scrollNextReel() = performSwipe(0.76f, 0.20f)
    fun scrollPrevReel() = performSwipe(0.24f, 0.78f)

    fun startAutoScroll(intervalSeconds: Int = 10, initialDelayMs: Long = 2000L) {
        handler.post {
            stopAutoScrollInternal()
            val safeInterval = intervalSeconds.coerceIn(3, 60) * 1000L
            isAutoScrolling = true
            onAutoScrollChanged?.invoke(true)
            val runnable = object : Runnable {
                override fun run() {
                    if (!isAutoScrolling) return
                    scrollNextReel()
                    handler.postDelayed(this, safeInterval)
                }
            }
            autoScrollRunnable = runnable
            handler.postDelayed(runnable, initialDelayMs)
        }
    }

    private fun stopAutoScrollInternal() {
        isAutoScrolling = false
        autoScrollRunnable?.let { handler.removeCallbacks(it) }
        autoScrollRunnable = null
        onAutoScrollChanged?.invoke(false)
    }

    fun stopAutoScroll() {
        handler.post { stopAutoScrollInternal() }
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
