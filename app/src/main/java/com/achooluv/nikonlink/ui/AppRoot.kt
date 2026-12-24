package com.achooluv.nikonlink.ui

import android.app.Activity
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.achooluv.nikonlink.ConnState
import com.achooluv.nikonlink.NikonLinkRepository
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Top-level destinations. Cloud is only present while Nikon Imaging Cloud is enabled. */
private enum class RootTab(val key: String, val label: String, val icon: ImageVector) {
    CONNECT("connect", "连接", Icons.Rounded.Link),
    BROWSE("browse", "浏览", Icons.Rounded.PhotoLibrary),
    REMOTE("remote", "遥控", Icons.Rounded.PhotoCamera),
    CLOUD("cloud", "云创", Icons.Rounded.Palette),
    SETTINGS("settings", "设置", Icons.Rounded.Settings),
}

@Composable
fun AppRoot(repo: NikonLinkRepository) {
    var tabKey by rememberSaveable { mutableStateOf(RootTab.CONNECT.key) }
    var settingsPageRequest by rememberSaveable { mutableStateOf<String?>(null) }
    val cloudEnabled by repo.settings.cloudEnabled.collectAsStateWithLifecycle()
    val tabs = remember(cloudEnabled) {
        RootTab.entries.filter { it != RootTab.CLOUD || cloudEnabled }
    }
    val activeTab = tabs.firstOrNull { it.key == tabKey } ?: RootTab.CONNECT

    var tryOnRecipe by remember { mutableStateOf<com.achooluv.nikonlink.cloud.CloudRecipe?>(null) }
    var filterImage by remember { mutableStateOf<android.net.Uri?>(null) }
    var lastFilterImage by remember { mutableStateOf<android.net.Uri?>(null) }
    var lastTryOn by remember { mutableStateOf<com.achooluv.nikonlink.cloud.CloudRecipe?>(null) }
    LaunchedEffect(filterImage) { if (filterImage != null) lastFilterImage = filterImage }
    LaunchedEffect(tryOnRecipe) { if (tryOnRecipe != null) lastTryOn = tryOnRecipe }
    val favoritesOnly by repo.settings.favoritesOnly.collectAsStateWithLifecycle()

    // Turning Nikon Imaging Cloud off hides its tab and every filter entry point
    // immediately, including an open filter/try-on overlay from before.
    LaunchedEffect(cloudEnabled, tabs) {
        if (!cloudEnabled) {
            filterImage = null
            tryOnRecipe = null
            if (tabKey == RootTab.CLOUD.key) tabKey = RootTab.CONNECT.key
        }
        if (tabs.none { it.key == tabKey }) tabKey = RootTab.CONNECT.key
    }

    // System Back from any secondary tab returns to the Connect tab first.
    BackHandler(enabled = activeTab != RootTab.CONNECT) { tabKey = RootTab.CONNECT.key }
    BackHandler(enabled = tryOnRecipe != null) { tryOnRecipe = null }
    BackHandler(enabled = filterImage != null) { filterImage = null }

    // Heartbeat interval is relaxed while the app is in the background.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> repo.setAppInForeground(true)
                Lifecycle.Event.ON_STOP -> repo.setAppInForeground(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        repo.setAppInForeground(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Keep the screen awake only while bytes are moving or the live viewfinder is
    // visible on its tab; both release the flag as soon as they end.
    val transferring by repo.progress.map { it.active }.distinctUntilChanged()
        .collectAsStateWithLifecycle(initialValue = false)
    val connected by repo.state.map { it is ConnState.Connected }.distinctUntilChanged()
        .collectAsStateWithLifecycle(initialValue = false)
    val activity = LocalContext.current as? Activity
    val keepAwake = transferring || (activeTab == RootTab.REMOTE && connected)
    val remoteFullScreen = activeTab == RootTab.REMOTE && connected
    LaunchedEffect(keepAwake) {
        val window = activity?.window ?: return@LaunchedEffect
        if (keepAwake) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    val tabStates = rememberSaveableStateHolder()
    Box(Modifier.fillMaxSize().background(Ink)) {
        Scaffold(
            containerColor = Ink,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                if (!remoteFullScreen) {
                    Column {
                        HorizontalDivider(thickness = 1.dp, color = InkLine)
                        NavigationBar(
                            containerColor = InkRaised,
                            tonalElevation = 0.dp,
                        ) {
                            tabs.forEach { tab ->
                                val selected = tab == activeTab
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { tabKey = tab.key },
                                    icon = { Icon(tab.icon, contentDescription = null) },
                                    label = {
                                        Text(
                                            tab.label,
                                            fontSize = 11.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                        )
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = Color(0xFF161200),
                                        selectedTextColor = NikonYellow,
                                        indicatorColor = NikonYellow,
                                        unselectedIconColor = PaperDim,
                                        unselectedTextColor = PaperDim,
                                    ),
                                )
                            }
                        }
                    }
                }
            },
        ) { inner ->
            Box(
                if (remoteFullScreen) {
                    Modifier.fillMaxSize()
                } else {
                    Modifier.fillMaxSize().padding(inner).statusBarsPadding()
                },
            ) {
                tabStates.SaveableStateProvider(activeTab.key) {
                    when (activeTab) {
                        RootTab.CONNECT -> ConnectScreen(
                            repo = repo,
                            onRemote = { tabKey = RootTab.REMOTE.key },
                            onOpenConnectionMethod = {
                                settingsPageRequest = SETTINGS_PAGE_USAGE
                                tabKey = RootTab.SETTINGS.key
                            },
                        )
                        RootTab.BROWSE -> BrowseScreen(repo, onFilterImage = { filterImage = it })
                        RootTab.REMOTE -> if (connected) {
                            RemoteCaptureScreen(repo = repo, onExit = { tabKey = RootTab.CONNECT.key })
                        } else {
                            RemoteEmptyState(onConnect = { tabKey = RootTab.CONNECT.key })
                        }
                        RootTab.CLOUD -> CloudScreen(onTry = { tryOnRecipe = it })
                        RootTab.SETTINGS -> SettingsScreen(
                            repo = repo,
                            initialPageKey = settingsPageRequest,
                            onInitialPageConsumed = { settingsPageRequest = null },
                        )
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = filterImage != null,
            enter = fadeIn(tween(220)) + slideInVertically(tween(260)) { height -> height / 14 },
            exit = fadeOut(tween(160)) + slideOutVertically(tween(200)) { height -> height / 14 },
        ) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } }) {
                lastFilterImage?.let { uri ->
                    FilterPreviewScreen(uri, favoritesOnly, onClose = { filterImage = null })
                }
            }
        }

        AnimatedVisibility(
            visible = tryOnRecipe != null,
            enter = fadeIn(tween(220)) + slideInVertically(tween(260)) { height -> height / 14 },
            exit = fadeOut(tween(160)) + slideOutVertically(tween(200)) { height -> height / 14 },
        ) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } }) {
                lastTryOn?.let { recipe -> TryOnScreen(recipe = recipe, onClose = { tryOnRecipe = null }) }
            }
        }
    }
}

/** Remote tab placeholder shown while no camera session is active. */
@Composable
private fun RemoteEmptyState(onConnect: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .size(76.dp)
                .clip(CircleShape)
                .background(InkRaised)
                .border(BorderStroke(1.dp, InkLine), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.PhotoCamera,
                contentDescription = null,
                tint = NikonYellow,
                modifier = Modifier.size(34.dp),
            )
        }
        Spacer(Modifier.height(20.dp))
        Text("连接相机后遥控拍摄", color = Paper, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            "连上相机后，这里会出现实时取景、点屏对焦、快门、间隔拍摄与拍摄参数。",
            color = PaperDim,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(22.dp))
        Button(
            onClick = onConnect,
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = NikonYellow,
                contentColor = Color(0xFF161200),
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("去连接相机", fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
    }
}
