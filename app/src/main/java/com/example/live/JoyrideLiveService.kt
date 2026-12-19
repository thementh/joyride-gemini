package com.example.live

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.ai.JoyrideAiSpec
import com.example.ai.toJoyrideToolCall
import com.example.control.AccessibilityControlExecutor
import com.example.control.InAppControlExecutor
import com.example.control.JoyrideSessionSnapshot
import com.example.control.JoyrideSessionStore
import com.example.control.PhoneControlExecutor
import com.example.control.SafetyGuard
import com.example.control.SessionStatus
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.FunctionResponsePart
import com.google.firebase.ai.type.InlineData
import com.google.firebase.ai.type.InlineDataPart
import com.google.firebase.ai.type.LiveServerContent
import com.google.firebase.ai.type.LiveServerGoAway
import com.google.firebase.ai.type.LiveServerSetupComplete
import com.google.firebase.ai.type.LiveServerToolCall
import com.google.firebase.ai.type.LiveSession
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.liveGenerationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "JoyrideLiveService"

@OptIn(PublicPreviewAPI::class)
class JoyrideLiveService : Service() {

    companion object {
        const val ACTION_START = "com.example.joyride.ACTION_START"
        const val ACTION_STOP = "com.example.joyride.ACTION_STOP"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"

        private const val NOTIFICATION_CHANNEL_ID = "joyride_live_channel"
        private const val NOTIFICATION_ID = 4102
        private const val MAX_SESSION_DURATION_SECONDS = JoyrideSessionSnapshot.MAX_SESSION_SECONDS

        fun createStartIntent(
            context: Context,
            resultCode: Int,
            resultData: Intent,
        ): Intent = Intent(context, JoyrideLiveService::class.java).apply {
            action = ACTION_START
            putExtra(EXTRA_RESULT_CODE, resultCode)
            putExtra(EXTRA_RESULT_DATA, resultData)
        }

        fun createStopIntent(context: Context): Intent =
            Intent(context, JoyrideLiveService::class.java).apply {
                action = ACTION_STOP
            }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val sendMutex = Mutex()
    private val stopping = AtomicBoolean(false)

    private var liveSession: LiveSession? = null
    private var audioEngine: AudioEngine? = null
    private var screenCaptureEngine: ScreenCaptureEngine? = null
    private var sessionJob: Job? = null
    private var timeoutJob: Job? = null
    private var screenLockReceiverRegistered = false

    private val screenLockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                Log.i(TAG, "Screen locked/off detected; auto-ending Joyride session.")
                stopSession(reason = "Ended because screen locked")
            }
        }
    }

    private val controlExecutor: PhoneControlExecutor by lazy {
        AccessibilityControlExecutor(
            context = applicationContext,
            onEndSessionRequested = {
                stopSession(reason = "Ended by voice command")
            },
            fallback = InAppControlExecutor(
                context = applicationContext,
                scope = serviceScope,
                onEndSessionRequested = {
                    stopSession(reason = "Ended by voice command")
                },
            ),
        )
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSession(reason = "Stopped by user")
                return START_NOT_STICKY
            }

            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Int.MIN_VALUE)
                val resultData = intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                if (resultCode == Int.MIN_VALUE || resultData == null) {
                    JoyrideSessionStore.updateStatus(
                        SessionStatus.Error("Screen capture permission token was missing.")
                    )
                    stopSelf()
                    return START_NOT_STICKY
                }
                startLiveSession(resultCode, resultData)
            }
        }
        return START_NOT_STICKY
    }

    private fun startLiveSession(resultCode: Int, resultData: Intent) {
        stopping.set(false)
        JoyrideSessionStore.resetSessionOverlays()
        JoyrideSessionStore.updateStatus(SessionStatus.Connecting)

        // Foreground promotion MUST precede getMediaProjection on Android 14+.
        val notification = buildNotification(getString(R.string.notification_text_connecting))
        startForeground(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
        )

        registerScreenLockWatcher()

        val projectionManager = getSystemService(MediaProjectionManager::class.java)
        val projection = try {
            projectionManager.getMediaProjection(resultCode, resultData)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create MediaProjection", e)
            failAndStop("Could not start screen capture: ${e.localizedMessage ?: "unknown error"}")
            return
        }

        if (projection == null) {
            failAndStop("Screen capture permission was revoked.")
            return
        }

        val audio = AudioEngine(serviceScope)
        audioEngine = audio

        val capture = ScreenCaptureEngine(
            context = applicationContext,
            scope = serviceScope,
            mediaProjection = projection,
            onProjectionStopped = {
                stopSession(reason = "Screen capture stopped")
            },
        )
        screenCaptureEngine = capture

        startAutoEndCountdown()

        sessionJob?.cancel()
        sessionJob = serviceScope.launch {
            try {
                if (SafetyGuard.isDeviceLocked(applicationContext)) {
                    stopSession(reason = "Ended because screen locked")
                    return@launch
                }

                val liveModel = Firebase.ai.liveModel(
                    modelName = JoyrideAiSpec.LIVE_MODEL_NAME,
                    generationConfig = liveGenerationConfig {
                        responseModality = ResponseModality.AUDIO
                    },
                    systemInstruction = content {
                        text(JoyrideAiSpec.SYSTEM_INSTRUCTION)
                    },
                    tools = JoyrideAiSpec.buildTools(),
                )

                val session = liveModel.connect()
                liveSession = session

                JoyrideSessionStore.updateStatus(SessionStatus.Listening)
                updateNotification(getString(R.string.notification_text_listening))

                audio.startPlayback()
                audio.startCapture { pcmChunk ->
                    sendAudioChunk(session, pcmChunk)
                }

                capture.start { jpegBytes ->
                    sendVideoFrame(session, jpegBytes)
                }

                session.receive().collect { message ->
                    if (!isActive || stopping.get()) return@collect
                    handleServerMessage(session, message)
                }

                if (!stopping.get()) {
                    stopSession(reason = "Session closed by Gemini")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Gemini Live session failed", e)
                failAndStop(e.localizedMessage ?: "Gemini Live connection error.")
            }
        }
    }

    private suspend fun sendAudioChunk(session: LiveSession, pcmBytes: ByteArray) {
        if (stopping.get()) return
        try {
            sendMutex.withLock {
                session.sendAudioRealtime(
                    InlineData(
                        data = pcmBytes,
                        mimeType = "audio/pcm;rate=${AudioEngine.CAPTURE_SAMPLE_RATE}",
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Audio chunk send failed", e)
        }
    }

    private suspend fun sendVideoFrame(session: LiveSession, jpegBytes: ByteArray) {
        if (stopping.get()) return
        try {
            sendMutex.withLock {
                session.sendVideoRealtime(
                    InlineData(
                        data = jpegBytes,
                        mimeType = "image/jpeg",
                    )
                )
            }
            JoyrideSessionStore.markFrameSent()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Screenshot frame send failed", e)
        }
    }

    private suspend fun handleServerMessage(session: LiveSession, message: Any) {
        when (message) {
            is LiveServerSetupComplete -> {
                Log.d(TAG, "Gemini Live setup complete.")
            }

            is LiveServerContent -> {
                if (message.interrupted) {
                    Log.d(TAG, "Gemini signaled interrupted; clearing and flushing AudioTrack.")
                    audioEngine?.interruptAndFlush()
                }
                val parts = message.content?.parts.orEmpty()
                for (part in parts) {
                    if (part is InlineDataPart && part.mimeType.startsWith("audio/")) {
                        audioEngine?.enqueuePcm24k(part.inlineData)
                    }
                }
            }

            is LiveServerToolCall -> {
                val calls = message.functionCalls
                if (calls.isEmpty()) return

                JoyrideSessionStore.updateStatus(SessionStatus.Working)
                updateNotification(getString(R.string.notification_text_working))

                val responses = mutableListOf<FunctionResponsePart>()
                var endedByTool = false

                for (call in calls) {
                    val parsed = call.toJoyrideToolCall()
                    val ok = controlExecutor.execute(parsed)
                    if (parsed is com.example.ai.JoyrideToolCall.EndSession) {
                        endedByTool = true
                    }
                    responses += FunctionResponsePart(
                        name = call.name,
                        response = JsonObject(
                            mapOf("result" to JsonPrimitive(if (ok) "ok" else "failed"))
                        ),
                        id = call.id,
                    )
                }

                try {
                    sendMutex.withLock {
                        session.sendFunctionResponse(responses)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed sending function response", e)
                }

                if (!endedByTool && !stopping.get()) {
                    // Send a fresh screenshot 400 ms after every action.
                    screenCaptureEngine?.schedulePostActionFrame(
                        ScreenCaptureEngine.POST_ACTION_DELAY_MS
                    )
                    JoyrideSessionStore.updateStatus(SessionStatus.Listening)
                    updateNotification(getString(R.string.notification_text_listening))
                }
            }

            is LiveServerGoAway -> {
                Log.i(TAG, "Server sent GoAway; ending live session.")
                stopSession(reason = "Session ended by server")
            }
        }
    }

    private fun startAutoEndCountdown() {
        timeoutJob?.cancel()
        timeoutJob = serviceScope.launch {
            var remaining = MAX_SESSION_DURATION_SECONDS
            JoyrideSessionStore.updateRemainingSeconds(remaining)
            while (remaining > 0 && isActive && !stopping.get()) {
                delay(1_000L)
                remaining -= 1
                JoyrideSessionStore.updateRemainingSeconds(remaining)
                if (SafetyGuard.isDeviceLocked(applicationContext)) {
                    stopSession(reason = "Ended because screen locked")
                    return@launch
                }
            }
            if (!stopping.get()) {
                Log.i(TAG, "10-minute session limit reached; auto-ending.")
                stopSession(reason = "Auto-ended after 10 minutes")
            }
        }
    }

    private fun failAndStop(errorMessage: String) {
        if (!stopping.compareAndSet(false, true)) return
        cleanupResources()
        JoyrideSessionStore.updateStatus(SessionStatus.Error(errorMessage))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopSession(reason: String) {
        if (!stopping.compareAndSet(false, true)) return
        cleanupResources()
        JoyrideSessionStore.updateStatus(SessionStatus.Ended(reason))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun cleanupResources() {
        timeoutJob?.cancel()
        timeoutJob = null
        sessionJob?.cancel()
        sessionJob = null

        unregisterScreenLockWatcher()

        screenCaptureEngine?.release()
        screenCaptureEngine = null

        audioEngine?.release()
        audioEngine = null

        val sessionToClose = liveSession
        liveSession = null
        if (sessionToClose != null) {
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    sessionToClose.close()
                } catch (e: Exception) {
                    Log.w(TAG, "Error closing LiveSession", e)
                }
            }
        }
        JoyrideSessionStore.resetSessionOverlays()
    }

    private fun registerScreenLockWatcher() {
        if (screenLockReceiverRegistered) return
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        registerReceiver(screenLockReceiver, filter)
        screenLockReceiverRegistered = true
    }

    private fun unregisterScreenLockWatcher() {
        if (!screenLockReceiverRegistered) return
        try {
            unregisterReceiver(screenLockReceiver)
        } catch (_: Exception) {
        }
        screenLockReceiverRegistered = false
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notification_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(contentText: String): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            createStopIntent(this),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPendingIntent)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.notification_action_stop),
                stopPendingIntent,
            )
            .build()
    }

    private fun updateNotification(contentText: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(contentText))
    }

    override fun onDestroy() {
        cleanupResources()
        serviceScope.cancel()
        super.onDestroy()
    }
}
