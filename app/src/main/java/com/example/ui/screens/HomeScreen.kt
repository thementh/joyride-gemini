package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ai.KeyAction
import com.example.ai.ScrollDirection
import com.example.control.FocusedStageField
import com.example.control.JoyrideSessionSnapshot
import com.example.control.JoyrideSessionStore
import com.example.control.SessionStatus
import com.example.control.StageHitTarget
import com.example.control.ToolActionLogEntry
import com.example.control.VoiceStageState
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanContainer
import com.example.ui.theme.LiveEmerald
import com.example.ui.theme.MistSlate
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.ObsidianOutline
import com.example.ui.theme.ObsidianOutlineSubtle
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianSurfaceHigh
import com.example.ui.theme.RoyalCobalt
import com.example.ui.theme.StopCoral
import com.example.ui.theme.StopCoralContainer
import com.example.ui.theme.WorkingAmber
import java.util.Locale

@Composable
fun HomeScreen(
    sessionState: JoyrideSessionSnapshot,
    permissionNotice: String?,
    onDismissPermissionNotice: () -> Unit,
    onStartRequested: () -> Unit,
    onStopRequested: () -> Unit,
    onOpenControlsInfo: () -> Unit,
    onCommand: (String) -> Unit = {},
) {
    val scrollState = rememberScrollState()
    val focusManager = LocalFocusManager.current

    // Respond to Gemini scroll() / swipe() commands inside the Compose hierarchy
    LaunchedEffect(sessionState.pendingScroll?.id) {
        val command = sessionState.pendingScroll ?: return@LaunchedEffect
        val delta = when (command.direction) {
            ScrollDirection.DOWN -> 420
            ScrollDirection.UP -> -420
            else -> 0
        }
        if (delta != 0) {
            val target = (scrollState.value + delta).coerceIn(0, scrollState.maxValue)
            scrollState.animateScrollTo(target)
        }
        JoyrideSessionStore.consumeScroll(command.id)
    }

    // Respond to Gemini press_key() commands inside the Compose hierarchy
    LaunchedEffect(sessionState.pendingKey?.id) {
        val command = sessionState.pendingKey ?: return@LaunchedEffect
        when (command.key) {
            KeyAction.BACK -> focusManager.clearFocus()
            KeyAction.HOME -> {
                focusManager.clearFocus()
                scrollState.animateScrollTo(0)
            }
            KeyAction.RECENTS, KeyAction.ENTER -> Unit
        }
        JoyrideSessionStore.consumeKey(command.id)
    }

    Scaffold(
        containerColor = ObsidianBg,
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(ObsidianBg, Color(0xFF0E1730), ObsidianBg),
                    )
                )
                .padding(innerPadding),
        ) {
            val isExpanded = maxWidth >= 840.dp

            Column(modifier = Modifier.fillMaxSize()) {
                HomeTopBar(
                    status = sessionState.status,
                    remainingSeconds = sessionState.remainingSeconds,
                    onOpenControlsInfo = onOpenControlsInfo,
                )

                if (isExpanded) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 24.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(24.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(0.45f)
                                .verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            NoticeBanner(
                                permissionNotice = permissionNotice,
                                status = sessionState.status,
                                onDismissPermissionNotice = onDismissPermissionNotice,
                            )
                            StartStopConsole(
                                status = sessionState.status,
                                onStartRequested = onStartRequested,
                                onStopRequested = onStopRequested,
                            )
                        }

                        Column(
                            modifier = Modifier
                                .weight(0.55f)
                                .verticalScroll(scrollState),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            CommandCard(onCommand = onCommand)
                            SavedMemoryCard(onCommand = onCommand)
                            InAppVoiceStageCard(stage = sessionState.voiceStage)
                            RecentActionsCard(actions = sessionState.actionLog)
                        }
                    }
                } else {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .widthIn(max = 600.dp)
                                .verticalScroll(scrollState)
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            NoticeBanner(
                                permissionNotice = permissionNotice,
                                status = sessionState.status,
                                onDismissPermissionNotice = onDismissPermissionNotice,
                            )

                            StartStopConsole(
                                status = sessionState.status,
                                onStartRequested = onStartRequested,
                                onStopRequested = onStopRequested,
                            )

                            CommandCard(onCommand = onCommand)

                            SavedMemoryCard(onCommand = onCommand)

                            InAppVoiceStageCard(stage = sessionState.voiceStage)

                            RecentActionsCard(actions = sessionState.actionLog)

                            Spacer(modifier = Modifier.height(24.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeTopBar(
    status: SessionStatus,
    remainingSeconds: Int,
    onOpenControlsInfo: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = "GEMINI LIVE · BUILD " + com.example.BuildConfig.VERSION_CODE,
                style = MaterialTheme.typography.labelSmall,
                color = ElectricCyan,
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AnimatedVisibility(visible = status.isActive) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = ObsidianSurfaceHigh,
                    border = BorderStroke(1.dp, ObsidianOutline),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Timer,
                            contentDescription = null,
                            tint = ElectricCyan,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = formatMinutesSeconds(remainingSeconds),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }

            IconButton(
                onClick = onOpenControlsInfo,
                modifier = Modifier.testTag("open_controls_info_button"),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = stringResource(R.string.cd_controls_info),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@Composable
private fun NoticeBanner(
    permissionNotice: String?,
    status: SessionStatus,
    onDismissPermissionNotice: () -> Unit,
) {
    val errorText = when {
        permissionNotice != null -> permissionNotice
        status is SessionStatus.Error -> status.message
        else -> null
    }

    AnimatedVisibility(visible = errorText != null) {
        errorText?.let { message ->
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = StopCoralContainer,
                border = BorderStroke(1.dp, StopCoral.copy(alpha = 0.6f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onDismissPermissionNotice),
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = StopCoral,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
        }
    }
}

@Composable
private fun StartStopConsole(
    status: SessionStatus,
    onStartRequested: () -> Unit,
    onStopRequested: () -> Unit,
) {
    val isActive = status.isActive

    val accentColor by animateColorAsState(
        targetValue = when (status) {
            is SessionStatus.Idle -> ElectricCyan
            is SessionStatus.Connecting -> RoyalCobalt
            is SessionStatus.Listening -> LiveEmerald
            is SessionStatus.Working -> WorkingAmber
            is SessionStatus.Ended -> MistSlate
            is SessionStatus.Error -> StopCoral
        },
        animationSpec = tween(250),
        label = "status_accent_color",
    )

    val statusText = when (status) {
        is SessionStatus.Idle -> stringResource(R.string.status_idle)
        is SessionStatus.Connecting -> stringResource(R.string.status_connecting)
        is SessionStatus.Listening -> stringResource(R.string.status_listening)
        is SessionStatus.Working -> stringResource(R.string.status_working)
        is SessionStatus.Ended -> stringResource(R.string.status_ended)
        is SessionStatus.Error -> stringResource(R.string.status_ended)
    }

    val statusSubtext = when (status) {
        is SessionStatus.Ended -> status.reason
        is SessionStatus.Listening -> "Streaming 16 kHz mic & 1 fps screen"
        is SessionStatus.Working -> "Executing Gemini tool call…"
        is SessionStatus.Connecting -> "Connecting to Gemini Live…"
        else -> "Tap Start to share screen & microphone"
    }

    val infiniteTransition = rememberInfiniteTransition(label = "voice_pulse")
    val pulseProgress by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pulse_ring",
    )

    val buttonCd = if (isActive) {
        stringResource(R.string.cd_stop_session)
    } else {
        stringResource(R.string.cd_start_session)
    }

    Surface(
        shape = RoundedCornerShape(28.dp),
        color = ObsidianSurface,
        border = BorderStroke(1.dp, ObsidianOutlineSubtle),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 28.dp, horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // Live Status Line pill
            Surface(
                shape = RoundedCornerShape(50),
                color = ObsidianSurfaceHigh,
                border = BorderStroke(1.dp, accentColor.copy(alpha = 0.5f)),
                modifier = Modifier.testTag("session_status_pill"),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(accentColor),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = statusText.uppercase(Locale.US),
                        style = MaterialTheme.typography.labelMedium,
                        color = accentColor,
                    )
                }
            }

            // Big Start / Stop Pulsing Orb Button
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(230.dp),
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val baseRadius = 92.dp.toPx()
                    if (isActive) {
                        val ring1Radius = baseRadius + (pulseProgress * 28.dp.toPx())
                        val ring1Alpha = (1f - pulseProgress) * 0.55f
                        drawCircle(
                            color = accentColor.copy(alpha = ring1Alpha),
                            radius = ring1Radius,
                            style = Stroke(width = 3.dp.toPx()),
                        )

                        val phase2 = (pulseProgress + 0.5f) % 1f
                        val ring2Radius = baseRadius + (phase2 * 28.dp.toPx())
                        val ring2Alpha = (1f - phase2) * 0.4f
                        drawCircle(
                            color = accentColor.copy(alpha = ring2Alpha),
                            radius = ring2Radius,
                            style = Stroke(width = 2.dp.toPx()),
                        )
                    } else {
                        drawCircle(
                            color = ElectricCyan.copy(alpha = 0.22f),
                            radius = baseRadius + 10.dp.toPx(),
                            style = Stroke(width = 1.5.dp.toPx()),
                        )
                    }
                }

                val buttonBrush = if (isActive) {
                    Brush.radialGradient(colors = listOf(StopCoral, Color(0xFFBE123C)))
                } else {
                    Brush.radialGradient(colors = listOf(ElectricCyan, RoyalCobalt))
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(180.dp)
                        .shadow(
                            elevation = 18.dp,
                            shape = CircleShape,
                            ambientColor = if (isActive) StopCoral else ElectricCyan,
                            spotColor = if (isActive) StopCoral else ElectricCyan,
                        )
                        .clip(CircleShape)
                        .background(buttonBrush)
                        .semantics { contentDescription = buttonCd }
                        .clickable(
                            role = Role.Button,
                            onClick = if (isActive) onStopRequested else onStartRequested,
                        )
                        .testTag("start_stop_button"),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = if (isActive) Icons.Rounded.Stop else Icons.Rounded.Mic,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(44.dp),
                        )
                        Text(
                            text = if (isActive) {
                                stringResource(R.string.home_stop_button)
                            } else {
                                stringResource(R.string.home_start_button)
                            },
                            style = MaterialTheme.typography.headlineSmall,
                            color = Color.White,
                        )
                    }
                }
            }

            if (!statusSubtext.isNullOrBlank()) {
                Text(
                    text = statusSubtext,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Type a command instead of saying it. */
@Composable
private fun CommandCard(onCommand: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val send = {
        val command = text.trim()
        if (command.isNotEmpty()) {
            text = ""
            focus.clearFocus()
            onCommand(command)
        }
    }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        placeholder = { Text("Type a command instead of talking") },
        singleLine = true,
        shape = RoundedCornerShape(20.dp),
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
            imeAction = androidx.compose.ui.text.input.ImeAction.Send,
        ),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = { send() }),
        trailingIcon = {
            IconButton(onClick = { send() }) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Send,
                    contentDescription = "Send command",
                    tint = ElectricCyan,
                )
            }
        },
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = ElectricCyan,
            unfocusedBorderColor = ObsidianOutline,
            focusedContainerColor = ObsidianSurface,
            unfocusedContainerColor = ObsidianSurface,
        ),
        modifier = Modifier.fillMaxWidth().testTag("command_input"),
    )
}

/** Routines (tap to run) and rules Joyride keeps between sessions; each can be deleted here. */
@Composable
private fun SavedMemoryCard(onCommand: (String) -> Unit) {
    val memory by com.example.control.JoyrideMemory.state.collectAsState()
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = ObsidianSurface,
        border = BorderStroke(1.dp, ObsidianOutlineSubtle),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Routines and memory",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (memory.rules.isEmpty() && memory.routines.isEmpty()) {
                Text(
                    text = "Nothing saved yet. Say \"remember that…\" or \"save a routine called morning: open " +
                        "Spotify, then set the volume to 40\".",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            memory.routines.forEach { (name, steps) ->
                SavedRow(title = name, body = steps, onRun = { onCommand("Run my saved routine: " + name) }) {
                    com.example.control.JoyrideMemory.forget(name)
                }
            }
            memory.rules.forEach { rule ->
                SavedRow(title = null, body = rule, onRun = null) {
                    com.example.control.JoyrideMemory.forget(rule)
                }
            }
        }
    }
}

@Composable
private fun SavedRow(title: String?, body: String, onRun: (() -> Unit)?, onDelete: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(ObsidianSurfaceHigh)
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(vertical = 10.dp)) {
            if (title != null) {
                Text(text = title, style = MaterialTheme.typography.labelLarge, color = ElectricCyan)
            }
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onRun != null) {
            IconButton(onClick = onRun) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = "Run " + title, tint = LiveEmerald)
            }
        }
        IconButton(onClick = onDelete) {
            Icon(Icons.Rounded.Close, contentDescription = "Delete", tint = MistSlate)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InAppVoiceStageCard(
    stage: VoiceStageState,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = ObsidianSurface,
        border = BorderStroke(1.dp, ObsidianOutlineSubtle),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = stringResource(R.string.home_sandbox_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.home_sandbox_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Interactive Toggle Chips registered as hit targets for Gemini's tap(x, y)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                stage.quickToggles.forEach { (label, enabled) ->
                    val targetId = "chip_$label"
                    DisposableEffect(targetId) {
                        onDispose { JoyrideSessionStore.unregisterHitTarget(targetId) }
                    }

                    FilterChip(
                        selected = enabled,
                        onClick = { JoyrideSessionStore.toggleQuickOption(label) },
                        label = {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge,
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ElectricCyanContainer,
                            selectedLabelColor = ElectricCyan,
                            containerColor = ObsidianSurfaceHigh,
                            labelColor = MistSlate,
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = enabled,
                            borderColor = ObsidianOutlineSubtle,
                            selectedBorderColor = ElectricCyan.copy(alpha = 0.65f),
                        ),
                        modifier = Modifier
                            .onGloballyPositioned { coords ->
                                JoyrideSessionStore.registerHitTarget(
                                    StageHitTarget(
                                        id = targetId,
                                        boundsInWindow = coords.boundsInWindow(),
                                        onTap = { JoyrideSessionStore.toggleQuickOption(label) },
                                    )
                                )
                            }
                            .testTag("stage_chip_${label.lowercase().replace(' ', '_')}"),
                    )
                }
            }

            // Standard editable text field (type_text appends here, press_key("enter") submits)
            DisposableEffect("field_draft_note") {
                onDispose { JoyrideSessionStore.unregisterHitTarget("field_draft_note") }
            }
            OutlinedTextField(
                value = stage.draftNote,
                onValueChange = { JoyrideSessionStore.updateDraftNote(it) },
                label = { Text(stringResource(R.string.home_sandbox_note_label)) },
                placeholder = { Text(stringResource(R.string.home_sandbox_note_placeholder)) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = ElectricCyan,
                    unfocusedBorderColor = ObsidianOutline,
                    focusedLabelColor = ElectricCyan,
                    unfocusedLabelColor = MistSlate,
                    focusedContainerColor = ObsidianSurfaceHigh,
                    unfocusedContainerColor = ObsidianSurfaceHigh,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { focusState ->
                        if (focusState.isFocused) {
                            JoyrideSessionStore.setFocusedField(FocusedStageField.DRAFT_NOTE)
                        }
                    }
                    .onGloballyPositioned { coords ->
                        JoyrideSessionStore.registerHitTarget(
                            StageHitTarget(
                                id = "field_draft_note",
                                boundsInWindow = coords.boundsInWindow(),
                                onTap = {
                                    JoyrideSessionStore.setFocusedField(FocusedStageField.DRAFT_NOTE)
                                },
                            )
                        )
                    }
                    .testTag("stage_draft_input"),
            )

            // Protected Password Field — SafetyGuard blocks type_text when focused!
            DisposableEffect("field_password_protected") {
                onDispose { JoyrideSessionStore.unregisterHitTarget("field_password_protected") }
            }
            OutlinedTextField(
                value = stage.passwordPreview,
                onValueChange = { JoyrideSessionStore.updatePasswordPreview(it) },
                label = { Text(stringResource(R.string.home_sandbox_password_label)) },
                placeholder = { Text(stringResource(R.string.home_sandbox_password_placeholder)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = WorkingAmber,
                        modifier = Modifier.size(18.dp),
                    )
                },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = WorkingAmber,
                    unfocusedBorderColor = ObsidianOutline,
                    focusedLabelColor = WorkingAmber,
                    unfocusedLabelColor = MistSlate,
                    focusedContainerColor = ObsidianSurfaceHigh,
                    unfocusedContainerColor = ObsidianSurfaceHigh,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { focusState ->
                        if (focusState.isFocused) {
                            JoyrideSessionStore.setFocusedField(FocusedStageField.PROTECTED_PASSWORD)
                        }
                    }
                    .onGloballyPositioned { coords ->
                        JoyrideSessionStore.registerHitTarget(
                            StageHitTarget(
                                id = "field_password_protected",
                                boundsInWindow = coords.boundsInWindow(),
                                onTap = {
                                    JoyrideSessionStore.setFocusedField(
                                        FocusedStageField.PROTECTED_PASSWORD
                                    )
                                },
                            )
                        )
                    }
                    .testTag("stage_password_input"),
            )

            if (stage.submittedNotes.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "SUBMITTED NOTES",
                        style = MaterialTheme.typography.labelSmall,
                        color = ElectricCyan,
                    )
                    stage.submittedNotes.forEach { note ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = ObsidianSurfaceHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = note,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentActionsCard(
    actions: List<ToolActionLogEntry>,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = ObsidianSurface,
        border = BorderStroke(1.dp, ObsidianOutlineSubtle),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.home_activity_log_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (actions.isNotEmpty()) {
                    IconButton(
                        onClick = { JoyrideSessionStore.clearActionLog() },
                        modifier = Modifier.testTag("clear_action_log_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteSweep,
                            contentDescription = stringResource(R.string.cd_clear_log),
                            tint = MistSlate,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            if (actions.isEmpty()) {
                Text(
                    text = stringResource(R.string.home_activity_log_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                actions.take(8).forEach { entry ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(ObsidianSurfaceHigh)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = if (entry.succeeded) {
                                Icons.Rounded.CheckCircle
                            } else {
                                Icons.Rounded.ErrorOutline
                            },
                            contentDescription = null,
                            tint = if (entry.succeeded) LiveEmerald else StopCoral,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = entry.toolName,
                                style = MaterialTheme.typography.labelMedium,
                                color = ElectricCyan,
                            )
                            Text(
                                text = entry.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (entry.succeeded) {
                                LiveEmerald.copy(alpha = 0.16f)
                            } else {
                                StopCoral.copy(alpha = 0.16f)
                            },
                        ) {
                            Text(
                                text = if (entry.succeeded) "ok" else "failed",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (entry.succeeded) LiveEmerald else StopCoral,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatMinutesSeconds(totalSeconds: Int): String {
    val safe = totalSeconds.coerceAtLeast(0)
    val mins = safe / 60
    val secs = safe % 60
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}
