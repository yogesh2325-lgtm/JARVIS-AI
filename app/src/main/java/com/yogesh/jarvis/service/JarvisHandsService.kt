package com.yogesh.jarvis.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class JarvisHandsService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var autoScrollRunnable: Runnable? = null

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

    fun scrollNextReel() {
        performSwipe(0.78f, 0.22f)
    }

    fun scrollPrevReel() {
        performSwipe(0.25f, 0.78f)
    }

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

    fun tapByText(targetText: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val matches = root.findAccessibilityNodeInfosByText(targetText)
        if (!matches.isNullOrEmpty()) {
            for (node in matches) {
                var clickable: AccessibilityNodeInfo? = node
                while (clickable != null && !clickable.isClickable) {
                    clickable = clickable.parent
                }
                if (clickable != null && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
            }
        }
        return false
    }

    fun pressBack() = performGlobalAction(GLOBAL_ACTION_BACK)
    fun pressHome() = performGlobalAction(GLOBAL_ACTION_HOME)
    fun openNotifications() = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    fun openRecents() = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun lockScreen() = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
}
