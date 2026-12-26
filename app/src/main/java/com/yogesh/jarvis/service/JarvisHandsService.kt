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

    @Volatile
    private var lastExternalAppPackage: String = ""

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
                    val single = Runnable { lowerVolumeOneStep(); singleVolRunnable = null }
                    singleVolRunnable = single
                    handler.postDelayed(single, 340L)
                    val hold = object : Runnable {
                        override fun run() {
                            if (volKeyDown) { lowerVolumeOneStep(); handler.postDelayed(this, 130L) }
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

            // Case 1: Already inside the target chat
            val msgBox = findWhatsAppMessageBox(root)
            val headerMatch = findFuzzyChatNode(root, variants, 0, (screenH * 0.22f).toInt())
            if (msgBox != null && headerMatch != null) {
                finishTyping(msgBox)
                return@post
            }

            // Case 2: Chat visible in open list / hidden chat list
            val chatRowNode = findFuzzyChatNode(root, variants, (screenH * 0.14f).toInt(), (screenH * 0.92f).toInt())
            if (chatRowNode != null && clickNodeOrParent(chatRowNode)) {
                handler.postDelayed({
                    val newMsgBox = findWhatsAppMessageBox(rootInActiveWindow)
                    if (newMsgBox != null) finishTyping(newMsgBox)
                    else onDone(true, "$targetName ki chat khol di hai.")
                }, 900L)
                return@post
            }

            // Case 3: Inside WhatsApp -> search automatically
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
