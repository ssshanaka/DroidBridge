package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

class DroidBridgeAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        _instance.value = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        super.onDestroy()
        if (_instance.value === this) {
            _instance.value = null
        }
    }

    private fun resolveCoords(rawX: Float, rawY: Float, normalized: Boolean): Pair<Float, Float> {
        val dm = resources.displayMetrics
        return if (normalized) {
            (rawX.coerceIn(0f, 1f) * dm.widthPixels) to (rawY.coerceIn(0f, 1f) * dm.heightPixels)
        } else {
            rawX.coerceIn(0f, dm.widthPixels.toFloat()) to rawY.coerceIn(0f, dm.heightPixels.toFloat())
        }
    }

    suspend fun injectTap(x: Float, y: Float, normalized: Boolean = false): Boolean {
        val (px, py) = resolveCoords(x, y, normalized)
        return dispatchPathStroke(
            Path().apply { moveTo(px, py) },
            durationMs = 60L
        )
    }

    suspend fun injectLongPress(
        x: Float,
        y: Float,
        durationMs: Long = 600L,
        normalized: Boolean = false
    ): Boolean {
        val (px, py) = resolveCoords(x, y, normalized)
        return dispatchPathStroke(
            Path().apply { moveTo(px, py) },
            durationMs = durationMs.coerceIn(300L, 2500L)
        )
    }

    suspend fun injectSwipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long = 280L,
        normalized: Boolean = false
    ): Boolean {
        val (startX, startY) = resolveCoords(x1, y1, normalized)
        val (endX, endY) = resolveCoords(x2, y2, normalized)
        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        return dispatchPathStroke(path, durationMs = durationMs.coerceIn(50L, 2000L))
    }

    private suspend fun dispatchPathStroke(path: Path, durationMs: Long): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    deferred.complete(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    deferred.complete(false)
                }
            },
            null
        )
        if (!dispatched) return false
        return deferred.await()
    }

    fun pressGlobalKey(key: String): Boolean {
        return when (key.trim().uppercase()) {
            "BACK" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "HOME" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "RECENTS", "APP_SWITCH" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "NOTIFICATIONS" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "QUICK_SETTINGS" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            "ENTER", "IME_ENTER" -> {
                val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                } else {
                    focused.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
            }
            else -> false
        }
    }

    fun injectText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findEditableNode(root) ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun findEditableNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val match = findEditableNode(child)
            if (match != null) return match
        }
        return null
    }

    suspend fun takeAccessibilityScreenshotBase64(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val deferred = CompletableDeferred<String?>()
        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    val hardwareBitmap = Bitmap.wrapHardwareBuffer(
                        screenshot.hardwareBuffer,
                        screenshot.colorSpace
                    )
                    val softBitmap = hardwareBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                    screenshot.hardwareBuffer.close()
                    if (softBitmap == null) {
                        deferred.complete(null)
                        return
                    }
                    val baos = ByteArrayOutputStream()
                    softBitmap.compress(Bitmap.CompressFormat.JPEG, 82, baos)
                    softBitmap.recycle()
                    hardwareBitmap.recycle()
                    deferred.complete(Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP))
                }

                override fun onFailure(errorCode: Int) {
                    deferred.complete(null)
                }
            }
        )
        return deferred.await()
    }

    fun inspectUiTree(maxNodes: Int = 140): JSONObject {
        val root = rootInActiveWindow
            ?: return JSONObject().put("ok", false).put("error", "No active window accessible")
        val dm = resources.displayMetrics
        val screenW = dm.widthPixels.coerceAtLeast(1)
        val screenH = dm.heightPixels.coerceAtLeast(1)
        val nodes = JSONArray()

        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (nodes.length() >= maxNodes || depth > 24) return
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val viewId = node.viewIdResourceName?.trim().orEmpty()
            val interesting = node.isClickable || node.isEditable || node.isScrollable ||
                text.isNotEmpty() || desc.isNotEmpty() || viewId.isNotEmpty()

            if (interesting && rect.width() > 0 && rect.height() > 0) {
                val cx = ((rect.exactCenterX() / screenW.toFloat()).coerceIn(0f, 1f))
                val cy = ((rect.exactCenterY() / screenH.toFloat()).coerceIn(0f, 1f))
                nodes.put(JSONObject().apply {
                    put("index", nodes.length())
                    put("depth", depth)
                    if (text.isNotEmpty()) put("text", text)
                    if (desc.isNotEmpty()) put("content_description", desc)
                    if (viewId.isNotEmpty()) put("view_id", viewId)
                    put("class_name", node.className?.toString()?.substringAfterLast('.') ?: "View")
                    put("clickable", node.isClickable)
                    put("editable", node.isEditable)
                    put("scrollable", node.isScrollable)
                    put("checked", node.isChecked)
                    put("focused", node.isFocused)
                    put("enabled", node.isEnabled)
                    put("bounds", JSONObject().apply {
                        put("left", rect.left)
                        put("top", rect.top)
                        put("right", rect.right)
                        put("bottom", rect.bottom)
                    })
                    put("center_normalized", JSONObject().apply {
                        put("x", (cx * 10000).toInt() / 10000.0)
                        put("y", (cy * 10000).toInt() / 10000.0)
                    })
                })
            }

            for (i in 0 until node.childCount) {
                if (nodes.length() >= maxNodes) break
                val child = node.getChild(i) ?: continue
                visit(child, depth + 1)
            }
        }

        visit(root, 0)
        return JSONObject().apply {
            put("ok", true)
            put("package_name", root.packageName?.toString().orEmpty())
            put("screen_width", screenW)
            put("screen_height", screenH)
            put("node_count", nodes.length())
            put("nodes", nodes)
        }
    }

    companion object {
        private val _instance = MutableStateFlow<DroidBridgeAccessibilityService?>(null)
        val instance: StateFlow<DroidBridgeAccessibilityService?> = _instance.asStateFlow()
    }
}
