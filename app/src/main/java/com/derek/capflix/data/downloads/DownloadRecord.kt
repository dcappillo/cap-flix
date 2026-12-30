package com.derek.capflix.data.downloads

import com.derek.capflix.data.Item
import com.derek.capflix.data.Segment
import kotlinx.serialization.Serializable

@Serializable
enum class DownloadStatus { Queued, Downloading, WaitingWifi, WaitingServer, Failed, Done }

/** A subtitle saved next to the video: Jellyfin's stream index and the file name. */
@Serializable
data class LocalSub(val index: Int, val codec: String? = null, val file: String)

/**
 * One title saved (or being saved) on the phone. [item] is the title's
 * details as of the download, so the Downloads screen and the player work
 * with no connection to the PC.
 */
@Serializable
data class DownloadRecord(
    val itemId: String,
    val item: Item,
    val mediaSourceId: String,
    val quality: DownloadQuality = DownloadQuality.Original,
    /** Smaller copies keep one audio track: this one. */
    val audioStreamIndex: Int? = null,
    /** File name in the app's own downloads folder (also the stem for subtitles and posters). */
    val file: String,
    /** The video in the phone's Movies folder (Android 11+): its MediaStore address and path. */
    val publicUri: String? = null,
    val publicPath: String? = null,
    val expectedBytes: Long? = null,
    val bytes: Long = 0,
    val segmentsDone: Int = 0,
    val segmentsTotal: Int = 0,
    val playSessionId: String = "",
    val status: DownloadStatus = DownloadStatus.Queued,
    val error: String? = null,
    val subs: List<LocalSub> = emptyList(),
    val poster: String? = null,
    val still: String? = null,
    val segments: List<Segment> = emptyList(),
    val addedAt: Long = 0,
    val completedAt: Long? = null,
    /** Where you stopped watching on this phone, and when. */
    val positionMs: Long = 0,
    val positionAt: Long? = null,
    val played: Boolean = false,
    /** The spot above hasn't reached Jellyfin yet (watched with no connection). */
    val needsSync: Boolean = false,
) {
    val isDone get() = status == DownloadStatus.Done
    val isActive get() = status in ACTIVE

    /** 0..1 for the progress ring. */
    val fraction: Float
        get() = when {
            isDone -> 1f
            !quality.isOriginal && segmentsTotal > 0 -> (segmentsDone.toFloat() / segmentsTotal).coerceIn(0f, 1f)
            expectedBytes != null && expectedBytes > 0 -> (bytes.toFloat() / expectedBytes).coerceIn(0f, 1f)
            else -> 0f
        }

    /** Bytes still to come, for the free-space check. */
    val remainingBytes: Long
        get() = if (isDone) 0 else ((expectedBytes ?: 0L) - bytes).coerceAtLeast(0L)

    companion object {
        val ACTIVE = setOf(DownloadStatus.Queued, DownloadStatus.Downloading, DownloadStatus.WaitingWifi, DownloadStatus.WaitingServer)
    }
}
