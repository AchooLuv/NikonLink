package com.achooluv.nikonlink.cloud

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Approximate emulation of a Nikon Imaging Recipe on an 8-bit image. */
object RecipeFilter {

    private val NUMBER = Regex("-?\\d+(\\.\\d+)?")

    private fun number(params: Map<String, String>, key: String): Float {
        val raw = params[key] ?: return 0f
        if (raw.equals("gamma", true)) return 0f
        return NUMBER.find(raw)?.value?.toFloatOrNull() ?: 0f
    }

    fun apply(source: Bitmap, params: Map<String, String>): Bitmap {
        val saturation = number(params, "saturation")
        val clarity = number(params, "clarity")
        val sharpening = number(params, "sharpening")
        val middleSharp = number(params, "middleRangeSharp")

        val out = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val satFactor = (1f + saturation / 100f).coerceIn(0.4f, 2.0f)
        val cm = ColorMatrix()
        cm.setSaturation(satFactor)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        paint.colorFilter = ColorMatrixColorFilter(cm)
        canvas.drawBitmap(source, 0f, 0f, paint)

        val contrast = (0.18f + clarity * 0.010f + sharpening * 0.006f + middleSharp * 0.004f)
            .coerceIn(0.05f, 0.45f)
        val lut = IntArray(256) { i ->
            val x = i / 255f
            val s = x + contrast * (x - 0.5f) * (1f - kotlin.math.abs(x - 0.5f) * 1.1f)
            (s.coerceIn(0f, 1f) * 255f).toInt()
        }
        val w = out.width
        val h = out.height
        val pixels = IntArray(w * h)
        out.getPixels(pixels, 0, w, 0, 0, w, h)
        for (index in pixels.indices) {
            val c = pixels[index]
            val r = lut[(c shr 16) and 0xFF]
            val g = lut[(c shr 8) and 0xFF]
            val b = lut[c and 0xFF]
            pixels[index] = (c and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
        }

        val sharpen = ((sharpening + clarity * 0.5f) / 100f).coerceIn(0f, 0.5f)
        if (sharpen > 0.01f && w > 0 && h > 0) {
            var prevRow = IntArray(w)
            var curRow = IntArray(w)
            var nextRow = IntArray(w)
            val outRow = IntArray(w)
            for (x in 0 until w) {
                prevRow[x] = pixels[x]
                curRow[x] = pixels[x]
                nextRow[x] = pixels[(if (h > 1) w else 0) + x]
            }
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val x0 = if (x > 0) x - 1 else 0
                    val x1 = if (x < w - 1) x + 1 else w - 1
                    var rr = 0
                    var gg = 0
                    var bb = 0
                    for (xx in x0..x1) {
                        var c = prevRow[xx]; rr += (c shr 16) and 0xFF; gg += (c shr 8) and 0xFF; bb += c and 0xFF
                        c = curRow[xx]; rr += (c shr 16) and 0xFF; gg += (c shr 8) and 0xFF; bb += c and 0xFF
                        c = nextRow[xx]; rr += (c shr 16) and 0xFF; gg += (c shr 8) and 0xFF; bb += c and 0xFF
                    }
                    val c = curRow[x]
                    val r = (c shr 16) and 0xFF
                    val g = (c shr 8) and 0xFF
                    val b = c and 0xFF
                    val n = 3 * (x1 - x0 + 1)
                    val nr = (r + (r - rr.toFloat() / n) * sharpen).toInt().coerceIn(0, 255)
                    val ng = (g + (g - gg.toFloat() / n) * sharpen).toInt().coerceIn(0, 255)
                    val nb = (b + (b - bb.toFloat() / n) * sharpen).toInt().coerceIn(0, 255)
                    outRow[x] = (c and 0xFF000000.toInt()) or (nr shl 16) or (ng shl 8) or nb
                }
                System.arraycopy(outRow, 0, pixels, y * w, w)
                if (y + 1 < h) {
                    val swap = prevRow
                    prevRow = curRow
                    curRow = nextRow
                    nextRow = swap
                    val ny = (y + 2).coerceAtMost(h - 1)
                    System.arraycopy(pixels, ny * w, nextRow, 0, w)
                }
            }
        }
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    suspend fun decode(context: Context, uri: Uri, maxSide: Int): Bitmap? = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return@withContext null
        val rotation = runCatching {
            resolver.openInputStream(uri)?.use { input ->
                when (android.media.ExifInterface(input).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
                    android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
        }.getOrDefault(0f)
        if (rotation == 0f) bitmap else {
            val matrix = Matrix().apply { postRotate(rotation) }
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            bitmap.recycle()
            rotated
        }
    }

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
