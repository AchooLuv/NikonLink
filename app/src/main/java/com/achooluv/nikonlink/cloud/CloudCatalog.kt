package com.achooluv.nikonlink.cloud

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class CloudRecipe(
    val id: String,
    val name: String,
    val cameraName: String,
    val author: String,
    val date: String,
    val coverUrl: String,
    val params: Map<String, String>,
) {
    /** UI title without the "by author" suffix; [name] stays intact for search. */
    val displayName: String
        get() = name.substringBeforeLast(" by ", name).trim().ifBlank { name.trim() }
}

/** Fills recipes with newly fetched parameters without discarding other cached state. */
internal fun recipesWithFetchedParams(
    recipes: List<CloudRecipe>,
    fetched: Map<String, Map<String, String>>,
): List<CloudRecipe> = recipes.map { recipe ->
    if (recipe.params.isNotEmpty()) return@map recipe
    val params = fetched[recipe.id]
    if (params != null && params.isNotEmpty()) recipe.copy(params = params) else recipe
}

/** In-memory catalogue so switching tabs never re-downloads. */
object CloudCache {
    var recipes: List<CloudRecipe>? = null
}

/** Reads the public Nikon Imaging Cloud catalogue; no account required. */
object CloudCatalog {
    private const val LIST_URL = "https://api.user.cwp.imagingcloud.nikon.com.cn/bff/recipe/release"
    private const val DETAIL_URL = "https://api.user.ir.imagingcloud.nikon.com.cn/publicrecipe/0000000000000001/"
    private const val BOOK_ID = "01HXDNNTHY1AZ6RVMMXSXY3BTK"
    private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14) NikonLink"
    private const val CACHE_FILE = "cloud_catalog.json"
    private const val PARAM_FETCH_BATCH = 16
    private const val PARAM_FETCH_CONCURRENCY = 8

    private fun cacheFile(context: Context) = File(context.filesDir, CACHE_FILE)

    suspend fun loadCached(context: Context): List<CloudRecipe>? = withContext(Dispatchers.IO) {
        CloudCache.recipes?.let { return@withContext it }
        val file = cacheFile(context)
        if (!file.exists()) return@withContext null
        runCatching {
            val root = JSONObject(file.readText())
            val array = root.optJSONArray("recipes") ?: JSONArray()
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val paramsObj = o.optJSONObject("params") ?: JSONObject()
                val params = buildMap {
                    paramsObj.keys().forEach { k -> put(k, paramsObj.optString(k)) }
                }
                CloudRecipe(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    cameraName = o.optString("cameraName"),
                    author = o.optString("author"),
                    date = o.optString("date"),
                    coverUrl = o.optString("coverUrl"),
                    params = params,
                )
            }.also { CloudCache.recipes = it }
        }.getOrNull()
    }

    private fun saveCache(context: Context, recipes: List<CloudRecipe>) {
        val array = JSONArray()
        recipes.forEach { r ->
            val params = JSONObject()
            r.params.forEach { (k, v) -> params.put(k, v) }
            array.put(
                JSONObject()
                    .put("id", r.id)
                    .put("name", r.name)
                    .put("cameraName", r.cameraName)
                    .put("author", r.author)
                    .put("date", r.date)
                    .put("coverUrl", r.coverUrl)
                    .put("params", params),
            )
        }
        cacheFile(context).writeText(JSONObject().put("recipes", array).toString())
        CloudCache.recipes = recipes
    }

    /** Refresh the catalogue list; missing parameters are prefetched separately. */
    suspend fun refresh(context: Context): List<CloudRecipe> =
        withContext(Dispatchers.IO) {
            val list = fetchList()
            if (list.isEmpty()) {
                // Never overwrite a good cache with an empty response.
                return@withContext CloudCache.recipes ?: loadCached(context) ?: emptyList()
            }
            // Keep previously resolved parameters for recipes that did not change.
            val previous = (CloudCache.recipes ?: loadCached(context)).orEmpty().associateBy { it.id }
            val merged = list.map { r -> r.copy(params = previous[r.id]?.params ?: emptyMap()) }
            saveCache(context, merged)
            merged
        }

    suspend fun updateParams(context: Context, recipe: CloudRecipe, params: Map<String, String>) = withContext(Dispatchers.IO) {
        val updated = CloudCache.recipes?.map { if (it.id == recipe.id) it.copy(params = params) else it } ?: return@withContext
        saveCache(context, updated)
    }

    /**
     * Fetches parameters for cached recipes that have none yet. Parameters are
     * normally only pulled on demand, so without this an AP-mode session (camera
     * hotspot, no internet) would have to wait for a doomed network request for
     * every filter. Work is done in small batches and saved after each batch, so
     * leaving the cloud page part-way through still keeps completed filters.
     */
    suspend fun prefetchParams(
        context: Context,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): List<CloudRecipe> = withContext(Dispatchers.IO) {
        var current = CloudCache.recipes ?: loadCached(context) ?: return@withContext emptyList()
        val targets = current.filter { it.params.isEmpty() }
        if (targets.isEmpty()) return@withContext current
        onProgress(0, targets.size)
        var done = 0
        for (batch in targets.chunked(PARAM_FETCH_BATCH)) {
            val fetched = fetchParamsBatch(batch)
            if (fetched.isNotEmpty()) {
                current = recipesWithFetchedParams(current, fetched)
                saveCache(context, current)
            }
            done += batch.size
            onProgress(done, targets.size)
        }
        current
    }

    private suspend fun fetchParamsBatch(batch: List<CloudRecipe>): Map<String, Map<String, String>> =
        coroutineScope {
            val gate = Semaphore(PARAM_FETCH_CONCURRENCY)
            batch.map { recipe ->
                async {
                    gate.withPermit {
                        val params = try {
                            fetchParams(recipe.id)
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            emptyMap()
                        }
                        recipe.id to params
                    }
                }
            }.awaitAll().filter { it.second.isNotEmpty() }.toMap()
        }

    private suspend fun fetchList(): List<CloudRecipe> = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("ownerUserId", "nikon")
            .put("bookId", BOOK_ID)
            .put("sortType", 0)
            .put("lang_code", "zhCn")
            .put("country", "CN")
            .toString()
        val conn = (URL(LIST_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 25_000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Origin", "https://imagingcloud.nikon.com.cn")
            setRequestProperty("User-Agent", USER_AGENT)
        }
        try {
            conn.outputStream.use { it.write(body.toByteArray()) }
            val root = parseCloudJson(readCloudText(conn))
            val array = root.optJSONArray("recipe") ?: return@withContext emptyList()
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val name = o.optString("name")
                CloudRecipe(
                    id = o.optString("id"),
                    name = name,
                    cameraName = o.optString("picture_controll_name"),
                    author = name.substringAfterLast(" by ", "").ifBlank { "Nikon" },
                    date = o.optString("public_date").take(10),
                    coverUrl = o.optJSONObject("img")?.optString("url").orEmpty(),
                    params = emptyMap(),
                )
            }
        } finally {
            conn.disconnect()
        }
    }

    private const val PREFS = "nikonlink.cloud"
    private const val FAVORITE_ORDER = "favorite_order"
    private const val FAVORITES = "favorites"

    fun loadFavoriteOrder(context: Context): List<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val stored = prefs.getString(FAVORITE_ORDER, "").orEmpty()
        return if (stored.isBlank()) {
            (prefs.getStringSet(FAVORITES, emptySet()) ?: emptySet()).toList()
        } else stored.split(",").filter { it.isNotBlank() }
    }

    fun saveFavoriteOrder(context: Context, ids: List<String>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(FAVORITE_ORDER, ids.joinToString(",")).apply()
    }

    suspend fun fetchParams(id: String): Map<String, String> = withContext(Dispatchers.IO) {
        val conn = (URL(DETAIL_URL + id + "?sortType=0&isPagenation=false").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Origin", "https://imagingcloud.nikon.com.cn")
            setRequestProperty("User-Agent", USER_AGENT)
        }
        try {
            val pc = parseCloudJson(readCloudText(conn)).optJSONObject("pictureControl")
                ?: return@withContext emptyMap()
            buildMap { pc.keys().forEach { k -> put(k, pc.optString(k)) } }
        } finally {
            conn.disconnect()
        }
    }

    /** Reads a JSON response; maintenance HTML and HTTP errors become short, user-facing failures. */
    private fun readCloudText(conn: HttpURLConnection): String {
        val code = conn.responseCode
        if (code !in 200..299) {
            throw CloudServiceException(
                if (code >= 500) CLOUD_UNAVAILABLE_MESSAGE else CLOUD_BAD_RESPONSE_MESSAGE,
            )
        }
        val text = conn.inputStream.bufferedReader().use { it.readText() }
        val trimmed = text.trim().removePrefix("\uFEFF").trimStart()
        if (!trimmed.startsWith("{")) throw CloudServiceException(CLOUD_UNAVAILABLE_MESSAGE)
        return trimmed
    }

    private fun parseCloudJson(text: String): JSONObject = try {
        JSONObject(text)
    } catch (_: JSONException) {
        throw CloudServiceException(CLOUD_BAD_RESPONSE_MESSAGE)
    }

    private fun decodeSmall(bytes: ByteArray): Bitmap? =
        com.achooluv.nikonlink.util.BitmapDecoding.sampledBytes(bytes, 240)

    suspend fun loadCover(context: Context, recipe: CloudRecipe): Bitmap? = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, "cloud_covers").apply { mkdirs() }
        val file = File(dir, recipe.id + ".jpg")
        if (file.exists()) {
            decodeSmall(file.readBytes())?.let { return@withContext it }
        }
        if (recipe.coverUrl.isBlank()) return@withContext null
        runCatching {
            val conn = (URL(recipe.coverUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 20_000
                setRequestProperty("User-Agent", USER_AGENT)
            }
            try {
                val bytes = conn.inputStream.use { it.readBytes() }
                file.writeBytes(bytes)
                decodeSmall(bytes)
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }
}
