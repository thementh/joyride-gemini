package com.example.live

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import com.example.control.CoordinateMapper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "ScreenCaptureEngine"

/**
 * Captures periodic screen frames via MediaProjection + VirtualDisplay + ImageReader:
 * - Scales capture dimensions so the short edge is 540 px
 * - Compresses each frame to JPEG quality 70
 * - Sends ~1 frame/second plus an extra fresh frame 400 ms after every tool action
 */
class ScreenCaptureEngine(
    private val context: Context,
    private val scope: CoroutineScope,
    private val mediaProjection: MediaProjection?,
    private val onProjectionStopped: () -> Unit,
) {
    companion object {
        const val SHORT_EDGE_PX = 768
        const val JPEG_QUALITY = 80
        const val PERIODIC_INTERVAL_MS = 1_000L
        const val POST_ACTION_DELAY_MS = 400L
    }

    private val released = AtomicBoolean(false)
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var periodicJob: Job? = null
    private var onFrameReadyCallback: (suspend (ByteArray) -> Unit)? = null

    private var captureWidth: Int = SHORT_EDGE_PX
    private var captureHeight: Int = SHORT_EDGE_PX

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TAG, "MediaProjection stopped by system or user.")
            release()
            onProjectionStopped()
        }
    }

    fun start(onJpegFrame: suspend (ByteArray) -> Unit) {
        onFrameReadyCallback = onJpegFrame

        val screen = CoordinateMapper.currentScreenDimensions(context)
        val scale = SHORT_EDGE_PX.toFloat() / minOf(screen.widthPx, screen.heightPx).toFloat()
        captureWidth = (screen.widthPx * scale).toInt().coerceAtLeast(2)
        captureHeight = (screen.heightPx * scale).toInt().coerceAtLeast(2)

        val thread = HandlerThread("JoyrideScreenCapture").apply { start() }
        val handler = Handler(thread.looper)
        captureThread = thread
        captureHandler = handler

        // No MediaProjection = screenshots come from Joyride Controls (no screen-sharing prompt).
        val projection = mediaProjection
        if (projection != null) {
            // Android 14+ requires registering a MediaProjection.Callback before createVirtualDisplay.
            projection.registerCallback(projectionCallback, handler)
            val reader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 2)
            imageReader = reader
            val densityDpi = context.resources.displayMetrics.densityDpi
            virtualDisplay = projection.createVirtualDisplay(
                "JoyrideVirtualDisplay",
                captureWidth,
                captureHeight,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler,
            )
        }

        periodicJob = scope.launch(Dispatchers.IO) {
            // Brief warm-up so VirtualDisplay renders its first frame
            delay(250L)
            while (isActive && !released.get()) {
                captureAndEmitFrame(periodic = true)
                delay(PERIODIC_INTERVAL_MS)
            }
        }
    }

    /**
     * Schedules an extra fresh screenshot 400 ms after a tool action executes.
     */
    /** Captures and sends a screenshot right now (used to show Gemini the result of its action). */
    suspend fun captureNow() {
        if (!released.get()) captureAndEmitFrame()
    }

    fun schedulePostActionFrame(delayMs: Long = POST_ACTION_DELAY_MS) {
        scope.launch(Dispatchers.IO) {
            delay(delayMs)
            if (!released.get()) {
                captureAndEmitFrame()
            }
        }
    }

    @Volatile private var lastSentLook: IntArray? = null
    @Volatile private var lastSentAtMs = 0L

    /** A tiny grayscale copy of a frame, just big enough to notice that something changed. */
    private fun lookOf(jpeg: ByteArray): IntArray? {
        val options = android.graphics.BitmapFactory.Options().apply { inSampleSize = 8 }
        val small = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options) ?: return null
        val pixels = IntArray(small.width * small.height)
        small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
        small.recycle()
        for (i in pixels.indices) {
            val p = pixels[i]
            pixels[i] = (((p shr 16) and 0xFF) * 3 + ((p shr 8) and 0xFF) * 6 + (p and 0xFF)) / 10
        }
        return pixels
    }

    private fun looksSame(a: IntArray?, b: IntArray?): Boolean {
        if (a == null || b == null || a.size != b.size) return false
        var changed = 0
        for (i in a.indices) {
            if (kotlin.math.abs(a[i] - b[i]) > 14 && ++changed >= 3) return false
        }
        return true
    }

    private suspend fun captureAndEmitFrame(periodic: Boolean = false) {
        val jpegBytes = captureLatestJpeg() ?: return
        // Data saver: skip routine frames while the screen looks the same (but send one every 10 s).
        val look = lookOf(jpegBytes)
        val now = android.os.SystemClock.uptimeMillis()
        val saver = com.example.control.JoyrideSessionStore.state.value.voiceStage.quickToggles["Data saver"] ?: true
        if (periodic && saver && now - lastSentAtMs < 10_000L && looksSame(look, lastSentLook)) return
        lastSentLook = look
        lastSentAtMs = now
        try {
            onFrameReadyCallback?.invoke(jpegBytes)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to dispatch captured frame", e)
        }
    }

    private suspend fun captureLatestJpeg(): ByteArray? {
        if (released.get()) return null
        if (mediaProjection == null) {
            return com.example.control.JoyrideAccessibilityService.instance
                ?.captureJpeg(captureWidth, captureHeight, JPEG_QUALITY)
        }
        val reader = imageReader ?: return null
        val image = try {
            reader.acquireLatestImage()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to acquire latest image", e)
            return null
        } ?: return null

        var rawBitmap: Bitmap? = null
        var croppedBitmap: Bitmap? = null
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * captureWidth
            val paddedWidth = captureWidth + (rowPadding / pixelStride)

            rawBitmap = Bitmap.createBitmap(paddedWidth, captureHeight, Bitmap.Config.ARGB_8888)
            rawBitmap.copyPixelsFromBuffer(buffer)

            val outputBitmap = if (paddedWidth != captureWidth) {
                croppedBitmap = Bitmap.createBitmap(rawBitmap, 0, 0, captureWidth, captureHeight)
                croppedBitmap
            } else {
                rawBitmap
            }

            val stream = ByteArrayOutputStream()
            val sent = if (com.example.control.precisionGridOn()) {
                com.example.control.drawPrecisionGrid(outputBitmap)
            } else {
                outputBitmap
            }
            sent.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, stream)
            if (sent !== outputBitmap) sent.recycle()
            stream.toByteArray()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to encode screenshot to JPEG", e)
            null
        } finally {
            croppedBitmap?.recycle()
            rawBitmap?.recycle()
            image.close()
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        periodicJob?.cancel()
        periodicJob = null

        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        }
        virtualDisplay = null

        try {
            imageReader?.close()
        } catch (_: Exception) {
        }
        imageReader = null

        try {
            mediaProjection?.unregisterCallback(projectionCallback)
        } catch (_: Exception) {
        }

        try {
            mediaProjection?.stop()
        } catch (_: Exception) {
        }

        captureThread?.quitSafely()
        captureThread = null
        captureHandler = null
    }
}
