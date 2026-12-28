package com.derek.capflix.player

import android.media.MediaCodecList
import com.derek.capflix.data.MediaSource

/** What this phone's video hardware can do. */
object DeviceCaps {
    val dolbyVision: Boolean by lazy {
        runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                !info.isEncoder && info.supportedTypes.any { it.equals("video/dolby-vision", true) }
            }
        }.getOrDefault(false)
    }

    /** Dolby Vision profile 5 has no normal-color layer: without DV support the picture is purple/green. */
    fun needsDolbyVisionFix(ms: MediaSource): Boolean {
        val range = ms.streams.firstOrNull { it.type == "Video" }?.videoRangeType?.uppercase() ?: return false
        if (range != "DOVI") return false   // DOVIWithHDR10 etc. fall back fine
        return !dolbyVision
    }
}
