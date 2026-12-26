package com.achooluv.nikonlink.ui

import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.achooluv.nikonlink.cloud.CloudCache
import com.achooluv.nikonlink.cloud.CloudCatalog
import com.achooluv.nikonlink.cloud.CloudRecipe
import com.achooluv.nikonlink.cloud.cloudErrorMessage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class CloudSort(val label: String) { DATE("最新"), AUTHOR("作者"), NAME("名称"), FAVORITE("收藏") }

/** Survives tab switches so covers, scroll and favourites do not flash. */
internal object CloudUiCache {
    val covers = mutableStateMapOf<String, Bitmap>()
    val favorites = mutableStateOf<List<String>>(emptyList())

    fun toggleFavorite(context: android.content.Context, id: String) {
        val current = favorites.value
        val updated = if (id in current) current - id else listOf(id) + current
        favorites.value = updated
        CloudCatalog.saveFavoriteOrder(context, updated)
    }
}


@Composable
fun CloudScreen(onTry: (CloudRecipe) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var recipes by remember { mutableStateOf(CloudCache.recipes ?: emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var prefetching by remember { mutableStateOf(false) }
    var prefetchProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(CloudSort.DATE) }
    val covers = CloudUiCache.covers
    val favorites by CloudUiCache.favorites
    LaunchedEffect(Unit) {
        CloudUiCache.favorites.value = CloudCatalog.loadFavoriteOrder(context)
    }
    fun toggleFavorite(id: String) {
        CloudUiCache.toggleFavorite(context, id)
    }

    fun prefetchMissing() {
        if (prefetching) return
        val missing = recipes.count { it.params.isEmpty() }
        if (missing == 0) return
        prefetching = true
        prefetchProgress = 0 to missing
        scope.launch {
            try {
                recipes = CloudCatalog.prefetchParams(context) { done, total ->
                    scope.launch { prefetchProgress = done to total }
                }
                val remaining = recipes.count { it.params.isEmpty() }
                if (remaining > 0) {
                    error = "还有 $remaining 个滤镜参数未缓存成功，请稍后刷新重试。"
                }
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (_: Exception) {
                error = "滤镜参数缓存失败，请稍后刷新重试。"
            } finally {
                prefetching = false
                prefetchProgress = null
            }
        }
    }

    fun refresh() {
        if (loading || prefetching) return
        loading = true
        error = null
        scope.launch {
            try {
                recipes = CloudCatalog.refresh(context)
                prefetchMissing()
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (e: Exception) {
                error = cloudErrorMessage(e)
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(Unit) {
        if (recipes.isEmpty()) {
            CloudCatalog.loadCached(context)?.let { recipes = it }
        }
        if (recipes.isNotEmpty() && recipes.any { it.params.isEmpty() } &&
            hasValidatedInternet(context)
        ) {
            prefetchMissing()
        }
    }

    val visible = remember(recipes, query, sort, favorites) {
        val filtered = if (query.isBlank()) recipes else recipes.filter {
            // Keep matching the original full name so searching by author or by
            // the old "name by author" string still works.
            it.name.contains(query, true) ||
                it.displayName.contains(query, true) ||
                it.author.contains(query, true)
        }
        when (sort) {
            CloudSort.DATE -> filtered.sortedByDescending { it.date }
            CloudSort.AUTHOR -> filtered.sortedBy { it.author.lowercase() }
            CloudSort.NAME -> filtered.sortedBy { it.displayName.lowercase() }
            CloudSort.FAVORITE -> filtered
                .filter { it.id in favorites }
                .sortedBy { favorites.indexOf(it.id) }
        }
    }

    val missingParams = recipes.count { it.params.isEmpty() }
    val busy = loading || prefetching
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("云创", color = Paper, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(3.dp))
                Text(
                    when {
                        loading -> "正在获取滤镜目录…"
                        prefetching -> prefetchProgress?.let {
                            "正在缓存滤镜参数 ${it.first}/${it.second}…"
                        } ?: "正在缓存滤镜参数…"
                        recipes.isNotEmpty() && missingParams == 0 ->
                            "${recipes.size} 个官方滤镜 · 参数已缓存，离线可用"
                        missingParams > 0 ->
                            "${recipes.size} 个官方滤镜 · 部分参数未缓存，联网后刷新"
                        else -> "${recipes.size} 个官方滤镜 · 直接套用滤镜，实时预览和下载"
                    },
                    color = NikonLinkTheme.colors.dim,
                    fontSize = 12.sp,
                )
            }
            IconButton(onClick = { refresh() }, enabled = !busy) {
                if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = NikonYellow)
                else Icon(Icons.Rounded.Refresh, contentDescription = "刷新", tint = Paper)
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CloudSort.entries.forEach { s ->
                    val active = sort == s
                    Box(
                        Modifier
                            .height(30.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (active) NikonYellow else InkCard)
                            .clickable { sort = s }
                            .padding(horizontal = 11.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(s.label, color = if (active) Color(0xFF161200) else PaperDim, fontSize = 11.sp)
                    }
                }
            }
            Spacer(Modifier.size(8.dp))
            Row(
                Modifier
                    .weight(1f)
                    .height(30.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(InkCard)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Search, null, tint = PaperDim, modifier = Modifier.size(13.dp))
                Spacer(Modifier.size(5.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) Text("搜索", color = PaperDim, fontSize = 10.sp)
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = TextStyle(color = Paper, fontSize = 10.sp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // With no cached list there is nothing to scan below the error, so show it
        // as the centred empty state instead of a red line under the filters.
        val centeredError = error.takeIf { recipes.isEmpty() }
        if (centeredError == null) {
            // Cached recipes stay visible; keep the refresh failure as a centred notice.
            error?.let {
                Text(
                    it,
                    color = Ember,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
                )
            }
        }

        if (visible.isEmpty()) {
            Box(
                Modifier.fillMaxSize().padding(horizontal = 28.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (centeredError != null) {
                    Text(
                        centeredError,
                        color = Ember,
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        textAlign = TextAlign.Center,
                    )
                } else {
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
            }
        } else {
            val state = androidx.compose.foundation.lazy.rememberLazyListState()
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
                    val cover by remember(recipe.id) { derivedStateOf { covers[recipe.id] } }
                    CloudRow(recipe, cover, favorite = recipe.id in favorites, onClick = { onTry(recipe) }, onFavorite = { toggleFavorite(recipe.id) })
                    LaunchedEffect(recipe.id, cover == null) {
                        if (cover != null) return@LaunchedEffect
                        repeat(3) {
                            val loaded = CloudCatalog.loadCover(context, recipe)
                            if (loaded != null) {
                                covers[recipe.id] = loaded
                                if (covers.size > 60) {
                                    val visibleIds = visible.mapTo(HashSet()) { r -> r.id }
                                    covers.keys.firstOrNull { key -> key !in visibleIds }?.let { key -> covers.remove(key) }
                                }
                                return@LaunchedEffect
                            }
                            delay(1200)
                        }
                    }
                }
            }
        }
    }

}

/** True when the current default network is validated for internet access. */
private fun hasValidatedInternet(context: Context): Boolean {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
    val network = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(network) ?: return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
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
                    contentDescription = recipe.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Spacer(Modifier.size(10.dp))
        Column(Modifier.weight(1f)) {
            Text(recipe.displayName, color = Paper, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
