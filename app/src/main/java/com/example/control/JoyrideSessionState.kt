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
        "Data saver" to true,
        "Google answers" to true,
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

    // ---- Options are remembered between app restarts ----
    private var optionPrefs: android.content.SharedPreferences? = null

    @Synchronized
    fun init(context: android.content.Context) {
        JoyrideMemory.init(context)
        if (optionPrefs != null) return
        val prefs = context.applicationContext
            .getSharedPreferences("joyride_options", android.content.Context.MODE_PRIVATE)
        _state.update { current ->
            val restored = current.voiceStage.quickToggles.mapValues { (label, value) ->
                if (label == "Floating bubble") value else prefs.getBoolean(label, value)
            }
            current.copy(voiceStage = current.voiceStage.copy(quickToggles = restored))
        }
        optionPrefs = prefs
    }

    // ---- Typed commands and routines waiting for a session to connect ----
    @Volatile private var queuedCommand: Pair<Long, String>? = null

    fun queueCommand(text: String) {
        queuedCommand = System.currentTimeMillis() to text
    }

    fun hasQueuedCommand(): Boolean = queuedCommand != null

    /** Returns the waiting command once; an old one (start was cancelled) is dropped. */
    fun takeQueuedCommand(): String? {
        val waiting = queuedCommand ?: return null
        queuedCommand = null
        return waiting.second.takeIf { System.currentTimeMillis() - waiting.first < 90_000L }
    }

    fun toggleQuickOption(label: String) {
        flipQuickOption(label)
        optionPrefs?.edit()?.putBoolean(label, _state.value.voiceStage.quickToggles[label] ?: true)?.apply()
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

data class JoyrideMemoryState(
    val rules: List<String> = emptyList(),
    val routines: Map<String, String> = emptyMap(),
)

/** Rules and routines the user asked Joyride to keep. Stored only on this phone. */
object JoyrideMemory {
    private const val MAX_RULES = 40
    private const val MAX_ROUTINES = 20
    private var prefs: android.content.SharedPreferences? = null
    private val _state = MutableStateFlow(JoyrideMemoryState())
    val state: StateFlow<JoyrideMemoryState> = _state.asStateFlow()

    @Synchronized
    fun init(context: android.content.Context) {
        if (prefs != null) return
        val p = context.applicationContext
            .getSharedPreferences("joyride_memory", android.content.Context.MODE_PRIVATE)
        try {
            val rules = org.json.JSONArray(p.getString("rules", "[]"))
            val routines = org.json.JSONObject(p.getString("routines", "{}") ?: "{}")
            _state.value = JoyrideMemoryState(
                rules = (0 until rules.length()).map { rules.getString(it) },
                routines = routines.keys().asSequence().associateWith { routines.getString(it) },
            )
        } catch (e: Exception) {
            android.util.Log.w("JoyrideMemory", "Could not read saved memory", e)
        }
        prefs = p
    }

    private fun save(next: JoyrideMemoryState) {
        _state.value = next
        prefs?.edit()
            ?.putString("rules", org.json.JSONArray(next.rules).toString())
            ?.putString("routines", org.json.JSONObject(next.routines).toString())
            ?.apply()
    }

    @Synchronized
    fun remember(raw: String): Pair<Boolean, String> {
        val text = raw.trim().take(300)
        val now = _state.value
        if (text.isEmpty()) return false to "Nothing to remember."
        if (now.rules.any { it.equals(text, ignoreCase = true) }) return true to "Already remembered."
        if (now.rules.size >= MAX_RULES) return false to "Memory is full. Ask the user what to forget."
        save(now.copy(rules = now.rules + text))
        return true to "Remembered for every future session."
    }

    @Synchronized
    fun saveRoutine(rawName: String, rawSteps: String): Pair<Boolean, String> {
        val name = rawName.trim().take(40)
        val steps = rawSteps.trim().take(800)
        val now = _state.value
        if (name.isEmpty() || steps.isEmpty()) return false to "A routine needs a name and steps."
        val others = now.routines.filterKeys { !it.equals(name, ignoreCase = true) }
        if (others.size >= MAX_ROUTINES) return false to "Too many routines. Ask the user which to delete."
        save(now.copy(routines = others + (name to steps)))
        return true to ("Saved routine '" + name + "'.")
    }

    /** Forgets one rule or routine. If several match, nothing is deleted. */
    @Synchronized
    fun forget(raw: String): Pair<Boolean, String> {
        val q = raw.trim().lowercase()
        if (q.isEmpty()) return false to "Say what to forget."
        val now = _state.value
        val all = now.rules + now.routines.keys
        val exact = all.filter { it.lowercase() == q }
        val hits = exact.ifEmpty { all.filter { it.lowercase().contains(q) } }
        if (hits.size != 1) {
            val shown = (if (hits.isEmpty()) all else hits).joinToString("; ")
            return false to ((if (hits.isEmpty()) "No match. " else "Several match, ask which. ") + "Saved: " + shown)
        }
        save(now.copy(rules = now.rules - hits[0], routines = now.routines - hits[0]))
        return true to ("Forgot: " + hits[0])
    }
}
