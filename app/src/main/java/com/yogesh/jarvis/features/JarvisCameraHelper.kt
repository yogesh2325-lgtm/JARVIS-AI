package com.yogesh.jarvis.features

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import com.yogesh.jarvis.service.JarvisHandsService
import java.util.Locale
import kotlin.concurrent.thread

object JarvisCameraHelper {

    fun capturePhotoBlocking(context: Context, front: Boolean, delaySec: Int, onReply: (String) -> Unit) {
        val svc = JarvisHandsService.instance
        val hasShizuku = JarvisShizukuHelper.hasPermission()
        if (svc == null && !hasShizuku) {
            openCameraApp(context, front)
            onReply("Camera khol diya hai Yogesh, par auto-click ke liye JARVIS Hands ya Shizuku ON hona chahiye.")
            return
        }
        try {
            val curPkg = try { svc?.getCurrentAppPackage()?.lowercase(Locale.ROOT) ?: "" } catch (_: Throwable) { "" }
            val alreadyInCam = curPkg.contains("camera") || (
                hasShizuku && (JarvisShizukuHelper.exec("dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity' | head -n 2") ?: "")
                    .lowercase(Locale.ROOT).contains("camera")
                )
            if (!alreadyInCam) {
                openCameraApp(context, front)
            }
            val safeDelay = delaySec.coerceIn(0, 30)
            val waitMs = when {
                safeDelay > 0 -> safeDelay * 1000L
                alreadyInCam -> 700L
                else -> 2600L
            }
            Thread.sleep(waitMs)

            val clicked = tapCameraShutter(context, svc)
            if (clicked) {
                onReply("Photo click kar di hai Yogesh!")
            } else {
                onReply("Camera khul gaya hai Yogesh, par shutter button tap nahi ho paya.")
            }
        } catch (e: Throwable) {
            onReply("Photo click karte waqt dikkat aayi: ${e.message?.take(45)}")
        }
    }

    fun tryHandleOffline(context: Context, spokenText: String, onReply: (String) -> Unit): Boolean {
        val q = spokenText.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return false
        val mentionsCam = listOf("camera", "कैमरा").any { q.contains(it) }
        val mentionsPhoto = listOf("photo", "selfie", "pic", "picture", "tasveer", "फोटो", "सेल्फी").any { q.contains(it) }
        if (!mentionsCam && !mentionsPhoto) return false

        // Do not hijack privacy blockers, gallery, editing, sending, or video recording
        if (listOf(
                "gallery", "album", "dikhao", "banao", "create", "generate", "edit",
                "send", "bhejo", "delete", "video record", "recording",
                "block", "unblock", "allow", "permission", "privacy", "freeze", "unfreeze", "apk", "backup"
            ).any { q.contains(it) }
        ) {
            return false
        }

        val isFront = listOf("selfie", "front", "aage", "सेल्फी", "फ्रंट").any { q.contains(it) }
        val wantsCapture = listOf(
            "khich", "kheech", "khinch", "click", "capture", "snap", "shoot",
            "le lo", "lelo", "lena", "lo", "खींच", "खीच", "क्लिक", "ले लो"
        ).any { q.contains(it) } || q.contains("selfie")
        val delayMatch = Regex("(\\d+)\\s*(?:sec|second|seconds|s\\b|सेकंड)").find(q)
        val delaySec = (delayMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0).coerceIn(0, 30)

        if (!wantsCapture && delaySec == 0) {
            openCameraApp(context, isFront)
            onReply(if (isFront) "Front camera khol raha hoon Yogesh." else "Camera khol raha hoon Yogesh.")
            return true
        }
        if (delaySec > 0) {
            onReply("Camera khol raha hoon Yogesh, $delaySec second baad photo click kar dunga!")
        } else {
            onReply("Photo click kar raha hoon Yogesh!")
        }
        thread(start = true) { capturePhotoBlocking(context.applicationContext, isFront, delaySec, onReply) }
        return true
    }

    fun openCameraApp(context: Context, front: Boolean) {
        try {
            val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (front) {
                    putExtra("android.intent.extras.CAMERA_FACING", 1)
                    putExtra("android.intent.extras.LENS_FACING_FRONT", 1)
                    putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
                    putExtra("camerafacing", "front")
                }
            }
            context.startActivity(intent)
        } catch (_: Throwable) {
            if (JarvisShizukuHelper.hasPermission()) {
                JarvisShizukuHelper.exec("am start -a android.media.action.STILL_IMAGE_CAMERA")
            }
        }
    }

    private fun tapCameraShutter(context: Context, svc: JarvisHandsService?): Boolean {
        return try {
            // 1. Best: Find exact Shutter node via Accessibility
            val root = try { svc?.rootInActiveWindow } catch (_: Throwable) { null }
            if (root != null) {
                val shutter = findShutterNode(root)
                if (shutter != null && safeClickNode(svc, shutter)) return true
            }
            // 2. Hardware Camera Shutter KeyEvent via Shizuku (works on almost all OEM cameras)
            if (JarvisShizukuHelper.hasPermission()) {
                JarvisShizukuHelper.exec("input keyevent 27")
                try { Thread.sleep(250) } catch (_: Throwable) {}
                val dm = Resources.getSystem().displayMetrics
                JarvisShizukuHelper.tap((dm.widthPixels * 0.50f).toInt(), (dm.heightPixels * 0.865f).toInt())
                return true
            }
            // 3. Fallback Accessibility gesture tap at bottom-center shutter
            if (svc != null) {
                val dm = svc.resources.displayMetrics
                tapPoint(svc, dm.widthPixels * 0.50f, dm.heightPixels * 0.865f)
                return true
            }
            false
        } catch (_: Throwable) { false }
    }

    private fun findShutterNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 300) {
            val n = queue.removeFirst()
            visited++
            try {
                if (!n.isVisibleToUser) continue
                val d = (n.contentDescription?.toString() ?: "").lowercase(Locale.ROOT)
                val t = (n.text?.toString() ?: "").lowercase(Locale.ROOT)
                val id = (n.viewIdResourceName ?: "").lowercase(Locale.ROOT)
                val isShutter = listOf(
                    "shutter", "take photo", "take picture", "capture", "shoot",
                    "फोटो लें", "फोटो खींचें", "शटर"
                ).any { d.contains(it) || t.contains(it) || id.contains(it) }
                val isNotVideo = !d.contains("video") && !id.contains("video") &&
                    !d.contains("switch") && !id.contains("switch") && !id.contains("thumbnail")
                if (isShutter && isNotVideo) return n
                for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
            } catch (_: Throwable) {}
        }
        return null
    }

    private fun safeClickNode(svc: AccessibilityService?, node: AccessibilityNodeInfo): Boolean {
        try {
            var cur: AccessibilityNodeInfo? = node
            var depth = 0
            while (cur != null && depth < 4) {
                if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                cur = cur.parent
                depth++
            }
            val r = Rect()
            node.getBoundsInScreen(r)
            if (!r.isEmpty) {
                if (JarvisShizukuHelper.hasPermission()) {
                    return JarvisShizukuHelper.tap(r.centerX(), r.centerY())
                }
                if (svc != null) {
                    tapPoint(svc, r.exactCenterX(), r.exactCenterY())
                    return true
                }
            }
        } catch (_: Throwable) {}
        return false
    }

    private fun tapPoint(svc: AccessibilityService, x: Float, y: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        try {
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0, 90)
            svc.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        } catch (_: Throwable) {}
    }
}
