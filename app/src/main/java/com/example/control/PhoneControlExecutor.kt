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
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            lastPackage = event.packageName?.toString()
            lastClass = event.className?.toString()
        }
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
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
        return svc.stroke(path, holdMs)
    }

    private suspend fun swipe(svc: JoyrideAccessibilityService, x1: Float, y1: Float, x2: Float, y2: Float, screen: ScreenDimensions): Boolean {
        val a = CoordinateMapper.toScreenPixels(x1, y1, screen)
        val b = CoordinateMapper.toScreenPixels(x2, y2, screen)
        val path = Path().apply { moveTo(a.x, a.y); lineTo(b.x, b.y) }
        return svc.stroke(path, 300L)
    }

    private fun typeText(svc: JoyrideAccessibilityService, text: String): Boolean {
        val node = svc.focusedEditable() ?: return false
        if (SafetyGuard.isPasswordFieldBlocked(node.isPassword)) return false
        val existing = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, existing + text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }
}
