package com.achooluv.nikonlink.ui

import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.width
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.zIndex
import kotlin.math.abs
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.achooluv.nikonlink.Diagnostics
import com.achooluv.nikonlink.cloud.CloudCatalog
import com.achooluv.nikonlink.cloud.CloudRecipe
import com.achooluv.nikonlink.cloud.RecipeFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Full-screen filter preview for one already-downloaded photo. */
@Composable
fun FilterPreviewScreen(
    imageUri: android.net.Uri,
    favoritesOnly: Boolean,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var catalog by remember { mutableStateOf<List<CloudRecipe>?>(null) }
    var source by remember { mutableStateOf<Bitmap?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var showOriginal by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var filterError by remember { mutableStateOf<String?>(null) }
    val rendered = remember { mutableStateMapOf<String, Bitmap>() }
    val paramsCache = remember { mutableStateMapOf<String, Map<String, String>>() }

    LaunchedEffect(Unit) {
        val all = CloudCatalog.loadCached(context).orEmpty()
        catalog = if (favoritesOnly) {
            val prefs = context.getSharedPreferences("nikonlink.cloud", android.content.Context.MODE_PRIVATE)
            val order = prefs.getString("favorite_order", "").orEmpty().split(",").filter { it.isNotBlank() }
            order.mapNotNull { id -> all.firstOrNull { it.id == id } }
        } else {
            all.sortedByDescending { it.date }
        }
        source = RecipeFilter.decode(context, imageUri, 1800)
        if (source == null) {
            loadError = "图片读取失败，可能已被移动或删除"
        } else if (catalog.isNullOrEmpty()) {
            loadError = if (favoritesOnly) "还没有收藏滤镜，去云创页收藏后再来" else "请先在云创页刷新滤镜"
        }
    }

    val filters = catalog.orEmpty()
    var index by remember { mutableStateOf(0) }
    val current = filters.getOrNull(index)

    suspend fun paramsFor(recipe: CloudRecipe): Map<String, String> {
        if (recipe.params.isNotEmpty()) return recipe.params
        paramsCache[recipe.id]?.let { return it }
        val fetched = CloudCatalog.fetchParams(recipe.id)
        if (fetched.isNotEmpty()) {
            paramsCache[recipe.id] = fetched
            try {
                CloudCatalog.updateParams(context, recipe, fetched)
            } catch (e: Exception) {
                Diagnostics.log("滤镜参数缓存写入失败：${e.message}")
            }
        }
        return fetched
    }

    LaunchedEffect(index, filters, source) {
        val src = source ?: return@LaunchedEffect
        if (filters.isEmpty()) return@LaunchedEffect
        filterError = null
        val order = listOf(index, index - 1, index + 1, index - 2, index + 2)
            .filter { it in filters.indices }
        for (i in order) {
            val recipe = filters[i]
            if (rendered.containsKey(recipe.id)) continue
            val params = try {
                paramsFor(recipe)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                if (i == index) filterError = "滤镜参数加载失败，请检查网络后重试"
                continue
            }
            if (params.isEmpty()) {
                if (i == index) filterError = "这个滤镜没有可用的参数"
                continue
            }
            rendered[recipe.id] = withContext(Dispatchers.Default) { RecipeFilter.apply(src, params) }
        }
        val keep = ((index - 4)..(index + 4)).mapNotNull { filters.getOrNull(it)?.id }.toSet()
        rendered.keys.filter { it !in keep }.forEach { rendered.remove(it) }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Ink)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                AnimatedContent(
                    targetState = current,
                    transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                    label = "filterTitle",
                ) { recipe ->
                    Text(
                        recipe?.name ?: if (favoritesOnly) "仅收藏滤镜" else "选择滤镜",
                        color = Paper,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    if (filters.isNotEmpty()) "${index + 1}/${filters.size} · ${current?.author.orEmpty()}"
                    else "上下滑动切换滤镜",
                    color = PaperDim,
                    fontSize = 11.sp,
                )
            }
            IconButton(onClick = onClose) {
                Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = Paper)
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            when {
                loadError != null -> Text(
                    loadError!!, color = PaperDim, fontSize = 13.sp,
                    modifier = Modifier.padding(24.dp), textAlign = TextAlign.Center,
                )
                source == null -> CircularProgressIndicator(color = NikonYellow)
                filters.isEmpty() -> Text(
                    if (favoritesOnly) "还没有收藏滤镜，去云创页收藏后再来" else "请先在云创页刷新滤镜",
                    color = PaperDim, fontSize = 13.sp, modifier = Modifier.padding(24.dp), textAlign = TextAlign.Center,
                )
                else -> androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
                    val src = source ?: return@BoxWithConstraints
                    if (filterError != null) {
                        Text(
                            filterError!!,
                            color = PaperDim,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(24.dp),
                            textAlign = TextAlign.Center,
                        )
                        return@BoxWithConstraints
                    }
                    val srcAspect = src.width.toFloat() / src.height.toFloat()
                    val cardAspect = srcAspect.coerceIn(1.2f, 1.9f)
                    val gap = 10.dp
                    val miniScale = 0.64f
                    val fitHeight = ((maxHeight / 2 - gap - 8.dp) / 1.14f).coerceAtLeast(160.dp)
                    val mainH = ((maxWidth - 36.dp) / cardAspect).coerceAtMost(fitHeight)
                    val mainW = mainH * cardAspect
                    val slot = mainH / 2 + gap + (mainH * miniScale) / 2
                    val offset = remember { Animatable(0f) }
                    fun settle() {
                        scope.launch {
                            val target = when {
                                offset.value > 0.18f -> 1f
                                offset.value < -0.18f -> -1f
                                else -> 0f
                            }
                            offset.animateTo(target, tween(220))
                            if (target != 0f) {
                                index = (index + target.toInt()).coerceIn(0, filters.lastIndex)
                                offset.snapTo(0f)
                            }
                        }
                    }
                    Box(
                        Modifier
                            .fillMaxSize()
                            .clipToBounds()
                            .pointerInput(filters.size, slot) {
                                detectVerticalDragGestures(
                                    onDragEnd = { settle() },
                                    onVerticalDrag = { _, dy ->
                                        scope.launch {
                                            offset.snapTo((offset.value - dy / slot.toPx()).coerceIn(-1f, 1f))
                                        }
                                    },
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        for (i in (index - 2)..(index + 2)) {
                            if (i !in filters.indices) continue
                            val recipe = filters[i]
                            val bitmap = rendered[recipe.id] ?: src
                            val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
                            val posBase = (i - index).toFloat()
                            val isCurrent = i == index
                            Box(
                                Modifier
                                    .size(mainW, mainH)
                                    .zIndex(2f - abs(posBase))
                                    .graphicsLayer {
                                        val pos = posBase - offset.value
                                        val dist = abs(pos).coerceAtMost(1f)
                                        val scale = 1f - (1f - miniScale) * dist
                                        translationY = pos * slot.toPx()
                                        scaleX = scale
                                        scaleY = scale
                                        alpha = if (abs(pos) > 1.7f) 0f else 1f
                                    }
                                    .clip(RoundedCornerShape(18.dp)),
                            ) {
                                Image(
                                    bitmap = if (showOriginal) src.asImageBitmap() else imageBitmap,
                                    contentDescription = recipe.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                if (!isCurrent) {
                                    Text(
                                        recipe.name,
                                        color = Paper,
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .fillMaxWidth()
                                            .background(Color(0x99000000))
                                            .padding(horizontal = 10.dp, vertical = 4.dp)
                                            .graphicsLayer {
                                                val pos = posBase - offset.value
                                                val dist = abs(pos).coerceAtMost(1f)
                                                val scale = 1f - (1f - miniScale) * dist
                                                alpha = ((0.82f - scale) / (0.82f - miniScale)).coerceIn(0f, 1f)
                                            },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (filters.isNotEmpty() && source != null && loadError == null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.weight(1f).height(46.dp).clip(RoundedCornerShape(14.dp)).background(InkCard)
                        .pointerInput(Unit) {
                            detectTapGestures(onPress = {
                                showOriginal = true
                                tryAwaitRelease()
                                showOriginal = false
                            })
                        },
                    contentAlignment = Alignment.Center,
                ) { Text("按住对比原图", color = PaperDim, fontSize = 12.sp) }
                Button(
                    onClick = {
                        val recipe = filters.getOrNull(index) ?: return@Button
                        val bitmap = rendered[recipe.id] ?: source ?: return@Button
                        saving = true
                        scope.launch {
                            try {
                                // Native resolution: the row-wise filter no longer needs a
                                // second full-image buffer, so 5568 px stays within heap.
                                val full = withContext(Dispatchers.IO) { RecipeFilter.decode(context, imageUri, 6000) } ?: bitmap
                                val params = try {
                                    paramsFor(recipe)
                                } catch (cancel: CancellationException) {
                                    throw cancel
                                } catch (e: Exception) {
                                    Toast.makeText(context, "滤镜参数加载失败，未保存", Toast.LENGTH_LONG).show()
                                    return@launch
                                }
                                if (params.isEmpty()) {
                                    Toast.makeText(context, "滤镜没有可用参数，未保存", Toast.LENGTH_LONG).show()
                                    return@launch
                                }
                                val output = withContext(Dispatchers.Default) { RecipeFilter.apply(full, params) }
                                val name = "NikonLink_" + (recipe.cameraName.ifBlank { recipe.id }) + "_" + System.currentTimeMillis() + ".jpg"
                                val ok = RecipeFilter.saveToGallery(context, output, name)
                                if (output !== bitmap) output.recycle()
                                if (full !== bitmap && full !== output) full.recycle()
                                Toast.makeText(context, if (ok) "已保存到相册" else "保存失败", Toast.LENGTH_LONG).show()
                            } finally {
                                saving = false
                            }
                        }
                    },
                    enabled = !saving && filterError == null,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = NikonYellow, contentColor = Color(0xFF161200)),
                ) { Text(if (saving) "保存中…" else "保存 JPEG", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
            }
            Text(
                "上下滑动切换滤镜 · 仅已下载至手机的图片",
                color = NikonLinkTheme.colors.dim, fontSize = 10.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
    }
}
