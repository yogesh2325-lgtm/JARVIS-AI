package com.yogesh.jarvis.features

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.yogesh.jarvis.service.JarvisHandsService
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

object JarvisReelController {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val stateListeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile var autoScrollEnabled: Boolean = false
        private set
    @Volatile var liveMicEnabled: Boolean = false
        private set
    @Volatile var statusText: String = "IDLE"
        private set

    private val autoScrollThreadRunning = AtomicBoolean(false)
    private var lastAdSkipAt = 0L
    private var lastScrollAt = 0L
    private var lastCommandAt = 0L
    private var lastHandledPhrase = ""
    private var awaitingCommentText = false

    private var speechRecognizer: SpeechRecognizer? = null
    private var appContext: Context? = null

    fun addStateListener(l: () -> Unit) {
        stateListeners.add(l)
    }

    fun removeStateListener(l: () -> Unit) {
        stateListeners.remove(l)
    }

    private fun notifyState() {
        mainHandler.post { stateListeners.forEach { try { it() } catch (_: Throwable) {} } }
    }

    // ---------------------------------------------------------
    // 1. AUTO-SKIP YOUTUBE / VIDEO ADS (Accessibility Hook)
    // ---------------------------------------------------------
    fun onAccessibilityEvent(service: AccessibilityService, event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: ""
        if (pkg.isNotEmpty() && !pkg.contains("youtube") && !pkg.contains("hotstar") && !pkg.contains("jio")) {
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastAdSkipAt < 750L) return

        val root = try { service.rootInActiveWindow } catch (_: Throwable) { null } ?: return
        val skipNode = findSkipAdNode(root) ?: return

        lastAdSkipAt = now
        val clicked = clickNodeOrParent(skipNode)
        if (!clicked && JarvisShizukuHelper.hasPermission()) {
            val rect = Rect()
            skipNode.getBoundsInScreen(rect)
            if (!rect.isEmpty) {
                Thread {
                    JarvisShizukuHelper.tap(rect.centerX(), rect.centerY())
                }.start()
            }
        }
    }

    private fun findSkipAdNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 180) {
            val node = queue.removeFirst()
            visited++

            val resId = node.viewIdResourceName?.lowercase(Locale.ROOT) ?: ""
            val txt = node.text?.toString()?.trim()?.lowercase(Locale.ROOT) ?: ""
            val desc = node.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT) ?: ""

            val isCountdown = txt.contains(" in ") || desc.contains(" in ") ||
                txt.contains("second") || desc.contains("second") ||
                txt.matches(Regex(".*\\d+.*"))

            val idMatch = resId.contains("skip_ad_button") || resId.contains("modern_skip_ad")
            val labelMatch = txt in setOf("skip", "skip ad", "skip ads", "skip video", "स्किप", "विज्ञापन छोड़ें") ||
                desc in setOf("skip", "skip ad", "skip ads", "skip video", "skip ad button", "स्किप", "विज्ञापन छोड़ें") ||
                (txt.startsWith("skip ad") && !isCountdown) ||
                (desc.startsWith("skip ad") && !isCountdown)

            if ((idMatch && !isCountdown) || labelMatch) {
                if (node.isVisibleToUser) return node
            }

            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        var hops = 0
        while (cur != null && hops < 5) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            cur = cur.parent
            hops++
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    // ---------------------------------------------------------
    // 2. SMART REEL / SHORTS AUTO-SCROLL (Progress Bar + No-Bar Loop Detector)
    // ---------------------------------------------------------
    fun setAutoScroll(context: Context?, enable: Boolean) {
        if (context != null) appContext = context.applicationContext
        autoScrollEnabled = enable
        statusText = if (enable) "AUTO-SCROLL ON" else if (liveMicEnabled) "MIC LIVE" else "IDLE"
        notifyState()
        if (enable && autoScrollThreadRunning.compareAndSet(false, true)) {
            Thread { runAutoScrollLoop() }.start()
        }
    }

    fun toggleAutoScroll(context: Context?) {
        setAutoScroll(context, !autoScrollEnabled)
    }

    private fun runAutoScrollLoop() {
        var reelStartAt = System.currentTimeMillis()
        var lastBarPct = -1f
        var anchorFrame: IntArray? = null
        var prevFrame: IntArray? = null
        var movedAwayFromAnchor = false
        var staticCount = 0

        try {
            while (autoScrollEnabled) {
                try { Thread.sleep(1300L) } catch (_: Throwable) { break }
                if (!autoScrollEnabled) break

                val now = System.currentTimeMillis()
                if (now - lastScrollAt < 3800L) {
                    reelStartAt = now
                    lastBarPct = -1f
                    anchorFrame = null
                    prevFrame = null
                    movedAwayFromAnchor = false
                    staticCount = 0
                    continue
                }

                // Method A: Check SeekBar / ProgressBar if visible
                val barPct = readVideoProgressPercent()
                if (barPct != null) {
                    val finished = barPct >= 95f || (lastBarPct >= 68f && barPct <= 18f)
                    lastBarPct = barPct
                    if (finished) {
                        scrollNextReel()
                        reelStartAt = System.currentTimeMillis()
                        lastBarPct = -1f
                        anchorFrame = null
                        prevFrame = null
                        movedAwayFromAnchor = false
                        staticCount = 0
                    }
                    continue
                }

                // Method B: No progress bar -> Shizuku perceptual frame-loop detector
                if (!JarvisShizukuHelper.hasPermission()) continue
                val frame = captureCenterFingerprint() ?: continue
                val ageMs = now - reelStartAt

                if (anchorFrame == null) {
                    if (ageMs >= 1200L) {
                        anchorFrame = frame
                        prevFrame = frame
                        movedAwayFromAnchor = false
                        staticCount = 0
                    }
                    continue
                }

                val diffFromAnchor = frameMad(frame, anchorFrame)
                val diffFromPrev = prevFrame?.let { frameMad(frame, it) } ?: 99.0
                prevFrame = frame

                if (diffFromAnchor > 17.5) {
                    movedAwayFromAnchor = true
                }

                if (diffFromPrev < 2.2) {
                    staticCount++
                } else {
                    staticCount = 0
                }

                val loopedBack = movedAwayFromAnchor && ageMs >= 5500L && diffFromAnchor < 11.0
                val endedStatic = movedAwayFromAnchor && ageMs >= 7500L && staticCount >= 4

                if (loopedBack || endedStatic) {
                    scrollNextReel()
                    reelStartAt = System.currentTimeMillis()
                    lastBarPct = -1f
                    anchorFrame = null
                    prevFrame = null
                    movedAwayFromAnchor = false
                    staticCount = 0
                }
            }
        } finally {
            autoScrollThreadRunning.set(false)
        }
    }

    private fun scrollNextReel() {
        lastScrollAt = System.currentTimeMillis()
        if (JarvisShizukuHelper.hasPermission()) {
            JarvisShizukuHelper.scrollDown()
        }
    }

    private fun readVideoProgressPercent(): Float? {
        val root = try { JarvisHandsService.instance?.rootInActiveWindow } catch (_: Throwable) { null } ?: return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 120) {
            val n = queue.removeFirst()
            visited++
            val ri = n.rangeInfo
            if (ri != null && ri.max > ri.min) {
                val cls = n.className?.toString()?.lowercase(Locale.ROOT) ?: ""
                if (cls.contains("seekbar") || cls.contains("progressbar")) {
                    val pct = ((ri.current - ri.min) / (ri.max - ri.min)) * 100f
                    if (pct in 0f..100f) return pct
                }
            }
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun captureCenterFingerprint(): IntArray? {
        val png = JarvisShizukuHelper.captureScreenPngBytes() ?: return null
        val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
        val bmp = BitmapFactory.decodeByteArray(png, 0, png.size, opts) ?: return null
        return try {
            val w = bmp.width
            val h = bmp.height
            if (w < 16 || h < 16) return null
            val crop = Bitmap.createBitmap(bmp, w / 4, h / 5, w / 2, h / 2)
            val small = Bitmap.createScaledBitmap(crop, 12, 12, true)
            if (crop != bmp) crop.recycle()
            val out = IntArray(144)
            var idx = 0
            for (y in 0 until 12) {
                for (x in 0 until 12) {
                    val px = small.getPixel(x, y)
                    val r = (px shr 16) and 0xFF
                    val g = (px shr 8) and 0xFF
                    val b = px and 0xFF
                    out[idx++] = (r * 30 + g * 59 + b * 11) / 100
                }
            }
            small.recycle()
            out
        } catch (_: Throwable) {
            null
        } finally {
            try { bmp.recycle() } catch (_: Throwable) {}
        }
    }

    private fun frameMad(a: IntArray, b: IntArray): Double {
        if (a.size != b.size || a.isEmpty()) return 99.0
        var sum = 0L
        for (i in a.indices) sum += abs(a[i] - b[i])
        return sum.toDouble() / a.size.toDouble()
    }

    // ---------------------------------------------------------
    // 3. CONTINUOUS REEL LIVE MIC (Dedicated Toggle Button Mode)
    // ---------------------------------------------------------
    fun toggleLiveMic(context: Context) {
        if (liveMicEnabled) stopLiveMic() else startLiveMic(context)
    }

    fun startLiveMic(context: Context) {
        if (!JarvisMasterControl.isEnabled(context)) return
        appContext = context.applicationContext
        if (liveMicEnabled) return
        liveMicEnabled = true
        awaitingCommentText = false
        statusText = "MIC LIVE"
        notifyState()
        mainHandler.post { launchRecognizerCycle() }
    }

    fun stopLiveMic() {
        liveMicEnabled = false
        awaitingCommentText = false
        statusText = if (autoScrollEnabled) "AUTO-SCROLL ON" else "IDLE"
        notifyState()
        mainHandler.post {
            try { speechRecognizer?.cancel() } catch (_: Throwable) {}
            try { speechRecognizer?.destroy() } catch (_: Throwable) {}
            speechRecognizer = null
        }
    }

    private fun launchRecognizerCycle() {
        if (!liveMicEnabled) return
        val ctx = appContext ?: return
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
            stopLiveMic()
            return
        }
        try { speechRecognizer?.destroy() } catch (_: Throwable) {}

        val sr = SpeechRecognizer.createSpeechRecognizer(ctx)
        speechRecognizer = sr
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onPartialResults(partialResults: Bundle?) {
                if (!liveMicEnabled) return
                val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.trim() ?: return
                // Fast reaction on short instant verbs
                if (!awaitingCommentText && text.length <= 24) {
                    if (handleLiveVoiceCommand(ctx, text, isPartial = true)) {
                        scheduleNextCycle(650L)
                    }
                }
            }

            override fun onResults(results: Bundle?) {
                if (!liveMicEnabled) return
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.trim() ?: ""
                if (text.isNotEmpty()) {
                    handleLiveVoiceCommand(ctx, text, isPartial = false)
                }
                scheduleNextCycle(450L)
            }

            override fun onError(error: Int) {
                if (!liveMicEnabled) return
                val delay = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 900L else 500L
                scheduleNextCycle(delay)
            }
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 2)
        }
        try {
            sr.startListening(intent)
        } catch (_: Throwable) {
            scheduleNextCycle(1000L)
        }
    }

    private fun scheduleNextCycle(delayMs: Long) {
        mainHandler.removeCallbacksAndMessages("reel_mic_cycle")
        mainHandler.postDelayed({ launchRecognizerCycle() }, delayMs)
    }

    private fun handleLiveVoiceCommand(ctx: Context, raw: String, isPartial: Boolean): Boolean {
        val q = raw.lowercase(Locale.ROOT).trim()
        if (q.isEmpty()) return false

        val now = System.currentTimeMillis()
        if (q == lastHandledPhrase && now - lastCommandAt < 1800L) return false

        // If user previously said "comment" and is now dictating the comment text
        if (awaitingCommentText && !isPartial) {
            awaitingCommentText = false
            lastHandledPhrase = q
            lastCommandAt = now
            Thread { typeAndPostComment(ctx, raw) }.start()
            return true
        }

        // Turn off live mic
        if (hasAny(q, "mic band", "live mic off", "reel mic off", "reel mic band", "live mic band")) {
            stopLiveMic()
            return true
        }

        // Auto scroll toggle
        if (hasAny(q, "auto scroll", "autoscroll")) {
            val enable = !hasAny(q, "off", "band", "stop", "rok")
            lastHandledPhrase = q
            lastCommandAt = now
            setAutoScroll(ctx, enable)
            return true
        }

        // Pause / Stop
        if (Regex("\\b(pause|ruko|ruk|rok|roko|stop|thehro|hold)\\b").containsMatchIn(q)) {
            lastHandledPhrase = q
            lastCommandAt = now
            Thread { performPauseMedia(ctx) }.start()
            return true
        }

        // Play / Resume
        if (Regex("\\b(play|chalu|chala|resume|chalao|start)\\b").containsMatchIn(q)) {
            lastHandledPhrase = q
            lastCommandAt = now
            Thread { performResumeMedia(ctx) }.start()
            return true
        }

        // Like
        if (Regex("\\b(like|pasand|dil|heart)\\b").containsMatchIn(q)) {
            lastHandledPhrase = q
            lastCommandAt = now
            Thread { performLike(ctx) }.start()
            return true
        }

        // Follow / Subscribe
        if (Regex("\\b(follow|follo|falo|subscribe)\\b").containsMatchIn(q)) {
            lastHandledPhrase = q
            lastCommandAt = now
            Thread { performFollow(ctx) }.start()
            return true
        }

        // Comment (wait for final result if text is included)
        if (Regex("\\b(comment|coment|koment)\\b").containsMatchIn(q)) {
            if (isPartial) return false
            lastHandledPhrase = q
            lastCommandAt = now
            val body = raw.replace(Regex("(?i).*?\\b(comment|coment|koment)\\b\\s*(karo|kar\\s+do|likho)?\\s*"), "").trim()
            Thread { performComment(ctx, body) }.start()
            return true
        }

        // Next / Previous Reel
        if (Regex("\\b(next|agla|aage|scroll|neeche|niche)\\b").containsMatchIn(q)) {
            lastHandledPhrase = q
            lastCommandAt = now
            Thread { scrollNextReel() }.start()
            return true
        }
        if (Regex("\\b(previous|pichla|upar|wapas)\\b").containsMatchIn(q)) {
            lastHandledPhrase = q
            lastCommandAt = now
            Thread { if (JarvisShizukuHelper.hasPermission()) JarvisShizukuHelper.scrollUp() }.start()
            return true
        }

        return false
    }

    // ---------------------------------------------------------
    // 4. REEL ACTION EXECUTORS (Shizuku + Accessibility + Vision Fallback)
    // ---------------------------------------------------------
    private fun performPauseMedia(ctx: Context) {
        if (JarvisShizukuHelper.hasPermission()) {
            JarvisShizukuHelper.exec("input keyevent 127")
            try { Thread.sleep(280) } catch (_: Throwable) {}
            val am = try { ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager } catch (_: Throwable) { null }
            if (am?.isMusicActive == true) {
                // Fallback center tap for players that ignore KEYCODE_MEDIA_PAUSE
                val dm = Resources.getSystem().displayMetrics
                JarvisShizukuHelper.tap(dm.widthPixels / 2, dm.heightPixels / 2)
            }
        }
    }

    private fun performResumeMedia(ctx: Context) {
        if (JarvisShizukuHelper.hasPermission()) {
            JarvisShizukuHelper.exec("input keyevent 126")
            try { Thread.sleep(280) } catch (_: Throwable) {}
            val am = try { ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager } catch (_: Throwable) { null }
            if (am?.isMusicActive == false) {
                val dm = Resources.getSystem().displayMetrics
                JarvisShizukuHelper.tap(dm.widthPixels / 2, dm.heightPixels / 2)
            }
        }
    }

    private fun performLike(ctx: Context) {
        val node = findNodeByLabels(setOf("like", "like this video", "like button"), exclude = setOf("liked", "unlike", "dislike"))
        if (node != null && clickNodeOrParent(node)) return
        // Universal double-tap center works on Instagram Reels & YouTube Shorts
        if (JarvisShizukuHelper.hasPermission()) {
            val dm = Resources.getSystem().displayMetrics
            val cx = dm.widthPixels / 2
            val cy = dm.heightPixels / 2
            JarvisShizukuHelper.tap(cx, cy)
            try { Thread.sleep(95) } catch (_: Throwable) {}
            JarvisShizukuHelper.tap(cx, cy)
        }
    }

    private fun performFollow(ctx: Context) {
        val node = findNodeByLabels(setOf("follow", "subscribe"), exclude = setOf("following", "subscribed", "unfollow", "unsubscribe"))
        if (node != null && clickNodeOrParent(node)) return
        if (JarvisShizukuHelper.hasPermission()) {
            JarvisShizukuVision.findAndTapTarget(ctx, "Follow or Subscribe button")
        }
    }

    private fun performComment(ctx: Context, commentText: String) {
        val cNode = findNodeByLabels(setOf("comment", "comments", "view comments", "open comments"))
        val opened = if (cNode != null) {
            clickNodeOrParent(cNode)
        } else if (JarvisShizukuHelper.hasPermission()) {
            JarvisShizukuVision.findAndTapTarget(ctx, "Comment speech bubble icon")
            true
        } else {
            false
        }
        if (!opened) return

        if (commentText.isBlank()) {
            awaitingCommentText = true
            statusText = "SAY COMMENT..."
            notifyState()
            return
        }

        try { Thread.sleep(1500) } catch (_: Throwable) {}
        typeAndPostComment(ctx, commentText)
    }

    private fun typeAndPostComment(ctx: Context, text: String) {
        statusText = if (liveMicEnabled) "MIC LIVE" else "IDLE"
        notifyState()

        val editNode = findCommentInputNode()
        if (editNode != null) {
            clickNodeOrParent(editNode)
            try { Thread.sleep(500) } catch (_: Throwable) {}
        } else if (JarvisShizukuHelper.hasPermission()) {
            JarvisShizukuVision.findAndTapTarget(ctx, "Add a comment text input box")
            try { Thread.sleep(600) } catch (_: Throwable) {}
        }

        // Paste reliably via Clipboard + Shizuku KEYCODE_PASTE (supports Hindi/Hinglish/emoji)
        mainHandler.post {
            try {
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("jarvis_comment", text))
            } catch (_: Throwable) {}
        }
        try { Thread.sleep(300) } catch (_: Throwable) {}
        if (JarvisShizukuHelper.hasPermission()) {
            JarvisShizukuHelper.exec("input keyevent 279")
            try { Thread.sleep(650) } catch (_: Throwable) {}
            val postNode = findNodeByLabels(setOf("post", "send", "comment", "send comment", "post comment"))
            if (postNode == null || !clickNodeOrParent(postNode)) {
                JarvisShizukuVision.findAndTapTarget(ctx, "Post or Send arrow button next to the comment box")
            }
        }
    }

    private fun findNodeByLabels(targets: Set<String>, exclude: Set<String> = emptySet()): AccessibilityNodeInfo? {
        val root = try { JarvisHandsService.instance?.rootInActiveWindow } catch (_: Throwable) { null } ?: return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 180) {
            val n = queue.removeFirst()
            visited++
            val t = n.text?.toString()?.trim()?.lowercase(Locale.ROOT) ?: ""
            val d = n.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT) ?: ""
            val bad = exclude.any { t.contains(it) || d.contains(it) }
            if (!bad && n.isVisibleToUser) {
                if (targets.any { t == it || d == it || d.startsWith("$it ") }) {
                    return n
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return null
    }

    private fun findCommentInputNode(): AccessibilityNodeInfo? {
        val root = try { JarvisHandsService.instance?.rootInActiveWindow } catch (_: Throwable) { null } ?: return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 180) {
            val n = queue.removeFirst()
            visited++
            val cls = n.className?.toString()?.lowercase(Locale.ROOT) ?: ""
            val hint = n.hintText?.toString()?.lowercase(Locale.ROOT) ?: ""
            val txt = n.text?.toString()?.lowercase(Locale.ROOT) ?: ""
            if (n.isEditable || cls.contains("edittext") || hint.contains("comment") || txt.contains("add a comment")) {
                if (n.isVisibleToUser) return n
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return null
    }

    private fun hasAny(s: String, vararg keys: String): Boolean = keys.any { s.contains(it) }

    // ---------------------------------------------------------
    // 5. NORMAL VOICE COMMAND HANDLER (via JarvisShizukuCommands)
    // ---------------------------------------------------------
    fun tryHandle(context: Context?, rawQuery: String, onReply: (String) -> Unit): Boolean {
        val q = rawQuery.lowercase(Locale.ROOT).trim()
        if (q.isEmpty()) return false

        if (hasAny(q, "auto scroll", "autoscroll", "reel auto", "reels auto")) {
            val disable = hasAny(q, "off", "band", "stop", "rok", "hatao")
            setAutoScroll(context, !disable)
            onReply(
                if (!disable) "Smart auto-scroll on kar diya hai. Reel khatam ya repeat hote hi apne aap agla scroll ho jayega."
                else "Auto-scroll band kar diya hai."
            )
            return true
        }

        if (hasAny(q, "reel mic", "reels mic", "live mic", "continuous mic")) {
            val disable = hasAny(q, "off", "band", "stop", "rok")
            if (disable) {
                stopLiveMic()
                onReply("Reel live mic band kar diya hai.")
            } else if (context != null) {
                startLiveMic(context)
                onReply("Reel live mic chalu ho gaya hai. Ab seedha pause, play, like, comment, follow ya next bolo.")
            }
            return true
        }

        return false
    }
}
