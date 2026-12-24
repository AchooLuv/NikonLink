package com.achooluv.nikonlink.camera

import com.achooluv.nikonlink.ptp.ObjectInfo
import com.achooluv.nikonlink.ptp.Ptp
import java.util.Locale

/** What a camera object is, from the user's point of view. */
enum class FileKind { RAW, JPEG, MOVIE, OTHER }

/** A downloadable object on the camera. */
data class CameraFile(
    val handle: Int,
    val name: String,
    val format: Int,
    val size: Long,
    val captureTime: Long?,
) {
    val kind: FileKind
        get() = when {
            format == Ptp.FORMAT_NEF || format == Ptp.FORMAT_UNDEFINED ||
                name.uppercase(Locale.US).endsWith(".NEF") -> FileKind.RAW
            format == Ptp.FORMAT_JPEG || name.uppercase(Locale.US).let { it.endsWith(".JPG") || it.endsWith(".JPEG") } -> FileKind.JPEG
            format == Ptp.FORMAT_MOV ||
                name.uppercase(Locale.US).let { it.endsWith(".MOV") || it.endsWith(".MP4") } -> FileKind.MOVIE
            else -> FileKind.OTHER
        }

    val extension: String
        get() = name.substringAfterLast('.', "").uppercase(Locale.US)

    /** File name without extension, used to pair DSC_0001.NEF with DSC_0001.JPG. */
    val baseName: String
        get() = name.substringBeforeLast('.', name).uppercase(Locale.US)

    companion object {
        fun from(info: ObjectInfo, handle: Int): CameraFile = CameraFile(
            handle = handle,
            name = info.filename,
            format = info.format,
            size = info.compressedSize,
            captureTime = info.captureTime,
        )
    }
}

/**
 * Nikon body generation, as far as the connection and remote-control surface is
 * concerned. EXPEED 6 bodies behave differently from newer EXPEED 7 bodies: a bare
 * TCP probe to port 15740 tears down their Wi-Fi/PTP service, and only generation 3
 * bodies expose the PTP smart-device pairing operations.
 */
enum class CameraGeneration {
    /** Original Z 5 / Z 6 / Z 7 / Z 50 (EXPEED 6, generation 1 vendor surface). */
    GEN1,

    /** Z 6II / Z 7II / Z 30 / Z fc (EXPEED 6, generation 2 vendor surface). */
    GEN2,

    /** Z 8 / Z 9 / Z 6III / Z 5II / Z 50II / Zf / ZR (generation 3 vendor surface). */
    GEN3,

    /** Unrecognised body: keep the modern defaults. */
    UNKNOWN,
}

/** Capability knobs that vary by body. */
data class CameraProfile(
    val supportsPartialObject: Boolean,
    val supportsLargeThumb: Boolean,
    val generation: CameraGeneration = CameraGeneration.UNKNOWN,
    /** Friendly model name such as "Z6II" for the raw DeviceInfo string "Z 6_2". */
    val displayName: String = "",
) {
    /**
     * True when the body exposes the PTP smart-device pairing ops (0x9439 pairing
     * mode + 0x952B pairing code + 0x935A confirmation). Generation 1/2 bodies do
     * not: pairing on those bodies happens outside PTP (or not at all) and joining
     * the camera's Wi-Fi is the trust boundary.
     */
    val supportsPtpPairing: Boolean
        get() = generation == CameraGeneration.GEN3 || generation == CameraGeneration.UNKNOWN

    /** EXPEED 6 bodies drop/abort PTP/IP when a bare connect+close probe hits port 15740. */
    val sensitiveToBareProbe: Boolean
        get() = generation == CameraGeneration.GEN1 || generation == CameraGeneration.GEN2

    companion object {
        /** Uppercase model token with vendor prefix and separators removed ("NIKON Z 6_2" -> "Z62"). */
        private fun compact(model: String): String {
            var s = model.uppercase(Locale.US).trim()
            if (s.startsWith("NIKON")) s = s.removePrefix("NIKON").trim()
            return s.replace(" ", "").replace("_", "").replace("-", "")
        }

        /**
         * Known bodies keyed by [compact] token, with the name shown in the UI.
         * Nikon reports the second-generation bodies with an underscore digit
         * ("Z 6_2" for the Z 6II), which is why both spellings are listed.
         */
        private val KNOWN: Map<String, Pair<CameraGeneration, String>> = mapOf(
            // Generation 1 (EXPEED 6)
            "Z5" to (CameraGeneration.GEN1 to "Z5"),
            "Z6" to (CameraGeneration.GEN1 to "Z6"),
            "Z7" to (CameraGeneration.GEN1 to "Z7"),
            "Z50" to (CameraGeneration.GEN1 to "Z50"),
            // Generation 2 (EXPEED 6)
            "Z62" to (CameraGeneration.GEN2 to "Z6II"),
            "Z6II" to (CameraGeneration.GEN2 to "Z6II"),
            "Z72" to (CameraGeneration.GEN2 to "Z7II"),
            "Z7II" to (CameraGeneration.GEN2 to "Z7II"),
            "Z30" to (CameraGeneration.GEN2 to "Z30"),
            "ZFC" to (CameraGeneration.GEN2 to "Zfc"),
            // Generation 3
            "Z8" to (CameraGeneration.GEN3 to "Z8"),
            "Z9" to (CameraGeneration.GEN3 to "Z9"),
            "ZF" to (CameraGeneration.GEN3 to "Zf"),
            "Z63" to (CameraGeneration.GEN3 to "Z6III"),
            "Z6III" to (CameraGeneration.GEN3 to "Z6III"),
            "Z52" to (CameraGeneration.GEN3 to "Z5II"),
            "Z5II" to (CameraGeneration.GEN3 to "Z5II"),
            "Z52C" to (CameraGeneration.GEN3 to "Z5IIC"),
            "Z5IIC" to (CameraGeneration.GEN3 to "Z5IIC"),
            "Z502" to (CameraGeneration.GEN3 to "Z50II"),
            "Z50II" to (CameraGeneration.GEN3 to "Z50II"),
            "ZR" to (CameraGeneration.GEN3 to "ZR"),
        )

        /** Sensible defaults with per-model generation detection for Nikon Z bodies. */
        fun forModel(model: String): CameraProfile {
            val token = compact(model)
            val known = KNOWN[token]
            val generation = known?.first ?: CameraGeneration.UNKNOWN
            return CameraProfile(
                supportsPartialObject = true,
                supportsLargeThumb = token.contains("Z") || token.contains("D"),
                generation = generation,
                displayName = known?.second.orEmpty(),
            )
        }
    }
}

/** Identity of the connected body. */
data class CameraIdentity(
    val model: String,
    val serial: String,
    val firmware: String,
    val battery: Int?,
    val storageFree: Long?,
    val storageTotal: Long?,
)

/** Formats sizes the way a camera LCD would. */
fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.0f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}

fun formatSpeed(bytesPerSecond: Long): String =
    if (bytesPerSecond <= 0) "—" else formatBytes(bytesPerSecond) + "/s"

fun formatEta(remainingBytes: Long, bytesPerSecond: Long): String {
    if (bytesPerSecond <= 0 || remainingBytes <= 0) return ""
    val seconds = remainingBytes / bytesPerSecond
    return when {
        seconds < 60 -> "${seconds}s"
        seconds < 3600 -> "${seconds / 60}m ${seconds % 60}s"
        else -> "${seconds / 3600}h ${(seconds % 3600) / 60}m"
    }
}
