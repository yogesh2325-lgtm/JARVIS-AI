package com.yogesh.jarvis.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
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
import com.yogesh.jarvis.actions.WhatsAppController

class JarvisHandsService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var autoScrollRunnable: Runnable? = null

    private var lastVolDownTime = 0L
    private var volKeyDown = false
    private var singleVolRunnable: Runnable? = null
    private var holdVolRunnable: Runnable? = null

    // Smart Reel/Short End-Detection State
    private var reelStartTimeMs = 0L
    private var lastSwipeTimeMs = 0L
    private var peakProgress = 0f
    private var sawProgressOnThisReel = false
    private var lastProgressSeen = -1f
    private var lastActiveReelPkg = ""
    private var lastReelSignature = ""
    private var movingProgressCount = 0

    @Volatile
    private var lastExternalAppPackage: String = ""

    companion object {
        var instance: JarvisHandsService? = null
        var isConnected by mutableStateOf(false)
        var isAutoScrolling by mutableStateOf(false)
        var onAutoScrollChanged: ((Boolean) -> Unit)? = null

        private val REEL_APPS = listOf(
            "instagram", "youtube", "snapchat", "facebook", "moj", "josh", "sharechat", "tiktok"
        )
        private val TIME_RATIO_REGEX = Regex("""(\d+):(\d+)\s*/\s*(\d+):(\d+)""")
        private val SECONDS_OF_REGEX = Regex("""(\d+)\s*seconds?\s*of\s*(\d+)\s*seconds?""", RegexOption.IGNORE_CASE)
    }

    override fun onServiceConnected() {
        com.yogesh.jarvis.features.JarvisVolTriggerHelper.ensureKeyFilterFlag(this)
        super.onServiceConnected()
        instance = this
        try { com.yogesh.jarvis.features.JarvisCallAssistant.registerDynamicReceivers(this) } catch (_: Throwable) {}
        isConnected = true
    }

    private fun isIgnorableOverlayPkg(pkg: String): Boolean {
        val p = pkg.lowercase()
        return p.isBlank() ||
            p == packageName.lowercase() ||
            p.contains("systemui") ||
            p.contains("inputmethod") ||
            p.contains("keyboard") ||
            p.contains("gboard")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!com.yogesh.jarvis.features.JarvisMasterControl.isEnabled(this)) return
        com.yogesh.jarvis.features.JarvisAutoSuite.ensureWatcherStarted(this)
        com.yogesh.jarvis.features.JarvisReelController.onAccessibilityEvent(this, event)
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString() ?: ""
            if (!isIgnorableOverlayPkg(pkg)) {
                lastExternalAppPackage = pkg
            }
        }
    }

    override fun onInterrupt() {}

    fun getCurrentAppPackage(): String {
        val currentRootPkg = rootInActiveWindow?.packageName?.toString() ?: ""
        if (!isIgnorableOverlayPkg(currentRootPkg)) {
            lastExternalAppPackage = currentRootPkg
            return currentRootPkg
        }
        return lastExternalAppPackage
    }

    fun isWhatsAppOpen(): Boolean = getCurrentAppPackage().lowercase().contains("whatsapp")

    private fun isReelOrShortAppOpen(): Boolean {
        val pkg = rootInActiveWindow?.packageName?.toString()?.lowercase() ?: return false
        return REEL_APPS.any { pkg.contains(it) }
    }

    /**
     * Reads video progress (0.0..1.0) from YouTube Shorts / Instagram Reels SeekBar, ProgressBar, or time label if exposed.
     */
    private fun readActiveVideoProgress(root: AccessibilityNodeInfo?): Float? {
        if (root == null) return null
        val screenH = resources.displayMetrics.heightPixels
        var foundRatio: Float? = null

        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null || foundRatio != null) return
            try {
                // 1. Check RangeInfo (SeekBar / ProgressBar)
                val range = node.rangeInfo
                if (range != null && range.max > range.min) {
                    val rect = Rect()
                    node.getBoundsInScreen(rect)
                    // Video scrubbers sit in the lower half of the screen
                    val screenW = resources.displayMetrics.widthPixels
                    if (rect.bottom > (screenH * 0.45f) && rect.width() > (screenW * 0.35f) && rect.height() < (screenH * 0.16f) && range.max >= 1f) {
                        val ratio = ((range.current - range.min) / (range.max - range.min)).coerceIn(0f, 1f)
                        foundRatio = ratio
                        return
                    }
                }

                // 2. Check time labels like "0:14 / 0:15" or "14 seconds of 15 seconds"
                val text = node.text?.toString() ?: ""
                val desc = node.contentDescription?.toString() ?: ""
                val combined = "$text $desc"
                if (combined.length in 5..80) {
                    TIME_RATIO_REGEX.find(combined)?.let { m ->
                        val curSec = (m.groupValues[1].toIntOrNull() ?: 0) * 60 + (m.groupValues[2].toIntOrNull() ?: 0)
                        val totSec = (m.groupValues[3].toIntOrNull() ?: 0) * 60 + (m.groupValues[4].toIntOrNull() ?: 0)
                        if (totSec in 3..180) {
                            foundRatio = (curSec.toFloat() / totSec.toFloat()).coerceIn(0f, 1f)
                            return
                        }
                    }
                    SECONDS_OF_REGEX.find(combined)?.let { m ->
                        val curSec = m.groupValues[1].toIntOrNull() ?: 0
                        val totSec = m.groupValues[2].toIntOrNull() ?: 0
                        if (totSec in 3..180) {
                            foundRatio = (curSec.toFloat() / totSec.toFloat()).coerceIn(0f, 1f)
                            return
                        }
                    }
                }

                for (i in 0 until node.childCount) {
                    walk(node.getChild(i))
                    if (foundRatio != null) return
                }
            } catch (_: Exception) {}
        }

        walk(root)
        return foundRatio
    }

    private fun resetReelTracking(now: Long) {
        reelStartTimeMs = now
        peakProgress = 0f
        sawProgressOnThisReel = false
        lastProgressSeen = -1f
        movingProgressCount = 0
    }

    private fun captureReelSignature(root: AccessibilityNodeInfo?): String {
        if (root == null) return ""
        val sb = StringBuilder()
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null || sb.length > 110) return
            val t = n.text?.toString()?.trim()
            if (!t.isNullOrBlank() && t.length > 3 && !t.all { it.isDigit() || it == ':' || it == '.' || it == ',' }) {
                sb.append(t).append("|")
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(root)
        return sb.toString()
    }

    fun captureScreenText(): String {
        val root = rootInActiveWindow ?: return ""
        val sb = StringBuilder()
        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null || sb.length > 2600) return
            val t = node.text?.toString()?.trim()
            if (!t.isNullOrBlank() && t.length > 1) {
                sb.append(t).append("\n")
            }
            for (i in 0 until node.childCount) walk(node.getChild(i))
        }
        walk(root)
        return sb.toString().trim()
    }

    private fun lowerVolumeOneStep() {
        try {
            val audio = getSystemService(AUDIO_SERVICE) as AudioManager
            audio.adjustSuggestedStreamVolume(AudioManager.ADJUST_LOWER, AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI)
        } catch (_: Exception) {}
    }

    private fun clearVolumeCallbacks() {
        singleVolRunnable?.let { handler.removeCallbacks(it) }
        holdVolRunnable?.let { handler.removeCallbacks(it) }
        singleVolRunnable = null
        holdVolRunnable = null
    }

    override fun onKeyEvent(event: android.view.KeyEvent?): Boolean {
        if (!com.yogesh.jarvis.features.JarvisMasterControl.isEnabled(this)) {
            return super.onKeyEvent(event)
        }
        val handled = com.yogesh.jarvis.features.JarvisMasterControl.handleVolumeKeyZeroDrop(this, event) { ev ->
            if (com.yogesh.jarvis.features.JarvisVolTriggerHelper.handleKeyEvent(this, ev)) return@handleVolumeKeyZeroDrop true
            false
        }
        if (handled) return true
        return super.onKeyEvent(event)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        stopAutoScroll(); clearVolumeCallbacks(); isConnected = false; instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        stopAutoScroll(); clearVolumeCallbacks(); isConnected = false; instance = null
        super.onDestroy()
    }

    private fun performSwipe(startYRatio: Float, endYRatio: Float) {
        handler.post {
            try {
                val dm = resources.displayMetrics
                val x = dm.widthPixels * 0.52f
                val path = Path().apply {
                    moveTo(x, dm.heightPixels * startYRatio)
                    lineTo(x, dm.heightPixels * endYRatio)
                }
                val stroke = GestureDescription.StrokeDescription(path, 0L, 260L)
                dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
            } catch (_: Exception) {}
        }
    }

    fun scrollNextReel() = performSwipe(0.76f, 0.20f)
    fun scrollPrevReel() = performSwipe(0.24f, 0.78f)

    /**
     * Smart Reel/Short Auto-Scroll:
     * - Active ONLY inside Instagram/YouTube/Reels apps (pauses automatically on Home/WhatsApp).
     * - Watches live playback progress bar & time text; scrolls the instant reel reaches >=94% or loops back to start.
     * - Falls back cleanly to fallbackIntervalSeconds if the app hides its progress bar from Android Accessibility.
     */
    fun startAutoScroll(intervalSeconds: Int = 15, initialDelayMs: Long = 2000L) {
        handler.post {
            stopAutoScrollInternal()
            val fallbackMs = intervalSeconds.coerceIn(4, 90) * 1000L
            val now0 = System.currentTimeMillis()
            resetReelTracking(now0)
            lastSwipeTimeMs = now0
            lastActiveReelPkg = ""
            isAutoScrolling = true
            onAutoScrollChanged?.invoke(true)

            val monitor = object : Runnable {
                override fun run() {
                    if (!isAutoScrolling) return
                    val now = System.currentTimeMillis()

                    // Guard: Only auto-scroll when a Reels/Shorts app is actually open!
                    if (!isReelOrShortAppOpen()) {
                        resetReelTracking(now)
                        lastActiveReelPkg = ""
                        handler.postDelayed(this, 800L)
                        return
                    }

                    val curPkg = rootInActiveWindow?.packageName?.toString() ?: ""
                    if (curPkg != lastActiveReelPkg) {
                        lastActiveReelPkg = curPkg
                        resetReelTracking(now)
                    }

                    val rootNow = rootInActiveWindow
                    val sigNow = captureReelSignature(rootNow)
                    val sinceLastSwipe = now - lastSwipeTimeMs
                    if (sigNow.isNotEmpty() && lastReelSignature.isNotEmpty() && sigNow != lastReelSignature && sinceLastSwipe >= 2000L) {
                        lastReelSignature = sigNow
                        resetReelTracking(now)
                    } else if (sigNow.isNotEmpty() && lastReelSignature.isEmpty()) {
                        lastReelSignature = sigNow
                    }

                    val elapsed = now - reelStartTimeMs
                    val progress = readActiveVideoProgress(rootNow)
                    var shouldScroll = false

                    if (progress != null) {
                        if (lastProgressSeen >= 0f && kotlin.math.abs(progress - lastProgressSeen) > 0.005f) {
                            movingProgressCount++
                            sawProgressOnThisReel = true
                        }
                        if (progress > peakProgress) peakProgress = progress

                        // Case 1: Reel/Short 90%+ complete
                        if (progress >= 0.90f && elapsed >= 2500L && sinceLastSwipe >= 3000L) {
                            shouldScroll = true
                        }
                        // Case 2: Reel/Short looped back to start
                        else if (peakProgress >= 0.55f && progress <= 0.25f && elapsed >= 2500L && sinceLastSwipe >= 3000L) {
                            shouldScroll = true
                        }
                        // Case 3: Bar static/stuck -> timer se swipe karo
                        else if (movingProgressCount == 0 && elapsed >= fallbackMs && sinceLastSwipe >= 3500L) {
                            shouldScroll = true
                        }
                        // Safety cap
                        else if (elapsed >= (fallbackMs + 10000L) && sinceLastSwipe >= 3500L) {
                            shouldScroll = true
                        }
                        lastProgressSeen = progress
                    } else {
                        // Bottom bar NAHI dikh raha -> bina ruke fallbackMs par next reel chalao!
                        if (elapsed >= fallbackMs && sinceLastSwipe >= 3500L) {
                            shouldScroll = true
                        }
                    }

                    if (shouldScroll) {
                        scrollNextReel()
                        lastSwipeTimeMs = now
                        lastReelSignature = ""
                        resetReelTracking(now + 800L)
                        handler.postDelayed(this, 1400L)
                    } else {
                        handler.postDelayed(this, 500L)
                    }
                }
            }

            autoScrollRunnable = monitor
            handler.postDelayed(monitor, initialDelayMs)
        }
    }

    private fun stopAutoScrollInternal() {
        isAutoScrolling = false
        autoScrollRunnable?.let { handler.removeCallbacks(it) }
        autoScrollRunnable = null
        onAutoScrollChanged?.invoke(false)
    }

    fun stopAutoScroll() { handler.post { stopAutoScrollInternal() } }

    private fun getHintLower(node: AccessibilityNodeInfo): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) node.hintText?.toString()?.lowercase() ?: "" else ""
    }

    private fun findNodeByTextRecursive(node: AccessibilityNodeInfo?, queryLower: String, skipEditText: Boolean = false): AccessibilityNodeInfo? {
        if (node == null) return null
        val isEdit = node.isEditable || node.className?.toString()?.contains("EditText") == true
        if (!(skipEditText && isEdit)) {
            val text = node.text?.toString()?.lowercase() ?: ""
            val desc = node.contentDescription?.toString()?.lowercase() ?: ""
            if ((text.isNotBlank() && text.contains(queryLower)) || (desc.isNotBlank() && desc.contains(queryLower))) return node
        }
        for (i in 0 until node.childCount) {
            val found = findNodeByTextRecursive(node.getChild(i), queryLower, skipEditText)
            if (found != null) return found
        }
        return null
    }

    private fun findEditableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable || node.className?.toString()?.contains("EditText") == true) return node
        for (i in 0 until node.childCount) {
            val found = findEditableNode(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private fun findWhatsAppMessageBox(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null) return null
        val screenH = resources.displayMetrics.heightPixels
        var fallbackBottomEdit: AccessibilityNodeInfo? = null
        fun walk(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            val isEdit = node.isEditable || node.className?.toString()?.contains("EditText") == true
            if (isEdit) {
                val resId = node.viewIdResourceName?.lowercase() ?: ""
                val hint = getHintLower(node)
                val desc = node.contentDescription?.toString()?.lowercase() ?: ""
                val isSearchBar = resId.contains("search") || hint.contains("search") || hint.contains("meta ai") || desc.contains("search")
                if (!isSearchBar) {
                    if (resId.endsWith(":id/entry") || hint.contains("message") || hint.contains("मैसेज")) return node
                    val rect = Rect()
                    node.getBoundsInScreen(rect)
                    if (rect.top > (screenH * 0.42f)) fallbackBottomEdit = node
                }
            }
            for (i in 0 until node.childCount) {
                val found = walk(node.getChild(i))
                if (found != null) return found
            }
            return null
        }
        return walk(root) ?: fallbackBottomEdit
    }

    fun clickWhatsAppSendButton(): Boolean {
        val root = rootInActiveWindow ?: return false
        val dm = resources.displayMetrics
        val minTop = (dm.heightPixels * 0.45f).toInt()
        val minLeft = (dm.widthPixels * 0.65f).toInt()

        fun walk(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            val resId = node.viewIdResourceName?.lowercase() ?: ""
            val desc = node.contentDescription?.toString()?.lowercase() ?: ""
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.top >= minTop && rect.left >= minLeft) {
                if (resId.endsWith(":id/send") || desc == "send" || desc == "भेजें" || desc.contains("send")) {
                    return node
                }
            }
            for (i in 0 until node.childCount) {
                val found = walk(node.getChild(i))
                if (found != null) return found
            }
            return null
        }

        val sendBtn = walk(root) ?: return false
        return clickNodeOrParent(sendBtn)
    }

    fun scheduleAutoClickWhatsAppSend(delayMs: Long = 1600L, onResult: ((Boolean) -> Unit)? = null) {
        handler.postDelayed({
            val ok = clickWhatsAppSendButton()
            if (!ok) {
                handler.postDelayed({
                    val retryOk = clickWhatsAppSendButton()
                    onResult?.invoke(retryOk)
                }, 700L)
            } else {
                onResult?.invoke(true)
            }
        }, delayMs)
    }

    private fun findWhatsAppSearchTrigger(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null) return null
        val screenH = resources.displayMetrics.heightPixels
        fun walk(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.top < (screenH * 0.30f)) {
                val resId = node.viewIdResourceName?.lowercase() ?: ""
                val text = node.text?.toString()?.lowercase() ?: ""
                val desc = node.contentDescription?.toString()?.lowercase() ?: ""
                val hint = getHintLower(node)
                if (resId.contains("search") || desc.contains("search") || text.contains("ask meta ai") || hint.contains("ask meta ai") || hint.contains("search")) {
                    return node
                }
            }
            for (i in 0 until node.childCount) {
                val found = walk(node.getChild(i))
                if (found != null) return found
            }
            return null
        }
        return walk(root)
    }

    private fun findWhatsAppSearchInput(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null) return null
        val screenH = resources.displayMetrics.heightPixels
        fun walk(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            val isEdit = node.isEditable || node.className?.toString()?.contains("EditText") == true
            if (isEdit) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (rect.top < (screenH * 0.35f)) return node
            }
            for (i in 0 until node.childCount) {
                val found = walk(node.getChild(i))
                if (found != null) return found
            }
            return null
        }
        return walk(root)
    }

    private fun findFuzzyChatNode(root: AccessibilityNodeInfo?, variants: List<String>, minTopPx: Int, maxTopPx: Int): AccessibilityNodeInfo? {
        if (root == null || variants.isEmpty()) return null
        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = 0
        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null) return
            val isEdit = node.isEditable || node.className?.toString()?.contains("EditText") == true
            if (!isEdit) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (rect.top in minTopPx..maxTopPx && rect.height() > 0) {
                    val rawText = node.text?.toString()?.trim() ?: ""
                    if (rawText.isNotBlank() && rawText.length <= 45) {
                        val norm = WhatsAppController.normalizeText(rawText)
                        val compact = norm.replace(" ", "")
                        val tokens = norm.split(" ").filter { it.isNotBlank() }
                        val score = when {
                            variants.any { it == norm || it == compact } -> 100
                            variants.any { v -> tokens.any { it == v } } -> 85
                            variants.any { v -> v.length >= 3 && (norm.contains(v) || compact.contains(v)) } -> 65
                            else -> 0
                        }
                        if (score > bestScore) { bestScore = score; bestNode = node }
                    }
                }
            }
            for (i in 0 until node.childCount) walk(node.getChild(i))
        }
        walk(root)
        return bestNode
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo?): Boolean {
        var cur = node
        while (cur != null) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            cur = cur.parent
        }
        return false
    }

    private fun typeTextInBox(box: AccessibilityNodeInfo, text: String): Boolean {
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        box.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        box.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        return box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun tapByText(targetText: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val targetLower = targetText.lowercase().trim()
        if (targetLower.isBlank()) return false
        val match = findNodeByTextRecursive(root, targetLower, skipEditText = false) ?: return false
        return clickNodeOrParent(match)
    }

    fun postYouTubeComment(commentText: String, onDone: (Boolean, String) -> Unit) {
        handler.post {
            val root = rootInActiveWindow
            if (root == null) { onDone(false, "Pehle YouTube video kholo."); return@post }
            val openEdit = findEditableNode(root)
            if (openEdit != null) {
                typeTextInBox(openEdit, commentText)
                onDone(true, "Comment type kar diya hai, Send dabao.")
                return@post
            }
            val commentNode = findNodeByTextRecursive(root, "add a comment")
                ?: findNodeByTextRecursive(root, "comments")
                ?: findNodeByTextRecursive(root, "comment")
            if (commentNode != null && clickNodeOrParent(commentNode)) {
                handler.postDelayed({
                    val r2 = rootInActiveWindow
                    val edit2 = findEditableNode(r2)
                    if (edit2 != null) {
                        typeTextInBox(edit2, commentText)
                        onDone(true, "YouTube comment type kar diya hai, Send dabao.")
                    } else {
                        val addBox = findNodeByTextRecursive(r2, "add a comment")
                        if (addBox != null && clickNodeOrParent(addBox)) {
                            handler.postDelayed({
                                val edit3 = findEditableNode(rootInActiveWindow)
                                if (edit3 != null) {
                                    typeTextInBox(edit3, commentText)
                                    onDone(true, "YouTube comment type kar diya hai, Send dabao.")
                                } else onDone(false, "Comment box open nahi ho paya.")
                            }, 650L)
                        } else onDone(false, "YouTube comment box nahi mila.")
                    }
                }, 800L)
            } else onDone(false, "Screen par YouTube Comments button nahi mila.")
        }
    }

    fun openChatAndTypeOnScreen(
        targetName: String,
        message: String,
        autoSend: Boolean = true,
        onDone: (Boolean, String) -> Unit
    ) {
        handler.post {
            val root = rootInActiveWindow
            val variants = WhatsAppController.buildSearchVariants(targetName)
            if (root == null || variants.isEmpty()) { onDone(false, ""); return@post }

            val screenH = resources.displayMetrics.heightPixels

            fun finishTyping(box: AccessibilityNodeInfo) {
                if (typeTextInBox(box, message)) {
                    if (autoSend) {
                        handler.postDelayed({
                            val sent = clickWhatsAppSendButton()
                            if (sent) onDone(true, "$targetName ko message bhej diya hai.")
                            else onDone(true, "$targetName ki chat mein message type kar diya hai, Send dabao.")
                        }, 420L)
                    } else {
                        onDone(true, "$targetName ki chat mein message type kar diya hai, Send dabao.")
                    }
                } else {
                    onDone(false, "")
                }
            }

            val msgBox = findWhatsAppMessageBox(root)
            val headerMatch = findFuzzyChatNode(root, variants, 0, (screenH * 0.22f).toInt())
            if (msgBox != null && headerMatch != null) {
                finishTyping(msgBox)
                return@post
            }

            val chatRowNode = findFuzzyChatNode(root, variants, (screenH * 0.14f).toInt(), (screenH * 0.92f).toInt())
            if (chatRowNode != null && clickNodeOrParent(chatRowNode)) {
                handler.postDelayed({
                    val newMsgBox = findWhatsAppMessageBox(rootInActiveWindow)
                    if (newMsgBox != null) finishTyping(newMsgBox)
                    else onDone(true, "$targetName ki chat khol di hai.")
                }, 900L)
                return@post
            }

            if (isWhatsAppOpen()) {
                val searchTrigger = findWhatsAppSearchTrigger(root)
                if (searchTrigger != null && clickNodeOrParent(searchTrigger)) {
                    val shortSearchTerm = variants.firstOrNull { !it.contains(" ") } ?: variants.first()
                    handler.postDelayed({
                        val searchInput = findWhatsAppSearchInput(rootInActiveWindow)
                        if (searchInput != null && typeTextInBox(searchInput, shortSearchTerm)) {
                            handler.postDelayed({
                                val resultNode = findFuzzyChatNode(rootInActiveWindow, variants, (screenH * 0.20f).toInt(), (screenH * 0.88f).toInt())
                                if (resultNode != null && clickNodeOrParent(resultNode)) {
                                    handler.postDelayed({
                                        val finalMsgBox = findWhatsAppMessageBox(rootInActiveWindow)
                                        if (finalMsgBox != null) finishTyping(finalMsgBox)
                                        else onDone(true, "$targetName ki chat khol di hai.")
                                    }, 900L)
                                } else onDone(false, "")
                            }, 950L)
                        } else onDone(false, "")
                    }, 550L)
                    return@post
                }
            }
            onDone(false, "")
        }
    }

    fun pressBack() = performGlobalAction(GLOBAL_ACTION_BACK)
    fun pressHome() = performGlobalAction(GLOBAL_ACTION_HOME)
    fun openNotifications() = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    fun openRecents() = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun lockScreen() = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
}
