package com.achooluv.nikonlink.data

/**
 * Picks the live-view quality (0 = 流畅 VGA/Basic, 1 = 标准 XGA/Basic,
 * 2 = 高画质 XGA/Fine) from recent frame timings.
 *
 * A slow link drops quickly (two slow frames in a row), while upgrading needs a
 * continuously comfortable frame time, so the preset does not flap between levels
 * on a noisy Wi-Fi link.
 */
class AdaptivePreviewController(initialLevel: Int = 0) {

    var level: Int = initialLevel.coerceIn(0, MAX_LEVEL)
        private set

    private var fastSinceMs = -1L
    private var slowStreak = 0

    /**
     * Feeds one frame attempt. [frameMs] is the round-trip time to fetch the
     * frame (a failed fetch passes the failure delay), [bytes] its JPEG size.
     * Returns the level that should be applied to the next frame.
     */
    fun onFrame(frameMs: Long, bytes: Int, nowMs: Long): Int {
        val slow = frameMs >= SLOW_FRAME_MS[level] || bytes >= SLOW_BYTES[level]
        if (slow) {
            fastSinceMs = -1L
            slowStreak++
            if (slowStreak >= SLOW_STREAK_TO_DROP && level > 0) {
                level--
                slowStreak = 0
            }
            return level
        }
        slowStreak = 0
        if (level >= MAX_LEVEL) return level
        val fastEnough = frameMs <= UPGRADE_FRAME_MS[level] && bytes <= UPGRADE_BYTES[level]
        if (!fastEnough) {
            fastSinceMs = -1L
            return level
        }
        if (fastSinceMs < 0L) fastSinceMs = nowMs
        if (nowMs - fastSinceMs >= HOLD_MS[level]) {
            level++
            fastSinceMs = -1L
        }
        return level
    }

    /** Restarts the upgrade hold (used after the user or a capture changes modes). */
    fun resetHold() {
        fastSinceMs = -1L
        slowStreak = 0
    }

    companion object {
        const val MAX_LEVEL = 2
        const val SLOW_STREAK_TO_DROP = 2

        /** Per-level slow thresholds: above these, frames hurt interaction and power. */
        private val SLOW_FRAME_MS = longArrayOf(700L, 500L, 320L)
        private val SLOW_BYTES = intArrayOf(220 * 1024, 240 * 1024, 200 * 1024)

        /** Per-level comfort thresholds required before climbing one level. */
        private val UPGRADE_FRAME_MS = longArrayOf(130L, 170L)
        private val UPGRADE_BYTES = intArrayOf(64 * 1024, 120 * 1024)
        private val HOLD_MS = longArrayOf(3_000L, 6_000L)
    }
}
