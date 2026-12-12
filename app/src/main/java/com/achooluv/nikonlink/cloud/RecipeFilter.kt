package com.achooluv.nikonlink.cloud

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Approximate emulation of a Nikon Imaging Recipe on an 8-bit image. */
object RecipeFilter {

    private val NUMBER = Regex("-?\\d+(\\.\\d+)?")

    /**
     * Reads a numeric recipe value. The API uses "gamma" for an untouched tone
     * axis and "-" for an unsupported one; both mean "no adjustment".
     */
    private fun value(params: Map<String, String>, key: String): Float? {
        val raw = params[key]?.trim() ?: return null
        if (raw == "-" || raw.equals("gamma", true)) return null
        return NUMBER.find(raw)?.value?.toFloatOrNull()
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    fun apply(source: Bitmap, params: Map<String, String>): Bitmap {
        val saturation = value(params, "saturation")?.coerceIn(-100f, 100f) ?: 0f
        val clarity = value(params, "clarity")?.coerceIn(-100f, 100f) ?: 0f
        val sharpening = value(params, "sharpening")?.coerceIn(0f, 100f) ?: 0f
        val middleSharp = value(params, "middleRangeSharp")?.coerceIn(-100f, 100f) ?: 0f
        val contrast = value(params, "contrast")?.coerceIn(-100f, 100f) ?: 0f
        val highlight = value(params, "highlight")?.coerceIn(-100f, 100f) ?: 0f
        val shadow = value(params, "shadow")?.coerceIn(-100f, 100f) ?: 0f
        val whiteLevel = value(params, "whiteLevel")?.coerceIn(-100f, 100f) ?: 0f
        val blackLevel = value(params, "blackLevel")?.coerceIn(-100f, 100f) ?: 0f
        val brightness = value(params, "brightness")?.coerceIn(-100f, 100f) ?: 0f
        val hue = value(params, "hue")
        val baseName = params["baseName"].orEmpty().uppercase()
        val morning = baseName.contains("MORNING")

        val out = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val matrixNeeded = saturation != 0f || (hue != null && hue != 0f)
        if (matrixNeeded) {
            // Saturation + optional hue shift. The per-pixel tone curve below runs
            // afterwards so highlight/shadow controls are not lost in the matrix.
            val colorMatrix = ColorMatrix()
            colorMatrix.setSaturation((1f + saturation / 100f).coerceIn(0f, 2f))
            if (hue != null && hue != 0f) {
                val hueMatrix = ColorMatrix()
                hueMatrix.setRotate(0, hue)
                colorMatrix.postConcat(hueMatrix)
            }
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            paint.colorFilter = ColorMatrixColorFilter(colorMatrix)
            Canvas(out).drawBitmap(source, 0f, 0f, paint)
        }

        // Build one tone LUT per channel. MORNING is a warmer Picture Control;
        // FLEXIBLE COLOR stays neutral.
        val contrastScale = contrast / 100f * 0.82f
        val midtoneContrast = clarity * 0.010f + middleSharp * 0.004f
        val shadowAmount = shadow / 100f * 0.20f
        val highlightAmount = highlight / 100f * 0.20f
        val blackAmount = blackLevel / 100f * 0.14f
        val whiteAmount = whiteLevel / 100f * 0.14f
        val brightnessAmount = brightness / 100f * 0.12f
        val rGain = if (morning) 1.045f else 1f
        val gGain = 1f
        val bGain = if (morning) 0.955f else 1f
        val lift = if (morning) 0.012f else 0f

        fun tone(i: Int): Float {
            var x = i / 255f
            val shadowMask = 1f - smoothstep(0f, 0.68f, x)
            val highlightMask = smoothstep(0.32f, 1f, x)
            x += shadowAmount * shadowMask
            x += highlightAmount * highlightMask
            x += blackAmount * (1f - smoothstep(0f, 0.38f, x))
            x += whiteAmount * smoothstep(0.62f, 1f, x)
            x += brightnessAmount
            x = 0.5f + (x - 0.5f) * (1f + contrastScale + midtoneContrast)
            return x.coerceIn(0f, 1f)
        }

        val lutR = IntArray(256) { i -> ((tone(i) * rGain + lift).coerceIn(0f, 1f) * 255f).toInt() }
        val lutG = IntArray(256) { i -> ((tone(i) * gGain + lift).coerceIn(0f, 1f) * 255f).toInt() }
        val lutB = IntArray(256) { i -> ((tone(i) * bGain + lift).coerceIn(0f, 1f) * 255f).toInt() }

        val w = out.width
        val h = out.height

        fun lutRow(row: IntArray) {
            for (x in row.indices) {
                val c = row[x]
                val r = lutR[(c shr 16) and 0xFF]
                val g = lutG[(c shr 8) and 0xFF]
                val b = lutB[c and 0xFF]
                row[x] = (c and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
            }
        }

        val pixelSource = if (matrixNeeded) out else source
        fun loadRow(y: Int, row: IntArray) {
            pixelSource.getPixels(row, 0, w, 0, y, w, 1)
            lutRow(row)
        }

        var prev = IntArray(w)
        var cur = IntArray(w)
        var next = IntArray(w)
        val outRow = IntArray(w)
        loadRow(0, prev)
        loadRow(0, cur)
        loadRow(if (h > 1) 1 else 0, next)
        val sharpen = (sharpening * 0.010f + clarity * 0.008f + middleSharp * 0.004f)
            .coerceIn(0f, 0.5f)
        for (y in 0 until h) {
            if (sharpen > 0.01f) {
                for (x in 0 until w) {
                    val x0 = if (x > 0) x - 1 else 0
                    val x1 = if (x < w - 1) x + 1 else w - 1
                    var rr = 0
                    var gg = 0
                    var bb = 0
                    for (xx in x0..x1) {
                        var c = prev[xx]
                        rr += (c shr 16) and 0xFF; gg += (c shr 8) and 0xFF; bb += c and 0xFF
                        c = cur[xx]
                        rr += (c shr 16) and 0xFF; gg += (c shr 8) and 0xFF; bb += c and 0xFF
                        c = next[xx]
                        rr += (c shr 16) and 0xFF; gg += (c shr 8) and 0xFF; bb += c and 0xFF
                    }
                    val c = cur[x]
                    val r = (c shr 16) and 0xFF
                    val g = (c shr 8) and 0xFF
                    val b = c and 0xFF
                    val n = 3 * (x1 - x0 + 1)
                    val nr = (r + (r - rr.toFloat() / n) * sharpen).toInt().coerceIn(0, 255)
                    val ng = (g + (g - gg.toFloat() / n) * sharpen).toInt().coerceIn(0, 255)
                    val nb = (b + (b - bb.toFloat() / n) * sharpen).toInt().coerceIn(0, 255)
                    outRow[x] = (c and 0xFF000000.toInt()) or (nr shl 16) or (ng shl 8) or nb
                }
            } else {
                System.arraycopy(cur, 0, outRow, 0, w)
            }
            out.setPixels(outRow, 0, w, 0, y, w, 1)
            if (y + 1 < h) {
                val t = prev
                loadRow((y + 2).coerceAtMost(h - 1), t)
                prev = cur
                cur = next
                next = t
            }
        }
        return out
    }

    suspend fun decode(context: Context, uri: Uri, maxSide: Int): Bitmap? =
        com.achooluv.nikonlink.util.BitmapDecoding.fromUri(context, uri, maxSide)

    suspend fun saveToGallery(context: Context, bitmap: Bitmap, displayName: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/NikonLink")
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return@runCatching false
            try {
                val output = context.contentResolver.openOutputStream(uri)
                    ?: throw IllegalStateException("无法写入相册")
                output.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            } catch (e: Exception) {
                runCatching { context.contentResolver.delete(uri, null, null) }
                return@runCatching false
            }
            true
        }.getOrDefault(false)
    }
}
