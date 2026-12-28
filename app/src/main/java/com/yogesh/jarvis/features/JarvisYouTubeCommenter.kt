package com.yogesh.jarvis.features

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.yogesh.jarvis.service.JarvisHandsService
import java.net.URLEncoder
import java.util.Locale
import kotlin.concurrent.thread

object JarvisYouTubeCommenter {

    fun tryHandle(context: Context, spokenText: String, onReply: (String) -> Unit): Boolean {
        val raw = spokenText.trim()
        val q = raw.lowercase(Locale.ROOT)

        val hasCommentWord = listOf("comment", "कमेंट", "कॉमेंट").any { q.contains(it) }
        if (!hasCommentWord) return false

        val inYtNow = try {
            JarvisHandsService.instance?.getCurrentAppPackage()?.contains("youtube") == true
        } catch (_: Throwable) { false }

        val mentionsYtOrVid = listOf("youtube", "yt", "video", "channel", "latest", "वीडियो", "यूट्यूब", "is par", "is video").any { q.contains(it) }
        if (!inYtNow && !mentionsYtOrVid) return false

        val svc = JarvisHandsService.instance
        if (svc == null) {
            onReply("JARVIS Accessibility Service band hai Yogesh! Phone Settings → Accessibility mein JARVIS Hands ON karo, tab YouTube par auto-comment chalega.")
            return true
        }

        val splitRegex = Regex("(?i)(?:comment\\s+(?:karo|kar\\s*do|kardo|likho|likh\\s*do|daal\\s*do|dal\\s*do|karna\\s*hai|karne\\s*ko|bhejo)|कमेंट\\s*(?:करो|कर\\s*दो|लिखो)|comment\\b|कमेंट)")
        val match = splitRegex.find(raw)
        val before = if (match != null) raw.substring(0, match.range.first).trim() else ""
        val after = if (match != null) raw.substring(match.range.last + 1).trim() else ""

        val commentText = after
            .replace(Regex("(?i)^(ki|ke|ye|yeh|that|:|-|–)\\s+"), "")
            .replace(Regex("(?i)\\s+(likho|likh do|karo|kar do|kardo|bhej do)$"), "")
            .trim()

        if (commentText.isBlank()) {
            onReply("Kya comment likhna hai Yogesh? Aise bolo: Mr Indian Hacker latest video mein comment karo mast video hai.")
            return true
        }

        val targetQuery = before
            .replace(Regex("(?i)\\b(jarvis|youtube|yt|par|pe|mein|me|ke|ki|ka|ek|ak|is|this|video|videos|jao|jakar|khole|kholo|khol|kar|do|muje|mujhe|please|pls|वीडियो|यूट्यूब|पर|में|की)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        val shouldOpenNewVideo = targetQuery.length >= 2 && !listOf("current", "yahi", "isi", "same").contains(targetQuery.lowercase(Locale.ROOT))

        onReply(
            if (shouldOpenNewVideo) "Theek hai Yogesh, '$targetQuery' ki video khol kar '$commentText' comment kar raha hoon..."
            else "Is video par '$commentText' comment kar raha hoon..."
        )

        thread(start = true) {
            try {
                if (shouldOpenNewVideo) {
                    openYouTubeSearch(context, "$targetQuery latest video")
                    Thread.sleep(4000)
                    if (!clickFirstVideoResult(svc)) {
                        tapPoint(svc, 540f, 820f)
                    }
                    Thread.sleep(4500)
                } else {
                    Thread.sleep(1000)
                }

                for (attempt in 0 until 4) {
                    val root = svc.rootInActiveWindow
                    if (root != null) {
                        val directAdd = findNode(root) { n ->
                            val t = (n.text?.toString() ?: "").lowercase(Locale.ROOT)
                            val d = (n.contentDescription?.toString() ?: "").lowercase(Locale.ROOT)
                            t.contains("add a comment") || d.contains("add a comment") ||
                                t.contains("टिप्पणी जोड़ें") || d.contains("टिप्पणी जोड़ें")
                        }
                        if (directAdd != null) {
                            clickNodeOrBounds(svc, directAdd)
                            break
                        }

                        val commentHeader = findNode(root) { n ->
                            val t = (n.text?.toString() ?: "").lowercase(Locale.ROOT)
                            val d = (n.contentDescription?.toString() ?: "").lowercase(Locale.ROOT)
                            val id = (n.viewIdResourceName ?: "").lowercase(Locale.ROOT)
                            (t == "comments" || t.startsWith("comments ") || d.startsWith("comments") ||
                                t.contains("टिप्पणियां") || id.contains("comment_teaser") || id.contains("comments_entry")) &&
                                !t.contains("turn off")
                        }
                        if (commentHeader != null) {
                            clickNodeOrBounds(svc, commentHeader)
                            Thread.sleep(2000)
                            val root2 = svc.rootInActiveWindow
                            val addBtn = if (root2 != null) findNode(root2) { n ->
                                val t = (n.text?.toString() ?: "").lowercase(Locale.ROOT)
                                val d = (n.contentDescription?.toString() ?: "").lowercase(Locale.ROOT)
                                t.contains("add a comment") || d.contains("add a comment") ||
                                    t.contains("टिप्पणी जोड़ें") || n.className?.toString() == "android.widget.EditText"
                            } else null
                            if (addBtn != null) {
                                clickNodeOrBounds(svc, addBtn)
                                break
                            }
                        }
                    }
                    swipeUpSmall(svc)
                    Thread.sleep(1300)
                }

                Thread.sleep(1800)

                val rootEdit = svc.rootInActiveWindow
                val editNode = if (rootEdit != null) findNode(rootEdit) { n ->
                    n.className?.toString() == "android.widget.EditText" || n.isEditable
                } else null

                if (editNode == null) {
                    onReply("Video khul gayi hai Yogesh, par YouTube ka comment box screen par nahi mila. Ek baar comments par tap karke 'is video par comment karo $commentText' bolo.")
                    return@thread
                }

                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, commentText)
                }
                editNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                editNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                Thread.sleep(1300)

                val rootSend = svc.rootInActiveWindow
                val sendNode = if (rootSend != null) findNode(rootSend) { n ->
                    val d = (n.contentDescription?.toString() ?: "").lowercase(Locale.ROOT)
                    val t = (n.text?.toString() ?: "").lowercase(Locale.ROOT)
                    val id = (n.viewIdResourceName ?: "").lowercase(Locale.ROOT)
                    val good = d == "send" || d.contains("send comment") || d.contains("post comment") ||
                        d == "comment" || d.contains("भेजें") || t == "send" ||
                        id.contains("send_button") || id.contains("comment_send")
                    val bad = d.contains("add a comment") || d.contains("close") || d.contains("cancel")
                    good && !bad && n.isEnabled
                } else null

                if (sendNode != null) {
                    clickNodeOrBounds(svc, sendNode)
                    onReply("Done Yogesh! Video par '$commentText' comment post kar diya hai.")
                } else {
                    onReply("Comment '$commentText' type kar diya hai Yogesh, bas Send button par tap kar do.")
                }
            } catch (e: Throwable) {
                onReply("Comment karte waqt dikkat aayi: ${e.message?.take(55)}")
            }
        }
        return true
    }

    private fun openYouTubeSearch(context: Context, query: String) {
        try {
            val ytIntent = Intent(Intent.ACTION_SEARCH).apply {
                setPackage("com.google.android.youtube")
                putExtra("query", query)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(ytIntent)
        } catch (_: Throwable) {
            val webIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://www.youtube.com/results?search_query=" + URLEncoder.encode(query, "UTF-8"))
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try { context.startActivity(webIntent) } catch (_: Throwable) {}
        }
    }

    private fun clickFirstVideoResult(svc: AccessibilityService): Boolean {
        val root = svc.rootInActiveWindow ?: return false
        val vidNode = findNode(root) { n ->
            val d = (n.contentDescription?.toString() ?: "").lowercase(Locale.ROOT)
            val rect = Rect()
            n.getBoundsInScreen(rect)
            val isRealCard = rect.top > 250 && rect.height() > 140 && rect.width() > 350
            val looksLikeVideo = d.contains("views") || d.contains("ago") || d.contains("minute") ||
                d.contains("second") || d.contains("बार देखा") || d.contains("पहले")
            val isBad = d.contains("shorts") || d.contains("subscribe") || d.contains("sponsored") ||
                d.contains("search") || d.contains("filter")
            isRealCard && looksLikeVideo && !isBad && (n.isClickable || n.parent?.isClickable == true)
        }
        return if (vidNode != null) {
            clickNodeOrBounds(svc, vidNode)
            true
        } else false
    }

    private fun findNode(root: AccessibilityNodeInfo, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 450) {
            val node = queue.removeFirst()
            visited++
            if (predicate(node)) return node
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun clickNodeOrBounds(svc: AccessibilityService, node: AccessibilityNodeInfo) {
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 4) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
            cur = cur.parent
            depth++
        }
        val r = Rect()
        node.getBoundsInScreen(r)
        if (!r.isEmpty) tapPoint(svc, r.exactCenterX(), r.exactCenterY())
    }

    private fun tapPoint(svc: AccessibilityService, x: Float, y: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 80)
        svc.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun swipeUpSmall(svc: AccessibilityService) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        val dm = svc.resources.displayMetrics
        val x = dm.widthPixels * 0.5f
        val y1 = dm.heightPixels * 0.72f
        val y2 = dm.heightPixels * 0.42f
        val path = Path().apply { moveTo(x, y1); lineTo(x, y2) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 320)
        svc.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }
}
