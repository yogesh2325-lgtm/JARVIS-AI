package com.yogesh.jarvis.features

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import com.yogesh.jarvis.service.JarvisHandsService
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

object JarvisUniversalAgent {
    private const val BRIDGE_URL = "https://jarvis-cloud-bridge-9hu8.onrender.com/jarvis"
    private const val BRIDGE_TOKEN = "yogesh123"
    private const val MAX_STEPS = 10

    @Volatile private var isRunning = false
    @Volatile private var stopRequested = false

    private data class UiItem(
        val index: Int,
        val node: AccessibilityNodeInfo,
        val kind: String,
        val label: String,
        val resId: String,
        val cx: Int,
        val cy: Int,
        val focused: Boolean
    )

    fun handleStopIfRunning(q: String, onReply: (String) -> Unit): Boolean {
        if (!isRunning) return false
        if (listOf("ruko", "stop", "band karo", "cancel", "bas karo", "रुको", "बंद करो").any { q.contains(it) }) {
            stopRequested = true
            isRunning = false
            onReply("Theek hai Yogesh, screen agent rok diya hai.")
            return true
        }
        return false
    }

    fun runGoalBlocking(context: Context, appName: String, goal: String, onReply: (String) -> Unit) {
        val svc = JarvisHandsService.instance
        if (svc == null) {
            onReply("JARVIS Hands (Accessibility Service) band hai Yogesh! Settings → Accessibility mein use ON karo, tab screen agent chalega.")
            return
        }

        stopRequested = true
        try { Thread.sleep(150) } catch (_: Throwable) {}
        stopRequested = false
        isRunning = true

        val matchedApp = if (appName.isNotBlank()) {
            findMentionedApp(context, appName.lowercase(Locale.ROOT))
        } else {
            findMentionedApp(context, goal.lowercase(Locale.ROOT))
        }

        try {
            runAgentLoop(context.applicationContext, svc, goal, matchedApp, onReply)
        } catch (e: Throwable) {
            onReply("Screen agent mein dikkat aayi (${e.javaClass.simpleName}). Dobara try karo.")
        } finally {
            isRunning = false
        }
    }

    private fun runAgentLoop(
        context: Context,
        svc: JarvisHandsService,
        goal: String,
        targetApp: Pair<String, String>?,
        onReply: (String) -> Unit
    ) {
        val history = mutableListOf<String>()

        if (targetApp != null) {
            val curPkg = try { svc.getCurrentAppPackage() } catch (_: Throwable) { "" }
            if (curPkg != targetApp.first) {
                val launch = try { context.packageManager.getLaunchIntentForPackage(targetApp.first) } catch (_: Throwable) { null }
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        context.startActivity(launch)
                        history.add("Opened app ${targetApp.second} (${targetApp.first})")
                        Thread.sleep(2700)
                    } catch (_: Throwable) {}
                }
            }
        } else {
            Thread.sleep(700)
        }

        for (step in 1..MAX_STEPS) {
            if (stopRequested) return

            var items = emptyList<UiItem>()
            var curPkg = ""
            for (r in 0 until 3) {
                curPkg = try { svc.getCurrentAppPackage() } catch (_: Throwable) { "" }
                items = captureScreenItems(svc)
                if (items.isNotEmpty() && !curPkg.contains("com.yogesh.jarvis")) break
                Thread.sleep(750)
            }

            if (items.isEmpty() && step == 1) {
                history.add("Step $step: Waiting for screen load")
                Thread.sleep(900)
                items = captureScreenItems(svc)
            }

            val screenSummary = if (items.isEmpty()) {
                "(No accessibility nodes visible — inspect the attached screenshot and return TAP with xPercent/yPercent)"
            } else {
                buildScreenPrompt(curPkg, items)
            }
            val decision = JarvisOnDeviceVisionBrain.decideAgentStep(context, svc, goal, curPkg, screenSummary, history)
            if (decision == null) {
                onReply("On-device Vision AI se jawab nahi mila Yogesh — internet aur Settings mein Gemini API key check karo.")
                return
            }

            val action = decision.optString("action", "FAIL").uppercase(Locale.ROOT)
            val thought = decision.optString("thought", "").take(90)
            val msg = decision.optString("message", "").trim()
            val idx = decision.optInt("index", -1)
            val textArg = decision.optString("text", "").trim()
            val submitArg = decision.optBoolean("submit", true)

            when (action) {
                "DONE" -> {
                    onReply(msg.ifBlank { "Kaam poora kar diya hai Yogesh!" })
                    return
                }
                "FAIL" -> {
                    onReply(msg.ifBlank { "Is screen par aage ka option nahi mila Yogesh." })
                    return
                }
                "OPEN_APP" -> {
                    val appQ = decision.optString("app_name", textArg).lowercase(Locale.ROOT)
                    val found = findMentionedApp(context, appQ)
                    if (found != null) {
                        val li = try { context.packageManager.getLaunchIntentForPackage(found.first) } catch (_: Throwable) { null }
                        if (li != null) {
                            li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            try { context.startActivity(li) } catch (_: Throwable) {}
                            history.add("Step $step: OPEN_APP(${found.second})")
                            Thread.sleep(2500)
                        }
                    } else {
                        history.add("Step $step: OPEN_APP($appQ) not found")
                    }
                }
                "TAP" -> {
                    val item = items.firstOrNull { it.index == idx }
                    if (item != null) {
                        clickNodeOrBounds(svc, item.node, item.cx.toFloat(), item.cy.toFloat())
                        history.add("Step $step: TAP [$idx] '${item.label.take(30)}' ($thought)")
                    } else {
                        val rx = decision.optInt("x", -1)
                        val ry = decision.optInt("y", -1)
                        if (rx > 0 && ry > 0) {
                            if (!JarvisShizukuHelper.tap(rx, ry)) tapPoint(svc, rx.toFloat(), ry.toFloat())
                            history.add("Step $step: TAP ($rx,$ry)")
                        } else {
                            history.add("Step $step: TAP invalid index $idx")
                        }
                    }
                    Thread.sleep(1650)
                }
                "LONG_PRESS", "LONG_CLICK" -> {
                    val item = items.firstOrNull { it.index == idx }
                    if (item != null) {
                        longPressNodeOrBounds(svc, item.node, item.cx.toFloat(), item.cy.toFloat())
                        history.add("Step $step: LONG_PRESS [$idx] '${item.label.take(30)}' ($thought)")
                    } else {
                        val rx = decision.optInt("x", -1)
                        val ry = decision.optInt("y", -1)
                        if (rx > 0 && ry > 0) {
                            longPressPoint(svc, rx.toFloat(), ry.toFloat())
                            history.add("Step $step: LONG_PRESS ($rx,$ry)")
                        } else {
                            history.add("Step $step: LONG_PRESS invalid index $idx")
                        }
                    }
                    Thread.sleep(1400)
                }
                "TYPE" -> {
                    val item = items.firstOrNull { it.index == idx }
                    val ok = performSmartType(context, svc, item, textArg, submitArg)
                    history.add("Step $step: TYPE '$textArg' on [$idx] submit=$submitArg ok=$ok")
                    Thread.sleep(2050)
                }
                "ENTER" -> {
                    if (!JarvisShizukuHelper.enterKey()) submitActiveInput(svc)
                    history.add("Step $step: ENTER")
                    Thread.sleep(1700)
                }
                "SCROLL_DOWN" -> {
                    swipeVertical(svc, down = true)
                    history.add("Step $step: SCROLL_DOWN")
                    Thread.sleep(1250)
                }
                "SCROLL_UP" -> {
                    swipeVertical(svc, down = false)
                    history.add("Step $step: SCROLL_UP")
                    Thread.sleep(1250)
                }
                "BACK" -> {
                    if (!JarvisShizukuHelper.back()) { try { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) } catch (_: Throwable) {} }
                    history.add("Step $step: BACK")
                    Thread.sleep(1100)
                }
                "WAIT" -> {
                    history.add("Step $step: WAIT")
                    Thread.sleep(1700)
                }
                else -> {
                    history.add("Step $step: Unknown action $action")
                    Thread.sleep(900)
                }
            }
        }
        onReply("Screen par steps poore kar diye hain Yogesh — check kar lo!")
    }

    private fun performSmartType(
        context: Context,
        svc: JarvisHandsService,
        target: UiItem?,
        text: String,
        submit: Boolean
    ): Boolean {
        if (text.isBlank()) return false
        return try {
            if (target != null) {
                clickNodeOrBounds(svc, target.node, target.cx.toFloat(), target.cy.toFloat())
                Thread.sleep(950)
            }
            var editNode = findActiveEditText(svc)
            if (editNode == null) {
                Thread.sleep(750)
                editNode = findActiveEditText(svc)
            }
            if (editNode == null) return false

            try { editNode.performAction(AccessibilityNodeInfo.ACTION_CLICK) } catch (_: Throwable) {}
            try { editNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS) } catch (_: Throwable) {}
            Thread.sleep(250)

            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            var ok = try { editNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) } catch (_: Throwable) { false }

            Thread.sleep(300)
            val afterNode = findActiveEditText(svc) ?: editNode
            val curTxt = try { (afterNode.text?.toString() ?: "").lowercase(Locale.ROOT) } catch (_: Throwable) { "" }
            if (!ok || !curTxt.contains(text.lowercase(Locale.ROOT).take(4))) {
                copyToClipboard(context, text)
                Thread.sleep(250)
                try {
                    val curLen = afterNode.text?.length ?: 0
                    if (curLen > 0) {
                        val selArgs = Bundle().apply {
                            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, curLen)
                        }
                        afterNode.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
                    }
                    ok = afterNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                } catch (_: Throwable) {}
            }

            if (submit) {
                Thread.sleep(450)
                submitActiveInput(svc, afterNode)
            }
            ok
        } catch (_: Throwable) { false }
    }

    private fun submitActiveInput(svc: JarvisHandsService, knownEdit: AccessibilityNodeInfo? = null) {
        val edit = knownEdit ?: findActiveEditText(svc)
        var done = false
        if (edit != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try { done = edit.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) } catch (_: Throwable) {}
        }
        if (!done) {
            try {
                val dm = svc.resources.displayMetrics
                tapPoint(svc, dm.widthPixels * 0.91f, dm.heightPixels * 0.93f)
            } catch (_: Throwable) {}
        }
    }

    private fun findActiveEditText(svc: JarvisHandsService): AccessibilityNodeInfo? {
        return try {
            val root = svc.rootInActiveWindow ?: return null
            val focused = try { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) } catch (_: Throwable) { null }
            if (focused != null && (focused.isEditable || focused.className?.toString()?.contains("EditText") == true)) {
                return focused
            }
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < 400) {
                val n = queue.removeFirst()
                visited++
                try {
                    if (n.isVisibleToUser && (n.isEditable || n.className?.toString()?.contains("EditText") == true)) return n
                    for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
                } catch (_: Throwable) {}
            }
            null
        } catch (_: Throwable) { null }
    }

    private fun captureScreenItems(svc: JarvisHandsService): List<UiItem> {
        val out = mutableListOf<UiItem>()
        try {
            val root = svc.rootInActiveWindow ?: return emptyList()
            val dm = svc.resources.displayMetrics
            val seenKeys = mutableSetOf<String>()
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0

            while (queue.isNotEmpty() && visited < 500 && out.size < 65) {
                val n = queue.removeFirst()
                visited++
                try {
                    if (!n.isVisibleToUser) continue
                    val rect = Rect()
                    n.getBoundsInScreen(rect)
                    val validBox = rect.width() > 20 && rect.height() > 20 &&
                        rect.bottom > 0 && rect.top < dm.heightPixels &&
                        rect.right > 0 && rect.left < dm.widthPixels

                    val txt = (n.text?.toString() ?: "").replace("\n", " ").trim()
                    val desc = (n.contentDescription?.toString() ?: "").replace("\n", " ").trim()
                    val resIdFull = n.viewIdResourceName ?: ""
                    val resId = if (resIdFull.contains(":id/")) resIdFull.substringAfter(":id/") else ""
                    val isEdit = n.isEditable || n.className?.toString()?.contains("EditText") == true
                    val isClick = n.isClickable || (try { n.parent?.isClickable == true } catch (_: Throwable) { false })

                    val label = when {
                        txt.isNotBlank() && desc.isNotBlank() && !desc.equals(txt, ignoreCase = true) -> "${txt.take(48)} | ${desc.take(36)}"
                        txt.isNotBlank() -> txt.take(75)
                        desc.isNotBlank() -> desc.take(75)
                        isEdit -> resId.ifBlank { "Input Box" }
                        else -> ""
                    }

                    if (validBox && (label.isNotBlank() || isEdit)) {
                        val kind = when {
                            isEdit -> "EDIT"
                            isClick -> "BTN"
                            else -> "TXT"
                        }
                        val cx = rect.centerX()
                        val cy = rect.centerY()
                        val dedupKey = "$kind|${label.lowercase(Locale.ROOT)}|${cx / 40}|${cy / 40}"
                        if (seenKeys.add(dedupKey)) {
                            out.add(UiItem(out.size, n, kind, label, resId.take(28), cx, cy, n.isFocused))
                        }
                    }
                    for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
                } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}
        return out
    }

    private fun buildScreenPrompt(pkg: String, items: List<UiItem>): String {
        val sb = StringBuilder()
        sb.append("ACTIVE_APP: ").append(pkg).append("\nELEMENTS:\n")
        for (it in items) {
            val foc = if (it.focused) " FOCUSED" else ""
            val rid = if (it.resId.isNotBlank()) " id=${it.resId}" else ""
            sb.append("[${it.index}] ${it.kind}$foc \"${it.label}\"$rid (${it.cx},${it.cy})\n")
        }
        return sb.toString()
    }

    private fun askCloudAgent(goal: String, activePkg: String, screenText: String, history: List<String>): JSONObject? {
        for (attempt in 1..2) {
            try {
                val conn = (URL(BRIDGE_URL).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 35000
                    readTimeout = 45000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("X-Jarvis-Token", BRIDGE_TOKEN)
                }
                val payload = JSONObject()
                    .put("token", BRIDGE_TOKEN)
                    .put("mode", "screen_agent")
                    .put("command", goal)
                    .put("active_app", activePkg)
                    .put("screen_ui", screenText)
                    .put("history", history.takeLast(6).joinToString(" -> "))
                    .toString()

                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = if (stream != null) BufferedReader(InputStreamReader(stream)).use { it.readText() } else ""

                if (code in 200..299 && body.trim().startsWith("{")) {
                    val resp = JSONObject(body)
                    return resp.optJSONObject("plan") ?: resp
                }
            } catch (_: Throwable) {}
            if (attempt == 1) try { Thread.sleep(2200) } catch (_: Throwable) {}
        }
        return null
    }

    fun findMentionedApp(context: Context, q: String): Pair<String, String>? {
        val quickMap = linkedMapOf(
            "spotify" to listOf("spotify", "स्पॉटिफाई"),
            "youtube music" to listOf("yt music", "youtube music"),
            "youtube" to listOf("youtube", "yt", "यूट्यूब"),
            "instagram" to listOf("instagram", "insta", "इंस्टाग्राम", "इंस्टा"),
            "jiosaavn" to listOf("jiosaavn", "saavn", "जियोसावन"),
            "gaana" to listOf("gaana"),
            "flipkart" to listOf("flipkart", "फ्लिपकार्ट"),
            "amazon" to listOf("amazon", "अमेजन"),
            "meesho" to listOf("meesho", "मीशो"),
            "telegram" to listOf("telegram", "टेलीग्राम"),
            "snapchat" to listOf("snapchat", "स्नैपचैट"),
            "whatsapp" to listOf("whatsapp", "wp", "व्हाट्सएप"),
            "free fire" to listOf("free fire", "ff"),
            "album" to listOf("gallery", "album", "albums"),
            "calculator" to listOf("calculator", "calc"),
            "chrome" to listOf("chrome", "क्रोम"),
            "play store" to listOf("play store", "playstore"),
            "settings" to listOf("settings", "setting", "सेटिंग")
        )

        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
        val apps = try { pm.queryIntentActivities(mainIntent, 0) } catch (_: Throwable) { emptyList() }

        for ((canonical, keys) in quickMap) {
            if (keys.any { q == it || q.contains(it) }) {
                val match = apps.firstOrNull { ri ->
                    val lbl = ri.loadLabel(pm).toString().lowercase(Locale.ROOT)
                    val pkg = ri.activityInfo.packageName.lowercase(Locale.ROOT)
                    lbl.contains(canonical) || pkg.contains(canonical.replace(" ", ""))
                }
                if (match != null) return match.activityInfo.packageName to match.loadLabel(pm).toString()
            }
        }
        for (ri in apps) {
            val lbl = ri.loadLabel(pm).toString().trim()
            val low = lbl.lowercase(Locale.ROOT)
            if (low.length >= 3 && (q.contains(low) || low.contains(q)) && !low.contains("jarvis")) {
                return ri.activityInfo.packageName to lbl
            }
        }
        return null
    }

    private fun copyToClipboard(context: Context, text: String) {
        Handler(Looper.getMainLooper()).post {
            try {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("jarvis_agent", text))
            } catch (_: Throwable) {}
        }
    }

    private fun clickNodeOrBounds(svc: AccessibilityService, node: AccessibilityNodeInfo, cx: Float, cy: Float) {
        try {
            var cur: AccessibilityNodeInfo? = node
            var depth = 0
            while (cur != null && depth < 4) {
                if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
                cur = cur.parent
                depth++
            }
        } catch (_: Throwable) {}
        if (cx > 0f && cy > 0f) tapPoint(svc, cx, cy)
    }

    private fun longPressNodeOrBounds(svc: AccessibilityService, node: AccessibilityNodeInfo, cx: Float, cy: Float) {
        if (cx > 0f && cy > 0f && JarvisShizukuHelper.longPress(cx.toInt(), cy.toInt(), 1100)) return
        try {
            var cur: AccessibilityNodeInfo? = node
            var depth = 0
            while (cur != null && depth < 6) {
                if (cur.isLongClickable && cur.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return
                cur = cur.parent
                depth++
            }
        } catch (_: Throwable) {}
        if (cx > 0f && cy > 0f) {
            longPressPoint(svc, cx, cy)
        }
    }

    private fun longPressPoint(svc: AccessibilityService, x: Float, y: Float) {
        if (JarvisShizukuHelper.longPress(x.toInt(), y.toInt(), 1100)) return
        try {
            val path = android.graphics.Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 1100L)
            svc.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        } catch (_: Throwable) {}
    }

    private fun tapPoint(svc: AccessibilityService, x: Float, y: Float) {
        if (JarvisShizukuHelper.tap(x.toInt(), y.toInt())) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        try {
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0, 85)
            svc.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        } catch (_: Throwable) {}
    }

    private fun swipeVertical(svc: AccessibilityService, down: Boolean) {
        if (if (down) JarvisShizukuHelper.scrollDown() else JarvisShizukuHelper.scrollUp()) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        try {
            val dm = svc.resources.displayMetrics
            val x = dm.widthPixels * 0.5f
            val y1 = if (down) dm.heightPixels * 0.76f else dm.heightPixels * 0.28f
            val y2 = if (down) dm.heightPixels * 0.26f else dm.heightPixels * 0.76f
            val path = Path().apply { moveTo(x, y1); lineTo(x, y2) }
            val stroke = GestureDescription.StrokeDescription(path, 0, 350)
            svc.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        } catch (_: Throwable) {}
    }
}
