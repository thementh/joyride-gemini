package com.example.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Bundle
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.ai.JoyrideToolCall
import com.example.ai.KeyAction
import com.example.ai.ScrollDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val TAG = "PhoneControlExecutor"

/**
 * Clean abstraction for executing Gemini tool calls.
 * Default implementation stays strictly inside the app's Compose hierarchy to maintain
 * Google Play Creator Program compliance (no BIND_ACCESSIBILITY_SERVICE or SYSTEM_ALERT_WINDOW).
 */
interface PhoneControlExecutor {
    suspend fun execute(toolCall: JoyrideToolCall): Boolean
}

class InAppControlExecutor(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onEndSessionRequested: () -> Unit,
    private val foregroundScreenProvider: () -> Pair<String?, String?> = { context.packageName to null },
) : PhoneControlExecutor {

    private val mainHandler = Handler(Looper.getMainLooper())

    override suspend fun execute(toolCall: JoyrideToolCall): Boolean {
        if (toolCall is JoyrideToolCall.EndSession) {
            JoyrideSessionStore.appendActionLog("end_session", "Ending voice session", succeeded = true)
            onEndSessionRequested()
            return true
        }

        // Safety Rule 1: Never act on the lock screen.
        if (SafetyGuard.isDeviceLocked(context)) {
            Log.w(TAG, "Blocked ${toolCall.rawName}: device is locked.")
            JoyrideSessionStore.appendActionLog(toolCall.rawName, "Blocked on lock screen", succeeded = false)
            return false
        }

        // Safety Rule 2: Block restricted Settings / PermissionController / PackageInstaller screens.
        val (fgPkg, fgClass) = foregroundScreenProvider()
        if (SafetyGuard.isBlockedForegroundScreen(fgPkg, fgClass)) {
            Log.w(TAG, "Blocked ${toolCall.rawName}: restricted screen in front ($fgPkg/$fgClass).")
            JoyrideSessionStore.appendActionLog(
                toolCall.rawName,
                "Blocked on restricted system screen",
                succeeded = false,
            )
            return false
        }

        val screen = CoordinateMapper.currentScreenDimensions(context)

        return when (toolCall) {
            is JoyrideToolCall.Tap -> handlePointerAction(
                toolName = "tap",
                normX = toolCall.x,
                normY = toolCall.y,
                screen = screen,
                isLongPress = false,
                holdDurationMs = 45L,
            )

            is JoyrideToolCall.LongPress -> handlePointerAction(
                toolName = "long_press",
                normX = toolCall.x,
                normY = toolCall.y,
                screen = screen,
                isLongPress = true,
                holdDurationMs = 600L,
            )

            is JoyrideToolCall.Swipe -> {
                val start = CoordinateMapper.toScreenPixels(toolCall.x1, toolCall.y1, screen)
                val end = CoordinateMapper.toScreenPixels(toolCall.x2, toolCall.y2, screen)
                val trailId = JoyrideSessionStore.showSwipeTrail(start.x, start.y, end.x, end.y)
                val dx = end.x - start.x
                val dy = end.y - start.y
                val inferredDirection = inferScrollFromSwipe(dx, dy)
                if (inferredDirection != null) {
                    JoyrideSessionStore.emitScroll(inferredDirection)
                }
                scope.launch {
                    delay(650L)
                    JoyrideSessionStore.clearSwipeTrail(trailId)
                }
                JoyrideSessionStore.setLastGestureNote(
                    "Swiped (${toolCall.x1.toInt()},${toolCall.y1.toInt()}) -> (${toolCall.x2.toInt()},${toolCall.y2.toInt()})"
                )
                JoyrideSessionStore.appendActionLog(
                    "swipe",
                    "(${toolCall.x1.toInt()},${toolCall.y1.toInt()}) -> (${toolCall.x2.toInt()},${toolCall.y2.toInt()})",
                    succeeded = true,
                )
                delay(300L)
                true
            }

            is JoyrideToolCall.Scroll -> {
                val (x1, y1, x2, y2) = scrollVectorNormalized(toolCall.direction)
                val start = CoordinateMapper.toScreenPixels(x1, y1, screen)
                val end = CoordinateMapper.toScreenPixels(x2, y2, screen)
                val trailId = JoyrideSessionStore.showSwipeTrail(start.x, start.y, end.x, end.y)
                JoyrideSessionStore.emitScroll(toolCall.direction)
                scope.launch {
                    delay(650L)
                    JoyrideSessionStore.clearSwipeTrail(trailId)
                }
                JoyrideSessionStore.setLastGestureNote("Scrolled ${toolCall.direction.name.lowercase()}")
                JoyrideSessionStore.appendActionLog(
                    "scroll",
                    "direction=${toolCall.direction.name.lowercase()}",
                    succeeded = true,
                )
                delay(300L)
                true
            }

            is JoyrideToolCall.TypeText -> {
                val focused = JoyrideSessionStore.state.value.voiceStage.focusedField
                // Safety Rule 3: Never type into password fields (isPassword nodes).
                val isPasswordNode = focused == FocusedStageField.PROTECTED_PASSWORD
                if (SafetyGuard.isPasswordFieldBlocked(isPasswordNode)) {
                    Log.w(TAG, "Blocked type_text: focused node is a password field.")
                    JoyrideSessionStore.appendActionLog(
                        "type_text",
                        "Blocked: password field is protected",
                        succeeded = false,
                    )
                    false
                } else if (focused == FocusedStageField.NONE) {
                    JoyrideSessionStore.appendActionLog(
                        "type_text",
                        "No editable field focused",
                        succeeded = false,
                    )
                    false
                } else {
                    // Append to existing text in the focused editable node
                    JoyrideSessionStore.appendDraftNote(toolCall.text)
                    JoyrideSessionStore.setLastGestureNote("Appended \"${toolCall.text}\"")
                    JoyrideSessionStore.appendActionLog(
                        "type_text",
                        "Appended \"${toolCall.text}\"",
                        succeeded = true,
                    )
                    true
                }
            }

            is JoyrideToolCall.PressKey -> {
                when (toolCall.key) {
                    KeyAction.ENTER -> {
                        val focused = JoyrideSessionStore.state.value.voiceStage.focusedField
                        if (focused == FocusedStageField.PROTECTED_PASSWORD) {
                            JoyrideSessionStore.appendActionLog(
                                "press_key",
                                "Blocked enter on password field",
                                succeeded = false,
                            )
                            return false
                        }
                        JoyrideSessionStore.submitDraftNote()
                        JoyrideSessionStore.emitKey(KeyAction.ENTER)
                        JoyrideSessionStore.appendActionLog("press_key", "key=enter", succeeded = true)
                        true
                    }

                    KeyAction.BACK, KeyAction.HOME, KeyAction.RECENTS -> {
                        JoyrideSessionStore.emitKey(toolCall.key)
                        JoyrideSessionStore.setLastGestureNote("Key: ${toolCall.key.name.lowercase()}")
                        JoyrideSessionStore.appendActionLog(
                            "press_key",
                            "key=${toolCall.key.name.lowercase()}",
                            succeeded = true,
                        )
                        true
                    }
                }
            }

            is JoyrideToolCall.ShowLabel -> {
                val captionId = JoyrideSessionStore.showCaption(toolCall.text)
                scope.launch {
                    delay(5_000L)
                    JoyrideSessionStore.clearCaption(captionId)
                }
                JoyrideSessionStore.appendActionLog(
                    "show_label",
                    "\"${toolCall.text}\" (5s)",
                    succeeded = true,
                )
                true
            }

            is JoyrideToolCall.EndSession -> true

            is JoyrideToolCall.Unknown -> {
                JoyrideSessionStore.appendActionLog(toolCall.rawName, "Unsupported tool or invalid args", succeeded = false)
                false
            }
        }
    }

    private suspend fun handlePointerAction(
        toolName: String,
        normX: Float,
        normY: Float,
        screen: ScreenDimensions,
        isLongPress: Boolean,
        holdDurationMs: Long,
    ): Boolean {
        val point = CoordinateMapper.toScreenPixels(normX, normY, screen)
        val dotId = JoyrideSessionStore.showTapDot(point.x, point.y, isLongPress = isLongPress)

        var matchedTarget: String? = null
        mainHandler.post {
            matchedTarget = JoyrideSessionStore.dispatchInAppTap(point.x, point.y, isLongPress)
        }

        delay(holdDurationMs)

        scope.launch {
            delay(850L)
            JoyrideSessionStore.clearTapDot(dotId)
        }

        val detail = buildString {
            append("(${normX.toInt()}, ${normY.toInt()}) -> ${point.x.toInt()}x${point.y.toInt()}px")
            matchedTarget?.let { append(" [$it]") }
        }
        JoyrideSessionStore.setLastGestureNote(
            if (isLongPress) "Long-pressed (${normX.toInt()}, ${normY.toInt()})"
            else "Tapped (${normX.toInt()}, ${normY.toInt()})"
        )
        JoyrideSessionStore.appendActionLog(toolName, detail, succeeded = true)
        return true
    }

    private fun scrollVectorNormalized(direction: ScrollDirection): FloatArray {
        // "down" swipes upward from screen center to reveal content below.
        return when (direction) {
            ScrollDirection.DOWN -> floatArrayOf(500f, 680f, 500f, 260f)
            ScrollDirection.UP -> floatArrayOf(500f, 320f, 500f, 740f)
            ScrollDirection.RIGHT -> floatArrayOf(720f, 500f, 280f, 500f)
            ScrollDirection.LEFT -> floatArrayOf(280f, 500f, 720f, 500f)
        }
    }

    private fun inferScrollFromSwipe(dx: Float, dy: Float): ScrollDirection? {
        val absX = kotlin.math.abs(dx)
        val absY = kotlin.math.abs(dy)
        if (absX < 40f && absY < 40f) return null
        return if (absY >= absX) {
            if (dy < 0) ScrollDirection.DOWN else ScrollDirection.UP
        } else {
            if (dx < 0) ScrollDirection.RIGHT else ScrollDirection.LEFT
        }
    }
}


/**
 * "Joyride Controls": the system-wide AccessibilityService that lets Gemini act on any app.
 * The user turns it on in Settings > Accessibility. Not eligible for the Play Creator Program.
 */
class JoyrideAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile
        var instance: JoyrideAccessibilityService? = null
            private set
    }

    @Volatile var lastPackage: String? = null
        private set
    @Volatile var lastClass: String? = null
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        showBubble()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            lastPackage = event.packageName?.toString()
            lastClass = event.className?.toString()
        }
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        removeBubble()
        removeCaptionNow()
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        removeBubble()
        if (instance === this) instance = null
        super.onDestroy()
    }

    /** Full physical screen, matching the MediaProjection screenshot. */
    fun screen(): ScreenDimensions {
        val bounds = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        return ScreenDimensions(bounds.width().coerceAtLeast(1), bounds.height().coerceAtLeast(1))
    }

    fun foregroundPackage(): String? = rootInActiveWindow?.packageName?.toString() ?: lastPackage

    suspend fun stroke(path: Path, durationMs: Long): Boolean = suspendCancellableCoroutine { cont ->
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
            .build()
        val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                if (cont.isActive) cont.resume(true)
            }
            override fun onCancelled(gestureDescription: GestureDescription?) {
                if (cont.isActive) cont.resume(false)
            }
        }, null)
        if (!accepted && cont.isActive) cont.resume(false)
    }

    private val overlayHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * Game-style pointer drawn over any app at the exact pixel a gesture is dispatched to:
     * a mountain-shaped arrowhead whose peak (tip) is the tap point.
     */
    fun showTapDot(px: Float, py: Float) {
        overlayHandler.post {
            try {
                val wm = getSystemService(WindowManager::class.java)
                val density = resources.displayMetrics.density
                val w = (34 * density).toInt()
                val h = (38 * density).toInt()
                val tipInset = 2f * density
                val pointer = object : android.view.View(this) {
                    private val body = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        style = android.graphics.Paint.Style.FILL
                    }
                    private val edge = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        style = android.graphics.Paint.Style.STROKE
                        strokeWidth = 2.2f * density
                        strokeJoin = android.graphics.Paint.Join.ROUND
                        color = android.graphics.Color.WHITE
                    }
                    private val snow = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        color = android.graphics.Color.WHITE
                    }
                    private val tip = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        color = 0xFFFF3B30.toInt()
                    }
                    override fun onDraw(canvas: android.graphics.Canvas) {
                        val cx = width / 2f
                        val top = tipInset
                        val bottom = height - 3f * density
                        // Mountain arrowhead: peak at the tap point, notched base like a game cursor.
                        val outline = android.graphics.Path().apply {
                            moveTo(cx, top)
                            lineTo(width - 3f * density, bottom)
                            lineTo(cx, bottom - height * 0.24f)
                            lineTo(3f * density, bottom)
                            close()
                        }
                        body.shader = android.graphics.LinearGradient(
                            0f, top, 0f, bottom,
                            0xFF00E5FF.toInt(), 0xFF2F5BFF.toInt(),
                            android.graphics.Shader.TileMode.CLAMP,
                        )
                        canvas.drawPath(outline, body)
                        // Snow cap near the peak
                        val cap = android.graphics.Path().apply {
                            moveTo(cx, top)
                            lineTo(cx + width * 0.16f, top + height * 0.24f)
                            lineTo(cx, top + height * 0.18f)
                            lineTo(cx - width * 0.16f, top + height * 0.24f)
                            close()
                        }
                        canvas.drawPath(cap, snow)
                        canvas.drawPath(outline, edge)
                        // Exact tap point
                        canvas.drawCircle(cx, top, 2.6f * density, tip)
                    }
                }
                val lp = WindowManager.LayoutParams(
                    w,
                    h,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    android.graphics.PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = android.view.Gravity.TOP or android.view.Gravity.START
                    // Put the peak exactly on the tap point.
                    x = (px - w / 2f).toInt()
                    y = (py - tipInset).toInt()
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                }
                wm.addView(pointer, lp)
                // Gone before the post-action screenshot (sent ~400 ms after the action).
                overlayHandler.postDelayed({ runCatching { wm.removeView(pointer) } }, 330L)
            } catch (_: Exception) {
            }
        }
    }

    // ---------------- Prompt-free screenshots ----------------

    private val screenshotExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    val canScreenshot: Boolean
        get() = ((serviceInfo?.capabilities ?: 0) and
            android.accessibilityservice.AccessibilityServiceInfo.CAPABILITY_CAN_TAKE_SCREENSHOT) != 0

    /** Full-screen JPEG via AccessibilityService.takeScreenshot (no MediaProjection consent needed). */
    suspend fun captureJpeg(width: Int, height: Int, quality: Int): ByteArray? = suspendCancellableCoroutine { cont ->
        try {
            takeScreenshot(
                android.view.Display.DEFAULT_DISPLAY,
                screenshotExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(result: ScreenshotResult) {
                        val bytes = try {
                            val buffer = result.hardwareBuffer
                            val hw = android.graphics.Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                            val soft = hw?.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                            hw?.recycle()
                            buffer.close()
                            if (soft == null) {
                                null
                            } else {
                                val scaled = android.graphics.Bitmap.createScaledBitmap(soft, width, height, true)
                                lastHighlights = runCatching { findHighlights(scaled) }.getOrDefault(emptyList())
                                val out = java.io.ByteArrayOutputStream()
                                val sent = if (precisionGridOn()) drawPrecisionGrid(scaled) else scaled
                                sent.compress(android.graphics.Bitmap.CompressFormat.JPEG, quality, out)
                                if (sent !== scaled) sent.recycle()
                                if (scaled !== soft) scaled.recycle()
                                soft.recycle()
                                out.toByteArray()
                            }
                        } catch (_: Exception) {
                            null
                        }
                        if (cont.isActive) cont.resume(bytes)
                    }

                    override fun onFailure(errorCode: Int) {
                        if (cont.isActive) cont.resume(null)
                    }
                },
            )
        } catch (_: Exception) {
            if (cont.isActive) cont.resume(null)
        }
    }

    /** Full-size picture of the screen for the user, without Joyride's bubble, captions or grid. */
    suspend fun cleanScreenshot(): android.graphics.Bitmap? {
        clearCaptions()
        overlayHandler.post { bubble?.visibility = android.view.View.INVISIBLE }
        try {
            kotlinx.coroutines.delay(400)
            // Android allows about three screenshots a second and Gemini's frames use the same limit, so retry.
            repeat(5) {
                fullBitmap()?.let { shot -> return shot }
                kotlinx.coroutines.delay(400)
            }
            return null
        } finally {
            overlayHandler.post { bubble?.visibility = android.view.View.VISIBLE }
        }
    }

    private suspend fun fullBitmap(): android.graphics.Bitmap? = suspendCancellableCoroutine { cont ->
        try {
            takeScreenshot(
                android.view.Display.DEFAULT_DISPLAY,
                screenshotExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(result: ScreenshotResult) {
                        val shot = try {
                            val buffer = result.hardwareBuffer
                            val hw = android.graphics.Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                            val soft = hw?.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                            hw?.recycle()
                            buffer.close()
                            soft
                        } catch (_: Exception) {
                            null
                        }
                        if (cont.isActive) cont.resume(shot)
                    }

                    override fun onFailure(errorCode: Int) {
                        if (cont.isActive) cont.resume(null)
                    }
                },
            )
        } catch (_: Exception) {
            if (cont.isActive) cont.resume(null)
        }
    }

    /** Bright green markers found in the latest screenshot, as [x, y] centers in 0-1000. */
    @Volatile var lastHighlights: List<IntArray> = emptyList()
        private set

    /**
     * Finds bright lime/green markers, such as the move-target circles a game shows after you select a
     * piece. Works on a coarse grid of pixels and groups nearby hits into blobs.
     */
    private fun findHighlights(bmp: android.graphics.Bitmap): List<IntArray> {
        val step = 4
        val w = bmp.width
        val h = bmp.height
        val gw = w / step
        val gh = h / step
        if (gw <= 0 || gh <= 0) return emptyList()
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        val mask = BooleanArray(gw * gh)
        val hsv = FloatArray(3)
        for (gy in 0 until gh) {
            for (gx in 0 until gw) {
                android.graphics.Color.colorToHSV(pixels[(gy * step) * w + gx * step], hsv)
                if (hsv[0] in 65f..115f && hsv[1] > 0.55f && hsv[2] > 0.65f) mask[gy * gw + gx] = true
            }
        }
        val seen = BooleanArray(gw * gh)
        val queue = IntArray(gw * gh)
        val out = mutableListOf<IntArray>()
        val minSize = w * 0.03
        val maxSize = w * 0.25
        for (start in mask.indices) {
            if (!mask[start] || seen[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            seen[start] = true
            var minX = gw
            var maxX = 0
            var minY = gh
            var maxY = 0
            var count = 0
            while (head < tail) {
                val i = queue[head++]
                val x = i % gw
                val y = i / gw
                count++
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        val nx = x + dx
                        val ny = y + dy
                        if (nx < 0 || ny < 0 || nx >= gw || ny >= gh) continue
                        val j = ny * gw + nx
                        if (mask[j] && !seen[j]) {
                            seen[j] = true
                            queue[tail++] = j
                        }
                    }
                }
            }
            val bw = ((maxX - minX + 1) * step).toDouble()
            val bh = ((maxY - minY + 1) * step).toDouble()
            val ratio = bw / bh
            if (count >= 6 && bw in minSize..maxSize && bh in minSize..maxSize && ratio in 0.6..1.6) {
                val cx = ((minX + maxX + 1) * step / 2.0) / w * 1000.0
                val cy = ((minY + maxY + 1) * step / 2.0) / h * 1000.0
                out += intArrayOf(cx.toInt().coerceIn(0, 1000), cy.toInt().coerceIn(0, 1000))
            }
        }
        return out.sortedWith(compareBy({ it[1] }, { it[0] })).take(8)
    }

    // ---------------- Floating bubble ----------------

    private var bubble: android.view.View? = null

    private fun sessionActive(): Boolean = when (JoyrideSessionStore.state.value.status) {
        is SessionStatus.Connecting, is SessionStatus.Listening, is SessionStatus.Working -> true
        else -> false
    }

    private fun bubbleColor(): Int = when (JoyrideSessionStore.state.value.status) {
        is SessionStatus.Listening, is SessionStatus.Working ->
            when {
                com.example.live.JoyrideLiveService.micOpen -> 0xFF10B981.toInt() // green: listening
                com.example.live.JoyrideLiveService.working -> 0xFFE11D48.toInt() // red: working, press to stop
                else -> 0xFF8B5CF6.toInt() // purple: finished, press for another command
            }
        is SessionStatus.Connecting -> 0xFFF59E0B.toInt()
        else -> 0xFF2F7BFF.toInt()
    }

    /**
     * Draggable bubble over every app.
     * Tap: start/stop. Hold: an X appears at the bottom; drag onto it to close.
     * Released anywhere else, it snaps to the nearest side edge and stays on screen.
     */
    fun showBubble(force: Boolean = false) {
        overlayHandler.post {
            if (force) bubblePrefs.edit().putBoolean("hidden", false).apply()
            if (bubble != null || bubblePrefs.getBoolean("hidden", false)) return@post
            try {
                val wm = getSystemService(WindowManager::class.java)
                val density = resources.displayMetrics.density
                val size = (54 * density).toInt()
                val view = object : android.view.View(this) {
                    private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                    private val mark = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        color = android.graphics.Color.WHITE
                    }
                    override fun onDraw(canvas: android.graphics.Canvas) {
                        val r = width / 2f
                        fill.color = bubbleColor()
                        canvas.drawCircle(r, r, r * 0.92f, fill)
                        if (com.example.live.JoyrideLiveService.working) {
                            mark.style = android.graphics.Paint.Style.FILL
                            canvas.drawRoundRect(r * 0.64f, r * 0.64f, r * 1.36f, r * 1.36f, r * 0.1f, r * 0.1f, mark)
                            return
                        }
                        val w = r * 0.30f
                        mark.style = android.graphics.Paint.Style.FILL
                        canvas.drawRoundRect(r - w / 2f, r * 0.48f, r + w / 2f, r * 1.12f, w / 2f, w / 2f, mark)
                        mark.style = android.graphics.Paint.Style.STROKE
                        mark.strokeWidth = r * 0.09f
                        canvas.drawArc(r - r * 0.34f, r * 0.62f, r + r * 0.34f, r * 1.30f, 0f, 180f, false, mark)
                        mark.style = android.graphics.Paint.Style.FILL
                        canvas.drawRect(r - r * 0.045f, r * 1.30f, r + r * 0.045f, r * 1.50f, mark)
                    }
                }
                val lp = WindowManager.LayoutParams(
                    size,
                    size,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    android.graphics.PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = android.view.Gravity.TOP or android.view.Gravity.START
                    val b = bubbleBounds(size)
                    x = if (bubblePrefs.getBoolean("left", false)) b[0] else b[1]
                    y = (bubblePrefs.getFloat("yFrac", 0.35f) * screen().heightPx).toInt()
                        .coerceIn(b[2], maxOf(b[2], b[3]))
                }
                val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
                var downX = 0f
                var downY = 0f
                var startX = 0
                var startY = 0
                var dragging = false
                var overClose = false
                val hold = Runnable {
                    if (!dragging) {
                        dragging = true
                        view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                        showCloseTarget()
                    }
                }
                view.setOnTouchListener { v, e ->
                    when (e.actionMasked) {
                        android.view.MotionEvent.ACTION_DOWN -> {
                            downX = e.rawX
                            downY = e.rawY
                            startX = lp.x
                            startY = lp.y
                            dragging = false
                            overClose = false
                            overlayHandler.postDelayed(hold, 450L)
                            true
                        }
                        android.view.MotionEvent.ACTION_MOVE -> {
                            val dx = e.rawX - downX
                            val dy = e.rawY - downY
                            if (!dragging && (kotlin.math.abs(dx) > slop || kotlin.math.abs(dy) > slop)) {
                                dragging = true
                                overlayHandler.removeCallbacks(hold)
                                showCloseTarget()
                            }
                            if (dragging) {
                                val b = bubbleBounds(size)
                                lp.x = (startX + dx.toInt()).coerceIn(b[0], maxOf(b[0], b[1]))
                                lp.y = (startY + dy.toInt()).coerceIn(b[2], maxOf(b[2], b[3]))
                                val target = closeTargetCenter()
                                val cx = lp.x + size / 2f
                                val cy = lp.y + size / 2f
                                val near = kotlin.math.hypot(cx - target[0], cy - target[1]) < 80 * density
                                if (near != overClose) {
                                    overClose = near
                                    highlightCloseTarget(near)
                                    if (near) v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                                }
                                if (near) {
                                    // Magnet onto the X.
                                    lp.x = (target[0] - size / 2f).toInt()
                                    lp.y = (target[1] - size / 2f).toInt()
                                }
                                runCatching { wm.updateViewLayout(v, lp) }
                            }
                            true
                        }
                        android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                            overlayHandler.removeCallbacks(hold)
                            hideCloseTarget()
                            when {
                                overClose -> closeBubbleByUser()
                                dragging -> snapBubble(v, lp, animate = true)
                                e.actionMasked == android.view.MotionEvent.ACTION_UP -> {
                                    v.performClick()
                                    v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                                    toggleSession()
                                }
                            }
                            true
                        }
                        else -> false
                    }
                }
                wm.addView(view, lp)
                bubble = view
                bubbleParams = lp
                val refresh = object : Runnable {
                    override fun run() {
                        if (bubble === view) {
                            // Mostly see-through; a little stronger while a press would stop Gemini.
                            view.alpha = when {
                                dragging -> 0.9f
                                com.example.live.JoyrideLiveService.working -> 0.5f
                                else -> 0.3f
                            }
                            view.invalidate()
                            overlayHandler.postDelayed(this, 250L)
                        }
                    }
                }
                overlayHandler.post(refresh)
            } catch (e: Exception) {
                android.util.Log.w("JoyrideBubble", "Could not show bubble", e)
            }
        }
    }

    private val restoreBubbleTouch = Runnable {
        val v = bubble
        val lp = bubbleParams
        if (v != null && lp != null) {
            lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            runCatching { getSystemService(WindowManager::class.java).updateViewLayout(v, lp) }
        }
    }

    /**
     * Lets a gesture go through the bubble, but only when it really passes under it. Otherwise the
     * bubble stays pressable, so the user can always stop Gemini.
     */
    fun passThroughBubble(durationMs: Long, x1: Float, y1: Float, x2: Float, y2: Float) {
        overlayHandler.post {
            val v = bubble ?: return@post
            val lp = bubbleParams ?: return@post
            val pad = lp.width / 2f
            val covered = (0..20).any { i ->
                val x = x1 + (x2 - x1) * i / 20f
                val y = y1 + (y2 - y1) * i / 20f
                x > lp.x - pad && x < lp.x + lp.width + pad && y > lp.y - pad && y < lp.y + lp.height + pad
            }
            if (!covered) return@post
            lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            runCatching { getSystemService(WindowManager::class.java).updateViewLayout(v, lp) }
            overlayHandler.removeCallbacks(restoreBubbleTouch)
            overlayHandler.postDelayed(restoreBubbleTouch, durationMs)
        }
    }

    private fun removeBubble() {
        hideCloseTarget()
        val v = bubble ?: return
        bubble = null
        bubbleParams = null
        runCatching { getSystemService(WindowManager::class.java).removeView(v) }
    }

    /** Closed by dragging onto the X. Comes back the next time the Joyride app is opened. */
    val bubbleEnabled: Boolean
        get() = !bubblePrefs.getBoolean("hidden", false)

    /** "Floating bubble" option in the app. */
    fun setBubbleEnabled(on: Boolean) {
        if (on) {
            showBubble(force = true)
        } else {
            overlayHandler.post {
                bubblePrefs.edit().putBoolean("hidden", true).apply()
                removeBubble()
            }
        }
    }

    private fun closeBubbleByUser() {
        bubblePrefs.edit().putBoolean("hidden", true).apply()
        JoyrideSessionStore.setQuickOption("Floating bubble", false)
        removeBubble()
        runCatching {
            android.widget.Toast.makeText(
                this,
                "Bubble hidden. Use the Joyride Quick Settings tile, or turn the bubble back on in Joyride's Options.",
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }

    // ---- Live captions over any app ----

    private var captionView: android.widget.TextView? = null
    private val hideCaptionRunnable = Runnable { removeCaptionNow() }

    /** Shows "You: ..." and "Gemini: ..." near the top of the screen; fades after holdMs of quiet. */
    fun showCaptions(userText: String, geminiText: String, action: String = "", holdMs: Long = 12_000L) {
        overlayHandler.post {
            try {
                val text = buildString {
                    val u = userText.trim()
                    val g = geminiText.trim()
                    if (u.isNotEmpty()) append("You: ").append(u.takeLast(120))
                    if (g.isNotEmpty()) {
                        if (isNotEmpty()) append('\n')
                        append("Gemini: ").append(g.takeLast(400))
                    }
                    if (action.isNotEmpty()) {
                        if (isNotEmpty()) append('\n')
                        append("Doing: ").append(action)
                    }
                }
                if (text.isEmpty()) return@post
                var tv = captionView
                if (tv == null) {
                    val wm = getSystemService(WindowManager::class.java)
                    val d = resources.displayMetrics.density
                    tv = android.widget.TextView(this).apply {
                        setTextColor(android.graphics.Color.WHITE)
                        textSize = 15f
                        setLineSpacing(0f, 1.1f)
                        val pad = (12 * d).toInt()
                        setPadding(pad, (8 * d).toInt(), pad, (8 * d).toInt())
                        background = android.graphics.drawable.GradientDrawable().apply {
                            cornerRadius = 16 * d
                            setColor(0xD9111827.toInt())
                        }
                    }
                    val lp = WindowManager.LayoutParams(
                        screen().widthPx - (24 * d).toInt(),
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                        android.graphics.PixelFormat.TRANSLUCENT,
                    ).apply {
                        gravity = android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL
                        y = (44 * d).toInt()
                    }
                    wm.addView(tv, lp)
                    captionView = tv
                }
                tv.text = text
                overlayHandler.removeCallbacks(hideCaptionRunnable)
                overlayHandler.postDelayed(hideCaptionRunnable, holdMs)
            } catch (e: Exception) {
                android.util.Log.w("JoyrideCaptions", "Could not show captions", e)
            }
        }
    }

    fun clearCaptions() {
        overlayHandler.post { removeCaptionNow() }
    }

    private fun removeCaptionNow() {
        overlayHandler.removeCallbacks(hideCaptionRunnable)
        val v = captionView ?: return
        captionView = null
        runCatching { getSystemService(WindowManager::class.java).removeView(v) }
    }

    // ---- Close (X) target shown at the bottom while holding the bubble ----

    private var closeTarget: android.view.View? = null

    private fun closeTargetCenter(): FloatArray {
        val s = screen()
        return floatArrayOf(s.widthPx / 2f, s.heightPx - 130 * resources.displayMetrics.density)
    }

    private fun showCloseTarget() {
        if (closeTarget != null) return
        try {
            val wm = getSystemService(WindowManager::class.java)
            val density = resources.displayMetrics.density
            val size = (64 * density).toInt()
            val view = object : android.view.View(this) {
                private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                private val cross = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    color = android.graphics.Color.WHITE
                    style = android.graphics.Paint.Style.STROKE
                    strokeCap = android.graphics.Paint.Cap.ROUND
                }
                override fun onDraw(canvas: android.graphics.Canvas) {
                    val r = width / 2f
                    val active = tag == true
                    fill.color = if (active) 0xEEE5484D.toInt() else 0xB3000000.toInt()
                    canvas.drawCircle(r, r, if (active) r else r * 0.82f, fill)
                    cross.strokeWidth = r * 0.12f
                    val a = r * 0.28f
                    canvas.drawLine(r - a, r - a, r + a, r + a, cross)
                    canvas.drawLine(r + a, r - a, r - a, r + a, cross)
                }
            }
            val center = closeTargetCenter()
            val lp = WindowManager.LayoutParams(
                size,
                size,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                android.graphics.PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = android.view.Gravity.TOP or android.view.Gravity.START
                x = (center[0] - size / 2f).toInt()
                y = (center[1] - size / 2f).toInt()
            }
            view.alpha = 0f
            wm.addView(view, lp)
            view.animate().alpha(1f).setDuration(150L).start()
            closeTarget = view
        } catch (e: Exception) {
            android.util.Log.w("JoyrideBubble", "Could not show close target", e)
        }
    }

    private fun highlightCloseTarget(active: Boolean) {
        val v = closeTarget ?: return
        v.tag = active
        v.invalidate()
    }

    private fun hideCloseTarget() {
        val v = closeTarget ?: return
        closeTarget = null
        runCatching { getSystemService(WindowManager::class.java).removeView(v) }
    }

    // ---- Magnetic edges ----

    private val bubblePrefs by lazy { getSharedPreferences("joyride_bubble", MODE_PRIVATE) }
    private var bubbleParams: WindowManager.LayoutParams? = null

    /** Allowed bubble area: [minX, maxX, minY, maxY], clear of the status bar and gesture bar. */
    private fun bubbleBounds(size: Int): IntArray {
        val s = screen()
        val d = resources.displayMetrics.density
        val margin = (6 * d).toInt()
        return intArrayOf(
            margin,
            s.widthPx - size - margin,
            (56 * d).toInt(),
            s.heightPx - size - (96 * d).toInt(),
        )
    }

    /** Slide to the nearest left/right edge and remember the spot. */
    private fun snapBubble(view: android.view.View, lp: WindowManager.LayoutParams, animate: Boolean) {
        val s = screen()
        val b = bubbleBounds(lp.width)
        val toLeft = lp.x + lp.width / 2 < s.widthPx / 2
        val targetX = if (toLeft) b[0] else b[1]
        val targetY = lp.y.coerceIn(b[2], maxOf(b[2], b[3]))
        bubblePrefs.edit()
            .putBoolean("left", toLeft)
            .putFloat("yFrac", targetY.toFloat() / s.heightPx)
            .apply()
        val wm = getSystemService(WindowManager::class.java)
        if (!animate) {
            lp.x = targetX
            lp.y = targetY
            runCatching { wm.updateViewLayout(view, lp) }
            return
        }
        val fromX = lp.x
        val fromY = lp.y
        android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220L
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { a ->
                val f = a.animatedValue as Float
                lp.x = (fromX + (targetX - fromX) * f).toInt()
                lp.y = (fromY + (targetY - fromY) * f).toInt()
                if (bubble === view) runCatching { wm.updateViewLayout(view, lp) }
            }
            start()
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // Rotation or screen change: put the bubble back on a valid edge.
        overlayHandler.postDelayed({
            val v = bubble
            val lp = bubbleParams
            if (v != null && lp != null) snapBubble(v, lp, animate = false)
        }, 300L)
    }

    private fun toggleSession() {
        try {
            if (com.example.live.JoyrideLiveService.running) {
                // Working or listening: one press stops. Finished: press to give another command.
                startService(com.example.live.JoyrideLiveService.createPressIntent(this))
            } else if (!com.example.live.JoyrideLiveService.justStopped()) {
                startActivity(
                    Intent(this, com.example.QuickStartActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                )
            }
        } catch (e: Exception) {
            android.util.Log.w("JoyrideBubble", "Toggle failed", e)
        }
    }

    private fun openJoyride() {
        try {
            startActivity(Intent(this, com.example.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
        }
    }

    private val pendingNodes = HashMap<Int, AccessibilityNodeInfo>()

    /** Nodes behind the ids of the latest read_screen, so type_text can target a field directly. */
    @Volatile var lastNodes: Map<Int, AccessibilityNodeInfo> = emptyMap()
        private set

    /** Sets text straight into a field without tapping it, so the keyboard does not open. */
    fun setText(node: AccessibilityNodeInfo, text: String): Boolean {
        if (!node.isEditable || node.isPassword) return false
        val existing = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, existing + text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /** First visible, non-password text box on screen (used when nothing is focused). */
    fun firstEditable(): AccessibilityNodeInfo? {
        val roots = windows
            .filter { it.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
            .mapNotNull { it.root }
            .ifEmpty { listOfNotNull(rootInActiveWindow) }
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        roots.forEach { queue.add(it) }
        var visited = 0
        while (queue.isNotEmpty() && visited < 600) {
            val node = queue.removeFirst()
            visited++
            if (node.isEditable && node.isVisibleToUser && !node.isPassword) return node
            for (i in 0 until node.childCount) node.getChild(i)?.let { queue.add(it) }
        }
        return null
    }

    data class ScreenElement(val id: Int, val role: String, val label: String, val x: Int, val y: Int)

    @Volatile var lastElements: List<ScreenElement> = emptyList()
        private set

    /** Visible buttons, text and fields with exact 0-1000 centers (same space as the screenshot). */
    fun readScreen(max: Int = 90): List<ScreenElement> {
        val screen = screen()
        val out = mutableListOf<ScreenElement>()
        pendingNodes.clear()
        val roots = windows.filter { it.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }.mapNotNull { it.root }.ifEmpty { listOfNotNull(rootInActiveWindow) }
        for (root in roots) collect(root, screen, out, max, 0)
        lastElements = out
        lastNodes = HashMap(pendingNodes)
        return out
    }

    private fun collect(node: AccessibilityNodeInfo, screen: ScreenDimensions, out: MutableList<ScreenElement>, max: Int, depth: Int) {
        if (out.size >= max || depth > 40 || !node.isVisibleToUser) return
        val r = android.graphics.Rect()
        node.getBoundsInScreen(r)
        r.intersect(0, 0, screen.widthPx, screen.heightPx)
        val actionable = node.isClickable || node.isLongClickable || node.isEditable || node.isCheckable
        val ownText = node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        if (r.width() > 2 && r.height() > 2 && (actionable || ownText != null)) {
            val label = when {
                node.isPassword -> "[password field]"
                ownText != null -> ownText
                actionable -> childText(node, 0) ?: node.hintText?.toString()
                    ?: node.viewIdResourceName?.substringAfter('/') ?: ""
                else -> ""
            }.replace('\n', ' ').take(60)
            val role = when {
                node.isEditable -> "input"
                node.isCheckable -> if (node.isChecked) "toggle:on" else "toggle:off"
                actionable -> "button"
                else -> "text"
            }
            if (label.isNotEmpty() || actionable) {
                out += ScreenElement(
                    id = out.size + 1,
                    role = role,
                    label = label,
                    x = (r.exactCenterX() / screen.widthPx * 1000f).toInt().coerceIn(0, 1000),
                    y = (r.exactCenterY() / screen.heightPx * 1000f).toInt().coerceIn(0, 1000),
                )
                pendingNodes[out.size] = node
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collect(child, screen, out, max, depth + 1)
        }
    }

    private fun childText(node: AccessibilityNodeInfo, depth: Int): String? {
        if (depth > 3) return null
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val t = child.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                ?: child.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                ?: childText(child, depth + 1)
            if (t != null) return t
        }
        return null
    }

    fun formatElements(list: List<ScreenElement>): String =
        if (list.isEmpty()) "No elements found; use tap(x, y) from the screenshot."
        else list.joinToString("\n") { e -> e.id.toString() + " | " + e.role + " | " + e.label + " | (" + e.x + ", " + e.y + ")" }

    fun focusedEditable(): AccessibilityNodeInfo? =
        findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
}

/**
 * Executes Gemini tool calls on the real phone through Joyride Controls.
 * Falls back to the in-app executor when the service is off, and for in-app captions.
 */
class AccessibilityControlExecutor(
    private val context: Context,
    private val onEndSessionRequested: () -> Unit,
    private val fallback: PhoneControlExecutor,
) : PhoneControlExecutor {

    override suspend fun execute(toolCall: JoyrideToolCall): Boolean {
        val svc = JoyrideAccessibilityService.instance ?: return fallback.execute(toolCall)

        if (toolCall is JoyrideToolCall.EndSession) {
            JoyrideSessionStore.appendActionLog("end_session", "Ending voice session", succeeded = true)
            onEndSessionRequested()
            return true
        }
        if (toolCall is JoyrideToolCall.ShowLabel) return fallback.execute(toolCall)

        if (SafetyGuard.isDeviceLocked(context)) {
            JoyrideSessionStore.appendActionLog(toolCall.rawName, "Blocked on lock screen", succeeded = false)
            return false
        }
        val pkg = svc.foregroundPackage()
        if (SafetyGuard.isBlockedForegroundScreen(pkg, svc.lastClass)) {
            JoyrideSessionStore.appendActionLog(toolCall.rawName, "Blocked on restricted system screen", succeeded = false)
            return false
        }

        val screen = svc.screen()
        val ok = when (toolCall) {
            is JoyrideToolCall.Tap -> tap(svc, toolCall.x, toolCall.y, screen, 45L)
            is JoyrideToolCall.LongPress -> tap(svc, toolCall.x, toolCall.y, screen, 600L)
            is JoyrideToolCall.Swipe -> swipe(svc, toolCall.x1, toolCall.y1, toolCall.x2, toolCall.y2, screen)
            is JoyrideToolCall.Scroll -> when (toolCall.direction) {
                ScrollDirection.DOWN -> swipe(svc, 500f, 700f, 500f, 300f, screen)
                ScrollDirection.UP -> swipe(svc, 500f, 300f, 500f, 700f, screen)
                ScrollDirection.RIGHT -> swipe(svc, 750f, 500f, 250f, 500f, screen)
                ScrollDirection.LEFT -> swipe(svc, 250f, 500f, 750f, 500f, screen)
            }
            is JoyrideToolCall.TypeText -> typeText(svc, toolCall.text)
            is JoyrideToolCall.PressKey -> when (toolCall.key) {
                KeyAction.BACK -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                KeyAction.HOME -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                KeyAction.RECENTS -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
                KeyAction.ENTER -> {
                    val node = svc.focusedEditable()
                    node != null && !node.isPassword &&
                        node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                }
            }
            else -> false
        }
        JoyrideSessionStore.appendActionLog(toolCall.rawName, if (ok) "Done on " + (pkg ?: "screen") else "Failed", succeeded = ok)
        return ok
    }

    private suspend fun tap(svc: JoyrideAccessibilityService, x: Float, y: Float, screen: ScreenDimensions, holdMs: Long): Boolean {
        val p = CoordinateMapper.toScreenPixels(x, y, screen)
        val path = Path().apply { moveTo(p.x, p.y) }
        svc.showTapDot(p.x, p.y)
        svc.passThroughBubble(holdMs + 200L, p.x, p.y, p.x, p.y)
        kotlinx.coroutines.delay(80L)
        if (!com.example.live.JoyrideLiveService.running) return false
        return svc.stroke(path, holdMs)
    }

    private suspend fun swipe(svc: JoyrideAccessibilityService, x1: Float, y1: Float, x2: Float, y2: Float, screen: ScreenDimensions): Boolean {
        val a = CoordinateMapper.toScreenPixels(x1, y1, screen)
        val b = CoordinateMapper.toScreenPixels(x2, y2, screen)
        val path = Path().apply { moveTo(a.x, a.y); lineTo(b.x, b.y) }
        svc.showTapDot(a.x, a.y)
        svc.passThroughBubble(500L, a.x, a.y, b.x, b.y)
        kotlinx.coroutines.delay(80L)
        if (!com.example.live.JoyrideLiveService.running) return false
        return svc.stroke(path, 300L)
    }

    private fun typeText(svc: JoyrideAccessibilityService, text: String): Boolean {
        val node = svc.focusedEditable() ?: svc.firstEditable() ?: return false
        if (SafetyGuard.isPasswordFieldBlocked(node.isPassword)) return false
        val existing = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, existing + text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }
}
