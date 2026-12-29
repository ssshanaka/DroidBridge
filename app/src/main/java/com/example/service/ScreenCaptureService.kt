package com.example.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.Base64
import android.view.Display
import android.view.Surface
import androidx.core.app.NotificationCompat
import com.example.R
import com.example.protocol.DbsfFrameHeader
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

object MediaProjectionHolder {
    private val _isGranted = MutableStateFlow(false)
    val isGranted: StateFlow<Boolean> = _isGranted.asStateFlow()

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _isStreaming = MutableStateFlow(false)
    val isStreaming: StateFlow<Boolean> = _isStreaming.asStateFlow()

    private val _streamFps = MutableStateFlow(0)
    val streamFps: StateFlow<Int> = _streamFps.asStateFlow()

    var resultCode: Int = Activity.RESULT_CANCELED
    var resultData: Intent? = null

    fun setProjectionGrant(code: Int, data: Intent?) {
        resultCode = code
        resultData = data
        _isGranted.value = (code == Activity.RESULT_OK && data != null)
    }

    fun setRecording(recording: Boolean) {
        _isRecording.value = recording
    }

    fun setStreaming(streaming: Boolean, fps: Int = 0) {
        _isStreaming.value = streaming
        _streamFps.value = if (streaming) fps else 0
    }
}

class ScreenCaptureService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var mediaRecorder: MediaRecorder? = null
    private var currentRecordingFile: File? = null
    private var lastCompletedRecordingFile: File? = null

    private var streamDisplay: VirtualDisplay? = null
    private var streamReader: ImageReader? = null
    private var streamThread: HandlerThread? = null
    private var streamHandler: Handler? = null
    private val streamStopping = AtomicBoolean(false)

    private var activeStreamFps: Int = 15
    private var activeStreamQuality: Int = 65
    private var activeStreamMaxWidth: Int = 540
    private var activeStreamCallback: ((ByteArray) -> Unit)? = null
    private var lastDisplayRotation: Int = Surface.ROTATION_0
    private var displayListenerRegistered: Boolean = false

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY || !MediaProjectionHolder.isStreaming.value) return
            val dm = getSystemService(DisplayManager::class.java)
            val rot = dm?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
            if (rot != lastDisplayRotation) {
                lastDisplayRotation = rot
                val cb = activeStreamCallback ?: return
                Handler(Looper.getMainLooper()).postDelayed({
                    if (MediaProjectionHolder.isStreaming.value) {
                        startScreenStream(
                            fps = activeStreamFps,
                            quality = activeStreamQuality,
                            maxWidth = activeStreamMaxWidth,
                            onDbsfFrame = cb
                        )
                    }
                }, 180L)
            }
        }
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stopScreenStream()
            stopRecording()
            mediaProjection = null
            MediaProjectionHolder.setProjectionGrant(Activity.RESULT_CANCELED, null)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = buildNotification("Screen capture & live stream channel ready")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val code = MediaProjectionHolder.resultCode
        val data = MediaProjectionHolder.resultData
        if (code == Activity.RESULT_OK && data != null && mediaProjection == null) {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = mpm.getMediaProjection(code, data)?.also { proj ->
                proj.registerCallback(projectionCallback, Handler(Looper.getMainLooper()))
            }
        }
        return START_NOT_STICKY
    }

    suspend fun captureSingleScreenshotBase64(): String? {
        val projection = mediaProjection ?: return null
        val metrics = resources.displayMetrics
        val width = metrics.widthPixels.coerceAtMost(1080)
        val height = (metrics.heightPixels * (width.toFloat() / metrics.widthPixels)).toInt()
        val dpi = metrics.densityDpi

        val deferred = CompletableDeferred<String?>()
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        val display = projection.createVirtualDisplay(
            "DroidBridgeShot",
            width,
            height,
            dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            Handler(Looper.getMainLooper())
        )

        reader.setOnImageAvailableListener({ r ->
            val image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val plane = image.planes[0]
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * width
                val bmp = Bitmap.createBitmap(width + rowPadding / pixelStride, height, Bitmap.Config.ARGB_8888)
                bmp.copyPixelsFromBuffer(buffer)
                val cropped = Bitmap.createBitmap(bmp, 0, 0, width, height)
                bmp.recycle()
                val out = ByteArrayOutputStream()
                cropped.compress(Bitmap.CompressFormat.JPEG, 82, out)
                cropped.recycle()
                if (!deferred.isCompleted) {
                    deferred.complete(Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
                }
            } finally {
                image.close()
                display?.release()
                r.close()
            }
        }, Handler(Looper.getMainLooper()))

        return deferred.await()
    }

    fun startScreenStream(
        fps: Int = 15,
        quality: Int = 65,
        maxWidth: Int = 540,
        onDbsfFrame: (ByteArray) -> Unit
    ): Result<Pair<Int, Int>> {
        val projection = mediaProjection
            ?: return Result.failure(IllegalStateException("MediaProjection not granted"))

        stopScreenStream()
        streamStopping.set(false)

        return runCatching {
            val clampedFps = fps.coerceIn(2, 30)
            val clampedQuality = quality.coerceIn(25, 95)
            val clampedMaxW = maxWidth.coerceIn(240, 1080)
            activeStreamFps = clampedFps
            activeStreamQuality = clampedQuality
            activeStreamMaxWidth = clampedMaxW
            activeStreamCallback = onDbsfFrame

            val dm = getSystemService(DisplayManager::class.java)
            lastDisplayRotation = dm?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
            if (!displayListenerRegistered && dm != null) {
                dm.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
                displayListenerRegistered = true
            }

            val metrics = resources.displayMetrics
            val isLandscape = lastDisplayRotation == Surface.ROTATION_90 || lastDisplayRotation == Surface.ROTATION_270
            val naturalLong = maxOf(metrics.widthPixels, metrics.heightPixels)
            val naturalShort = minOf(metrics.widthPixels, metrics.heightPixels)
            val displayW = if (isLandscape) naturalLong else naturalShort
            val displayH = if (isLandscape) naturalShort else naturalLong

            val rawW = displayW.coerceAtMost(clampedMaxW)
            val width = (rawW and 0xFFFFFFFE.toInt()).coerceAtLeast(240)
            val rawH = (displayH * (width.toFloat() / displayW.coerceAtLeast(1))).toInt()
            val height = (rawH and 0xFFFFFFFE.toInt()).coerceAtLeast(240)
            val minIntervalMs = (1000L / clampedFps).coerceAtLeast(33L)
            val lastEmittedMs = AtomicLong(0L)

            val thread = HandlerThread("DroidBridgeScreenStream").apply { start() }
            val handler = Handler(thread.looper)
            streamThread = thread
            streamHandler = handler

            val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            streamReader = reader

            reader.setOnImageAvailableListener({ r ->
                if (streamStopping.get()) return@setOnImageAvailableListener
                val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                try {
                    val now = System.currentTimeMillis()
                    val prev = lastEmittedMs.get()
                    if (now - prev < minIntervalMs) {
                        return@setOnImageAvailableListener
                    }
                    lastEmittedMs.set(now)

                    val plane = image.planes[0]
                    val buffer = plane.buffer
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val rowPadding = rowStride - pixelStride * width
                    val paddedWidth = width + rowPadding / pixelStride
                    val bmp = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
                    bmp.copyPixelsFromBuffer(buffer)
                    val cropped = if (paddedWidth != width) {
                        Bitmap.createBitmap(bmp, 0, 0, width, height).also { bmp.recycle() }
                    } else {
                        bmp
                    }
                    val baos = ByteArrayOutputStream(24_576)
                    cropped.compress(Bitmap.CompressFormat.JPEG, clampedQuality, baos)
                    cropped.recycle()

                    val dbsfPacket = DbsfFrameHeader.encodeFrame(
                        width = width,
                        height = height,
                        timestampMs = now,
                        jpegBytes = baos.toByteArray()
                    )
                    onDbsfFrame(dbsfPacket)
                } catch (_: Throwable) {
                    // Ignore transient frame recycle races during stop
                } finally {
                    runCatching { image.close() }
                }
            }, handler)

            streamDisplay = projection.createVirtualDisplay(
                "DroidBridgeLiveStream",
                width,
                height,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler
            )
            MediaProjectionHolder.setStreaming(true, clampedFps)
            width to height
        }.onFailure {
            stopScreenStream()
        }
    }

    fun stopScreenStream() {
        streamStopping.set(true)
        if (displayListenerRegistered) {
            runCatching { getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(displayListener) }
            displayListenerRegistered = false
        }
        runCatching { streamDisplay?.release() }
        runCatching { streamReader?.setOnImageAvailableListener(null, null) }
        runCatching { streamReader?.close() }
        runCatching { streamThread?.quitSafely() }
        streamDisplay = null
        streamReader = null
        streamThread = null
        streamHandler = null
        MediaProjectionHolder.setStreaming(false, 0)
    }

    fun startRecording(): Result<File> {
        val projection = mediaProjection ?: return Result.failure(IllegalStateException("MediaProjection not granted"))
        if (MediaProjectionHolder.isRecording.value) {
            return Result.failure(IllegalStateException("Recording already active"))
        }

        return runCatching {
            val metrics = resources.displayMetrics
            val width = 720
            val height = ((metrics.heightPixels.toFloat() / metrics.widthPixels) * width).toInt() and 0xFFFFFFFE.toInt()
            val dir = File(cacheDir, "recordings").apply { mkdirs() }
            val outFile = File(dir, "rec_${System.currentTimeMillis()}.mp4")
            currentRecordingFile = outFile

            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            recorder.apply {
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setOutputFile(outFile.absolutePath)
                setVideoSize(width, height)
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                setVideoEncodingBitRate(3_000_000)
                setVideoFrameRate(30)
                prepare()
            }
            mediaRecorder = recorder
            virtualDisplay = projection.createVirtualDisplay(
                "DroidBridgeRecord",
                width,
                height,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                recorder.surface,
                null,
                null
            )
            recorder.start()
            MediaProjectionHolder.setRecording(true)
            outFile
        }
    }

    fun stopRecording(): File? {
        if (!MediaProjectionHolder.isRecording.value) return null
        runCatching { mediaRecorder?.stop() }
        runCatching { mediaRecorder?.reset() }
        runCatching { mediaRecorder?.release() }
        runCatching { virtualDisplay?.release() }
        mediaRecorder = null
        virtualDisplay = null
        MediaProjectionHolder.setRecording(false)
        val completed = currentRecordingFile?.takeIf { it.exists() && it.length() > 0L }
        if (completed != null) {
            lastCompletedRecordingFile = completed
        }
        return completed ?: currentRecordingFile
    }

    fun getLatestRecordingFile(): File? {
        return lastCompletedRecordingFile?.takeIf { it.exists() && it.length() > 0L }
            ?: currentRecordingFile?.takeIf { !MediaProjectionHolder.isRecording.value && it.exists() && it.length() > 0L }
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.screen_capture_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.screen_capture_channel_desc)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        stopScreenStream()
        stopRecording()
        runCatching { mediaProjection?.unregisterCallback(projectionCallback) }
        mediaProjection?.stop()
        mediaProjection = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "droidbridge_screen_capture"
        const val NOTIFICATION_ID = 2002
        var instance: ScreenCaptureService? = null
            private set
    }
}
