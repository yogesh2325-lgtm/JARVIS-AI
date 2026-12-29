package com.yogesh.jarvis.features

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import com.yogesh.jarvis.service.JarvisHandsService
import java.util.Locale

object JarvisQuickFixHelper {
    private val mainHandler = Handler(Looper.getMainLooper())

    fun playSpotify(context: Context, rawSong: String): String {
        val song = rawSong.trim()
        if (song.isBlank()) return "Kaunsa gaana chalana hai Spotify par?"
        val appCtx = context.applicationContext
        val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
            setPackage("com.spotify.music")
            putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
            putExtra(SearchManager.QUERY, song)
            putExtra(MediaStore.EXTRA_MEDIA_TITLE, song)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val launched = try {
            appCtx.startActivity(intent)
            true
        } catch (_: Throwable) {
            try {
                val uriIntent = Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:${Uri.encode(song)}")).apply {
                    setPackage("com.spotify.music")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appCtx.startActivity(uriIntent)
                true
            } catch (_: Throwable) {
                try {
                    val li = appCtx.packageManager.getLaunchIntentForPackage("com.spotify.music")
                    if (li != null) {
                        li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        appCtx.startActivity(li)
                        true
                    } else false
                } catch (_: Throwable) { false }
            }
        }
        if (!launched) return "Phone mein Spotify app nahi mila Yogesh."
        scheduleSpotifyAutoPlay(appCtx, song)
        return "Spotify par $song chala raha hoon."
    }

    fun playYouTube(context: Context, rawSong: String): String {
        val song = rawSong.trim()
        if (song.isBlank()) return "YouTube par kya chalana hai?"
        val appCtx = context.applicationContext
        val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
            setPackage("com.google.android.youtube")
            putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
            putExtra(SearchManager.QUERY, song)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        try {
            appCtx.startActivity(intent)
        } catch (_: Throwable) {
            try {
                val fallback = Intent(Intent.ACTION_SEARCH).apply {
                    setPackage("com.google.android.youtube")
                    putExtra(SearchManager.QUERY, song)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appCtx.startActivity(fallback)
            } catch (_: Throwable) {
                val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(song)}")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try { appCtx.startActivity(web) } catch (_: Throwable) {}
            }
        }
        scheduleYouTubeAutoPlay(appCtx, song)
        return "YouTube par $song chala raha hoon."
    }

    fun setAlarm(context: Context, hourMin: String, label: String = "JARVIS Alarm"): String {
        val parts = hourMin.trim().split(":")
        val hr = parts.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 23) ?: return "Alarm ka time sahi se samajh nahi aaya, dobara bolo."
        val min = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 59) ?: 0
        val appCtx = context.applicationContext
        val i = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hr)
            putExtra(AlarmClock.EXTRA_MINUTES, min)
            putExtra(AlarmClock.EXTRA_MESSAGE, label.ifBlank { "JARVIS Alarm" })
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            appCtx.startActivity(i)
            scheduleAlarmSaveTap()
            val amPm = if (hr >= 12) "PM" else "AM"
            val h12 = when {
                hr == 0 -> 12
                hr > 12 -> hr - 12
                else -> hr
            }
            val minStr = if (min < 10) "0$min" else "$min"
            "$h12:$minStr $amPm ka alarm set kar diya hai Yogesh!"
        } catch (_: Throwable) {
            "Alarm app open nahi ho paya."
        }
    }

    fun scheduleAlarmSaveTap() {
        mainHandler.postDelayed({
            val svc = JarvisHandsService.instance ?: return@postDelayed
            val root = svc.rootInActiveWindow ?: return@postDelayed
            val pkg = root.packageName?.toString()?.lowercase(Locale.ROOT) ?: ""
            if (!pkg.contains("clock") && !pkg.contains("alarm")) return@postDelayed
            val saveNode = findNodeByHints(root, listOf("save", "done", "ok", "confirm", "set", "सेव", "सहेजें"))
            if (saveNode != null) clickOrTap(svc, saveNode)
        }, 1500L)
    }

    private fun isAudioPlaying(context: Context): Boolean {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.isMusicActive == true
        } catch (_: Throwable) { false }
    }

    private fun scheduleSpotifyAutoPlay(context: Context, song: String) {
        val keywords = song.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.length >= 2 }

        mainHandler.postDelayed({
            if (isAudioPlaying(context)) return@postDelayed
            val svc = JarvisHandsService.instance ?: return@postDelayed
            val root = svc.rootInActiveWindow ?: return@postDelayed
            val pkg = root.packageName?.toString()?.lowercase(Locale.ROOT) ?: ""
            if (!pkg.contains("spotify")) return@postDelayed

            val dm = svc.resources.displayMetrics
            val playBtn = findSpotifyPlayButton(root, dm.heightPixels)
            if (playBtn != null) {
                clickOrTap(svc, playBtn)
                return@postDelayed
            }
            val songNode = findMatchingResultNode(root, keywords, (dm.heightPixels * 0.17f).toInt(), (dm.heightPixels * 0.86f).toInt())
            if (songNode != null) {
                clickOrTap(svc, songNode)
                return@postDelayed
            }

            // Fallback agar Spotify Home page par hi ruk gaya ho (Search tab -> Type -> Tap)
            val searchTab = findNodeInYRange(root, listOf("search", "खोजें"), (dm.heightPixels * 0.78f).toInt(), dm.heightPixels)
            if (searchTab != null) {
                clickOrTap(svc, searchTab)
                mainHandler.postDelayed({
                    val r2 = svc.rootInActiveWindow ?: return@postDelayed
                    val box = findEditableOrSearchBar(r2, dm.heightPixels)
                    if (box != null) {
                        clickOrTap(svc, box)
                        mainHandler.postDelayed({
                            val r3 = svc.rootInActiveWindow ?: return@postDelayed
                            val edit = findEditableOrSearchBar(r3, dm.heightPixels)
                            if (edit != null) {
                                typeAndSubmit(svc, edit, song)
                                mainHandler.postDelayed({
                                    if (isAudioPlaying(context)) return@postDelayed
                                    val r4 = svc.rootInActiveWindow ?: return@postDelayed
                                    val hit = findMatchingResultNode(r4, keywords, (dm.heightPixels * 0.17f).toInt(), (dm.heightPixels * 0.84f).toInt())
                                    if (hit != null) clickOrTap(svc, hit)
                                    else tapPoint(svc, dm.widthPixels * 0.45f, dm.heightPixels * 0.28f)
                                }, 1900L)
                            }
                        }, 700L)
                    }
                }, 900L)
            }
        }, 2800L)

        // Second check: agar track khul gaya par Play button daba nahi
        mainHandler.postDelayed({
            if (isAudioPlaying(context)) return@postDelayed
            val svc = JarvisHandsService.instance ?: return@postDelayed
            val root = svc.rootInActiveWindow ?: return@postDelayed
            val pkg = root.packageName?.toString()?.lowercase(Locale.ROOT) ?: ""
            if (!pkg.contains("spotify")) return@postDelayed
            val dm = svc.resources.displayMetrics
            val playBtn = findSpotifyPlayButton(root, dm.heightPixels)
            if (playBtn != null) {
                clickOrTap(svc, playBtn)
            } else {
                val songNode = findMatchingResultNode(root, keywords, (dm.heightPixels * 0.17f).toInt(), (dm.heightPixels * 0.82f).toInt())
                if (songNode != null) clickOrTap(svc, songNode)
            }
        }, 5400L)
    }

    private fun scheduleYouTubeAutoPlay(context: Context, song: String) {
        val keywords = song.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.length >= 2 }
        listOf(2800L, 5000L).forEach { delay ->
            mainHandler.postDelayed({
                if (isAudioPlaying(context)) return@postDelayed
                val svc = JarvisHandsService.instance ?: return@postDelayed
                val root = svc.rootInActiveWindow ?: return@postDelayed
                val pkg = root.packageName?.toString()?.lowercase(Locale.ROOT) ?: ""
                if (!pkg.contains("youtube")) return@postDelayed

                // Agar already watch page par video chal rahi hai
                if (findNodeByHints(root, listOf("pause video", "minimize")) != null) return@postDelayed
                val playVid = findNodeByHints(root, listOf("play video"))
                if (playVid != null) {
                    clickOrTap(svc, playVid)
                    return@postDelayed
                }

                val dm = svc.resources.displayMetrics
                val hit = findMatchingResultNode(root, keywords, (dm.heightPixels * 0.16f).toInt(), (dm.heightPixels * 0.80f).toInt())
                    ?: findFirstLargeCard(root, (dm.heightPixels * 0.16f).toInt(), (dm.heightPixels * 0.72f).toInt())
                if (hit != null) clickOrTap(svc, hit)
            }, delay)
        }
    }

    private fun findSpotifyPlayButton(root: AccessibilityNodeInfo?, screenH: Int): AccessibilityNodeInfo? {
        if (root == null) return null
        fun walk(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null) return null
            val desc = n.contentDescription?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val txt = n.text?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val rect = Rect()
            n.getBoundsInScreen(rect)
            if (rect.top > (screenH * 0.14f) && rect.bottom < (screenH * 0.92f) && rect.width() > 20) {
                val isPlay = (desc == "play" || desc.startsWith("play ") || desc.contains("shuffle play") || txt == "play") &&
                    !desc.contains("pause") && !desc.contains("playing") && !desc.contains("playlist")
                if (isPlay) return n
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))?.let { return it }
            return null
        }
        return walk(root)
    }

    private fun findNodeByHints(root: AccessibilityNodeInfo?, hints: List<String>): AccessibilityNodeInfo? {
        if (root == null) return null
        fun walk(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null) return null
            val txt = n.text?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val desc = n.contentDescription?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val rid = n.viewIdResourceName?.lowercase(Locale.ROOT) ?: ""
            for (h in hints) {
                if (txt == h || desc == h || desc.contains(h) || rid.endsWith(":id/$h") || rid.contains("_$h")) {
                    return n
                }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))?.let { return it }
            return null
        }
        return walk(root)
    }

    private fun findNodeInYRange(root: AccessibilityNodeInfo?, hints: List<String>, minY: Int, maxY: Int): AccessibilityNodeInfo? {
        if (root == null) return null
        fun walk(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null) return null
            val rect = Rect()
            n.getBoundsInScreen(rect)
            if (rect.top in minY..maxY) {
                val txt = n.text?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
                val desc = n.contentDescription?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
                if (hints.any { txt == it || desc == it || desc.contains(it) }) return n
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))?.let { return it }
            return null
        }
        return walk(root)
    }

    private fun findEditableOrSearchBar(root: AccessibilityNodeInfo?, screenH: Int): AccessibilityNodeInfo? {
        if (root == null) return null
        var fallback: AccessibilityNodeInfo? = null
        fun walk(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null) return null
            val isEdit = n.isEditable || n.className?.toString()?.contains("EditText") == true
            if (isEdit) return n
            val rect = Rect()
            n.getBoundsInScreen(rect)
            if (rect.top < (screenH * 0.35f)) {
                val txt = "${n.text ?: ""} ${n.contentDescription ?: ""}".lowercase(Locale.ROOT)
                if (txt.contains("what do you want") || txt.contains("search")) fallback = n
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))?.let { return it }
            return null
        }
        return walk(root) ?: fallback
    }

    private fun findMatchingResultNode(root: AccessibilityNodeInfo?, keywords: List<String>, minY: Int, maxY: Int): AccessibilityNodeInfo? {
        if (root == null || keywords.isEmpty()) return null
        var best: AccessibilityNodeInfo? = null
        var bestScore = 0
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null) return
            val isEdit = n.isEditable || n.className?.toString()?.contains("EditText") == true
            if (!isEdit) {
                val rect = Rect()
                n.getBoundsInScreen(rect)
                if (rect.top in minY..maxY && rect.height() > 24) {
                    val combined = "${n.text ?: ""} ${n.contentDescription ?: ""}".lowercase(Locale.ROOT)
                    if (combined.isNotBlank() && !combined.contains("sponsored") && !combined.startsWith("ad ")) {
                        val score = keywords.count { combined.contains(it) }
                        if (score > bestScore) {
                            bestScore = score
                            best = n
                        }
                    }
                }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(root)
        return best
    }

    private fun findFirstLargeCard(root: AccessibilityNodeInfo?, minY: Int, maxY: Int): AccessibilityNodeInfo? {
        if (root == null) return null
        fun walk(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null) return null
            val rect = Rect()
            n.getBoundsInScreen(rect)
            if (n.isClickable && rect.top in minY..maxY && rect.height() > 150 && rect.width() > 250) {
                val txt = "${n.text ?: ""} ${n.contentDescription ?: ""}".lowercase(Locale.ROOT)
                if (!txt.contains("sponsored") && !txt.contains("ad ·")) return n
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))?.let { return it }
            return null
        }
        return walk(root)
    }

    private fun typeAndSubmit(svc: AccessibilityService, edit: AccessibilityNodeInfo, text: String) {
        try {
            edit.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                edit.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }
        } catch (_: Throwable) {}
    }

    private fun clickOrTap(svc: AccessibilityService, node: AccessibilityNodeInfo) {
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 5) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
            cur = cur.parent
            depth++
        }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (!rect.isEmpty) tapPoint(svc, rect.exactCenterX(), rect.exactCenterY())
    }

    private fun tapPoint(svc: AccessibilityService, x: Float, y: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        try {
            val p = Path().apply { moveTo(x, y) }
            val s = GestureDescription.StrokeDescription(p, 0L, 80L)
            svc.dispatchGesture(GestureDescription.Builder().addStroke(s).build(), null, null)
        } catch (_: Throwable) {}
    }
}
