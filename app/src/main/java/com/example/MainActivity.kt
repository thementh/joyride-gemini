package com.example

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.live.GeminiKeyStore
import com.example.live.JoyrideLiveService
import com.example.ui.JoyrideScreen
import com.example.ui.JoyrideViewModel
import com.example.ui.components.JoyrideOverlayLayer
import com.example.ui.screens.ControlsSetupScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.WelcomeScreen
import com.example.ui.theme.JoyrideGeminiTheme

class MainActivity : ComponentActivity() {

    private val viewModel: JoyrideViewModel by viewModels()

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            viewModel.dismissPermissionNotice()
            val startIntent = JoyrideLiveService.createStartIntent(
                context = this,
                resultCode = result.resultCode,
                resultData = data,
            )
            startForegroundService(startIntent)
        } else {
            viewModel.showPermissionNotice(getString(R.string.permission_screen_capture_cancelled))
        }
    }

    private val runtimePermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val micGranted = grants[Manifest.permission.RECORD_AUDIO] == true || hasMicPermission()
        if (micGranted) {
            viewModel.dismissPermissionNotice()
            requestScreenCaptureConsent()
        } else {
            viewModel.showPermissionNotice(getString(R.string.permission_mic_required))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.example.control.JoyrideSessionStore.init(applicationContext)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )

        setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            val sessionState by viewModel.sessionState.collectAsStateWithLifecycle()

            JoyrideGeminiTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    when (uiState.currentScreen) {
                        JoyrideScreen.Welcome -> WelcomeScreen(
                            onContinue = viewModel::onWelcomeContinue,
                        )

                        JoyrideScreen.ControlsSetup -> ControlsSetupScreen(
                            onBack = viewModel::navigateBackFromControls,
                            onOpenAppInfo = ::openAppInfoSettings,
                            onContinue = viewModel::onControlsContinue,
                        )

                        JoyrideScreen.Home -> HomeScreen(
                            sessionState = sessionState,
                            permissionNotice = uiState.permissionNotice,
                            onDismissPermissionNotice = viewModel::dismissPermissionNotice,
                            onStartRequested = ::beginStartSessionFlow,
                            onStopRequested = ::stopLiveSession,
                            onOpenControlsInfo = viewModel::openControlsInfoFromHome,
                            onCommand = ::runCommand,
                        )
                    }

                    JoyrideOverlayLayer(
                        tapDot = sessionState.activeTapDot,
                        swipeTrail = sessionState.activeSwipeTrail,
                        caption = sessionState.activeCaption,
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Keep the "Floating bubble" option in sync with the bubble's saved state.
        val bubbleOn = com.example.control.JoyrideAccessibilityService.instance?.bubbleEnabled ?: true
        com.example.control.JoyrideSessionStore.setQuickOption("Floating bubble", bubbleOn)
    }

    /** Runs a typed command or saved routine, starting a session first if needed. */
    private fun runCommand(text: String) {
        if (JoyrideLiveService.running) {
            startService(JoyrideLiveService.createCommandIntent(this, text))
        } else {
            com.example.control.JoyrideSessionStore.queueCommand(text)
            beginStartSessionFlow()
        }
    }

    private fun beginStartSessionFlow() {
        if (GeminiKeyStore.read(this) == null) {
            askForApiKey()
            return
        }
        continueStartSessionFlow()
    }

    /** Asks for the user's own Gemini API key (from aistudio.google.com/apikey) on first Start. */
    private fun askForApiKey() {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val input = android.widget.EditText(this).apply {
            hint = "Paste your Gemini API key"
            isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val box = android.widget.FrameLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Gemini API key")
            .setMessage(
                "Joyride talks to Gemini with your own free key from Google AI Studio. " +
                    "It is stored encrypted on this phone only."
            )
            .setView(box)
            .setNeutralButton("Get a key") { _, _ ->
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey")))
            }
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save & start") { _, _ ->
                val key = input.text.toString().trim()
                if (key.isNotEmpty()) GeminiKeyStore.save(this, key)
                continueStartSessionFlow()
            }
            .show()
    }

    private fun continueStartSessionFlow() {
        val needed = buildList {
            if (!hasMicPermission()) {
                add(Manifest.permission.RECORD_AUDIO)
            }
            if (!hasNotificationPermission()) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (needed.isNotEmpty()) {
            runtimePermissionsLauncher.launch(needed.toTypedArray())
        } else {
            requestScreenCaptureConsent()
        }
    }

    private fun requestScreenCaptureConsent() {
        // With Joyride Controls on, screenshots come from it: no screen-sharing prompt.
        val controls = com.example.control.JoyrideAccessibilityService.instance
        if (controls != null && controls.canScreenshot) {
            viewModel.dismissPermissionNotice()
            startForegroundService(JoyrideLiveService.createQuickStartIntent(this))
            return
        }
        val projectionManager = getSystemService(MediaProjectionManager::class.java)
        mediaProjectionLauncher.launch(projectionManager.createScreenCaptureIntent())
    }

    private fun stopLiveSession() {
        startService(JoyrideLiveService.createStopIntent(this))
    }

    private fun openAppInfoSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
        }
        startActivity(intent)
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun hasNotificationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
}

/** Invisible trampoline used by the floating bubble: starts a session with no prompts. */
class QuickStartActivity : android.app.Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (JoyrideLiveService.running) {
            // Working or listening: stop. Finished: listen for another command.
            startService(JoyrideLiveService.createPressIntent(this))
            finish()
            return
        }
        if (JoyrideLiveService.justStopped()) {
            finish()
            return
        }
        val controls = com.example.control.JoyrideAccessibilityService.instance
        // The bubble was closed: the tile brings it back first. The next press talks as usual.
        if (controls != null && !controls.bubbleEnabled) {
            controls.setBubbleEnabled(true)
            com.example.control.JoyrideSessionStore.setQuickOption("Floating bubble", true)
            finish()
            return
        }
        val ready = controls != null && controls.canScreenshot &&
            GeminiKeyStore.read(this) != null &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (ready) {
            startForegroundService(JoyrideLiveService.createQuickStartIntent(this))
        } else {
            // First run or something missing: open the app so the user can finish setup.
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        finish()
    }
}

/** Quick Settings tile: swipe down, tap "Joyride" to start, give another command, or stop. */
class JoyrideTileService : android.service.quicksettings.TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.let { tile ->
            tile.state = if (JoyrideLiveService.running) {
                android.service.quicksettings.Tile.STATE_ACTIVE
            } else {
                android.service.quicksettings.Tile.STATE_INACTIVE
            }
            tile.subtitle = when {
                !JoyrideLiveService.running &&
                    com.example.control.JoyrideAccessibilityService.instance?.bubbleEnabled == false ->
                    "Tap to show bubble"
                !JoyrideLiveService.running -> "Tap to start"
                JoyrideLiveService.micOpen -> "Listening"
                JoyrideLiveService.working -> "Working, tap to stop"
                else -> "Tap to talk"
            }
            tile.updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, QuickStartActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            val pending = android.app.PendingIntent.getActivity(
                this,
                0,
                intent,
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
            )
            startActivityAndCollapse(pending)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
