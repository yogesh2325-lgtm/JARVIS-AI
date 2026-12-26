package com.yogesh.jarvis.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo

data class AgentUiNode(
    val id: Int,
    val label: String,
    val kind: String,
    val bounds: Rect,
    val isEditable: Boolean
)

object AgentScreenHelper {

    fun captureUiMap(service: AccessibilityService): Pair<String, List<AgentUiNode>> {
        val root = service.rootInActiveWindow ?: return "(Screen empty)" to emptyList()
        val dm = service.resources.displayMetrics
        val screenW = dm.widthPixels
        val screenH = dm.heightPixels

        val nodes = mutableListOf<AgentUiNode>()
        val seenKeys = HashSet<String>()

        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null || nodes.size >= 45) return
            try {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val visible = rect.width() > 14 && rect.height() > 14 &&
                    rect.right > 0 && rect.bottom > 0 &&
                    rect.left < screenW && rect.top < screenH

                if (visible) {
                    val isEdit = node.isEditable || node.className?.toString()?.contains("EditText") == true
                    val isClick = node.isClickable || (node.parent?.isClickable == true)
                    val txt = node.text?.toString()?.trim()?.replace("\n", " ") ?: ""
                    val desc = node.contentDescription?.toString()?.trim()?.replace("\n", " ") ?: ""
                    val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        node.hintText?.toString()?.trim()?.replace("\n", " ") ?: ""
                    } else ""
                    val resShort = node.viewIdResourceName?.substringAfterLast("/") ?: ""

                    val bestLabel = when {
                        txt.isNotBlank() -> txt.take(40)
                        desc.isNotBlank() -> desc.take(40)
                        hint.isNotBlank() -> hint.take(40)
                        isEdit && resShort.isNotBlank() -> resShort.take(30)
                        isClick && resShort.isNotBlank() -> resShort.take(30)
                        else -> ""
                    }

                    if (bestLabel.isNotBlank() && (isEdit || isClick || txt.isNotBlank())) {
                        val dedupe = "${bestLabel.lowercase()}_${rect.centerX() / 40}_${rect.centerY() / 40}"
                        if (seenKeys.add(dedupe)) {
                            val kind = when {
                                isEdit -> "INPUT"
                                isClick -> "CLICK"
                                else -> "TEXT"
                            }
                            nodes.add(AgentUiNode(nodes.size, bestLabel, kind, rect, isEdit))
                        }
                    }
                }
                for (i in 0 until node.childCount) {
                    walk(node.getChild(i))
                    if (nodes.size >= 45) return
                }
            } catch (_: Exception) {}
        }

        walk(root)
        val summary = nodes.joinToString("\n") { n ->
            "[${n.id}] ${n.kind} \"${n.label}\" @(${n.bounds.centerX()},${n.bounds.centerY()})"
        }
        return summary to nodes
    }

    fun tapBounds(service: AccessibilityService, rect: Rect) {
        val dm = service.resources.displayMetrics
        val x = rect.centerX().toFloat().coerceIn(2f, (dm.widthPixels - 2).toFloat())
        val y = rect.centerY().toFloat().coerceIn(2f, (dm.heightPixels - 2).toFloat())
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 85L)
        service.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun tapPercent(service: AccessibilityService, xPercent: Float, yPercent: Float) {
        val dm = service.resources.displayMetrics
        val x = (dm.widthPixels * xPercent.coerceIn(0.02f, 0.98f)).coerceIn(2f, (dm.widthPixels - 2).toFloat())
        val y = (dm.heightPixels * yPercent.coerceIn(0.02f, 0.98f)).coerceIn(2f, (dm.heightPixels - 2).toFloat())
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 85L)
        service.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun typeIntoBounds(service: AccessibilityService, rect: Rect, text: String, pressEnter: Boolean): Boolean {
        val root = service.rootInActiveWindow ?: return false
        var bestEdit: AccessibilityNodeInfo? = null
        var bestDist = Int.MAX_VALUE

        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null) return
            val isEdit = node.isEditable || node.className?.toString()?.contains("EditText") == true
            if (isEdit) {
                val r = Rect()
                node.getBoundsInScreen(r)
                val dist = kotlin.math.abs(r.centerX() - rect.centerX()) + kotlin.math.abs(r.centerY() - rect.centerY())
                if (dist < bestDist) {
                    bestDist = dist
                    bestEdit = node
                }
            }
            for (i in 0 until node.childCount) walk(node.getChild(i))
        }

        walk(root)
        val target = bestEdit ?: return false
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val typed = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (pressEnter && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            } catch (_: Exception) {}
        }
        return typed
    }
}
