package com.achooluv.nikonlink.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.zIndex
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.achooluv.nikonlink.ConnState
import com.achooluv.nikonlink.NikonLinkRepository
import com.achooluv.nikonlink.camera.CameraFile
import com.achooluv.nikonlink.camera.FileKind
import com.achooluv.nikonlink.camera.formatBytes
import com.achooluv.nikonlink.camera.formatEta
import com.achooluv.nikonlink.camera.formatSpeed
import com.achooluv.nikonlink.data.TransferQuality

private enum class LibraryFilter(val label: String) {
    ALL("全部"),
    NEW("未下载"),
    PHOTO("照片"),
    VIDEO("视频"),
    RAW("RAW"),
    MARKED("相机标记"),
}

/**
 * Bounded bitmap cache for the grid. Evicted cells fall back to the repository's
 * byte cache and are decoded again on demand, so scrolling a 5000-shot card
 * cannot balloon into hundreds of megabytes of bitmaps.
 */
private object BrowseThumbCache {
    val store = ThumbStore()
}

private class ThumbStore(private val maxBytes: Long = 32L * 1024 * 1024) {
    /**
     * One snapshot state per handle: a freshly decoded bitmap only invalidates the
     * cell that owns it, instead of every visible cell (a single SnapshotStateMap
     * would invalidate all readers on each put).
     */
    private val states = HashMap<Int, MutableState<Bitmap?>>()
    private val order = LinkedHashMap<Int, Long>(32, 0.75f, true)
    private var used = 0L

    fun state(handle: Int): MutableState<Bitmap?> =
        states.getOrPut(handle) { mutableStateOf(null) }

    fun put(handle: Int, bitmap: Bitmap) {
        val size = bitmap.byteCount.toLong()
        used += size - (order[handle] ?: 0L)
        order[handle] = size
        state(handle).value = bitmap
        trim()
    }

    fun markEmpty(handle: Int) {
        states.remove(handle)?.value = null
        order.remove(handle)?.let { used -= it }
    }

    private fun trim() {
        val iterator = order.entries.iterator()
        while (used > maxBytes && order.size > 1 && iterator.hasNext()) {
            val oldest = iterator.next()
            used -= oldest.value
            states.remove(oldest.key)?.value = null
            iterator.remove()
        }
    }
}

@Immutable
private data class LibraryItem(
    val key: String,
    val files: List<CameraFile>,
    val primary: CameraFile,
    val badge: String,
) {
    val name: String get() = primary.name
    val size: Long get() = files.sumOf { it.size }
}

private fun buildItems(source: List<CameraFile>): List<LibraryItem> =
    source.groupBy { it.name.substringBeforeLast('.', it.name) }
        .map { (key, group) ->
            val jpg = group.firstOrNull { it.kind == FileKind.JPEG }
            val raw = group.firstOrNull { it.kind == FileKind.RAW }
            val movie = group.firstOrNull { it.kind == FileKind.MOVIE }
            when {
                movie != null -> LibraryItem(key, group, movie, "MOV")
                jpg != null && raw != null -> LibraryItem(key, group, jpg, "RAW+JPG")
                raw != null -> LibraryItem(key, group, raw, "RAW")
                else -> LibraryItem(key, group, group.first(), "JPG")
            }
        }
        .sortedByDescending { it.primary.handle }

@Composable
fun BrowseScreen(repo: NikonLinkRepository, onFilterImage: (android.net.Uri) -> Unit) {
    val state by repo.state.collectAsStateWithLifecycle()
    val files by repo.files.collectAsStateWithLifecycle()
    val busy by repo.libraryBusy.collectAsStateWithLifecycle()
    val hasMore by repo.hasMore.collectAsStateWithLifecycle()
    val importsRev by repo.importsVersion.collectAsStateWithLifecycle()
    val queue by repo.transferQueue.collectAsStateWithLifecycle()
    val queueBusy by repo.queueBusy.collectAsStateWithLifecycle()
    val queueSupported by repo.queueSupported.collectAsStateWithLifecycle()
    val deleting by repo.deleteState.map { it.active }.distinctUntilChanged()
        .collectAsStateWithLifecycle(initialValue = false)
    val transferHandles by repo.transferHandles.collectAsStateWithLifecycle()
    val transferQuality by repo.settings.transferQuality.collectAsStateWithLifecycle()
    val cloudEnabled by repo.settings.cloudEnabled.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    var filter by remember { mutableStateOf(LibraryFilter.ALL) }
    var selection by remember { mutableStateOf(setOf<String>()) }
    var pendingDelete by remember { mutableStateOf<List<CameraFile>?>(null) }
    val thumbs = BrowseThumbCache.store

    val connected = state is ConnState.Connected
    // Grouping is independent of download state; rebuilding it on every finished
    // file would re-group the whole page once per transfer.
    val items = remember(files) { buildItems(files) }
    val queueItems = remember(queue) { buildItems(queue) }
    val importedKeys = remember(items, importsRev, transferQuality) {
        items
            .filter { item -> item.files.all { repo.isImported(it) } }
            .map { it.key }
            .toSet()
    }
    val visible = remember(items, queueItems, filter, importedKeys, transferQuality) {
        val source = if (filter == LibraryFilter.MARKED) queueItems else items
        source.filter { item ->
            when (filter) {
                LibraryFilter.ALL, LibraryFilter.MARKED -> true
                LibraryFilter.NEW -> item.files.any { !repo.isImported(it) }
                LibraryFilter.PHOTO -> item.files.any { it.kind == FileKind.JPEG }
                LibraryFilter.VIDEO -> item.files.any { it.kind == FileKind.MOVIE }
                LibraryFilter.RAW -> item.files.any { it.kind == FileKind.RAW }
            }
        }
    }
    val selectedItems = remember(visible, selection) {
        visible.filter { it.key in selection }
    }

    LaunchedEffect(filter, connected) {
        selection = emptySet()
        if (connected && filter == LibraryFilter.MARKED) repo.refreshTransferQueue()
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("浏览", color = Paper, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(3.dp))
                Text(
                    when {
                        !connected -> "相机未连接"
                        busy && files.isEmpty() -> "正在读取存储卡…"
                        filter == LibraryFilter.MARKED ->
                            if (queueSupported) "相机上标记了 ${queue.size} 个 · 按相机 i 键可标记" else "这台相机不支持标记队列"
                        filter == LibraryFilter.NEW -> "${visible.size} 个未下载 · 可全选后一键下载"
                        else -> "${visible.size} 个文件 · 预览使用相机 JPEG 缩略图"
                    },
                    color = NikonLinkTheme.colors.dim,
                    fontSize = 12.sp,
                )
            }
            if (connected && visible.isNotEmpty()) {
                TextButton(onClick = { selection = visible.map { it.key }.toSet() }) {
                    Text("全选", color = PaperDim, fontSize = 12.sp)
                }
            }
            IconButton(
                onClick = {
                    if (filter == LibraryFilter.MARKED) repo.refreshTransferQueue() else repo.refreshLibrary()
                },
                enabled = connected && !busy && !queueBusy,
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = NikonYellow,
                    )
                } else {
                    Icon(
                        Icons.Rounded.Refresh,
                        contentDescription = "刷新",
                        tint = if (connected) Paper else PaperDim,
                    )
                }
            }
        }

        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 8.dp)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LibraryFilter.entries.forEach { f ->
                FilterChip(
                    selected = filter == f,
                    onClick = { filter = f },
                    label = { Text(f.label, fontSize = 11.sp) },
                    modifier = Modifier.height(30.dp),
                    shape = RoundedCornerShape(9.dp),
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = NikonLinkTheme.colors.card,
                        labelColor = PaperDim,
                        selectedContainerColor = NikonYellow,
                        selectedLabelColor = Color(0xFF161200),
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = filter == f,
                        borderColor = NikonLinkTheme.colors.line,
                        selectedBorderColor = NikonYellow,
                    ),
                )
            }
        }

        Box(Modifier.weight(1f)) {
            if (!connected) {
                EmptyState("先连接相机", "连接成功后，这里会显示存储卡里的照片、视频与 RAW。")
            } else if (visible.isEmpty() && busy) {
                SkeletonGrid()
            } else if (visible.isEmpty() && !busy) {
                if (filter == LibraryFilter.MARKED) {
                    EmptyState(
                        if (queueSupported) "相机上没有标记" else "这台相机不支持标记队列",
                        if (queueSupported) {
                            "在相机上按 i 键（或回放菜单）选择「发送到智能设备」，再回来点右上角刷新。"
                        } else {
                            "改用「全部」手动挑选，或在设置里打开自动拉取。"
                        },
                    )
                } else {
                    EmptyState("没有可下载的文件", "换个筛选条件，或在相机上拍一张再刷新。")
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 130.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(visible, key = { it.key }) { item ->
                        ThumbCell(
                            item = item,
                            store = thumbs,
                            selected = item.key in selection,
                            imported = item.key in importedKeys,
                            downloading = item.files.any { it.handle in transferHandles },
                            load = {
                                repo.thumbnail(item.primary.handle)
                                    ?: if (item.primary.kind == FileKind.MOVIE && repo.isImported(item.primary)) {
                                        repo.videoPoster(item.primary.name)
                                    } else null
                            },
                            enabled = !busy && !deleting,
                            onClick = {
                                selection = if (item.key in selection) {
                                    selection - item.key
                                } else {
                                    selection + item.key
                                }
                            },
                            // With Nikon Imaging Cloud disabled only videos keep their
                            // corner button; the photo palette entry is hidden too.
                            onPlay = if (item.key in importedKeys && !busy &&
                                (cloudEnabled || item.primary.kind == FileKind.MOVIE)
                            ) {
                                {
                                    if (item.primary.kind == FileKind.MOVIE) {
                                        scope.launch {
                                            if (!repo.openMedia(item.primary)) {
                                                android.widget.Toast.makeText(
                                                    context,
                                                    "找不到本地文件，请先下载",
                                                    android.widget.Toast.LENGTH_SHORT,
                                                ).show()
                                            }
                                        }
                                    } else {
                                        // A RAW-only shot downloaded as a compressed JPG has no
                                        // JPEG sibling on the card, so fall back to its own
                                        // local share copy (DSC_0001.NEF → DSC_0001.JPG).
                                        val target = item.files.firstOrNull { it.kind == FileKind.JPEG }
                                            ?: item.primary
                                        scope.launch {
                                            val uri = repo.imageUriFor(target)
                                            if (uri == null) {
                                                android.widget.Toast.makeText(
                                                    context,
                                                    "这条没有本地 JPG，无法套用滤镜",
                                                    android.widget.Toast.LENGTH_SHORT,
                                                ).show()
                                            } else onFilterImage(uri)
                                        }
                                    }
                                }
                            } else null,
                        )
                    }

                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 12.dp),
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            if (hasMore) {
                                TextButton(onClick = { repo.loadMore() }, enabled = !busy) {
                                    Text(if (busy) "加载中…" else "加载更多", color = NikonYellow, fontSize = 13.sp)
                                }
                            } else if (visible.isNotEmpty()) {
                                Text("已经是全部文件", color = PaperDim, fontSize = 11.sp)
                            }
                        }
                    }
                }
            }

            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .zIndex(2f)
                    .padding(bottom = if (selection.isNotEmpty()) 92.dp else 8.dp),
            ) {
                TransferStatusArea(repo)
                DeleteStatusHost(repo)
            }

            if (selection.isNotEmpty()) {
                SelectionBar(
                    modifier = Modifier.align(Alignment.BottomCenter),
                    count = selection.size,
                    bytes = selectedItems.sumOf { it.size },
                    quality = transferQuality,
                    onQuality = { repo.settings.setTransferQuality(it) },
                    onClear = { selection = emptySet() },
                    enabled = !busy && !deleting,
                    onDownload = {
                        repo.download(selectedItems.flatMap { it.files })
                        selection = emptySet()
                    },
                    onDelete = {
                        pendingDelete = selectedItems.flatMap { it.files }
                    },
                )
            }


            pendingDelete?.let { files ->
                AlertDialog(
                    onDismissRequest = { pendingDelete = null },
                    containerColor = InkRaised,
                    title = {
                        Text(
                            "从相机删除 ${files.size} 个文件？",
                            color = Paper, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                        )
                    },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            files.take(8).chunked(2).forEach { pair ->
                                Row(Modifier.fillMaxWidth()) {
                                    pair.forEach { file ->
                                        Text(
                                            file.name,
                                            color = PaperDim, fontSize = 12.sp,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                                }
                            }
                            if (files.size > 8) {
                                Text("等 ${files.size} 个文件", color = PaperDim, fontSize = 11.sp)
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            repo.deleteFromCamera(files, repo.settings.deleteLocalCopies.value)
                            selection = emptySet()
                            pendingDelete = null
                        }) {
                            Text("删除", color = Ember, fontWeight = FontWeight.Bold)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { pendingDelete = null }) {
                            Text("取消", color = PaperDim)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun SkeletonGrid() {
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 130.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        userScrollEnabled = false,
    ) {
        items(9) {
            Column {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(InkCard),
                )
                Spacer(Modifier.height(6.dp))
                Box(
                    Modifier
                        .fillMaxWidth(0.6f)
                        .height(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(InkCard),
                )
            }
        }
    }
}

@Composable
private fun ThumbCell(
    item: LibraryItem,
    store: ThumbStore,
    selected: Boolean,
    imported: Boolean,
    downloading: Boolean = false,
    load: suspend () -> ByteArray?,
    enabled: Boolean = true,
    onClick: () -> Unit,
    onPlay: (() -> Unit)? = null,
) {
    val bitmap = store.state(item.primary.handle).value

    // Re-runs when the entry was never attempted (null + no record) or when it was
    // evicted from the bounded cache; failures are recorded so they do not loop.
    LaunchedEffect(item.primary.handle, bitmap == null) {
        if (bitmap == null) {
            val bytes = load()
            val decoded = bytes?.let {
                // JPEG decoding is CPU-bound; keep it off the UI dispatcher so
                // scrolling/refreshing a large grid does not freeze the page.
                withContext(Dispatchers.Default) {
                    com.achooluv.nikonlink.util.BitmapDecoding.sampledBytes(
                        it, 360, android.graphics.Bitmap.Config.RGB_565,
                    )
                }
            }
            if (decoded != null) store.put(item.primary.handle, decoded) else store.markEmpty(item.primary.handle)
        }
    }

    Box(
        Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(12.dp))
            .background(InkCard)
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) NikonYellow else NikonLinkTheme.colors.line,
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = item.name,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    item.primary.extension.ifBlank { "IMG" },
                    color = PaperDim,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Badge(item.badge, filled = selected)
            if (imported) {
                Box(
                    Modifier
                        .size(18.dp)
                        .background(Color(0xCC0B0B0C), CircleShape)
                        .border(1.dp, Mint.copy(alpha = 0.6f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.Check,
                        contentDescription = "已下载",
                        tint = Mint,
                        modifier = Modifier.size(11.dp),
                    )
                }
            } else if (downloading) {
                Box(
                    Modifier
                        .size(18.dp)
                        .background(Color(0xCC0B0B0C), CircleShape)
                        .border(1.dp, NikonYellow.copy(alpha = 0.7f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(11.dp),
                        strokeWidth = 1.5.dp,
                        color = NikonYellow,
                    )
                }
            }
        }

        Column(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .background(Color(0xB3000000))
                .padding(start = 7.dp, end = 6.dp, top = 6.dp, bottom = 3.dp),
        ) {
            Text(
                item.name,
                color = Paper,
                fontSize = 9.sp,
                lineHeight = 9.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(formatBytes(item.size), color = PaperDim, fontSize = 8.5.sp, lineHeight = 8.5.sp)
            }
        }

        if (onPlay != null) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 8.dp, bottom = 8.dp)
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(Color(0x33FFFFFF))
                    .clickable { onPlay() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (item.primary.kind == FileKind.MOVIE) Icons.Rounded.PlayArrow else Icons.Rounded.Palette,
                    contentDescription = if (item.primary.kind == FileKind.MOVIE) "播放视频" else "套用滤镜",
                    tint = NikonYellow,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
    }
}

@Composable
private fun SelectionBar(
    modifier: Modifier = Modifier,
    count: Int,
    bytes: Long,
    quality: TransferQuality,
    onQuality: (TransferQuality) -> Unit,
    onClear: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    enabled: Boolean = true,
) {
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
        shape = RoundedCornerShape(20.dp),
        color = InkRaised,
        border = androidx.compose.foundation.BorderStroke(1.dp, NikonLinkTheme.colors.line),
        shadowElevation = 12.dp,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("已选 $count 项", color = Paper, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text("共 ${formatBytes(bytes)}", color = PaperDim, fontSize = 11.sp)
                }
                TextButton(onClick = onClear, enabled = enabled) { Text("清空", color = PaperDim, fontSize = 12.sp) }
                TextButton(onClick = onDelete, enabled = enabled) {
                    Icon(Icons.Rounded.Delete, null, modifier = Modifier.size(16.dp), tint = Ember)
                    Spacer(Modifier.size(4.dp))
                    Text("删除", color = Ember, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = onDownload,
                    enabled = enabled,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NikonYellow,
                        contentColor = Color(0xFF161200),
                    ),
                ) {
                    Icon(Icons.Rounded.Download, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("下载", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("保存为", color = PaperDim, fontSize = 11.sp)
                Spacer(Modifier.size(8.dp))
                QualityPill(
                    label = "原图",
                    selected = quality == TransferQuality.ORIGINAL,
                    onClick = { onQuality(TransferQuality.ORIGINAL) },
                )
                Spacer(Modifier.size(6.dp))
                QualityPill(
                    label = "压缩 JPG · 约 2MP",
                    selected = quality == TransferQuality.COMPRESSED,
                    onClick = { onQuality(TransferQuality.COMPRESSED) },
                )
                if (quality == TransferQuality.COMPRESSED) {
                    Spacer(Modifier.size(8.dp))
                    Text("视频仍原文件", color = PaperDim, fontSize = 10.sp, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun QualityPill(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .height(28.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) NikonYellow else Ink)
            .border(
                width = 1.dp,
                color = if (selected) NikonYellow else NikonLinkTheme.colors.line,
                shape = RoundedCornerShape(9.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (selected) Color(0xFF161200) else PaperDim,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
        )
    }
}

@Composable
private fun DeleteStatusHost(repo: NikonLinkRepository) {
    val state by repo.deleteState.collectAsStateWithLifecycle()
    DeleteStatusArea(state) { repo.clearDeleteState() }
}

@Composable
private fun DeleteStatusArea(
    state: NikonLinkRepository.DeleteState,
    onClose: () -> Unit,
) {
    if (!state.active && state.message == null) return
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .background(InkCard, RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (state.active) "正在删除" else "删除完成",
                color = Paper, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            Text(
                if (state.total > 0) "${state.done}/${state.total}" else "",
                color = PaperDim, fontSize = 11.sp,
            )
            if (!state.active) {
                TextButton(onClick = onClose) { Text("关闭", color = PaperDim, fontSize = 12.sp) }
            }
        }
        if (state.active && state.currentName.isNotBlank()) {
            Text(state.currentName, color = PaperDim, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(6.dp))
        if (state.active) {
            ThinProgress(if (state.total > 0) state.done.toFloat() / state.total else 0f)
        } else {
            Text(
                state.message.orEmpty(),
                color = if (state.failed > 0) Ember else Mint,
                fontSize = 12.sp,
            )
        }
    }
}

@Composable
private fun TransferStatusArea(repo: NikonLinkRepository) {
    val progress by repo.progress.collectAsStateWithLifecycle()
    val failed by repo.failedFiles.collectAsStateWithLifecycle()
    val lastUri by repo.lastUri.collectAsStateWithLifecycle()

    if (progress.active) {
        DownloadBanner(
            name = progress.fileName,
            fraction = progress.totalFraction,
            speed = progress.speed,
            eta = formatEta(progress.totalSize - progress.totalBytes, progress.speed),
            index = progress.index,
            count = progress.count,
            onCancel = { repo.cancelDownloads() },
        )
    } else if (progress.message != null && (progress.doneCount > 0 || failed.isNotEmpty())) {
        TransferResultBar(
            message = progress.message ?: "",
            done = progress.doneCount,
            total = progress.doneCount + progress.failedCount,
            failed = failed.size,
            galleryUri = lastUri,
            onRetry = { repo.retryFailed() },
            onDismiss = { repo.clearTransferResult() },
        )
    }
}

@Composable
private fun DownloadBanner(
    name: String,
    fraction: Float,
    speed: Long,
    eta: String,
    index: Int,
    count: Int,
    onCancel: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .background(InkCard, RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "正在下载",
                color = Paper, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            Text("$index / $count", color = PaperDim, fontSize = 11.sp)
            TextButton(onClick = onCancel) { Text("取消", color = PaperDim, fontSize = 12.sp) }
        }
        if (name.isNotBlank()) {
            Text(name, color = PaperDim, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(6.dp))
        ThinProgress(fraction)
        Spacer(Modifier.height(4.dp))
        Text(
            buildString {
                append("${(fraction * 100).toInt()}% · ${formatSpeed(speed)}")
                if (eta.isNotBlank()) append(" · 剩余 $eta")
            },
            color = NikonLinkTheme.colors.dim,
            fontSize = 10.5.sp,
        )
    }
}

@Composable
private fun TransferResultBar(
    message: String,
    done: Int,
    total: Int,
    failed: Int,
    galleryUri: String?,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .background(InkCard, RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "下载完成",
                color = Paper, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            if (total > 0) Text("$done/$total", color = PaperDim, fontSize = 11.sp)
            TextButton(onClick = onDismiss) { Text("关闭", color = PaperDim, fontSize = 12.sp) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                message,
                color = if (failed > 0) Ember else Mint,
                fontSize = 12.sp,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (galleryUri != null) {
                TextButton(
                    onClick = {
                        runCatching {
                            context.startActivity(
                                android.content.Intent(
                                    android.content.Intent.ACTION_VIEW,
                                    android.net.Uri.parse(galleryUri),
                                ),
                            )
                        }
                    },
                ) {
                    Text("打开相册", color = NikonYellow, fontSize = 12.sp)
                }
            }
            if (failed > 0) {
                TextButton(onClick = onRetry) {
                    Text("重试失败项", color = Mint, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun EmptyState(title: String, body: String) {
    Column(
        Modifier.fillMaxSize().padding(40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, color = Paper, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Text(body, color = PaperDim, fontSize = 12.sp, lineHeight = 18.sp)
    }
}


