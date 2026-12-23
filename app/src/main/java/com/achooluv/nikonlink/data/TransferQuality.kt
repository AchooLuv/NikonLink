package com.achooluv.nikonlink.data

/**
 * How still photos are saved on the phone.
 *
 * [ORIGINAL] writes the camera object byte-for-byte. [COMPRESSED] mirrors
 * SnapBridge's "smart device" copy: a small JPEG (long edge [SHARE_JPEG_MAX_EDGE],
 * about 2 MP) generated on the phone so pictures take far less space and are easy
 * to share. Movies are always transferred untouched.
 */
enum class TransferQuality(val key: String, val label: String) {
    ORIGINAL("original", "原图"),
    COMPRESSED("compressed", "压缩 JPG"),
    ;

    companion object {
        fun from(value: String?): TransferQuality =
            entries.firstOrNull { it.key == value } ?: ORIGINAL
    }
}

/** Long edge of a compressed "instant share" JPEG, close to SnapBridge's 2 MP copy. */
const val SHARE_JPEG_MAX_EDGE = 1920

/** JPEG encoder quality for the compressed copy. */
const val SHARE_JPEG_QUALITY = 85

/**
 * MediaStore display name for a compressed still: a RAW object becomes the JPEG
 * name of the same shot (DSC_0001.NEF → DSC_0001.JPG), a JPEG keeps its name.
 */
fun shareJpegName(fileName: String, isRaw: Boolean): String {
    if (!isRaw) return fileName
    val dot = fileName.lastIndexOf('.')
    val stem = if (dot > 0) fileName.substring(0, dot) else fileName
    return "$stem.JPG"
}

/** Fits (width, height) inside a square of [maxEdge]; never upscales. */
fun fitWithin(width: Int, height: Int, maxEdge: Int = SHARE_JPEG_MAX_EDGE): Pair<Int, Int> {
    if (width <= 0 || height <= 0) return width to height
    val longest = maxOf(width, height)
    if (longest <= maxEdge) return width to height
    val scale = maxEdge.toDouble() / longest
    return maxOf(1, Math.round(width * scale).toInt()) to
        maxOf(1, Math.round(height * scale).toInt())
}
