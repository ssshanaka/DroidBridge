package com.example.service

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicLong

data class AppBehaviorEvent(
    val seq: Long,
    val timestampMs: Long,
    val category: String,
    val packageName: String,
    val className: String,
    val summary: String,
    val details: JSONObject = JSONObject()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("seq", seq)
        put("timestamp_ms", timestampMs)
        put("category", category)
        put("package_name", packageName)
        put("class_name", className)
        put("summary", summary)
        if (details.length() > 0) {
            put("details", details)
        }
    }
}

/**
 * Thread-safe sequenced ring buffer and real-time event stream for Android app behavior,
 * Accessibility notifications (screen transitions, toasts, dialogs, scrolls, clicks, edits),
 * crashes, and opt-in custom app telemetry hooks.
 */
object AppBehaviorEventBus {
    private const val MAX_EVENTS = 250

    private val seqCounter = AtomicLong(0L)
    private val lock = Any()
    private val ringBuffer = ArrayDeque<AppBehaviorEvent>(MAX_EVENTS)

    private val _events = MutableSharedFlow<AppBehaviorEvent>(extraBufferCapacity = 128)
    val events: SharedFlow<AppBehaviorEvent> = _events.asSharedFlow()

    @Volatile
    var lastUiMutationMs: Long = System.currentTimeMillis()
        private set

    @Volatile
    var activePackageName: String = ""
        private set

    @Volatile
    var activeWindowClass: String = ""
        private set

    @Volatile
    private var lastScrollEmitMs: Long = 0L

    @Volatile
    private var lastTextEmitMs: Long = 0L

    @Volatile
    private var lastWindowChangedEmitMs: Long = 0L

    fun currentSeq(): Long = seqCounter.get()

    fun markUiMutation(timestampMs: Long = System.currentTimeMillis()) {
        lastUiMutationMs = timestampMs
    }

    fun record(
        category: String,
        packageName: String,
        className: String = "",
        summary: String,
        details: JSONObject = JSONObject()
    ): AppBehaviorEvent? {
        val now = System.currentTimeMillis()

        // Intelligent debounce on noisy high-frequency UI events
        when (category) {
            "scrolled" -> {
                lastUiMutationMs = now
                if (now - lastScrollEmitMs < 220L) return null
                lastScrollEmitMs = now
            }
            "text_changed" -> {
                lastUiMutationMs = now
                if (now - lastTextEmitMs < 180L) return null
                lastTextEmitMs = now
            }
            "window_changed" -> {
                lastUiMutationMs = now
                if (now - lastWindowChangedEmitMs < 250L) return null
                lastWindowChangedEmitMs = now
            }
            "screen_changed" -> {
                lastUiMutationMs = now
                if (packageName.isNotBlank()) activePackageName = packageName
                if (className.isNotBlank()) activeWindowClass = className
            }
            "dialog_opened", "toast", "view_clicked", "view_long_clicked", "focus_changed" -> {
                lastUiMutationMs = now
            }
        }

        val event = AppBehaviorEvent(
            seq = seqCounter.incrementAndGet(),
            timestampMs = now,
            category = category,
            packageName = packageName,
            className = className,
            summary = summary,
            details = details
        )

        synchronized(lock) {
            if (ringBuffer.size >= MAX_EVENTS) {
                ringBuffer.removeFirst()
            }
            ringBuffer.addLast(event)
        }
        _events.tryEmit(event)
        return event
    }

    fun query(
        sinceSeq: Long = 0L,
        category: String? = null,
        packageName: String? = null,
        limit: Int = 50
    ): List<AppBehaviorEvent> {
        val clamped = limit.coerceIn(1, MAX_EVENTS)
        val catFilter = category?.trim()?.takeIf { it.isNotBlank() }
        val pkgFilter = packageName?.trim()?.takeIf { it.isNotBlank() }
        synchronized(lock) {
            return ringBuffer
                .asSequence()
                .filter { evt ->
                    evt.seq > sinceSeq &&
                        (catFilter == null || evt.category.equals(catFilter, ignoreCase = true)) &&
                        (pkgFilter == null || evt.packageName.contains(pkgFilter, ignoreCase = true))
                }
                .toList()
                .takeLast(clamped)
        }
    }

    fun recentByCategory(category: String, limit: Int = 8): List<AppBehaviorEvent> {
        return query(sinceSeq = 0L, category = category, limit = limit)
    }

    suspend fun waitForEvent(
        category: String? = null,
        queryText: String? = null,
        packageName: String? = null,
        sinceSeq: Long = currentSeq(),
        timeoutMs: Long = 5000L
    ): JSONObject {
        val clampedTimeout = timeoutMs.coerceIn(250L, 30_000L)
        val start = System.currentTimeMillis()
        val deadline = start + clampedTimeout
        val q = queryText?.trim().orEmpty()

        while (System.currentTimeMillis() <= deadline) {
            val candidates = query(sinceSeq = sinceSeq, category = category, packageName = packageName, limit = 100)
            val matched = candidates.firstOrNull { evt ->
                if (q.isEmpty()) true
                else evt.summary.contains(q, ignoreCase = true) ||
                    evt.className.contains(q, ignoreCase = true) ||
                    evt.details.toString().contains(q, ignoreCase = true)
            }
            if (matched != null) {
                return JSONObject().apply {
                    put("ok", true)
                    put("matched", true)
                    put("elapsed_ms", System.currentTimeMillis() - start)
                    put("event", matched.toJson())
                    put("latest_seq", currentSeq())
                }
            }
            delay(150L)
        }

        return JSONObject().apply {
            put("ok", false)
            put("matched", false)
            put("elapsed_ms", System.currentTimeMillis() - start)
            put("latest_seq", currentSeq())
            put("error", "No matching app event within ${clampedTimeout}ms (category=${category.orEmpty()}, query=$q)")
        }
    }

    fun toJsonArray(events: List<AppBehaviorEvent>): JSONArray {
        return JSONArray().apply {
            events.forEach { put(it.toJson()) }
        }
    }
}
