package com.derek.capflix.data.downloads

import java.net.URI
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Locale

/**
 * Sizes a download can come in. Original is the file on the PC, byte for
 * byte. The others are a smaller copy that Jellyfin converts on the RTX card
 * while the phone downloads it.
 */
enum class DownloadQuality(val label: String, val short: String, val maxWidth: Int, val videoBitrate: Long) {
    Original("Original file", "Original", 0, 0),
    High("High (1080p)", "1080p", 1920, 8_000_000),
    Medium("Medium (720p)", "720p", 1280, 4_000_000),
    Small("Small (480p)", "480p", 854, 1_500_000);

    val isOriginal get() = this == Original
}

/** One size the phone can download, with its estimated size in bytes (null if unknown). */
data class QualityOption(val quality: DownloadQuality, val bytes: Long?)

/** Pure helpers for downloads. No Android in here, so they can be tested on a PC. */
object DownloadMath {
    const val AUDIO_BITRATE = 192_000L

    /** Phones keep this much free after a download, so the camera and updates still work. */
    const val RESERVE_BYTES = 1_000_000_000L

    fun formatBytes(b: Long): String {
        if (b < 1000) return "$b B"
        val units = listOf("KB", "MB", "GB", "TB")
        var v = b.toDouble()
        var i = -1
        while (v >= 1000 && i < units.size - 1) { v /= 1000; i++ }
        return if (v >= 100 || i == 0) String.format(Locale.US, "%.0f %s", v, units[i])
        else String.format(Locale.US, "%.1f %s", v, units[i])
    }

    /** bits per second over the runtime -> bytes. Jellyfin ticks are 100 ns. */
    fun estimateBytes(totalBitrate: Long, runTimeTicks: Long?): Long? {
        val ticks = runTimeTicks ?: return null
        if (ticks <= 0 || totalBitrate <= 0) return null
        val seconds = ticks / 10_000_000.0
        return (seconds * totalBitrate / 8).toLong()
    }

    /**
     * The sizes worth offering for one file. A smaller copy is only offered
     * when it really is smaller (at least 15%) than the original, so a 2 GB
     * 720p file doesn't get a "720p" copy that's the same size.
     */
    fun offeredQualities(originalBytes: Long?, originalBitrate: Long?, runTimeTicks: Long?): List<QualityOption> {
        val origBytes = originalBytes?.takeIf { it > 0 }
            ?: originalBitrate?.let { estimateBytes(it, runTimeTicks) }
        val out = mutableListOf(QualityOption(DownloadQuality.Original, origBytes))
        for (q in DownloadQuality.entries) {
            if (q.isOriginal) continue
            val est = estimateBytes(q.videoBitrate + AUDIO_BITRATE, runTimeTicks) ?: continue
            if (origBytes == null || est < origBytes * 0.85) out += QualityOption(q, est)
        }
        return out
    }

    /**
     * The playlist to download from a master.m3u8: the best variant that has
     * a picture (a RESOLUTION), never an audio-only one if a video one exists.
     */
    fun parseVariantUrl(master: String): String? {
        val lines = master.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val variants = mutableListOf<Pair<String, String>>()   // attributes to address
        for ((i, line) in lines.withIndex()) {
            if (!line.startsWith("#EXT-X-STREAM-INF:")) continue
            lines.drop(i + 1).firstOrNull { !it.startsWith("#") }?.let { variants += line to it }
        }
        if (variants.isEmpty()) return lines.firstOrNull { !it.startsWith("#") }
        fun bandwidth(a: String) = Regex("(?<![-A-Z])BANDWIDTH=(\\d+)").find(a)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val withVideo = variants.filter { (a, _) -> a.contains("RESOLUTION=") || Regex("CODECS=\"[^\"]*(avc1|hvc1|hev1)").containsMatchIn(a) }
        return (withVideo.ifEmpty { variants }).maxByOrNull { bandwidth(it.first) }?.second
    }

    /** The init piece (#EXT-X-MAP) that fMP4 playlists put before the first segment, if any. */
    fun parseInitSegment(media: String): String? =
        media.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("#EXT-X-MAP:") }
            ?.let { Regex("URI=\"([^\"]+)\"").find(it)?.groupValues?.get(1) }

    /** Every segment address in a media playlist, in order. */
    fun parseSegments(media: String): List<String> =
        media.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()

    /** Resolve a playlist line against the playlist's own address. */
    fun resolve(base: String, ref: String): String {
        if (ref.startsWith("http://") || ref.startsWith("https://")) return ref
        return runCatching { URI(base).resolve(ref).toString() }.getOrElse {
            // An address java.net.URI won't parse: resolve it by hand.
            val noQuery = base.substringBefore('?')
            if (ref.startsWith("/")) noQuery.substringBefore("://") + "://" + noQuery.substringAfter("://").substringBefore('/') + ref
            else noQuery.substringBeforeLast('/') + "/" + ref
        }
    }

    /** "bytes 100-199/1000" -> 1000 */
    fun contentRangeTotal(header: String?): Long? =
        header?.substringAfterLast('/', "")?.trim()?.toLongOrNull()

    /** Jellyfin dates look like 2026-12-28T22:41:58.1234567Z. */
    fun parseIsoMs(s: String?): Long? {
        if (s.isNullOrBlank()) return null
        return runCatching { Instant.parse(s).toEpochMilli() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
    }

    fun isoUtc(ms: Long): String = Instant.ofEpochMilli(ms).toString()

    /**
     * Where to start a downloaded title. Whichever side was watched last wins:
     * the phone's own spot (saved even with no connection) or Jellyfin's.
     */
    fun chooseResumeMs(serverTicks: Long?, serverLastPlayedMs: Long?, localMs: Long, localUpdatedMs: Long?, localPlayed: Boolean): Long {
        val serverMs = (serverTicks ?: 0L) / 10_000
        if (localUpdatedMs == null) return serverMs
        if (serverLastPlayedMs != null && serverLastPlayedMs >= localUpdatedMs) return serverMs
        return if (localPlayed) 0L else localMs
    }

    /** Counts as watched once 90% is behind you, like Jellyfin. */
    fun isPlayed(positionMs: Long, lengthMs: Long): Boolean = lengthMs > 0 && positionMs >= lengthMs * 0.9

    /** File-safe name: letters, numbers, spaces and a few marks. */
    fun safeName(s: String, max: Int = 80): String =
        s.replace(Regex("[^A-Za-z0-9 ._()&'-]"), " ").replace(Regex("\\s+"), " ").trim().take(max).ifBlank { "video" }

    /**
     * Names people can read in a file app: "Heat (1995).mkv" and
     * "The Office S02E05 - Halloween.mkv".
     */
    fun publicName(isEpisode: Boolean, name: String, year: Int?, seriesName: String?, season: Int?, episode: Int?, ext: String): String {
        val base = if (isEpisode) {
            val code = buildString {
                season?.let { append("S").append(String.format(Locale.US, "%02d", it)) }
                episode?.let { append("E").append(String.format(Locale.US, "%02d", it)) }
            }
            listOf(seriesName ?: "Show", code).filter { it.isNotBlank() }.joinToString(" ") + " - " + name
        } else name + (year?.let { " ($it)" } ?: "")
        return safeName(base, 120) + "." + ext
    }

    /** Jellyfin lists mp4 as "mov,mp4,m4a,3gp,3g2,mj2": pick a normal file extension. */
    fun extensionFor(container: String?): String {
        val c = (container ?: "").lowercase()
        return when {
            c.contains("mp4") -> "mp4"
            c.contains("matroska") || c.contains("mkv") -> "mkv"
            c.contains("webm") -> "webm"
            c.contains("avi") -> "avi"
            c.contains("mpegts") || c == "ts" || c.contains("m2ts") -> "ts"
            c.isBlank() -> "mkv"
            else -> c.substringBefore(',').filter { it.isLetterOrDigit() }.ifBlank { "mkv" }
        }
    }
}
