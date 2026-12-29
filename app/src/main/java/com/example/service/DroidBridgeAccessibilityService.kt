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
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

class DroidBridgeAccessibilityService : AccessibilityService() {

    private val lastSnapshotNodes = ConcurrentHashMap<String, UiNodeRecord>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        _instance.value = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        val cls = event.className?.toString().orEmpty()
        val shortCls = cls.substringAfterLast('.')
        val eventText = event.text?.joinToString(" ") { it?.toString().orEmpty() }?.trim().orEmpty()
        val desc = event.contentDescription?.toString()?.trim().orEmpty()

        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                AppBehaviorEventBus.markUiMutation()
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val isDialog = cls.contains("Dialog", ignoreCase = true) ||
                    cls.contains("Popup", ignoreCase = true) ||
                    cls.contains("BottomSheet", ignoreCase = true) ||
                    cls.contains("Alert", ignoreCase = true)
                val category = if (isDialog) "dialog_opened" else "screen_changed"
                val summary = if (isDialog) {
                    "Dialog '$shortCls' opened" + if (eventText.isNotEmpty()) ": ${eventText.take(120)}" else ""
                } else {
                    "Screen $pkg/$shortCls"
                }
                AppBehaviorEventBus.record(
                    category = category,
                    packageName = pkg,
                    className = cls,
                    summary = summary,
                    details = JSONObject().apply {
                        if (eventText.isNotEmpty()) put("text", eventText.take(240))
                        if (desc.isNotEmpty()) put("content_description", desc.take(160))
                    }
                )
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                AppBehaviorEventBus.record(
                    category = "window_changed",
                    packageName = pkg.ifEmpty { AppBehaviorEventBus.activePackageName },
                    className = cls,
                    summary = "Interactive windows updated"
                )
            }
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED -> {
                if (eventText.isNotEmpty() || desc.isNotEmpty()) {
                    val label = eventText.ifEmpty { desc }
                    val isToast = cls.contains("Toast", ignoreCase = true) || cls.contains("Snackbar", ignoreCase = true)
                    AppBehaviorEventBus.record(
                        category = "toast",
                        packageName = pkg,
                        className = cls,
                        summary = "${if (isToast) "Toast/Snackbar" else "Notification"}: ${label.take(200)}",
                        details = JSONObject().put("text", label.take(300)).put("is_toast", isToast)
                    )
                }
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                val label = eventText.ifEmpty { desc.ifEmpty { shortCls } }
                AppBehaviorEventBus.record(
                    category = "view_clicked",
                    packageName = pkg,
                    className = cls,
                    summary = "Clicked '${label.take(120)}'",
                    details = JSONObject().apply {
                        if (eventText.isNotEmpty()) put("text", eventText.take(160))
                        if (desc.isNotEmpty()) put("content_description", desc.take(160))
                    }
                )
            }
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> {
                val label = eventText.ifEmpty { desc.ifEmpty { shortCls } }
                AppBehaviorEventBus.record(
                    category = "view_long_clicked",
                    packageName = pkg,
                    className = cls,
                    summary = "Long-clicked '${label.take(120)}'"
                )
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                AppBehaviorEventBus.record(
                    category = "text_changed",
                    packageName = pkg,
                    className = cls,
                    summary = "Text changed in $shortCls (${eventText.length} chars)",
                    details = JSONObject().put("text_preview", eventText.take(120))
                )
            }
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                AppBehaviorEventBus.record(
                    category = "scrolled",
                    packageName = pkg,
                    className = cls,
                    summary = "Scrolled $shortCls (from=${event.fromIndex}, to=${event.toIndex}, count=${event.itemCount})",
                    details = JSONObject().apply {
                        put("from_index", event.fromIndex)
                        put("to_index", event.toIndex)
                        put("item_count", event.itemCount)
                        put("scroll_x", event.scrollX)
                        put("scroll_y", event.scrollY)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            put("max_scroll_x", event.maxScrollX)
                            put("max_scroll_y", event.maxScrollY)
                        }
                    }
                )
            }
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> {
                val label = eventText.ifEmpty { desc.ifEmpty { shortCls } }
                AppBehaviorEventBus.record(
                    category = "focus_changed",
                    packageName = pkg,
                    className = cls,
                    summary = "Focused '${label.take(100)}'"
                )
            }
        }
    }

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
        return dispatchPathStroke(Path().apply { moveTo(px, py) }, durationMs = 60L)
    }

    suspend fun injectDoubleTap(x: Float, y: Float, normalized: Boolean = false): Boolean {
        val first = injectTap(x, y, normalized)
        if (!first) return false
        delay(85L)
        return injectTap(x, y, normalized)
    }

    suspend fun injectLongPress(
        x: Float,
        y: Float,
        durationMs: Long = 600L,
        normalized: Boolean = false
    ): Boolean {
        val (px, py) = resolveCoords(x, y, normalized)
        return dispatchPathStroke(Path().apply { moveTo(px, py) }, durationMs = durationMs.coerceIn(300L, 2500L))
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
        return dispatchPathStroke(path, durationMs = durationMs.coerceIn(50L, 2500L))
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
                    val hardwareBitmap = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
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

    private data class CollectedWindowTree(
        val records: List<UiNodeRecord>,
        val windowsJson: JSONArray,
        val activePackage: String,
        val imeVisible: Boolean,
        val imeHeightDp: Int,
        val screenW: Int,
        val screenH: Int,
        val density: Float
    )

    private fun windowTypeName(type: Int): String = when (type) {
        AccessibilityWindowInfo.TYPE_APPLICATION -> "application"
        AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "ime"
        AccessibilityWindowInfo.TYPE_SYSTEM -> "system"
        AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> "overlay"
        else -> "other"
    }

    private fun collectMultiWindowTree(
        maxNodes: Int,
        includeAllWindows: Boolean,
        includeNonInteractive: Boolean
    ): CollectedWindowTree? {
        val dm = resources.displayMetrics
        val screenW = dm.widthPixels.coerceAtLeast(1)
        val screenH = dm.heightPixels.coerceAtLeast(1)
        val density = dm.density.coerceAtLeast(0.5f)
        val screenArea = screenW.toFloat() * screenH.toFloat()

        val activeRoot = rootInActiveWindow
        val rawWindows = runCatching { windows }.getOrNull().orEmpty()
        var imeVisible = false
        var imeHeightDp = 0
        val windowsJson = JSONArray()
        val rootsToWalk = mutableListOf<Triple<AccessibilityNodeInfo, Int, String>>()

        if (rawWindows.isNotEmpty()) {
            for (win in rawWindows) {
                val wType = windowTypeName(win.type)
                val wRect = Rect()
                win.getBoundsInScreen(wRect)
                if (win.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD && wRect.height() > 0) {
                    imeVisible = true
                    imeHeightDp = (wRect.height() / density).roundToInt()
                }
                val root = win.root
                windowsJson.put(JSONObject().apply {
                    put("window_id", win.id)
                    put("type", wType)
                    put("title", win.title?.toString().orEmpty())
                    put("focused", win.isFocused)
                    put("active", win.isActive)
                    put("package_name", root?.packageName?.toString().orEmpty())
                    put("bounds_dp", JSONObject().apply {
                        put("left", (wRect.left / density).roundToInt())
                        put("top", (wRect.top / density).roundToInt())
                        put("right", (wRect.right / density).roundToInt())
                        put("bottom", (wRect.bottom / density).roundToInt())
                    })
                })
                if (root != null) {
                    val includeWin = if (includeAllWindows) {
                        win.type == AccessibilityWindowInfo.TYPE_APPLICATION ||
                            win.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD ||
                            win.type == AccessibilityWindowInfo.TYPE_SYSTEM
                    } else {
                        win.isActive || win.type == AccessibilityWindowInfo.TYPE_APPLICATION
                    }
                    if (includeWin) {
                        val refinedType = if (win.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                            wRect.width() < screenW * 0.96f && wRect.height() < screenH * 0.92f
                        ) "dialog" else wType
                        rootsToWalk.add(Triple(root, win.id, refinedType))
                    }
                }
            }
        }

        if (rootsToWalk.isEmpty()) {
            val fallback = activeRoot ?: return null
            rootsToWalk.add(Triple(fallback, fallback.windowId, "application"))
        }

        val records = mutableListOf<UiNodeRecord>()

        fun hasLabeledChild(node: AccessibilityNodeInfo, depthLeft: Int = 4): Boolean {
            if (depthLeft <= 0) return false
            for (i in 0 until node.childCount) {
                val c = node.getChild(i) ?: continue
                if (!c.text.isNullOrBlank() || !c.contentDescription.isNullOrBlank()) return true
                if (hasLabeledChild(c, depthLeft - 1)) return true
            }
            return false
        }

        fun visit(
            node: AccessibilityNodeInfo,
            parentId: String?,
            windowId: Int,
            windowType: String,
            depth: Int
        ) {
            if (records.size >= maxNodes || depth > 28) return
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val viewId = node.viewIdResourceName?.trim().orEmpty()
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) node.hintText?.toString()?.trim().orEmpty() else ""
            val err = node.error?.toString()?.trim().orEmpty()
            val stateDesc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) node.stateDescription?.toString()?.trim().orEmpty() else ""

            val interesting = includeNonInteractive ||
                node.isClickable || node.isLongClickable || node.isEditable || node.isScrollable ||
                node.isCheckable || text.isNotEmpty() || desc.isNotEmpty() || hint.isNotEmpty() ||
                err.isNotEmpty() || viewId.isNotEmpty()

            var currentId = parentId
            if (interesting && (rect.width() > 0 && rect.height() > 0 || includeNonInteractive)) {
                val nodeId = "n${records.size}"
                currentId = nodeId
                val cx = (rect.exactCenterX() / screenW.toFloat()).coerceIn(0f, 1f)
                val cy = (rect.exactCenterY() / screenH.toFloat()).coerceIn(0f, 1f)
                val coverage = ((rect.width().coerceAtLeast(0).toFloat() * rect.height().coerceAtLeast(0).toFloat()) / screenArea) * 100f
                val clipped = rect.left < -2 || rect.top < -2 || rect.right > screenW + 2 || rect.bottom > screenH + 2

                val rangeJson = node.rangeInfo?.let { r ->
                    JSONObject().put("current", r.current).put("min", r.min).put("max", r.max)
                }
                val collJson = node.collectionInfo?.let { c ->
                    JSONObject().put("rows", c.rowCount).put("cols", c.columnCount)
                }

                records.add(
                    UiNodeRecord(
                        nodeId = nodeId,
                        parentId = parentId,
                        windowId = windowId,
                        windowType = windowType,
                        packageName = node.packageName?.toString().orEmpty(),
                        depth = depth,
                        childCount = node.childCount,
                        text = text,
                        contentDescription = desc,
                        hintText = hint,
                        errorText = err,
                        stateDescription = stateDesc,
                        viewId = viewId,
                        className = node.className?.toString()?.substringAfterLast('.') ?: "View",
                        visible = node.isVisibleToUser,
                        clickable = node.isClickable,
                        longClickable = node.isLongClickable,
                        editable = node.isEditable,
                        scrollable = node.isScrollable,
                        checkable = node.isCheckable,
                        checked = node.isChecked,
                        selected = node.isSelected,
                        focused = node.isFocused,
                        enabled = node.isEnabled,
                        password = node.isPassword,
                        bounds = rect,
                        widthDp = rect.width() / density,
                        heightDp = rect.height() / density,
                        leftDp = rect.left / density,
                        topDp = rect.top / density,
                        rightDp = rect.right / density,
                        bottomDp = rect.bottom / density,
                        centerXNorm = cx,
                        centerYNorm = cy,
                        screenCoveragePct = coverage,
                        clippedOffscreen = clipped,
                        rangeInfoJson = rangeJson,
                        collectionInfoJson = collJson,
                        hasLabeledDescendant = if (text.isEmpty() && desc.isEmpty() && (node.isClickable || node.isEditable)) hasLabeledChild(node) else false
                    )
                )
            }

            for (i in 0 until node.childCount) {
                if (records.size >= maxNodes) break
                val child = node.getChild(i) ?: continue
                visit(child, currentId, windowId, windowType, depth + 1)
            }
        }

        for ((root, winId, wType) in rootsToWalk) {
            visit(root, null, winId, wType, 0)
        }

        val activePkg = activeRoot?.packageName?.toString()
            ?.takeIf { it.isNotBlank() }
            ?: AppBehaviorEventBus.activePackageName

        return CollectedWindowTree(
            records = records,
            windowsJson = windowsJson,
            activePackage = activePkg,
            imeVisible = imeVisible,
            imeHeightDp = imeHeightDp,
            screenW = screenW,
            screenH = screenH,
            density = density
        )
    }

    fun inspectUiTree(
        maxNodes: Int = 180,
        includeAllWindows: Boolean = true,
        includeNonInteractive: Boolean = false
    ): JSONObject {
        val tree = collectMultiWindowTree(
            maxNodes = maxNodes.coerceIn(20, 350),
            includeAllWindows = includeAllWindows,
            includeNonInteractive = includeNonInteractive
        ) ?: return JSONObject().put("ok", false).put("error", "No active window accessible")

        lastSnapshotNodes.clear()
        val nodesJson = JSONArray()
        for (rec in tree.records) {
            lastSnapshotNodes[rec.nodeId] = rec
            nodesJson.put(rec.toJson())
        }

        return JSONObject().apply {
            put("ok", true)
            put("package_name", tree.activePackage)
            put("active_window", AppBehaviorEventBus.activeWindowClass)
            put("screen_width", tree.screenW)
            put("screen_height", tree.screenH)
            put("density", (tree.density * 100).roundToInt() / 100.0)
            put("ime_visible", tree.imeVisible)
            put("ime_height_dp", tree.imeHeightDp)
            put("window_count", tree.windowsJson.length())
            put("windows", tree.windowsJson)
            put("node_count", nodesJson.length())
            put("nodes", nodesJson)
        }
    }

    fun auditUiLayout(includeAllWindows: Boolean = true): JSONObject {
        val tree = collectMultiWindowTree(
            maxNodes = 260,
            includeAllWindows = includeAllWindows,
            includeNonInteractive = false
        ) ?: return JSONObject().put("ok", false).put("error", "No active window accessible")

        lastSnapshotNodes.clear()
        tree.records.forEach { lastSnapshotNodes[it.nodeId] = it }

        return UiLayoutAuditor.audit(
            nodes = tree.records,
            screenWidthPx = tree.screenW,
            screenHeightPx = tree.screenH,
            density = tree.density,
            windowCount = tree.windowsJson.length(),
            imeVisible = tree.imeVisible,
            imeHeightDp = tree.imeHeightDp
        )
    }

    fun captureUiFingerprint(crashCount: Int): UiFingerprint? {
        val tree = collectMultiWindowTree(maxNodes = 120, includeAllWindows = true, includeNonInteractive = false)
            ?: return null
        val texts = LinkedHashSet<String>()
        val states = LinkedHashMap<String, String>()
        for (rec in tree.records) {
            if (rec.windowType != "application" && rec.windowType != "dialog") continue
            val lbl = rec.displayLabel()
            if (lbl.isNotEmpty() && texts.size < 80) texts.add(lbl.take(80))
            if (lbl.isNotEmpty() && (rec.clickable || rec.editable || rec.checkable)) {
                val stateStr = buildString {
                    append(if (rec.enabled) "en" else "dis")
                    if (rec.checkable) append(if (rec.checked) ",chk" else ",unchk")
                    if (rec.selected) append(",sel")
                    if (rec.focused) append(",foc")
                    if (rec.errorText.isNotEmpty()) append(",err:${rec.errorText.take(40)}")
                }
                states[lbl.take(50)] = stateStr
            }
        }
        return UiFingerprint(
            timestampMs = System.currentTimeMillis(),
            packageName = tree.activePackage,
            windowClass = AppBehaviorEventBus.activeWindowClass,
            keyboardVisible = tree.imeVisible,
            windowCount = tree.windowsJson.length(),
            visibleTexts = texts,
            nodeStates = states,
            eventSeq = AppBehaviorEventBus.currentSeq(),
            crashCount = crashCount
        )
    }

    fun getAppStateSummary(crashCount: Int): JSONObject {
        val tree = collectMultiWindowTree(maxNodes = 60, includeAllWindows = true, includeNonInteractive = false)
        val recentToasts = AppBehaviorEventBus.recentByCategory("toast", 5)
        val recentCustom = AppBehaviorEventBus.recentByCategory("custom_app_event", 8)
        val recentScreens = AppBehaviorEventBus.recentByCategory("screen_changed", 5)

        return JSONObject().apply {
            put("ok", true)
            put("package_name", tree?.activePackage ?: AppBehaviorEventBus.activePackageName)
            put("active_window", AppBehaviorEventBus.activeWindowClass)
            put("ime_visible", tree?.imeVisible ?: false)
            put("ime_height_dp", tree?.imeHeightDp ?: 0)
            put("window_count", tree?.windowsJson?.length() ?: 0)
            put("windows", tree?.windowsJson ?: JSONArray())
            put("latest_event_seq", AppBehaviorEventBus.currentSeq())
            put("crash_count", crashCount)
            put("recent_toasts", AppBehaviorEventBus.toJsonArray(recentToasts))
            put("recent_screens", AppBehaviorEventBus.toJsonArray(recentScreens))
            put("recent_custom_events", AppBehaviorEventBus.toJsonArray(recentCustom))
        }
    }

    data class MatchedLiveNode(
        val record: UiNodeRecord,
        val liveNode: AccessibilityNodeInfo?
    )

    private fun findLiveMatchingNodes(
        nodeId: String? = null,
        query: String? = null,
        viewId: String? = null,
        hint: String? = null,
        className: String? = null,
        clickableOnly: Boolean = false,
        editableOnly: Boolean = false,
        exact: Boolean = false
    ): List<MatchedLiveNode> {
        val nid = nodeId?.trim().orEmpty()
        if (nid.isNotEmpty()) {
            val cached = lastSnapshotNodes[nid]
            if (cached != null) {
                return listOf(MatchedLiveNode(cached, findLiveNodeByBounds(cached.bounds)))
            }
        }

        val q = query?.trim().orEmpty()
        val vid = viewId?.trim().orEmpty()
        val h = hint?.trim().orEmpty()
        val clsFilter = className?.trim().orEmpty()
        if (q.isEmpty() && vid.isEmpty() && h.isEmpty() && clsFilter.isEmpty() && !editableOnly) return emptyList()

        val tree = collectMultiWindowTree(maxNodes = 240, includeAllWindows = true, includeNonInteractive = false)
            ?: return emptyList()
        lastSnapshotNodes.clear()
        tree.records.forEach { lastSnapshotNodes[it.nodeId] = it }

        fun matches(candidate: String, target: String): Boolean {
            if (target.isEmpty()) return true
            return if (exact) candidate.equals(target, ignoreCase = true) else candidate.contains(target, ignoreCase = true)
        }

        val matched = tree.records.filter { rec ->
            if (!rec.visible || rec.bounds.width() <= 0 || rec.bounds.height() <= 0) return@filter false
            if (clickableOnly && !rec.clickable) return@filter false
            if (editableOnly && !rec.editable) return@filter false
            val qOk = q.isEmpty() || matches(rec.text, q) || matches(rec.contentDescription, q) || matches(rec.hintText, q)
            val vOk = vid.isEmpty() || matches(rec.viewId, vid)
            val hOk = h.isEmpty() || matches(rec.hintText, h)
            val cOk = clsFilter.isEmpty() || matches(rec.className, clsFilter)
            qOk && vOk && hOk && cOk
        }

        return matched.map { MatchedLiveNode(it, findLiveNodeByBounds(it.bounds)) }
    }

    private fun findLiveNodeByBounds(targetBounds: Rect): AccessibilityNodeInfo? {
        val roots = runCatching { windows.mapNotNull { it.root } }.getOrNull().orEmpty().ifEmpty {
            listOfNotNull(rootInActiveWindow)
        }
        val tmp = Rect()
        fun visit(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
            if (depth > 28) return null
            node.getBoundsInScreen(tmp)
            if (tmp == targetBounds) return node
            for (i in 0 until node.childCount) {
                val c = node.getChild(i) ?: continue
                val found = visit(c, depth + 1)
                if (found != null) return found
            }
            return null
        }
        for (r in roots) {
            val found = visit(r, 0)
            if (found != null) return found
        }
        return null
    }

    private fun findClickableAncestor(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var cur = node
        var guard = 0
        while (cur != null && guard < 8) {
            if (cur.isClickable) return cur
            cur = cur.parent
            guard++
        }
        return null
    }

    suspend fun tapElement(
        nodeId: String? = null,
        query: String? = null,
        viewId: String? = null,
        hint: String? = null,
        className: String? = null,
        exact: Boolean = false,
        nth: Int = 0,
        timeoutMs: Long = 3500L
    ): JSONObject {
        val clamped = timeoutMs.coerceIn(250L, 15_000L)
        val deadline = System.currentTimeMillis() + clamped
        var target: MatchedLiveNode? = null
        while (System.currentTimeMillis() <= deadline) {
            val list = findLiveMatchingNodes(nodeId, query, viewId, hint, className, exact = exact)
            if (list.isNotEmpty()) {
                target = list[nth.coerceIn(0, list.lastIndex)]
                break
            }
            delay(180L)
        }
        val match = target ?: return JSONObject().apply {
            put("ok", false)
            put("error", "No UI element matched (node_id=${nodeId.orEmpty()}, query=${query.orEmpty()}, view_id=${viewId.orEmpty()}, hint=${hint.orEmpty()})")
        }

        val tapped = injectTap(match.record.centerXNorm, match.record.centerYNorm, normalized = true)
        val finalOk = tapped || (findClickableAncestor(match.liveNode)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)

        return JSONObject().apply {
            put("ok", finalOk)
            put("x", match.record.centerXNorm)
            put("y", match.record.centerYNorm)
            put("normalized", true)
            put("node", match.record.toJson())
        }
    }

    suspend fun doubleTapElement(
        nodeId: String? = null,
        query: String? = null,
        viewId: String? = null,
        exact: Boolean = false,
        nth: Int = 0,
        timeoutMs: Long = 3500L
    ): JSONObject {
        val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(250L, 15_000L)
        var target: MatchedLiveNode? = null
        while (System.currentTimeMillis() <= deadline) {
            val list = findLiveMatchingNodes(nodeId, query, viewId, exact = exact)
            if (list.isNotEmpty()) {
                target = list[nth.coerceIn(0, list.lastIndex)]
                break
            }
            delay(180L)
        }
        val match = target ?: return JSONObject().put("ok", false).put("error", "Element not found for double-tap")
        val ok = injectDoubleTap(match.record.centerXNorm, match.record.centerYNorm, normalized = true)
        return JSONObject().put("ok", ok).put("node", match.record.toJson())
    }

    suspend fun longPressElement(
        nodeId: String? = null,
        query: String? = null,
        viewId: String? = null,
        exact: Boolean = false,
        nth: Int = 0,
        durationMs: Long = 700L,
        timeoutMs: Long = 3500L
    ): JSONObject {
        val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(250L, 15_000L)
        var target: MatchedLiveNode? = null
        while (System.currentTimeMillis() <= deadline) {
            val list = findLiveMatchingNodes(nodeId, query, viewId, exact = exact)
            if (list.isNotEmpty()) {
                target = list[nth.coerceIn(0, list.lastIndex)]
                break
            }
            delay(180L)
        }
        val match = target ?: return JSONObject().put("ok", false).put("error", "Element not found for long-press")
        val ok = injectLongPress(match.record.centerXNorm, match.record.centerYNorm, durationMs, normalized = true)
        return JSONObject().put("ok", ok).put("duration_ms", durationMs).put("node", match.record.toJson())
    }

    suspend fun dragAndDrop(
        fromNodeId: String? = null,
        fromQuery: String? = null,
        toNodeId: String? = null,
        toQuery: String? = null,
        x1: Float? = null,
        y1: Float? = null,
        x2: Float? = null,
        y2: Float? = null,
        durationMs: Long = 550L,
        normalized: Boolean = true
    ): JSONObject {
        val src = if (!fromNodeId.isNullOrBlank() || !fromQuery.isNullOrBlank()) {
            findLiveMatchingNodes(nodeId = fromNodeId, query = fromQuery).firstOrNull()
                ?: return JSONObject().put("ok", false).put("error", "Source element not found for drag")
        } else null
        val dst = if (!toNodeId.isNullOrBlank() || !toQuery.isNullOrBlank()) {
            findLiveMatchingNodes(nodeId = toNodeId, query = toQuery).firstOrNull()
                ?: return JSONObject().put("ok", false).put("error", "Target element not found for drag")
        } else null

        val sx = src?.record?.centerXNorm ?: x1 ?: return JSONObject().put("ok", false).put("error", "Source coordinates or node required")
        val sy = src?.record?.centerYNorm ?: y1 ?: return JSONObject().put("ok", false).put("error", "Source coordinates or node required")
        val ex = dst?.record?.centerXNorm ?: x2 ?: return JSONObject().put("ok", false).put("error", "Target coordinates or node required")
        val ey = dst?.record?.centerYNorm ?: y2 ?: return JSONObject().put("ok", false).put("error", "Target coordinates or node required")
        val norm = if (src != null || dst != null) true else normalized

        val ok = injectSwipe(sx, sy, ex, ey, durationMs.coerceIn(180L, 2500L), normalized = norm)
        return JSONObject().apply {
            put("ok", ok)
            put("from", JSONObject().put("x", sx).put("y", sy))
            put("to", JSONObject().put("x", ex).put("y", ey))
            put("duration_ms", durationMs)
        }
    }

    suspend fun typeIntoField(
        nodeId: String? = null,
        query: String? = null,
        viewId: String? = null,
        hint: String? = null,
        text: String,
        clearFirst: Boolean = true,
        submit: Boolean = false,
        exact: Boolean = false,
        timeoutMs: Long = 3500L
    ): JSONObject {
        val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(250L, 15_000L)
        var target: MatchedLiveNode? = null
        while (System.currentTimeMillis() <= deadline) {
            val specific = findLiveMatchingNodes(nodeId, query, viewId, hint, editableOnly = true, exact = exact)
            if (specific.isNotEmpty()) {
                target = specific.first()
                break
            }
            val anyMatch = findLiveMatchingNodes(nodeId, query, viewId, hint, exact = exact)
            if (anyMatch.isNotEmpty()) {
                target = anyMatch.first()
                break
            }
            delay(180L)
        }

        val match = target ?: return JSONObject().put("ok", false).put("error", "Editable field not found")
        // Focus field via tap first
        injectTap(match.record.centerXNorm, match.record.centerYNorm, normalized = true)
        delay(180L)

        val live = findLiveNodeByBounds(match.record.bounds)
            ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: match.liveNode

        val finalValue = if (clearFirst) {
            text
        } else {
            val existing = live?.text?.toString().orEmpty()
            existing + text
        }

        val setOk = if (live != null) {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, finalValue)
            }
            live.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } else {
            injectText(finalValue)
        }

        var submitted = false
        if (submit && setOk) {
            delay(120L)
            submitted = pressGlobalKey("IME_ENTER")
        }

        delay(100L)
        val refreshedText = findLiveNodeByBounds(match.record.bounds)?.text?.toString().orEmpty()

        return JSONObject().apply {
            put("ok", setOk)
            put("entered_text", text)
            put("verified_text", refreshedText)
            put("submitted", submitted)
            put("node", match.record.toJson())
        }
    }

    suspend fun scrollAction(
        direction: String = "down",
        nodeId: String? = null,
        distanceRatio: Float = 0.52f,
        durationMs: Long = 320L
    ): JSONObject {
        val dir = direction.trim().lowercase()
        val beforeSig = captureUiFingerprint(0)?.visibleTexts ?: linkedSetOf()

        var usedContainerAction = false
        var actionOk = false
        if (!nodeId.isNullOrBlank()) {
            val rec = lastSnapshotNodes[nodeId]
            val live = rec?.let { findLiveNodeByBounds(it.bounds) }
            if (live != null && live.isScrollable) {
                val accAction = if (dir == "up" || dir == "left") {
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                } else {
                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                }
                actionOk = live.performAction(accAction)
                usedContainerAction = actionOk
            }
        }

        if (!usedContainerAction) {
            val ratio = distanceRatio.coerceIn(0.15f, 0.8f)
            val half = ratio / 2f
            actionOk = when (dir) {
                "up" -> injectSwipe(0.5f, 0.5f - half, 0.5f, 0.5f + half, durationMs, normalized = true)
                "left" -> injectSwipe(0.5f - half, 0.5f, 0.5f + half, 0.5f, durationMs, normalized = true)
                "right" -> injectSwipe(0.5f + half, 0.5f, 0.5f - half, 0.5f, durationMs, normalized = true)
                else -> injectSwipe(0.5f, 0.5f + half, 0.5f, 0.5f - half, durationMs, normalized = true)
            }
        }

        delay(300L)
        val afterSig = captureUiFingerprint(0)?.visibleTexts ?: linkedSetOf()
        val reachedEnd = beforeSig.isNotEmpty() && beforeSig == afterSig

        return JSONObject().apply {
            put("ok", actionOk)
            put("direction", dir)
            put("used_container_action", usedContainerAction)
            put("reached_end", reachedEnd)
            put("newly_visible_count", afterSig.count { it !in beforeSig })
        }
    }

    suspend fun waitForElement(
        query: String? = null,
        viewId: String? = null,
        exact: Boolean = false,
        timeoutMs: Long = 5000L
    ): JSONObject {
        val clamped = timeoutMs.coerceIn(250L, 20_000L)
        val start = System.currentTimeMillis()
        val deadline = start + clamped
        while (System.currentTimeMillis() <= deadline) {
            val found = findLiveMatchingNodes(query = query, viewId = viewId, exact = exact).firstOrNull()
            if (found != null) {
                return JSONObject().apply {
                    put("ok", true)
                    put("found", true)
                    put("elapsed_ms", System.currentTimeMillis() - start)
                    put("node", found.record.toJson())
                }
            }
            delay(200L)
        }
        return JSONObject().apply {
            put("ok", false)
            put("found", false)
            put("elapsed_ms", System.currentTimeMillis() - start)
            put("error", "Element not found within ${clamped}ms (query=${query.orEmpty()}, view_id=${viewId.orEmpty()})")
        }
    }

    suspend fun waitUntilGone(
        query: String? = null,
        viewId: String? = null,
        exact: Boolean = false,
        timeoutMs: Long = 5000L
    ): JSONObject {
        val clamped = timeoutMs.coerceIn(250L, 20_000L)
        val start = System.currentTimeMillis()
        val deadline = start + clamped
        while (System.currentTimeMillis() <= deadline) {
            val found = findLiveMatchingNodes(query = query, viewId = viewId, exact = exact).firstOrNull()
            if (found == null) {
                return JSONObject().apply {
                    put("ok", true)
                    put("gone", true)
                    put("elapsed_ms", System.currentTimeMillis() - start)
                }
            }
            delay(200L)
        }
        return JSONObject().apply {
            put("ok", false)
            put("gone", false)
            put("elapsed_ms", System.currentTimeMillis() - start)
            put("error", "Element still visible after ${clamped}ms (query=${query.orEmpty()}, view_id=${viewId.orEmpty()})")
        }
    }

    suspend fun waitForIdle(quietMs: Long = 450L, timeoutMs: Long = 5000L): JSONObject {
        val clampedQuiet = quietMs.coerceIn(150L, 3000L)
        val clampedTimeout = timeoutMs.coerceIn(clampedQuiet, 20_000L)
        val start = System.currentTimeMillis()
        val deadline = start + clampedTimeout

        while (System.currentTimeMillis() <= deadline) {
            val idleFor = System.currentTimeMillis() - AppBehaviorEventBus.lastUiMutationMs
            if (idleFor >= clampedQuiet) {
                return JSONObject().apply {
                    put("ok", true)
                    put("idle", true)
                    put("elapsed_ms", System.currentTimeMillis() - start)
                    put("quiet_ms", idleFor)
                }
            }
            delay(100L)
        }

        return JSONObject().apply {
            put("ok", false)
            put("idle", false)
            put("elapsed_ms", System.currentTimeMillis() - start)
            put("error", "UI did not become idle for ${clampedQuiet}ms within ${clampedTimeout}ms")
        }
    }

    suspend fun tapByText(
        query: String? = null,
        viewId: String? = null,
        exact: Boolean = false,
        timeoutMs: Long = 3500L
    ): JSONObject = tapElement(query = query, viewId = viewId, exact = exact, timeoutMs = timeoutMs)

    suspend fun scrollToText(
        query: String,
        direction: String = "down",
        maxSwipes: Int = 6
    ): JSONObject {
        val q = query.trim()
        if (q.isEmpty()) return JSONObject().put("ok", false).put("error", "query is required")

        val limit = maxSwipes.coerceIn(1, 15)
        var staleCount = 0
        for (attempt in 0..limit) {
            val found = findLiveMatchingNodes(query = q, exact = false).firstOrNull()
            if (found != null) {
                return JSONObject().apply {
                    put("ok", true)
                    put("found", true)
                    put("swipes_performed", attempt)
                    put("node", found.record.toJson())
                }
            }
            if (attempt < limit) {
                val scrollRes = scrollAction(direction = direction, distanceRatio = 0.54f, durationMs = 320L)
                if (scrollRes.optBoolean("reached_end", false)) {
                    staleCount++
                    if (staleCount >= 2) {
                        return JSONObject().apply {
                            put("ok", false)
                            put("found", false)
                            put("reached_end", true)
                            put("swipes_performed", attempt + 1)
                            put("error", "Reached end of scrollable view without finding '$q'")
                        }
                    }
                } else {
                    staleCount = 0
                }
            }
        }
        return JSONObject().apply {
            put("ok", false)
            put("found", false)
            put("swipes_performed", limit)
            put("error", "Could not find '$q' after $limit swipes ($direction)")
        }
    }

    suspend fun assertElementState(
        nodeId: String? = null,
        query: String? = null,
        viewId: String? = null,
        hint: String? = null,
        exact: Boolean = false,
        expectedVisible: Boolean = true,
        expectedText: String? = null,
        expectedEnabled: Boolean? = null,
        expectedChecked: Boolean? = null,
        expectedSelected: Boolean? = null,
        expectedFocused: Boolean? = null,
        expectedError: String? = null,
        timeoutMs: Long = 3500L
    ): JSONObject {
        val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(250L, 15_000L)
        var match: MatchedLiveNode? = null

        if (!expectedVisible) {
            val gone = waitUntilGone(query = query, viewId = viewId, exact = exact, timeoutMs = timeoutMs)
            return JSONObject().apply {
                put("ok", gone.optBoolean("gone", false))
                put("passed", gone.optBoolean("gone", false))
                put("expected_visible", false)
                if (!gone.optBoolean("gone", false)) put("error", gone.optString("error"))
            }
        }

        while (System.currentTimeMillis() <= deadline) {
            match = findLiveMatchingNodes(nodeId, query, viewId, hint, exact = exact).firstOrNull()
            if (match != null) break
            delay(180L)
        }

        val found = match ?: return JSONObject().apply {
            put("ok", false)
            put("passed", false)
            put("error", "Assertion failed: element not visible (node_id=${nodeId.orEmpty()}, query=${query.orEmpty()}, view_id=${viewId.orEmpty()})")
        }

        val failures = JSONArray()
        val rec = found.record
        if (!expectedText.isNullOrEmpty()) {
            val okText = if (exact) rec.text.equals(expectedText, ignoreCase = true) else rec.text.contains(expectedText, ignoreCase = true)
            if (!okText) failures.put("Expected text '$expectedText' but got '${rec.text}'")
        }
        if (expectedEnabled != null && rec.enabled != expectedEnabled) {
            failures.put("Expected enabled=$expectedEnabled but got ${rec.enabled}")
        }
        if (expectedChecked != null && rec.checked != expectedChecked) {
            failures.put("Expected checked=$expectedChecked but got ${rec.checked}")
        }
        if (expectedSelected != null && rec.selected != expectedSelected) {
            failures.put("Expected selected=$expectedSelected but got ${rec.selected}")
        }
        if (expectedFocused != null && rec.focused != expectedFocused) {
            failures.put("Expected focused=$expectedFocused but got ${rec.focused}")
        }
        if (!expectedError.isNullOrEmpty() && !rec.errorText.contains(expectedError, ignoreCase = true)) {
            failures.put("Expected error '$expectedError' but got '${rec.errorText}'")
        }

        val passed = failures.length() == 0
        return JSONObject().apply {
            put("ok", passed)
            put("passed", passed)
            put("node", rec.toJson())
            if (!passed) {
                put("failures", failures)
                put("error", failures.optString(0))
            }
        }
    }

    companion object {
        private val _instance = MutableStateFlow<DroidBridgeAccessibilityService?>(null)
        val instance: StateFlow<DroidBridgeAccessibilityService?> = _instance.asStateFlow()
    }
}
