package com.achooluv.nikonlink.ui

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.achooluv.nikonlink.cloud.cloudErrorMessage
import kotlinx.coroutines.Dispatchers
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.provider.MediaStore

@Composable
fun TryOnScreen(recipe: CloudRecipe, onClose: () -> Unit) {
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
    var photosLoaded by remember { mutableStateOf(false) }
    var params by remember(recipe.id) { mutableStateOf(recipe.params) }
    var paramsReady by remember(recipe.id) { mutableStateOf(recipe.params.isNotEmpty()) }
    var paramsError by remember(recipe.id) { mutableStateOf<String?>(null) }
    val filtered = remember(recipe.id) { mutableStateMapOf<String, Bitmap>() }
    val originals = remember(recipe.id) { mutableStateMapOf<String, Bitmap>() }
    var showOriginal by remember(recipe.id) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val pagerState = rememberPagerState(pageCount = { photos.size })

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) permissionLauncher.launch(permission) }
    LaunchedEffect(recipe.id) {
        if (!paramsReady) {
            try {
                val fetched = CloudCatalog.fetchParams(recipe.id)
                if (fetched.isEmpty()) {
                    paramsError = "这个滤镜没有可用的参数"
                } else {
                    params = fetched
                    paramsReady = true
                    try {
                        CloudCatalog.updateParams(context, recipe, fetched)
                    } catch (e: Exception) {
                        Diagnostics.log("滤镜参数缓存写入失败：${e.message}")
                    }
                }
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (e: Exception) {
                paramsError = cloudErrorMessage(e)
            }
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
        photosLoaded = true
    }
    LaunchedEffect(recipe.id, pagerState.currentPage, photos, paramsReady, params) {
        if (photos.isEmpty() || !paramsReady) return@LaunchedEffect
        for (index in (pagerState.currentPage - 1)..(pagerState.currentPage + 1)) {
            if (index !in photos.indices) continue
            val key = photos[index].toString()
            if (filtered.containsKey(key)) continue
            coroutineContext.ensureActive()
            val bitmap = RecipeFilter.decode(context, photos[index], 1440) ?: continue
            coroutineContext.ensureActive()
            val result = withContext(Dispatchers.Default) { RecipeFilter.apply(bitmap, params) }
            originals[key] = bitmap
            filtered[key] = result
        }
        // Keep only the pages around the current one so bitmaps cannot pile up.
        val keep = ((pagerState.currentPage - 2)..(pagerState.currentPage + 2))
            .mapNotNull { photos.getOrNull(it)?.toString() }.toSet()
        filtered.keys.filter { it !in keep }.forEach { filtered.remove(it); originals.remove(it) }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Ink)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 0.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(recipe.displayName, color = Paper, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (photos.isNotEmpty()) "${pagerState.currentPage + 1}/${photos.size} · ${recipe.author}" else recipe.author,
                    color = PaperDim, fontSize = 11.sp,
                )
            }
            IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, null, tint = Paper) }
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
                paramsError != null -> Text(
                    paramsError!!, color = PaperDim, fontSize = 13.sp,
                    modifier = Modifier.padding(24.dp), textAlign = TextAlign.Center,
                )
                !photosLoaded -> CircularProgressIndicator(color = NikonYellow)
                photos.isEmpty() -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("相册里没有可用于试色的照片", color = Paper, fontSize = 13.sp)
                    Spacer(Modifier.height(6.dp))
                    Text("需要 500px 以上、宽高比不超过 2:1 的图片", color = PaperDim, fontSize = 11.sp)
                }
                else -> HorizontalPager(
                    state = pagerState,
                    contentPadding = PaddingValues(horizontal = 26.dp),
                    pageSpacing = 12.dp,
                    modifier = Modifier.fillMaxSize(),
                ) { page ->
                    val key = photos[page].toString()
                    BoxWithConstraints(
                        Modifier
                            .fillMaxSize()
                            .padding(top = 2.dp, bottom = 6.dp)
                            .graphicsLayer {
                                val offset = kotlin.math.abs(
                                    (pagerState.currentPage - page) + pagerState.currentPageOffsetFraction,
                                )
                                val s = 1f - 0.05f * offset.coerceAtMost(1f)
                                scaleX = s; scaleY = s
                            },
                    ) {
                        val shown = if (showOriginal && page == pagerState.currentPage) originals[key] else filtered[key]
                        if (shown != null) {
                            val imageBitmap = remember(shown) { shown.asImageBitmap() }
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
                                    bitmap = imageBitmap,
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
                        val uri = photos.getOrNull(pagerState.currentPage) ?: return@Button
                        val preview = filtered[uri.toString()]
                        if (preview == null) {
                            Toast.makeText(context, "预览还没准备好，请稍候", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        saving = true
                        scope.launch {
                            try {
                                val full = withContext(Dispatchers.IO) { RecipeFilter.decode(context, uri, 6000) } ?: preview
                                val output = withContext(Dispatchers.Default) { RecipeFilter.apply(full, params) }
                                val name = "NikonLink_" + recipe.cameraName.ifBlank { recipe.id } + "_" + System.currentTimeMillis() + ".jpg"
                                val ok = RecipeFilter.saveToGallery(context, output, name)
                                if (output !== preview) output.recycle()
                                if (full !== preview && full !== output) full.recycle()
                                Toast.makeText(context, if (ok) "已保存到相册" else "保存失败", Toast.LENGTH_LONG).show()
                            } finally {
                                saving = false
                            }
                        }
                    },
                    enabled = !saving && paramsReady && paramsError == null,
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
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
    }
}
