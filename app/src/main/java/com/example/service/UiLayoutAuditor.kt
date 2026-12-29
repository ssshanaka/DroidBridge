package com.example.service

import android.graphics.Rect
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class UiNodeRecord(
    val nodeId: String,
    val parentId: String?,
    val windowId: Int,
    val windowType: String,
    val packageName: String,
    val depth: Int,
    val childCount: Int,
    val text: String,
    val contentDescription: String,
    val hintText: String,
    val errorText: String,
    val stateDescription: String,
    val viewId: String,
    val className: String,
    val visible: Boolean,
    val clickable: Boolean,
    val longClickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val checkable: Boolean,
    val checked: Boolean,
    val selected: Boolean,
    val focused: Boolean,
    val enabled: Boolean,
    val password: Boolean,
    val bounds: Rect,
    val widthDp: Float,
    val heightDp: Float,
    val leftDp: Float,
    val topDp: Float,
    val rightDp: Float,
    val bottomDp: Float,
    val centerXNorm: Float,
    val centerYNorm: Float,
    val screenCoveragePct: Float,
    val clippedOffscreen: Boolean,
    val rangeInfoJson: JSONObject? = null,
    val collectionInfoJson: JSONObject? = null,
    val hasLabeledDescendant: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("node_id", nodeId)
        if (parentId != null) put("parent_id", parentId)
        put("window_id", windowId)
        put("window_type", windowType)
        put("depth", depth)
        put("child_count", childCount)
        if (text.isNotEmpty()) put("text", text)
        if (contentDescription.isNotEmpty()) put("content_description", contentDescription)
        if (hintText.isNotEmpty()) put("hint_text", hintText)
        if (errorText.isNotEmpty()) put("error_text", errorText)
        if (stateDescription.isNotEmpty()) put("state_description", stateDescription)
        if (viewId.isNotEmpty()) put("view_id", viewId)
        put("class_name", className)
        put("visible", visible)
        put("clickable", clickable)
        put("long_clickable", longClickable)
        put("editable", editable)
        put("scrollable", scrollable)
        put("checkable", checkable)
        put("checked", checked)
        put("selected", selected)
        put("focused", focused)
        put("enabled", enabled)
        if (password) put("password", true)
        put("clipped_offscreen", clippedOffscreen)
        put("screen_coverage_pct", (screenCoveragePct * 100f).roundToInt() / 100.0)
        put("bounds", JSONObject().apply {
            put("left", bounds.left)
            put("top", bounds.top)
            put("right", bounds.right)
            put("bottom", bounds.bottom)
        })
        put("bounds_dp", JSONObject().apply {
            put("left", leftDp.roundToInt())
            put("top", topDp.roundToInt())
            put("right", rightDp.roundToInt())
            put("bottom", bottomDp.roundToInt())
        })
        put("size_dp", JSONObject().apply {
            put("width", widthDp.roundToInt())
            put("height", heightDp.roundToInt())
        })
        put("center_normalized", JSONObject().apply {
            put("x", (centerXNorm * 10000).toInt() / 10000.0)
            put("y", (centerYNorm * 10000).toInt() / 10000.0)
        })
        if (rangeInfoJson != null) put("range_info", rangeInfoJson)
        if (collectionInfoJson != null) put("collection_info", collectionInfoJson)
    }

    fun displayLabel(): String {
        return text.ifEmpty { contentDescription.ifEmpty { hintText.ifEmpty { viewId.substringAfterLast('/') } } }
    }
}

data class UiFingerprint(
    val timestampMs: Long,
    val packageName: String,
    val windowClass: String,
    val keyboardVisible: Boolean,
    val windowCount: Int,
    val visibleTexts: LinkedHashSet<String>,
    val nodeStates: Map<String, String>,
    val eventSeq: Long,
    val crashCount: Int
)

object UiLayoutAuditor {

    fun audit(
        nodes: List<UiNodeRecord>,
        screenWidthPx: Int,
        screenHeightPx: Int,
        density: Float,
        windowCount: Int,
        imeVisible: Boolean,
        imeHeightDp: Int
    ): JSONObject {
        val issues = JSONArray()
        var overlapCount = 0
        var clippedCount = 0
        var smallTouchCount = 0
        var missingLabelCount = 0
        var zeroSizeCount = 0

        val parentMap = nodes.associate { it.nodeId to it.parentId }

        fun isAncestor(candidateAncestor: String, nodeId: String): Boolean {
            var cur = parentMap[nodeId]
            var guard = 0
            while (cur != null && guard < 40) {
                if (cur == candidateAncestor) return true
                cur = parentMap[cur]
                guard++
            }
            return false
        }

        val appNodes = nodes.filter { it.windowType == "application" || it.windowType == "dialog" }

        // 1. Check individual node geometry and accessibility
        for (node in appNodes) {
            if (!node.visible) continue

            if (node.bounds.width() <= 0 || node.bounds.height() <= 0) {
                zeroSizeCount++
                if (issues.length() < 80) {
                    issues.put(issueJson(
                        type = "zero_size",
                        severity = "info",
                        node = node,
                        detail = "Visible node '${node.displayLabel().ifEmpty { node.className }}' has zero width or height."
                    ))
                }
                continue
            }

            if (node.clippedOffscreen && (node.clickable || node.editable || node.text.isNotEmpty())) {
                clippedCount++
                if (issues.length() < 80) {
                    issues.put(issueJson(
                        type = "clipped_offscreen",
                        severity = "warning",
                        node = node,
                        detail = "Element '${node.displayLabel().ifEmpty { node.className }}' extends outside viewport (${node.leftDp.roundToInt()},${node.topDp.roundToInt()}-${node.rightDp.roundToInt()},${node.bottomDp.roundToInt()}dp)."
                    ))
                }
            }

            if ((node.clickable || node.editable) && node.enabled) {
                if (node.widthDp < 44f || node.heightDp < 44f) {
                    smallTouchCount++
                    if (issues.length() < 80) {
                        issues.put(issueJson(
                            type = "small_touch_target",
                            severity = if (node.widthDp < 36f || node.heightDp < 36f) "error" else "warning",
                            node = node,
                            detail = "Touch target '${node.displayLabel().ifEmpty { node.className }}' is ${node.widthDp.roundToInt()}x${node.heightDp.roundToInt()}dp (recommended >= 48x48dp)."
                        ))
                    }
                }

                if (node.text.isEmpty() && node.contentDescription.isEmpty() && node.hintText.isEmpty() && !node.hasLabeledDescendant) {
                    missingLabelCount++
                    if (issues.length() < 80) {
                        issues.put(issueJson(
                            type = "missing_label",
                            severity = "warning",
                            node = node,
                            detail = "Interactive ${node.className} (${node.nodeId}) has no visible text, hint, or content_description."
                        ))
                    }
                }
            }
        }

        // 2. Check overlapping interactive siblings/unrelated controls within the same window
        val interactives = appNodes.filter {
            it.visible && (it.clickable || it.editable) && it.bounds.width() > 4 && it.bounds.height() > 4
        }
        for (i in interactives.indices) {
            val a = interactives[i]
            for (j in i + 1 until interactives.size) {
                val b = interactives[j]
                if (a.windowId != b.windowId) continue
                if (isAncestor(a.nodeId, b.nodeId) || isAncestor(b.nodeId, a.nodeId)) continue

                val interL = max(a.bounds.left, b.bounds.left)
                val interT = max(a.bounds.top, b.bounds.top)
                val interR = min(a.bounds.right, b.bounds.right)
                val interB = min(a.bounds.bottom, b.bounds.bottom)
                val interW = interR - interL
                val interH = interB - interT
                if (interW > 6 && interH > 6) {
                    val interArea = interW.toLong() * interH.toLong()
                    val areaA = a.bounds.width().toLong() * a.bounds.height().toLong()
                    val areaB = b.bounds.width().toLong() * b.bounds.height().toLong()
                    val minArea = min(areaA, areaB).coerceAtLeast(1L)
                    val overlapRatio = interArea.toDouble() / minArea.toDouble()
                    if (overlapRatio >= 0.18) {
                        overlapCount++
                        if (issues.length() < 80) {
                            issues.put(issueJson(
                                type = "overlap",
                                severity = "error",
                                node = a,
                                detail = "Interactive '${a.displayLabel().ifEmpty { a.nodeId }}' overlaps '${b.displayLabel().ifEmpty { b.nodeId }}' by ${(overlapRatio * 100).roundToInt()}%.",
                                peerNodeId = b.nodeId
                            ))
                        }
                    }
                }
            }
        }

        val penalty = (overlapCount * 15) + (clippedCount * 8) + (smallTouchCount * 6) + (missingLabelCount * 4) + (zeroSizeCount * 2)
        val score = (100 - penalty).coerceIn(0, 100)

        return JSONObject().apply {
            put("ok", true)
            put("score", score)
            put("passed", overlapCount == 0 && clippedCount == 0)
            put("screen_px", JSONObject().put("width", screenWidthPx).put("height", screenHeightPx))
            put("screen_dp", JSONObject().put("width", (screenWidthPx / density).roundToInt()).put("height", (screenHeightPx / density).roundToInt()))
            put("density", (density * 100).roundToInt() / 100.0)
            put("window_count", windowCount)
            put("ime_visible", imeVisible)
            put("ime_height_dp", imeHeightDp)
            put("inspected_node_count", appNodes.size)
            put("issue_count", issues.length())
            put("summary_counts", JSONObject().apply {
                put("overlap", overlapCount)
                put("clipped_offscreen", clippedCount)
                put("small_touch_target", smallTouchCount)
                put("missing_label", missingLabelCount)
                put("zero_size", zeroSizeCount)
            })
            put("issues", issues)
        }
    }

    fun computeStateDiff(
        before: UiFingerprint?,
        after: UiFingerprint?,
        eventsTriggered: List<AppBehaviorEvent>,
        newCrashCount: Int,
        settleMs: Long
    ): JSONObject {
        val diff = JSONObject()
        diff.put("settle_ms", settleMs)

        if (before == null || after == null) {
            diff.put("available", false)
            diff.put("events_triggered", AppBehaviorEventBus.toJsonArray(eventsTriggered.takeLast(12)))
            diff.put("new_crashes", newCrashCount)
            return diff
        }

        val screenChanged = before.packageName != after.packageName || before.windowClass != after.windowClass
        val addedTexts = after.visibleTexts.filter { it !in before.visibleTexts }.take(20)
        val removedTexts = before.visibleTexts.filter { it !in after.visibleTexts }.take(20)

        val stateChanges = JSONArray()
        for ((key, afterState) in after.nodeStates) {
            val prevState = before.nodeStates[key]
            if (prevState != null && prevState != afterState && stateChanges.length() < 15) {
                stateChanges.put(JSONObject().apply {
                    put("element", key)
                    put("before", prevState)
                    put("after", afterState)
                })
            }
        }

        diff.put("available", true)
        diff.put("active_package", after.packageName)
        diff.put("active_window", after.windowClass)
        diff.put("screen_changed", screenChanged)
        if (screenChanged) {
            diff.put("from_screen", "${before.packageName}/${before.windowClass}")
            diff.put("to_screen", "${after.packageName}/${after.windowClass}")
        }
        diff.put("keyboard_visible", after.keyboardVisible)
        if (before.keyboardVisible != after.keyboardVisible) {
            diff.put("keyboard_changed", if (after.keyboardVisible) "shown" else "hidden")
        }
        diff.put("window_count", after.windowCount)
        diff.put("ui_changed", screenChanged || addedTexts.isNotEmpty() || removedTexts.isNotEmpty() || stateChanges.length() > 0 || before.keyboardVisible != after.keyboardVisible)
        diff.put("added_texts", JSONArray(addedTexts))
        diff.put("removed_texts", JSONArray(removedTexts))
        diff.put("state_changes", stateChanges)
        diff.put("events_triggered", AppBehaviorEventBus.toJsonArray(eventsTriggered.takeLast(12)))
        diff.put("new_crashes", newCrashCount)
        return diff
    }

    private fun issueJson(
        type: String,
        severity: String,
        node: UiNodeRecord,
        detail: String,
        peerNodeId: String? = null
    ): JSONObject = JSONObject().apply {
        put("type", type)
        put("severity", severity)
        put("node_id", node.nodeId)
        if (peerNodeId != null) put("peer_node_id", peerNodeId)
        if (node.viewId.isNotEmpty()) put("view_id", node.viewId)
        if (node.displayLabel().isNotEmpty()) put("label", node.displayLabel())
        put("detail", detail)
        put("bounds_dp", JSONObject().apply {
            put("left", node.leftDp.roundToInt())
            put("top", node.topDp.roundToInt())
            put("right", node.rightDp.roundToInt())
            put("bottom", node.bottomDp.roundToInt())
        })
        put("size_dp", JSONObject().apply {
            put("width", node.widthDp.roundToInt())
            put("height", node.heightDp.roundToInt())
        })
    }
}
