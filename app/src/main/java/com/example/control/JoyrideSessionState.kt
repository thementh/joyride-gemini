package com.example.control

import androidx.compose.ui.geometry.Rect
import com.example.ai.KeyAction
import com.example.ai.ScrollDirection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

sealed interface SessionStatus {
    data object Idle : SessionStatus
    data object Connecting : SessionStatus
    data object Listening : SessionStatus
    data object Working : SessionStatus
    data class Ended(val reason: String? = null) : SessionStatus
    data class Error(val message: String) : SessionStatus

    val isActive: Boolean
        get() = this is Connecting || this is Listening || this is Working
}

data class TapDotOverlay(
    val id: Long,
    val xPx: Float,
    val yPx: Float,
    val isLongPress: Boolean = false,
)

data class SwipeTrailOverlay(
    val id: Long,
    val startXPx: Float,
    val startYPx: Float,
    val endXPx: Float,
    val endYPx: Float,
)

data class CaptionOverlay(
    val id: Long,
    val text: String,
)

data class ScrollCommand(
    val id: Long,
    val direction: ScrollDirection,
)

data class KeyCommand(
    val id: Long,
    val key: KeyAction,
)

data class ToolActionLogEntry(
    val id: Long,
    val toolName: String,
    val detail: String,
    val succeeded: Boolean,
    val timestampMs: Long = System.currentTimeMillis(),
)

enum class FocusedStageField {
    NONE,
    DRAFT_NOTE,
    PROTECTED_PASSWORD,
}

data class VoiceStageState(
    val draftNote: String = "",
    val passwordPreview: String = "",
    val focusedField: FocusedStageField = FocusedStageField.DRAFT_NOTE,
    val submittedNotes: List<String> = emptyList(),
    val quickToggles: Map<String, Boolean> = mapOf(
        "Talk me through it" to true,
        "Live captions" to true,
        "Precision grid" to true,
        "One command at a time" to true,
        "Voice replies" to false,
        "Floating bubble" to true,
    ),
    val lastGestureNote: String? = null,
)

data class StageHitTarget(
    val id: String,
    val boundsInWindow: Rect,
    val onTap: () -> Unit,
    val onLongPress: (() -> Unit)? = null,
)

data class JoyrideSessionSnapshot(
    val status: SessionStatus = SessionStatus.Idle,
    val remainingSeconds: Int = MAX_SESSION_SECONDS,
    val activeTapDot: TapDotOverlay? = null,
    val activeSwipeTrail: SwipeTrailOverlay? = null,
    val activeCaption: CaptionOverlay? = null,
    val pendingScroll: ScrollCommand? = null,
    val pendingKey: KeyCommand? = null,
    val actionLog: List<ToolActionLogEntry> = emptyList(),
    val voiceStage: VoiceStageState = VoiceStageState(),
    val lastFrameTimestampMs: Long = 0L,
) {
    companion object {
        const val MAX_SESSION_SECONDS = 600
    }
}

/**
 * Shared in-process state store bridging JoyrideLiveService and the Compose UI hierarchy.
 */
object JoyrideSessionStore {
    private val nextId = AtomicLong(1L)
    private val hitTargets = ConcurrentHashMap<String, StageHitTarget>()

    private val _state = MutableStateFlow(JoyrideSessionSnapshot())
    val state: StateFlow<JoyrideSessionSnapshot> = _state.asStateFlow()

    fun updateStatus(status: SessionStatus) {
        _state.update { it.copy(status = status) }
    }

    fun updateRemainingSeconds(seconds: Int) {
        _state.update { it.copy(remainingSeconds = seconds.coerceAtLeast(0)) }
    }

    fun markFrameSent() {
        _state.update { it.copy(lastFrameTimestampMs = System.currentTimeMillis()) }
    }

    fun showTapDot(xPx: Float, yPx: Float, isLongPress: Boolean = false): Long {
        val id = nextId.getAndIncrement()
        _state.update {
            it.copy(activeTapDot = TapDotOverlay(id = id, xPx = xPx, yPx = yPx, isLongPress = isLongPress))
        }
        return id
    }

    fun clearTapDot(id: Long) {
        _state.update { current ->
            if (current.activeTapDot?.id == id) current.copy(activeTapDot = null) else current
        }
    }

    fun showSwipeTrail(x1Px: Float, y1Px: Float, x2Px: Float, y2Px: Float): Long {
        val id = nextId.getAndIncrement()
        _state.update {
            it.copy(
                activeSwipeTrail = SwipeTrailOverlay(
                    id = id,
                    startXPx = x1Px,
                    startYPx = y1Px,
                    endXPx = x2Px,
                    endYPx = y2Px,
                )
            )
        }
        return id
    }

    fun clearSwipeTrail(id: Long) {
        _state.update { current ->
            if (current.activeSwipeTrail?.id == id) current.copy(activeSwipeTrail = null) else current
        }
    }

    fun showCaption(text: String): Long {
        val id = nextId.getAndIncrement()
        _state.update { it.copy(activeCaption = CaptionOverlay(id = id, text = text)) }
        return id
    }

    fun clearCaption(id: Long) {
        _state.update { current ->
            if (current.activeCaption?.id == id) current.copy(activeCaption = null) else current
        }
    }

    fun emitScroll(direction: ScrollDirection) {
        val id = nextId.getAndIncrement()
        _state.update { it.copy(pendingScroll = ScrollCommand(id = id, direction = direction)) }
    }

    fun consumeScroll(id: Long) {
        _state.update { current ->
            if (current.pendingScroll?.id == id) current.copy(pendingScroll = null) else current
        }
    }

    fun emitKey(key: KeyAction) {
        val id = nextId.getAndIncrement()
        _state.update { it.copy(pendingKey = KeyCommand(id = id, key = key)) }
    }

    fun consumeKey(id: Long) {
        _state.update { current ->
            if (current.pendingKey?.id == id) current.copy(pendingKey = null) else current
        }
    }

    fun appendActionLog(toolName: String, detail: String, succeeded: Boolean) {
        val entry = ToolActionLogEntry(
            id = nextId.getAndIncrement(),
            toolName = toolName,
            detail = detail,
            succeeded = succeeded,
        )
        _state.update { current ->
            current.copy(actionLog = (listOf(entry) + current.actionLog).take(25))
        }
    }

    fun clearActionLog() {
        _state.update { it.copy(actionLog = emptyList()) }
    }

    fun registerHitTarget(target: StageHitTarget) {
        hitTargets[target.id] = target
    }

    fun unregisterHitTarget(id: String) {
        hitTargets.remove(id)
    }

    fun dispatchInAppTap(xPx: Float, yPx: Float, isLongPress: Boolean): String? {
        val match = hitTargets.values.firstOrNull { target ->
            xPx >= target.boundsInWindow.left &&
                xPx <= target.boundsInWindow.right &&
                yPx >= target.boundsInWindow.top &&
                yPx <= target.boundsInWindow.bottom
        } ?: return null

        if (isLongPress) {
            (match.onLongPress ?: match.onTap).invoke()
        } else {
            match.onTap.invoke()
        }
        return match.id
    }

    fun setFocusedField(field: FocusedStageField) {
        _state.update { it.copy(voiceStage = it.voiceStage.copy(focusedField = field)) }
    }

    fun updateDraftNote(text: String) {
        _state.update { it.copy(voiceStage = it.voiceStage.copy(draftNote = text)) }
    }

    fun appendDraftNote(delta: String) {
        _state.update { current ->
            val updated = current.voiceStage.draftNote + delta
            current.copy(voiceStage = current.voiceStage.copy(draftNote = updated))
        }
    }

    fun updatePasswordPreview(text: String) {
        _state.update { it.copy(voiceStage = it.voiceStage.copy(passwordPreview = text)) }
    }

    fun submitDraftNote(): Boolean {
        var submitted = false
        _state.update { current ->
            val trimmed = current.voiceStage.draftNote.trim()
            if (trimmed.isNotEmpty()) {
                submitted = true
                current.copy(
                    voiceStage = current.voiceStage.copy(
                        draftNote = "",
                        submittedNotes = (listOf(trimmed) + current.voiceStage.submittedNotes).take(8),
                    )
                )
            } else {
                current
            }
        }
        return submitted
    }

    fun toggleQuickOption(label: String) {
        flipQuickOption(label)
        if (label == "Floating bubble") {
            val on = _state.value.voiceStage.quickToggles[label] ?: true
            JoyrideAccessibilityService.instance?.setBubbleEnabled(on)
        }
    }

    fun setQuickOption(label: String, value: Boolean) {
        _state.update { current ->
            val updated = current.voiceStage.quickToggles.toMutableMap()
            updated[label] = value
            current.copy(voiceStage = current.voiceStage.copy(quickToggles = updated))
        }
    }

    private fun flipQuickOption(label: String) {
        _state.update { current ->
            val updated = current.voiceStage.quickToggles.toMutableMap()
            updated[label] = !(updated[label] ?: false)
            current.copy(
                voiceStage = current.voiceStage.copy(
                    quickToggles = updated,
                    lastGestureNote = "Toggled $label",
                )
            )
        }
    }

    fun setLastGestureNote(note: String) {
        _state.update { it.copy(voiceStage = it.voiceStage.copy(lastGestureNote = note)) }
    }

    fun resetSessionOverlays() {
        _state.update {
            it.copy(
                activeTapDot = null,
                activeSwipeTrail = null,
                activeCaption = null,
                pendingScroll = null,
                pendingKey = null,
                remainingSeconds = JoyrideSessionSnapshot.MAX_SESSION_SECONDS,
            )
        }
    }
}
