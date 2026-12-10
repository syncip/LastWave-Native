package com.lastwave.app.ui.settings

import android.content.Context
import android.text.format.Formatter
import com.lastwave.app.R
import com.lastwave.app.data.repository.PlaybackSourceStats

/**
 * Data estimate per quality tier. FLAC bitrate depends on the master
 * (24/48 vs 24/192, quiet vs loud), so lossless tiers are a range.
 */
internal object QualityTraffic {
    /** Typical song, used to turn plays into listening time and kbps into a per-song size. */
    private const val SONG_SECONDS = 210L
    private const val DAY_MS = 86_400_000L

    /** Average audio bitrate in kbps, low..high. */
    private fun kbps(quality: Int): LongRange? = when (quality) {
        28 -> 768L..768L        // Dolby Atmos E-AC-3 JOC
        27 -> 1_500L..5_000L    // FLAC 24-bit, 48 to 192 kHz
        7 -> 1_500L..2_800L     // FLAC 24-bit, 48 to 96 kHz
        6 -> 700L..1_100L       // FLAC 16-bit / 44.1 kHz
        5 -> 320L..320L
        -1 -> 130L..256L        // YouTube Opus 251 .. AAC 256
        4 -> 96L..96L
        else -> null            // Auto / "choose at download": follows another setting
    }

    private fun bytes(kbps: Long, seconds: Long) = kbps * 1000 / 8 * seconds

    private fun range(context: Context, quality: Int, seconds: Long): String? = kbps(quality)?.let { r ->
        val low = Formatter.formatShortFileSize(context, bytes(r.first, seconds))
        if (r.first == r.last) low else "$low–${Formatter.formatShortFileSize(context, bytes(r.last, seconds))}"
    }

    fun perHour(context: Context, quality: Int): String? =
        range(context, quality, 3_600L)?.let { context.getString(R.string.traffic_per_hour, it) }

    fun perSong(context: Context, quality: Int): String? =
        range(context, quality, SONG_SECONDS)?.let { context.getString(R.string.traffic_per_song, it) }

    /**
     * Month forecast from the user's own pace (plays per day since stats began).
     * Null until a day of history and ten plays exist, so a fresh install
     * doesn't extrapolate one evening into a month.
     */
    fun perMonth(context: Context, quality: Int, stats: PlaybackSourceStats.Snapshot): String? {
        val days = (System.currentTimeMillis() - stats.sinceMillis) / DAY_MS.toDouble()
        if (days < 1.0 || stats.plays < 10) return null
        val secondsPerMonth = (stats.plays / days * 30 * SONG_SECONDS).toLong()
        return range(context, quality, secondsPerMonth)?.let { context.getString(R.string.traffic_per_month, it) }
    }
}
