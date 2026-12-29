package com.example.network

import org.json.JSONArray
import org.json.JSONObject

interface BridgeCommandDispatcher {
    suspend fun handleInstallApkBase64(
        base64Data: String?,
        splitsBase64: List<String>?,
        packageName: String?,
        autoLaunch: Boolean,
        sourceIde: String
    ): JSONObject

    suspend fun handleLaunchApp(packageName: String): JSONObject
    suspend fun handleStopApp(packageName: String): JSONObject
    suspend fun handleClearData(packageName: String): JSONObject
    suspend fun handleScreenshot(): JSONObject
    suspend fun handleRecordScreen(action: String, durationSec: Int): JSONObject
    suspend fun handleStreamScreen(action: String, fps: Int, quality: Int, maxWidth: Int): JSONObject
    suspend fun handleInjectTap(x: Float, y: Float, normalized: Boolean = false): JSONObject
    suspend fun handleInjectSwipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long,
        normalized: Boolean = false
    ): JSONObject
    suspend fun handleInjectLongPress(
        x: Float,
        y: Float,
        durationMs: Long,
        normalized: Boolean = false
    ): JSONObject
    suspend fun handleInjectText(text: String): JSONObject
    suspend fun handlePressKey(key: String): JSONObject
    suspend fun handleHotUiPatch(payload: JSONObject, sourceIde: String): JSONObject
    suspend fun handleHotReload(framework: String, devServerUrl: String?): JSONObject
    suspend fun handleGetStageState(): JSONObject
    suspend fun handleRequestLogs(channel: String?, level: String?, tag: String?, limit: Int): JSONObject
    suspend fun handleGetDeviceInfo(): JSONObject
    suspend fun handleGetRecentCrashes(): JSONObject
    suspend fun handleGetPerfMetrics(): JSONObject
    suspend fun handleInspectUiTree(maxNodes: Int = 140): JSONObject
    suspend fun handleGetStatusSnapshot(): JSONObject
    suspend fun handleGetClipboard(): JSONObject
    suspend fun handleSetClipboard(text: String): JSONObject
    suspend fun handleTapText(query: String?, viewId: String?, exact: Boolean, timeoutMs: Long): JSONObject
    suspend fun handleWaitForElement(query: String?, viewId: String?, exact: Boolean, timeoutMs: Long): JSONObject
    suspend fun handleScrollToText(query: String, direction: String, maxSwipes: Int): JSONObject
}

/**
 * Embedded Model Context Protocol (MCP) JSON-RPC 2.0 handler.
 * Exposes Android deployment, real-time simulator mirroring, Live Stage UI, and log tools + resources.
 */
class McpServerHandler(
    private val dispatcher: BridgeCommandDispatcher
) {

    suspend fun handleJsonRpc(rawJson: String): String {
        val req = runCatching { JSONObject(rawJson) }.getOrNull()
            ?: return jsonRpcError(JSONObject.NULL, -32700, "Parse error")

        val id = req.opt("id") ?: JSONObject.NULL
        val method = req.optString("method", "")
        val params = req.optJSONObject("params") ?: JSONObject()

        return when (method) {
            "initialize" -> {
                val result = JSONObject().apply {
                    put("protocolVersion", "2024-11-05")
                    put("capabilities", JSONObject().apply {
                        put("tools", JSONObject().apply { put("listChanged", true) })
                        put("resources", JSONObject().apply { put("subscribe", true); put("listChanged", true) })
                        put("logging", JSONObject())
                    })
                    put("serverInfo", JSONObject().apply {
                        put("name", "DroidBridge")
                        put("version", "1.1.0")
                    })
                }
                jsonRpcResult(id, result)
            }
            "notifications/initialized" -> jsonRpcResult(id, JSONObject())
            "ping" -> jsonRpcResult(id, JSONObject())
            "tools/list" -> jsonRpcResult(id, JSONObject().put("tools", buildToolsCatalog()))
            "tools/call" -> handleToolCall(id, params)
            "resources/list" -> jsonRpcResult(id, JSONObject().put("resources", buildResourcesCatalog()))
            "resources/read" -> handleResourceRead(id, params)
            else -> jsonRpcError(id, -32601, "Method not found: $method")
        }
    }

    private suspend fun handleToolCall(id: Any, params: JSONObject): String {
        val toolName = params.optString("name", "")
        val args = params.optJSONObject("arguments") ?: JSONObject()

        return try {
            val responseObj = when (toolName) {
                "antigravity_install_app" -> {
                    val splitsArray = args.optJSONArray("splits")
                    val splits = splitsArray?.let { arr ->
                        (0 until arr.length()).mapNotNull { idx -> arr.optString(idx).takeIf { it.isNotBlank() } }
                    }
                    dispatcher.handleInstallApkBase64(
                        base64Data = args.optString("apk_data").takeIf { it.isNotBlank() },
                        splitsBase64 = splits,
                        packageName = args.optString("package_name").takeIf { it.isNotBlank() },
                        autoLaunch = args.optBoolean("auto_launch", true),
                        sourceIde = "MCP Tool"
                    )
                }
                "antigravity_launch_app" -> dispatcher.handleLaunchApp(args.optString("package_name"))
                "antigravity_stop_app" -> dispatcher.handleStopApp(args.optString("package_name"))
                "antigravity_clear_data" -> dispatcher.handleClearData(args.optString("package_name"))
                "antigravity_screenshot" -> dispatcher.handleScreenshot()
                "antigravity_record_screen" -> dispatcher.handleRecordScreen(
                    action = args.optString("action", "start"),
                    durationSec = args.optInt("duration_sec", 10)
                )
                "antigravity_stream_screen" -> dispatcher.handleStreamScreen(
                    action = args.optString("action", "start"),
                    fps = args.optInt("fps", 15),
                    quality = args.optInt("quality", 65),
                    maxWidth = args.optInt("max_width", 540)
                )
                "antigravity_inject_tap" -> dispatcher.handleInjectTap(
                    x = args.optDouble("x", 0.0).toFloat(),
                    y = args.optDouble("y", 0.0).toFloat(),
                    normalized = args.optBoolean("normalized", false)
                )
                "antigravity_inject_swipe" -> dispatcher.handleInjectSwipe(
                    x1 = args.optDouble("x1", 0.0).toFloat(),
                    y1 = args.optDouble("y1", 0.0).toFloat(),
                    x2 = args.optDouble("x2", 0.0).toFloat(),
                    y2 = args.optDouble("y2", 0.0).toFloat(),
                    durationMs = args.optLong("duration_ms", 280L),
                    normalized = args.optBoolean("normalized", false)
                )
                "antigravity_press_key" -> dispatcher.handlePressKey(args.optString("key", "BACK"))
                "antigravity_inject_text" -> dispatcher.handleInjectText(args.optString("text", ""))
                "antigravity_render_stage_ui" -> dispatcher.handleHotUiPatch(args, "MCP Live Stage")
                "antigravity_hot_reload" -> dispatcher.handleHotReload(
                    framework = args.optString("framework", "react_native"),
                    devServerUrl = args.optString("dev_server_url").takeIf { it.isNotBlank() }
                )
                "antigravity_request_logs" -> dispatcher.handleRequestLogs(
                    channel = args.optString("channel").takeIf { it.isNotBlank() },
                    level = args.optString("level").takeIf { it.isNotBlank() },
                    tag = args.optString("tag").takeIf { it.isNotBlank() },
                    limit = args.optInt("limit", 100)
                )
                "antigravity_get_device_info" -> dispatcher.handleGetDeviceInfo()
                "antigravity_inspect_ui" -> dispatcher.handleInspectUiTree(args.optInt("max_nodes", 140))
                "antigravity_get_clipboard" -> dispatcher.handleGetClipboard()
                "antigravity_set_clipboard" -> dispatcher.handleSetClipboard(args.optString("text", ""))
                "antigravity_tap_text" -> dispatcher.handleTapText(
                    query = args.optString("query").takeIf { it.isNotBlank() },
                    viewId = args.optString("view_id").takeIf { it.isNotBlank() },
                    exact = args.optBoolean("exact", false),
                    timeoutMs = args.optLong("timeout_ms", 3500L)
                )
                "antigravity_wait_for_element" -> dispatcher.handleWaitForElement(
                    query = args.optString("query").takeIf { it.isNotBlank() },
                    viewId = args.optString("view_id").takeIf { it.isNotBlank() },
                    exact = args.optBoolean("exact", false),
                    timeoutMs = args.optLong("timeout_ms", 5000L)
                )
                "antigravity_scroll_to_text" -> dispatcher.handleScrollToText(
                    query = args.optString("query", ""),
                    direction = args.optString("direction", "down"),
                    maxSwipes = args.optInt("max_swipes", 6)
                )
                else -> return jsonRpcError(id, -32602, "Unknown tool: $toolName")
            }

            val content = JSONArray()
            if (toolName == "antigravity_screenshot" && responseObj.has("image_base64")) {
                content.put(JSONObject().apply {
                    put("type", "image")
                    put("data", responseObj.getString("image_base64"))
                    put("mimeType", "image/jpeg")
                })
            }
            content.put(JSONObject().apply {
                put("type", "text")
                put("text", responseObj.toString(2))
            })

            jsonRpcResult(
                id,
                JSONObject().apply {
                    put("content", content)
                    put("isError", !responseObj.optBoolean("ok", true))
                }
            )
        } catch (t: Throwable) {
            jsonRpcError(id, -32000, t.message ?: "Tool execution failed")
        }
    }

    private suspend fun handleResourceRead(id: Any, params: JSONObject): String {
        val uri = params.optString("uri", "")
        val payload = when (uri) {
            "droidbridge://logs/live" -> dispatcher.handleRequestLogs(null, null, null, 150)
            "droidbridge://device/status" -> dispatcher.handleGetDeviceInfo()
            "droidbridge://metrics/perf" -> dispatcher.handleGetPerfMetrics()
            "droidbridge://crashes/recent" -> dispatcher.handleGetRecentCrashes()
            "droidbridge://stage/tree" -> dispatcher.handleGetStageState()
            "droidbridge://ui/tree" -> dispatcher.handleInspectUiTree(140)
            else -> return jsonRpcError(id, -32002, "Resource not found: $uri")
        }

        val contents = JSONArray().put(
            JSONObject().apply {
                put("uri", uri)
                put("mimeType", "application/json")
                put("text", payload.toString(2))
            }
        )
        return jsonRpcResult(id, JSONObject().put("contents", contents))
    }

    fun buildToolsCatalog(): JSONArray {
        return JSONArray().apply {
            put(toolDef(
                name = "antigravity_install_app",
                description = "Install a single or split APK bundle on the connected Android device (prompts user for confirmation).",
                props = JSONObject().apply {
                    put("apk_data", JSONObject().put("type", "string").put("description", "Base64-encoded APK bytes"))
                    put("splits", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string")).put("description", "Optional Base64-encoded split APKs"))
                    put("package_name", JSONObject().put("type", "string"))
                    put("auto_launch", JSONObject().put("type", "boolean"))
                },
                required = listOf("apk_data")
            ))
            put(toolDef(
                name = "antigravity_launch_app",
                description = "Launch an installed Android app by package name.",
                props = JSONObject().put("package_name", JSONObject().put("type", "string")),
                required = listOf("package_name")
            ))
            put(toolDef(
                name = "antigravity_stop_app",
                description = "Stop or open force-stop controls for an app package.",
                props = JSONObject().put("package_name", JSONObject().put("type", "string")),
                required = listOf("package_name")
            ))
            put(toolDef(
                name = "antigravity_clear_data",
                description = "Clear app cache/data or open storage settings for a package.",
                props = JSONObject().put("package_name", JSONObject().put("type", "string")),
                required = listOf("package_name")
            ))
            put(toolDef(
                name = "antigravity_screenshot",
                description = "Capture a live screenshot from the device screen.",
                props = JSONObject().put("format", JSONObject().put("type", "string").put("enum", JSONArray(listOf("jpeg", "png")))),
                required = emptyList()
            ))
            put(toolDef(
                name = "antigravity_record_screen",
                description = "Start or stop MediaProjection screen recording on the device.",
                props = JSONObject().apply {
                    put("action", JSONObject().put("type", "string").put("enum", JSONArray(listOf("start", "stop"))))
                    put("duration_sec", JSONObject().put("type", "integer"))
                },
                required = listOf("action")
            ))
            put(toolDef(
                name = "antigravity_stream_screen",
                description = "Start or stop continuous MediaProjection DBSF binary JPEG screen streaming over WebSocket.",
                props = JSONObject().apply {
                    put("action", JSONObject().put("type", "string").put("enum", JSONArray(listOf("start", "stop"))))
                    put("fps", JSONObject().put("type", "integer").put("description", "Frames per second (2..30)"))
                    put("quality", JSONObject().put("type", "integer").put("description", "JPEG quality (25..95)"))
                    put("max_width", JSONObject().put("type", "integer").put("description", "Max stream width in px (240..1080)"))
                },
                required = listOf("action")
            ))
            put(toolDef(
                name = "antigravity_inject_tap",
                description = "Simulate a touch tap at screen coordinates (x, y) via AccessibilityService. Set normalized=true for 0.0..1.0 ratios.",
                props = JSONObject().apply {
                    put("x", JSONObject().put("type", "number"))
                    put("y", JSONObject().put("type", "number"))
                    put("normalized", JSONObject().put("type", "boolean"))
                },
                required = listOf("x", "y")
            ))
            put(toolDef(
                name = "antigravity_inject_swipe",
                description = "Simulate a swipe gesture from (x1, y1) to (x2, y2) via AccessibilityService. Supports normalized 0.0..1.0 coords.",
                props = JSONObject().apply {
                    put("x1", JSONObject().put("type", "number"))
                    put("y1", JSONObject().put("type", "number"))
                    put("x2", JSONObject().put("type", "number"))
                    put("y2", JSONObject().put("type", "number"))
                    put("duration_ms", JSONObject().put("type", "integer"))
                    put("normalized", JSONObject().put("type", "boolean"))
                },
                required = listOf("x1", "y1", "x2", "y2")
            ))
            put(toolDef(
                name = "antigravity_press_key",
                description = "Trigger an Android global key or IME action (BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS, ENTER).",
                props = JSONObject().put("key", JSONObject().put("type", "string")),
                required = listOf("key")
            ))
            put(toolDef(
                name = "antigravity_inject_text",
                description = "Inject text into the currently focused input field via AccessibilityService.",
                props = JSONObject().put("text", JSONObject().put("type", "string")),
                required = listOf("text")
            ))
            put(toolDef(
                name = "antigravity_render_stage_ui",
                description = "Push a declarative Material 3 JSON UI tree to DroidBridge's Live Stage tab in <50ms without APK rebuilds.",
                props = JSONObject().apply {
                    put("title", JSONObject().put("type", "string"))
                    put("tree", JSONObject().put("type", "object"))
                    put("state", JSONObject().put("type", "object"))
                    put("theme", JSONObject().put("type", "object"))
                    put("framework", JSONObject().put("type", "string"))
                    put("focus_stage", JSONObject().put("type", "boolean"))
                },
                required = listOf("tree")
            ))
            put(toolDef(
                name = "antigravity_hot_reload",
                description = "Trigger fast reload for React Native Metro (:8081/reload), Flutter dev server, or Live Stage.",
                props = JSONObject().apply {
                    put("framework", JSONObject().put("type", "string"))
                    put("dev_server_url", JSONObject().put("type", "string"))
                },
                required = listOf("framework")
            ))
            put(toolDef(
                name = "antigravity_request_logs",
                description = "Fetch recent filtered Logcat, backend, crash, perf, or agent logs.",
                props = JSONObject().apply {
                    put("channel", JSONObject().put("type", "string"))
                    put("level", JSONObject().put("type", "string"))
                    put("tag", JSONObject().put("type", "string"))
                    put("limit", JSONObject().put("type", "integer"))
                },
                required = emptyList()
            ))
            put(toolDef(
                name = "antigravity_get_device_info",
                description = "Return live hardware, OS, battery, network, and capability status for this Android device.",
                props = JSONObject(),
                required = emptyList()
            ))
            put(toolDef(
                name = "antigravity_inspect_ui",
                description = "Inspect the live Android Accessibility UI tree with text, view IDs, clickable/editable flags, and normalized tap coordinates.",
                props = JSONObject().put("max_nodes", JSONObject().put("type", "integer")),
                required = emptyList()
            ))
            put(toolDef(
                name = "antigravity_tap_text",
                description = "Find a UI element by visible text, content description, or view_id and tap it automatically.",
                props = JSONObject().apply {
                    put("query", JSONObject().put("type", "string"))
                    put("view_id", JSONObject().put("type", "string"))
                    put("exact", JSONObject().put("type", "boolean"))
                    put("timeout_ms", JSONObject().put("type", "integer"))
                },
                required = emptyList()
            ))
            put(toolDef(
                name = "antigravity_wait_for_element",
                description = "Wait until a UI element matching query or view_id appears on screen.",
                props = JSONObject().apply {
                    put("query", JSONObject().put("type", "string"))
                    put("view_id", JSONObject().put("type", "string"))
                    put("exact", JSONObject().put("type", "boolean"))
                    put("timeout_ms", JSONObject().put("type", "integer"))
                },
                required = emptyList()
            ))
            put(toolDef(
                name = "antigravity_scroll_to_text",
                description = "Scroll the screen until matching text becomes visible.",
                props = JSONObject().apply {
                    put("query", JSONObject().put("type", "string"))
                    put("direction", JSONObject().put("type", "string").put("enum", JSONArray(listOf("down", "up", "left", "right"))))
                    put("max_swipes", JSONObject().put("type", "integer"))
                },
                required = listOf("query")
            ))
            put(toolDef(
                name = "antigravity_get_clipboard",
                description = "Read the current plain text from the Android device clipboard.",
                props = JSONObject(),
                required = emptyList()
            ))
            put(toolDef(
                name = "antigravity_set_clipboard",
                description = "Write plain text to the Android device clipboard.",
                props = JSONObject().put("text", JSONObject().put("type", "string")),
                required = listOf("text")
            ))
        }
    }

    private fun buildResourcesCatalog(): JSONArray {
        return JSONArray().apply {
            put(resourceDef("droidbridge://logs/live", "Live Multi-Channel Logs", "Recent Logcat, backend, crash, perf, and agent logs"))
            put(resourceDef("droidbridge://device/status", "Device Hardware & Link Status", "OS version, battery, Wi-Fi/USB, and service permissions"))
            put(resourceDef("droidbridge://metrics/perf", "Performance Snapshot", "Memory, frame drop rate, CPU load, and network I/O"))
            put(resourceDef("droidbridge://crashes/recent", "Crash & ANR Reports", "Recent native crashes, uncaught exceptions, and exit reasons"))
            put(resourceDef("droidbridge://stage/tree", "Live Stage Declarative UI Tree", "Current Live Stage UI JSON tree, state bindings, and revision metrics"))
            put(resourceDef("droidbridge://ui/tree", "Active Window Accessibility UI Tree", "Live semantic node hierarchy and normalized bounds for automated testing"))
        }
    }

    private fun toolDef(
        name: String,
        description: String,
        props: JSONObject,
        required: List<String>
    ): JSONObject {
        return JSONObject().apply {
            put("name", name)
            put("description", description)
            put("inputSchema", JSONObject().apply {
                put("type", "object")
                put("properties", props)
                if (required.isNotEmpty()) put("required", JSONArray(required))
            })
        }
    }

    private fun resourceDef(uri: String, name: String, description: String): JSONObject {
        return JSONObject().apply {
            put("uri", uri)
            put("name", name)
            put("description", description)
            put("mimeType", "application/json")
        }
    }

    private fun jsonRpcResult(id: Any, result: JSONObject): String {
        return JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", id)
            put("result", result)
        }.toString()
    }

    private fun jsonRpcError(id: Any, code: Int, message: String): String {
        return JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", id)
            put("error", JSONObject().apply {
                put("code", code)
                put("message", message)
            })
        }.toString()
    }
}
