package com.achooluv.nikonlink.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.BurstMode
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Timelapse
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import kotlinx.coroutines.delay
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.achooluv.nikonlink.NikonLinkRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Remote shutter page: live view fills a 3:2 frame, camera parameters sit in an
 * aligned on-image overlay (tap one to drag a ruler), shutter below.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun RemoteCaptureScreen(repo: NikonLinkRepository, onClose: (() -> Unit)? = null) {
    val identity by repo.identity.collectAsStateWithLifecycle()
    val capture by repo.captureState.collectAsStateWithLifecycle()
    val note by repo.captureNote.collectAsStateWithLifecycle()
    val info by repo.remoteInfo.collectAsStateWithLifecycle()
    val liveState by repo.liveView.collectAsStateWithLifecycle()
    val autoQuality by repo.settings.liveViewAuto.collectAsStateWithLifecycle()
    val previewLevel by repo.previewLevel.collectAsStateWithLifecycle()
    val selfTimer by repo.settings.selfTimerSeconds.collectAsStateWithLifecycle()
    val gridLines by repo.settings.gridLines.collectAsStateWithLifecycle()
    val peaking by repo.settings.focusPeaking.collectAsStateWithLifecycle()
    val intervalState by repo.interval.collectAsStateWithLifecycle()
    val showGrid by repo.settings.showGrid.collectAsStateWithLifecycle()
    val showPeaking by repo.settings.showPeaking.collectAsStateWithLifecycle()
    val showWb by repo.settings.showWb.collectAsStateWithLifecycle()
    val showDrive by repo.settings.showDrive.collectAsStateWithLifecycle()
    val showInterval by repo.settings.showInterval.collectAsStateWithLifecycle()
    val showTimer by repo.settings.showTimer.collectAsStateWithLifecycle()
    val controls by repo.controls.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var showModels by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<NikonLinkRepository.CameraControl?>(null) }
    var editingDelay by remember { mutableStateOf(false) }
    var editingInterval by remember { mutableStateOf(false) }
    var showTools by remember { mutableStateOf(false) }
    var focusMark by remember { mutableStateOf<androidx.compose.ui.geometry.Offset?>(null) }

    BackHandler(enabled = onClose != null) { onClose?.invoke() }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> repo.beginRemote()
                Lifecycle.Event.ON_STOP -> repo.endRemote()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            repo.beginRemote()
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            repo.endRemote()
            repo.resetCaptureState()
        }
    }

    LaunchedEffect(focusMark) {
        if (focusMark != null) {
            kotlinx.coroutines.delay(1500)
            focusMark = null
        }
    }
    var afPressed by remember { mutableStateOf(false) }
    val afScale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (afPressed) 0.9f else 1f,
        label = "afScale",
    )
    val busy = capture == NikonLinkRepository.CaptureState.Busy
    Column(
        Modifier
            .fillMaxSize()
            .background(Ink)
            .statusBarsPadding()
            .padding(horizontal = 16.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onClose != null) {
                IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = Paper)
                }
            }
            val levelNames = listOf("流畅", "标准", "高画质")
            Column(Modifier.weight(1f).padding(start = if (onClose == null) 4.dp else 0.dp)) {
                Text(
                    "遥控拍摄",
                    color = Paper,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.3).sp,
                )
                Text(
                    listOfNotNull(
                        identity?.model?.takeIf { it.isNotBlank() },
                        if (autoQuality) "自动画质 · ${levelNames.getOrElse(previewLevel) { "—" }}" else null,
                    ).joinToString(" · "),
                    color = NikonLinkTheme.colors.dim,
                    fontSize = 12.sp,
                )
            }
            Box(
                Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .combinedClickable(
                        onClick = { showModels = true },
                        onLongClick = {
                            repo.probeWritableProps()
                            android.widget.Toast.makeText(context, "正在探测可写参数，结果见日志", android.widget.Toast.LENGTH_SHORT).show()
                        },
                    )
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text("机型支持", color = NikonLinkTheme.colors.dim, fontSize = 12.sp)
            }
            IconButton(onClick = { showTools = true }) {
                Icon(Icons.Rounded.Tune, contentDescription = "遥拍页设置", tint = PaperDim)
            }
        }

        Spacer(Modifier.height(12.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 2f)
                .clip(RoundedCornerShape(16.dp))
                .background(InkRaised),
            contentAlignment = Alignment.Center,
        ) {
            LiveViewport(
                repo = repo,
                liveState = liveState,
                gridLines = gridLines,
                peaking = peaking,
                onFocus = { offset, width, height ->
                    focusMark = offset
                    repo.focusAt(offset.x / width, offset.y / height)
                },
            )
            val mark = focusMark
            if (mark != null) {
                androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                    val half = 10.dp.toPx()
                    val stroke = 1.5.dp.toPx()
                    drawRect(
                        color = NikonYellow,
                        topLeft = androidx.compose.ui.geometry.Offset(mark.x - half, mark.y - half),
                        size = androidx.compose.ui.geometry.Size(half * 2, half * 2),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(stroke),
                    )
                }
            }
            val modeControl = controls.find { it.key == "mode" }
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .then(
                        if (modeControl?.writable == true) Modifier.clickable {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            editing = modeControl
                        } else Modifier,
                    )
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            ) {
                Text(
                    modeControl?.let { repo.controlLabel(it) } ?: (info?.mode ?: "—"),
                    color = Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                )
            }

            Row(
                Modifier.align(Alignment.TopEnd).padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val wbControl = controls.find { it.key == "wb" }
                val driveControl = controls.find { it.key == "drive" }
                if (showInterval) {
                    ToolIcon(
                        icon = Icons.Rounded.Timelapse,
                        description = "间隔拍摄",
                        active = intervalState.running,
                        onClick = {
                            if (intervalState.running) repo.stopInterval() else editingInterval = true
                        },
                    )
                }
                if (showGrid) {
                    ToolIcon(
                        icon = Icons.Rounded.GridOn,
                        description = "网格线",
                        active = gridLines,
                        onClick = { repo.settings.setGridLines(!gridLines) },
                    )
                }
                if (showPeaking) {
                    ToolIcon(
                        icon = Icons.Rounded.CenterFocusStrong,
                        description = "峰值对焦",
                        active = peaking,
                        onClick = { repo.settings.setFocusPeaking(!peaking) },
                    )
                }
                if (showWb) {
                    ToolIcon(
                        icon = Icons.Rounded.WbSunny,
                        description = "白平衡",
                        active = (wbControl?.current ?: 2) != 2,
                        onClick = { if (wbControl?.writable == true) editing = wbControl },
                    )
                }
                if (showDrive) {
                    ToolIcon(
                        icon = Icons.Rounded.BurstMode,
                        description = "驱动模式",
                        active = (driveControl?.current ?: 1) != 1,
                        onClick = { if (driveControl?.writable == true) editing = driveControl },
                    )
                }
                if (showTimer) {
                    SelfTimerPill(seconds = selfTimer, onClick = { editingDelay = true }, active = selfTimer != 0)
                }
            }

            // Camera-style OSD: main row + secondary row under one gradient.
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))),
                    ),
            ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 6.dp, top = 2.dp, bottom = 8.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                val cells = listOf(
                    Triple("aperture", "光圈", info?.aperture),
                    Triple("iso", "ISO", info?.iso),
                    Triple("shutter", "快门", info?.shutter),
                    Triple("ev", "曝光补偿", null),
                )
                cells.forEach { (key, label, fallback) ->
                    val control = controls.find { it.key == key }
                    val writable = control?.writable == true
                    // Exposure compensation has no effect on exposure in M on Nikon bodies.
                    val evBlocked = key == "ev" &&
                        (controls.find { it.key == "mode" }?.current == 1 || info?.mode == "M")
                    OsdCell(
                        label = label,
                        value = repo.controlLabel(control) ?: (fallback ?: "—"),
                        enabled = writable && !evBlocked,
                        onClick = if (writable) {
                            {
                                if (evBlocked) {
                                    android.widget.Toast.makeText(
                                        context,
                                        "M 挡下曝光补偿只影响测光，不改变曝光",
                                        android.widget.Toast.LENGTH_SHORT,
                                    ).show()
                                } else {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    editing = control
                                }
                            }
                        } else null,
                        modifier = Modifier.weight(1f),
                    )
                }
                OsdCell(
                    label = "焦段",
                    value = info?.focal ?: "—",
                    enabled = false,
                    onClick = null,
                    modifier = Modifier.weight(1f),
                )
            }
            }
        }

        Spacer(Modifier.weight(1f))
        Text(
            if (intervalState.running) {
                if (intervalState.total > 0) "间隔拍摄 ${intervalState.shot}/${intervalState.total}"
                else "间隔拍摄 第 ${intervalState.shot} 张（不限张数）"
            }
            else note ?: "轻触快门拍摄",
            modifier = Modifier.fillMaxWidth(),
            color = when (capture) {
                NikonLinkRepository.CaptureState.Failed -> Ember
                NikonLinkRepository.CaptureState.Done -> Mint
                else -> NikonLinkTheme.colors.dim
            },
            fontSize = 12.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(14.dp))

        Box(
            Modifier.fillMaxWidth().padding(bottom = 26.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .size(64.dp)
                    .graphicsLayer {
                        scaleX = afScale
                        scaleY = afScale
                    }
                    .clip(CircleShape)
                    .background(if (afPressed) NikonYellow.copy(alpha = 0.18f) else InkRaised)
                    .border(
                        1.5.dp,
                        when {
                            busy -> PaperDim
                            afPressed -> NikonYellow
                            else -> Color(0x99FFFFFF)
                        },
                        CircleShape,
                    )
                    .pointerInput(busy) {
                        awaitEachGesture {
                            if (busy) return@awaitEachGesture
                            awaitFirstDown().also { it.consume() }
                            afPressed = true
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            repo.afOn()
                            try {
                                waitForUpOrCancellation()
                            } finally {
                                afPressed = false
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "AF",
                    color = when {
                        busy -> PaperDim
                        afPressed -> NikonYellow
                        else -> Paper
                    },
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Box(
                Modifier
                    .size(92.dp)
                    .clip(CircleShape)
                    .border(3.dp, if (busy) PaperDim else NikonYellow, CircleShape)
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown().also { it.consume() }
                            var burst = false
                            val starter = scope.launch {
                                delay(280)
                                if (!repo.driveIsContinuousNow()) return@launch
                                burst = true
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                repo.startBurst()
                            }
                            try {
                                waitForUpOrCancellation()
                            } finally {
                                starter.cancel()
                                if (burst) repo.stopBurst()
                            }
                            if (!burst) {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                repo.capture()
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(InkRaised),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.PhotoCamera,
                        contentDescription = "拍摄",
                        tint = if (busy) PaperDim else NikonYellow,
                        modifier = Modifier.size(32.dp),
                    )
                }
            }
        }
    }

    if (showModels) LiveViewModelsDialog(onDismiss = { showModels = false })
    editing?.let { control ->
        ModalBottomSheet(
            onDismissRequest = { editing = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = InkRaised,
        ) {
            RulerPicker(
                label = control.label,
                options = control.options,
                currentRaw = control.current,
                haptics = haptics,
                onCommit = { raw ->
                    repo.setControl(control, raw)
                    editing = null
                },
            )
        }
    }
    if (showTools) {
        ModalBottomSheet(
            onDismissRequest = { showTools = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = InkRaised,
        ) {
            RemoteToolsSheet(repo = repo, onDismiss = { showTools = false })
        }
    }
    if (editingInterval) {
        ModalBottomSheet(
            onDismissRequest = { editingInterval = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = InkRaised,
        ) {
            IntervalSheet(
                onStart = { seconds, count ->
                    repo.startInterval(seconds, count)
                    editingInterval = false
                },
            )
        }
    }
    if (editingDelay) {
        ModalBottomSheet(
            onDismissRequest = { editingDelay = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = InkRaised,
        ) {
            RulerPicker(
                label = "延迟拍摄",
                options = listOf(
                    NikonLinkRepository.ParamOption(0, "关闭"),
                    NikonLinkRepository.ParamOption(3, "3 秒"),
                    NikonLinkRepository.ParamOption(5, "5 秒"),
                    NikonLinkRepository.ParamOption(10, "10 秒"),
                ),
                currentRaw = selfTimer,
                haptics = haptics,
                onCommit = { raw ->
                    repo.settings.setSelfTimerSeconds(raw)
                    editingDelay = false
                },
            )
        }
    }
}

@Composable
private fun ToolIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(34.dp)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = description,
            tint = if (active) NikonYellow else Color.White,
            modifier = Modifier.size(20.dp),
        )
    }
}


@Composable
private fun IntervalSheet(onStart: (Int, Int) -> Unit) {
    var seconds by remember { mutableStateOf(5) }
    var count by remember { mutableStateOf(20) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("间隔拍摄", color = Paper, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(14.dp))
        Text("间隔", color = NikonLinkTheme.colors.dim, fontSize = 11.sp)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(1, 2, 5, 10, 30, 60).forEach { value ->
                PickChip("${value}s", value == seconds) { seconds = value }
            }
        }
        Spacer(Modifier.height(14.dp))
        Text("张数", color = NikonLinkTheme.colors.dim, fontSize = 11.sp)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(5, 10, 20, 50).forEach { value ->
                PickChip("$value", value == count) { count = value }
            }
            PickChip("不限", count <= 0) { count = -1 }
        }
        Spacer(Modifier.height(18.dp))
        Text(
            "开始",
            color = Color(0xFF161200),
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(NikonYellow)
                .clickable { onStart(seconds, count) }
                .padding(vertical = 12.dp),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun PickChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        color = if (selected) Color(0xFF161200) else Paper,
        fontSize = 13.sp,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) NikonYellow else Ink)
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}


@Composable
private fun RemoteToolsSheet(repo: NikonLinkRepository, onDismiss: () -> Unit) {
    val s = repo.settings
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 40.dp),
    ) {
        Text("工具", color = Paper, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Text("默认全部关闭，打开后才会在画面上出现图标", color = NikonLinkTheme.colors.dim, fontSize = 11.sp)
        Spacer(Modifier.height(8.dp))
        QualityRow(s, repo)
        ToolRow(Icons.Rounded.Timelapse, "间隔拍摄", s.showInterval.collectAsStateWithLifecycle().value) {
            s.setShowInterval(it)
        }
        ToolRow(Icons.Rounded.GridOn, "网格线", s.showGrid.collectAsStateWithLifecycle().value) {
            s.setShowGrid(it)
        }
        ToolRow(Icons.Rounded.CenterFocusStrong, "峰值对焦", s.showPeaking.collectAsStateWithLifecycle().value) {
            s.setShowPeaking(it)
        }
        ToolRow(Icons.Rounded.WbSunny, "白平衡", s.showWb.collectAsStateWithLifecycle().value) {
            s.setShowWb(it)
        }
        ToolRow(Icons.Rounded.BurstMode, "驱动模式", s.showDrive.collectAsStateWithLifecycle().value) {
            s.setShowDrive(it)
        }
        ToolRow(Icons.Rounded.Timer, "延迟拍摄", s.showTimer.collectAsStateWithLifecycle().value) {
            s.setShowTimer(it)
        }
        Spacer(Modifier.height(20.dp))
    }
}


@Composable
private fun QualityRow(s: com.achooluv.nikonlink.data.SettingsStore, repo: NikonLinkRepository) {
    val auto by s.liveViewAuto.collectAsStateWithLifecycle()
    val manual by s.liveViewQuality.collectAsStateWithLifecycle()
    val effective by repo.previewLevel.collectAsStateWithLifecycle()
    val labels = listOf("流畅", "标准", "高画质")
    val current = (if (auto) effective else manual).coerceIn(0, labels.lastIndex)
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Rounded.HighQuality,
                contentDescription = null,
                tint = PaperDim,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("自动取景画质", color = Paper, fontSize = 14.sp)
                Text(
                    if (auto) {
                        "按网速与帧耗时自动升降档（当前：${labels[current]}）"
                    } else {
                        "已固定为手动档位"
                    },
                    color = NikonLinkTheme.colors.dim,
                    fontSize = 11.sp,
                )
            }
            androidx.compose.material3.Switch(
                checked = auto,
                onCheckedChange = { repo.setLiveViewAuto(it) },
                colors = androidx.compose.material3.SwitchDefaults.colors(
                    checkedThumbColor = Color(0xFF161200),
                    checkedTrackColor = NikonYellow,
                ),
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("画质", color = PaperDim, fontSize = 11.sp, modifier = Modifier.width(38.dp))
            labels.forEachIndexed { index, label ->
                val selected = current == index
                Text(
                    label,
                    color = if (selected) Color(0xFF161200) else PaperDim,
                    fontSize = 11.sp,
                    modifier = Modifier
                        .padding(start = 6.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (selected) NikonYellow else Ink)
                        .clickable {
                            // Picking a preset while auto is on fixes that preset and
                            // turns auto off, so the body does not fight the user.
                            s.setLiveViewQuality(index)
                            if (auto) repo.setLiveViewAuto(false) else repo.applyLiveViewQuality()
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }
        if (auto) {
            Spacer(Modifier.height(4.dp))
            Text("点任意档位会切回手动并固定该档", color = NikonLinkTheme.colors.dim, fontSize = 10.sp)
        }
    }
}

@Composable
private fun ToolRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = PaperDim, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(label, color = Paper, fontSize = 14.sp, modifier = Modifier.weight(1f))
        androidx.compose.material3.Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = androidx.compose.material3.SwitchDefaults.colors(
                checkedThumbColor = Color(0xFF161200),
                checkedTrackColor = NikonYellow,
            ),
        )
    }
}

/** Self-timer entry: timer icon when off, the chosen seconds otherwise. */
@Composable
private fun SelfTimerPill(
    seconds: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
) {
    Box(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .padding(horizontal = 4.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (seconds == 0) {
            Icon(
                Icons.Rounded.Timer,
                contentDescription = "延迟拍摄",
                tint = Color.White,
                modifier = Modifier.size(20.dp),
            )
        } else {
            Text(
                "${seconds}s",
                color = if (active) NikonYellow else Color.White,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun OsdCell(
    label: String,
    value: String,
    enabled: Boolean,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val alpha = if (enabled) 1f else 0.35f
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(label, color = Color(0x99FFFFFF).copy(alpha = alpha), fontSize = 9.sp)
        Text(
            value,
            color = Color.White.copy(alpha = alpha),
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            textAlign = TextAlign.Center,
        )
    }
}





/** Sobel edge highlight at low resolution, drawn over the preview for focus peaking. */
@Composable
private fun LiveViewport(
    repo: NikonLinkRepository,
    liveState: NikonLinkRepository.LiveViewState,
    gridLines: Boolean,
    peaking: Boolean,
    onFocus: (androidx.compose.ui.geometry.Offset, Int, Int) -> Unit,
) {
    val previewBytes by repo.preview.collectAsStateWithLifecycle()
    val shot by repo.lastShot.collectAsStateWithLifecycle()
    val useStill = previewBytes == null
    val frame by produceState<ImageBitmap?>(initialValue = null, shot, useStill) {
        value = if (!useStill) null else shot?.let { bytes ->
            withContext(Dispatchers.Default) { com.achooluv.nikonlink.util.BitmapDecoding.sampledBytes(bytes, 2800)?.asImageBitmap() }
        }
    }
    val liveFrame by produceState<ImageBitmap?>(initialValue = null, previewBytes) {
        value = previewBytes?.let { bytes ->
            withContext(Dispatchers.Default) { com.achooluv.nikonlink.util.BitmapDecoding.sampledBytes(bytes, 2400)?.asImageBitmap() }
        }
    }
    val peakingFrame by produceState<ImageBitmap?>(initialValue = null, liveFrame, peaking) {
        if (!peaking) {
            value = null
        } else {
            val now = System.currentTimeMillis()
            val src = liveFrame
            if (src != null && now - lastPeakingAt >= 120) {
                lastPeakingAt = now
                value = withContext(Dispatchers.Default) {
                    runCatching { renderPeaking(src.asAndroidBitmap())?.asImageBitmap() }.getOrNull()
                }
            }
        }
    }
    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            detectTapGestures { offset ->
                if (liveFrame != null) onFocus(offset, size.width, size.height)
            }
        },
    ) {
        val live = liveFrame
        val still = frame
        when {
            live != null -> Image(
                bitmap = live,
                contentDescription = "实时取景",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            still != null -> Image(
                bitmap = still,
                contentDescription = "拍摄的照片",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    Icons.Rounded.PhotoCamera,
                    contentDescription = null,
                    tint = PaperDim,
                    modifier = Modifier.size(40.dp),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    when (liveState) {
                        NikonLinkRepository.LiveViewState.Starting -> "正在获取取景画面"
                        NikonLinkRepository.LiveViewState.Failed -> "未收到取景画面"
                        else -> "等待取景"
                    },
                    color = Paper,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    if (liveState == NikonLinkRepository.LiveViewState.Failed) {
                        "可点右上角「机型支持」查看支持列表"
                    } else {
                        "相机数据会自动显示"
                    },
                    color = NikonLinkTheme.colors.dim,
                    fontSize = 11.sp,
                )
            }
        }
        if (gridLines) {
            androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                val stroke = 1.dp.toPx()
                val color = Color(0x66FFFFFF)
                for (i in 1..2) {
                    val x = size.width * i / 3f
                    val y = size.height * i / 3f
                    drawLine(color, androidx.compose.ui.geometry.Offset(x, 0f),
                        androidx.compose.ui.geometry.Offset(x, size.height), stroke)
                    drawLine(color, androidx.compose.ui.geometry.Offset(0f, y),
                        androidx.compose.ui.geometry.Offset(size.width, y), stroke)
                }
            }
        }
        val peakOverlay = peakingFrame
        if (peakOverlay != null) {
            Image(
                bitmap = peakOverlay,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = 0.8f,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private fun renderPeaking(source: android.graphics.Bitmap): android.graphics.Bitmap? {
    if (source.width <= 0 || source.height <= 0) return null
    val scale = 400f / source.width
    val w = (source.width * scale).toInt().coerceAtLeast(1)
    val h = (source.height * scale).toInt().coerceAtLeast(1)
    val small = if (w < source.width) android.graphics.Bitmap.createScaledBitmap(source, w, h, true) else source
    val pixels = IntArray(w * h)
    small.getPixels(pixels, 0, w, 0, 0, w, h)
    if (small !== source) small.recycle()
    val luma = IntArray(w * h)
    for (i in pixels.indices) {
        val c = pixels[i]
        luma[i] = (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
    }
    val out = IntArray(w * h)
    for (y in 1 until h - 1) {
        for (x in 1 until w - 1) {
            val i = y * w + x
            val gx = -luma[i - w - 1] - 2 * luma[i - 1] - luma[i + w - 1] +
                luma[i - w + 1] + 2 * luma[i + 1] + luma[i + w + 1]
            val gy = -luma[i - w - 1] - 2 * luma[i - w] - luma[i - w + 1] +
                luma[i + w - 1] + 2 * luma[i + w] + luma[i + w + 1]
            if (kotlin.math.abs(gx) + kotlin.math.abs(gy) > 85) out[i] = -0xC4D0
        }
    }
    val overlay = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
    overlay.setPixels(out, 0, w, 0, 0, w, h)
    return overlay
}

private var lastPeakingAt = 0L

/** Decodes a JPEG down to roughly [maxDim] px, so a 24 MP shot is never fully inflated. */


/** Ruler-style picker: drag the tick strip, release to write. */
@Composable
private fun RulerPicker(
    label: String,
    options: List<NikonLinkRepository.ParamOption>,
    currentRaw: Int,
    haptics: androidx.compose.ui.hapticfeedback.HapticFeedback,
    onCommit: (Int) -> Unit,
) {
    if (options.isEmpty()) return
    val initial = options.indexOfFirst { it.raw == currentRaw }.let { if (it < 0) 0 else it }
    var position by remember(label, options) { mutableFloatStateOf(initial.toFloat()) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val labelEvery = if (options.size <= 12) 1 else 5

    val centered = position.roundToInt().coerceIn(0, options.lastIndex)
    val density = androidx.compose.ui.platform.LocalDensity.current
    // Few options need wider spacing so every label stays readable.
    val stepDp = if (options.size <= 8) 56.dp else 22.dp
    val stepPx = with(density) { stepDp.toPx() }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, color = NikonLinkTheme.colors.dim, fontSize = 12.sp)
            Text(
                "完成",
                color = NikonYellow,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onCommit(options[centered].raw) }
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
        Text(
            options[centered].label,
            color = Paper,
            fontSize = 30.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(84.dp)
                .pointerInput(label, options) {
                    detectDragGestures(
                        onDragStart = { },
                        onDragEnd = {
                            val target = position.roundToInt().coerceIn(0, options.lastIndex)
                            scope.launch {
                                animate(position, target.toFloat(), animationSpec = tween(120)) { value, _ ->
                                    position = value
                                }
                            }
                        },
                        onDragCancel = { },
                    ) { change, dragAmount ->
                        change.consume()
                        position = (position - dragAmount.x / stepPx)
                            .coerceIn(0f, options.lastIndex.toFloat())
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                },
        ) {
            androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                val centerX = size.width / 2f
                val visible = (size.width / stepPx / 2f).toInt() + 2
                val base = position.roundToInt()
                val frac = position - base
                val textPaint = android.graphics.Paint().apply {
                    color = android.graphics.Color.WHITE
                    textSize = 9.sp.toPx()
                    isAntiAlias = true
                    textAlign = android.graphics.Paint.Align.CENTER
                    alpha = 160
                }
                for (offset in -visible..visible) {
                    val i = base + offset
                    if (i !in options.indices) continue
                    val x = centerX + (offset - frac) * stepPx
                    val major = i % labelEvery == 0
                    drawLine(
                        color = if (i == centered) NikonYellow else Color(0x66FFFFFF),
                        start = androidx.compose.ui.geometry.Offset(x, if (major) 18f else 30f),
                        end = androidx.compose.ui.geometry.Offset(x, size.height - 22f),
                        strokeWidth = if (major) 2f else 1.5f,
                    )
                    if (major) {
                        drawContext.canvas.nativeCanvas.drawText(
                            options[i].label, x, size.height - 4f, textPaint,
                        )
                    }
                }
                drawLine(
                    color = NikonYellow,
                    start = androidx.compose.ui.geometry.Offset(centerX, 0f),
                    end = androidx.compose.ui.geometry.Offset(centerX, size.height),
                    strokeWidth = 3f,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "拖动刻度选择，点右上角「完成」生效",
            color = NikonLinkTheme.colors.dim,
            fontSize = 11.sp,
        )
        Spacer(Modifier.height(20.dp))
    }
}

private val LIVE_VIEW_SUPPORTED = listOf(
    "Z9", "Z8", "Z7II", "Z7", "Z6III", "Z6II", "Z6",
    "Z5II", "Z5IIC", "Z50II", "Z30", "Zf", "ZR", "D6", "D780",
)

private val LIVE_VIEW_UNSUPPORTED = listOf("Z5", "Z50", "Zfc")

@Composable
private fun LiveViewModelsDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = InkRaised,
        titleContentColor = Paper,
        textContentColor = PaperDim,
        title = { Text("实时取景支持机型", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text("支持（尼康 NX Tether 官方列表）", color = Mint, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Text(LIVE_VIEW_SUPPORTED.joinToString(" · "), color = PaperDim, fontSize = 12.sp, lineHeight = 18.sp)
                Spacer(Modifier.height(12.dp))
                Text("不支持", color = Ember, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Text(LIVE_VIEW_UNSUPPORTED.joinToString(" · "), color = PaperDim, fontSize = 12.sp)
                Spacer(Modifier.height(12.dp))
                Text(
                    "未列出的机型多半可以连接与拍摄，但取景画面可能无法获取。",
                    color = NikonLinkTheme.colors.dim,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                )
            }
        },
        confirmButton = {
            Text("知道了", color = NikonYellow, modifier = Modifier.padding(8.dp).clickable { onDismiss() })
        },
    )
}
