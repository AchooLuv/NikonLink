package com.achooluv.nikonlink.ui

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.ui.graphics.graphicsLayer
import android.provider.MediaStore
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.achooluv.nikonlink.cloud.CloudCache
import com.achooluv.nikonlink.cloud.CloudCatalog
import com.achooluv.nikonlink.cloud.CloudRecipe
import com.achooluv.nikonlink.cloud.RecipeFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class CloudSort(val label: String) { DATE("最新"), AUTHOR("作者"), NAME("名称"), FAVORITE("收藏") }

/** Survives tab switches so covers, scroll and favourites do not flash. */
private object CloudUiCache {
    val covers = mutableStateMapOf<String, Bitmap>()
    var listState: androidx.compose.foundation.lazy.LazyListState? = null
    val favorites = mutableStateOf<List<String>>(emptyList())
}

@Composable
fun CloudScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var recipes by remember { mutableStateOf(CloudCache.recipes ?: emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(CloudSort.DATE) }
    var tryOn by remember { mutableStateOf<CloudRecipe?>(null) }
    val covers = CloudUiCache.covers
    val favorites by CloudUiCache.favorites
    var favoritesLoaded by remember { mutableStateOf(false) }
    if (!favoritesLoaded) {
        favoritesLoaded = true
        val prefs = context.getSharedPreferences("nikonlink.cloud", android.content.Context.MODE_PRIVATE)
        val stored = prefs.getString("favorite_order", "").orEmpty()
        val order = if (stored.isBlank()) {
            (prefs.getStringSet("favorites", emptySet()) ?: emptySet()).toList()
        } else stored.split(",").filter { it.isNotBlank() }
        CloudUiCache.favorites.value = order
    }
    fun toggleFavorite(id: String) {
        val current = CloudUiCache.favorites.value
        val updated = if (id in current) current - id else listOf(id) + current
        CloudUiCache.favorites.value = updated
        val prefs = context.getSharedPreferences("nikonlink.cloud", android.content.Context.MODE_PRIVATE)
        prefs.edit().putString("favorite_order", updated.joinToString(",")).apply()
    }

    LaunchedEffect(Unit) {
        if (recipes.isEmpty()) {
            CloudCatalog.loadCached(context)?.let { recipes = it }
        }
    }

    fun refresh() {
        if (loading) return
        loading = true
        error = null
        scope.launch {
            runCatching { CloudCatalog.refresh(context) }
                .onSuccess { recipes = it }
                .onFailure { error = it.message ?: "更新失败" }
            loading = false
        }
    }

    val visible = remember(recipes, query, sort, favorites) {
        val filtered = if (query.isBlank()) recipes else recipes.filter {
            it.name.contains(query, true) || it.author.contains(query, true)
        }
        when (sort) {
            CloudSort.DATE -> filtered.sortedByDescending { it.date }
            CloudSort.AUTHOR -> filtered.sortedBy { it.author.lowercase() }
            CloudSort.NAME -> filtered.sortedBy { it.name.lowercase() }
            CloudSort.FAVORITE -> filtered
                .filter { it.id in favorites }
                .sortedBy { favorites.indexOf(it.id) }
        }
    }

    Column(Modifier.fillMaxSize()) {
        // title + search + refresh in one row
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("云创", color = Paper, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.size(12.dp))
            Row(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(InkCard)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Search, null, tint = PaperDim, modifier = Modifier.size(15.dp))
                Spacer(Modifier.size(6.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) Text("搜索滤镜 / 作者", color = PaperDim, fontSize = 12.sp)
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = TextStyle(color = Paper, fontSize = 12.sp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            IconButton(onClick = { refresh() }, enabled = !loading) {
                if (loading) CircularProgressIndicator(Modifier.size(17.dp), strokeWidth = 2.dp, color = NikonYellow)
                else Icon(Icons.Rounded.Refresh, contentDescription = "刷新", tint = Paper)
            }
        }

        Text(
            if (loading) "正在获取滤镜目录…" else "${recipes.size} 个滤镜",
            color = NikonLinkTheme.colors.dim,
            fontSize = 11.sp,
            modifier = Modifier.padding(start = 20.dp, top = 2.dp),
        )

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CloudSort.entries.forEach { s ->
                val active = sort == s
                Box(
                    Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(if (active) NikonYellow else InkCard)
                        .clickable { sort = s }
                        .padding(horizontal = 11.dp, vertical = 5.dp),
                ) {
                    Text(s.label, color = if (active) Color(0xFF161200) else PaperDim, fontSize = 11.sp)
                }
            }
        }

        error?.let { Text(it, color = Ember, fontSize = 12.sp, modifier = Modifier.padding(20.dp)) }

        if (visible.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    when {
                        loading -> ""
                        recipes.isEmpty() -> "点右上角刷新，获取滤镜目录"
                        sort == CloudSort.FAVORITE && favorites.isEmpty() -> "还没有收藏，点右侧 ♡ 添加"
                        sort == CloudSort.FAVORITE -> "没有匹配的收藏"
                        else -> "没有匹配的滤镜"
                    },
                    color = PaperDim, fontSize = 13.sp,
                )
            }
        } else {
            val state = CloudUiCache.listState ?: androidx.compose.foundation.lazy.rememberLazyListState().also {
                CloudUiCache.listState = it
            }
            LaunchedEffect(sort, query) {
                if (visible.isNotEmpty()) state.scrollToItem(0)
            }
            LazyColumn(
                state = state,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 120.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(visible, key = { it.id }) { recipe ->
                    CloudRow(recipe, covers[recipe.id], favorite = recipe.id in favorites, onClick = { tryOn = recipe }, onFavorite = { toggleFavorite(recipe.id) })
                    LaunchedEffect(recipe.id) {
                        if (covers[recipe.id] == null) {
                            CloudCatalog.loadCover(context, recipe)?.let { covers[recipe.id] = it }
                        }
                    }
                }
            }
        }
    }

    tryOn?.let { recipe ->
        TryOnDialog(recipe = recipe, onDismiss = { tryOn = null })
    }
}

@Composable
private fun CloudRow(
    recipe: CloudRecipe,
    cover: Bitmap?,
    favorite: Boolean,
    onClick: () -> Unit,
    onFavorite: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(InkCard)
            .clickable(onClick = onClick)
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(58.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(InkRaised),
        ) {
            if (cover != null) {
                Image(
                    bitmap = cover.asImageBitmap(),
                    contentDescription = recipe.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Spacer(Modifier.size(10.dp))
        Column(Modifier.weight(1f)) {
            Text(recipe.name, color = Paper, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(3.dp))
            Text(
                "${recipe.author} · ${recipe.date}",
                color = PaperDim, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onFavorite) {
            Icon(
                if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                contentDescription = "收藏",
                tint = if (favorite) NikonYellow else PaperDim,
            )
        }
    }
}

@Composable
private fun DialogWindowEffect() {
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.LaunchedEffect(Unit) {
        val window = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window ?: return@LaunchedEffect
        window.setDimAmount(0f)
        window.setLayout(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
        )
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        androidx.core.view.WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = false
    }
}

@Composable
private fun TryOnDialog(recipe: CloudRecipe, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val permission = if (android.os.Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_IMAGES
    else android.Manifest.permission.READ_EXTERNAL_STORAGE
    var granted by remember {
        mutableStateOf(
            androidx.core.content.ContextCompat.checkSelfPermission(context, permission) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED,
        )
    }
    var photos by remember { mutableStateOf<List<android.net.Uri>>(emptyList()) }
    var params by remember { mutableStateOf(recipe.params) }
    var paramsReady by remember { mutableStateOf(params.isNotEmpty()) }
    val filtered = remember { mutableStateMapOf<String, Bitmap>() }
    val originals = remember { mutableStateMapOf<String, Bitmap>() }
    var showOriginal by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val pagerState = androidx.compose.foundation.pager.rememberPagerState(pageCount = { photos.size })

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) permissionLauncher.launch(permission) }
    LaunchedEffect(Unit) {
        if (!paramsReady) {
            params = runCatching { CloudCatalog.fetchParams(recipe.id) }.getOrDefault(emptyMap())
            if (params.isNotEmpty()) CloudCatalog.updateParams(context, recipe, params)
            paramsReady = true
        }
    }
    LaunchedEffect(granted) {
        if (!granted) return@LaunchedEffect
        photos = withContext(Dispatchers.IO) {
            val list = ArrayList<android.net.Uri>()
            val projection = arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.WIDTH,
                MediaStore.Images.Media.HEIGHT,
            )
            val sort = MediaStore.Images.Media.DATE_ADDED + " DESC"
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, projection, null, null, sort,
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val widthCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH)
                val heightCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)
                while (cursor.moveToNext() && list.size < 300) {
                    val w = cursor.getInt(widthCol)
                    val h = cursor.getInt(heightCol)
                    if (w < 500 || h < 500) continue
                    if (maxOf(w, h).toFloat() / minOf(w, h) > 2.0f) continue
                    list += android.content.ContentUris.withAppendedId(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cursor.getLong(idCol),
                    )
                }
            }
            list
        }
    }
    LaunchedEffect(pagerState.currentPage, photos, paramsReady) {
        if (photos.isEmpty() || !paramsReady) return@LaunchedEffect
        for (index in (pagerState.currentPage - 2)..(pagerState.currentPage + 2)) {
            if (index !in photos.indices) continue
            val key = photos[index].toString()
            if (filtered.containsKey(key)) continue
            val bitmap = RecipeFilter.decode(context, photos[index], 1440) ?: continue
            val result = withContext(Dispatchers.Default) { RecipeFilter.apply(bitmap, params) }
            originals[key] = bitmap
            filtered[key] = result
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        DialogWindowEffect()
        Column(Modifier.fillMaxSize().background(Ink)) {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(recipe.name, color = Paper, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (photos.isNotEmpty()) "${pagerState.currentPage + 1}/${photos.size} · ${recipe.author}" else recipe.author,
                        color = PaperDim, fontSize = 11.sp,
                    )
                }
                IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, null, tint = Paper) }
            }

            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                when {
                    !granted -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("需要访问相册才能试色", color = PaperDim, fontSize = 13.sp)
                        Spacer(Modifier.height(10.dp))
                        androidx.compose.material3.Button(
                            onClick = { permissionLauncher.launch(permission) },
                            shape = RoundedCornerShape(14.dp),
                            colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                                containerColor = NikonYellow, contentColor = Color(0xFF161200),
                            ),
                        ) { Text("允许访问") }
                    }
                    photos.isEmpty() -> CircularProgressIndicator(color = NikonYellow)
                    else -> androidx.compose.foundation.pager.HorizontalPager(
                        state = pagerState,
                        contentPadding = PaddingValues(horizontal = 26.dp),
                        pageSpacing = 12.dp,
                        modifier = Modifier.fillMaxSize(),
                    ) { page ->
                        val key = photos[page].toString()
                        val offset = ((pagerState.currentPage - page) + pagerState.currentPageOffsetFraction).let { kotlin.math.abs(it) }
                        androidx.compose.foundation.layout.BoxWithConstraints(
                            Modifier
                                .fillMaxSize()
                                .padding(vertical = 10.dp)
                                .graphicsLayer {
                                    val s = 1f - 0.05f * offset.coerceAtMost(1f)
                                    scaleX = s; scaleY = s
                                },
                        ) {
                            val shown = if (showOriginal && page == pagerState.currentPage) originals[key] else filtered[key]
                            if (shown != null) {
                                val aspect = shown.width.toFloat() / shown.height
                                var cardW = maxWidth
                                var cardH = cardW / aspect
                                if (cardH > maxHeight) { cardH = maxHeight; cardW = cardH * aspect }
                                Box(
                                    Modifier
                                        .align(Alignment.Center)
                                        .size(cardW, cardH)
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(InkCard),
                                ) {
                                    Image(
                                        bitmap = shown.asImageBitmap(),
                                        contentDescription = null,
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            } else {
                                CircularProgressIndicator(color = NikonYellow, modifier = Modifier.align(Alignment.Center))
                            }
                        }
                    }
                }
            }

            if (photos.isNotEmpty()) {
                Spacer(Modifier.height(40.dp))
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
                    androidx.compose.material3.Button(
                        onClick = {
                            val key = photos.getOrNull(pagerState.currentPage)?.toString() ?: return@Button
                            val bitmap = filtered[key] ?: return@Button
                            saving = true
                            scope.launch {
                                val name = "NikonLink_" + recipe.cameraName.ifBlank { recipe.id } + "_" + System.currentTimeMillis() + ".jpg"
                                val ok = RecipeFilter.saveToGallery(context, bitmap, name)
                                saving = false
                                Toast.makeText(context, if (ok) "已保存到相册" else "保存失败", Toast.LENGTH_LONG).show()
                            }
                        },
                        enabled = !saving,
                        modifier = Modifier.height(46.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                            containerColor = NikonYellow, contentColor = Color(0xFF161200),
                        ),
                    ) { Text(if (saving) "保存中…" else "保存 JPEG", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                }
                Text(
                    "左右滑动切换照片 · 仅显示手机相册图片，相机照片请先下载",
                    color = NikonLinkTheme.colors.dim, fontSize = 10.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                )
            }
        }
    }
}
