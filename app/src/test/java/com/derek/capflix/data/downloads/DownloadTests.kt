package com.derek.capflix.data.downloads

import com.derek.capflix.data.Item
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import kotlin.test.*

/** Run with: gradlew test (no phone needed). */
class DownloadTests {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }

    // Trimmed from the shape Jellyfin 10.11 returns for /Items/{id}.
    private val movieJson = """
    {"Name":"Heat","Id":"a1b2c3d4e5f6a7b8c9d0","Type":"Movie","ProductionYear":1995,"RunTimeTicks":102000000000,
     "UserData":{"PlaybackPositionTicks":36000000000,"Played":false,"IsFavorite":true,"LastPlayedDate":"2026-12-20T03:04:05.1234567Z"},
     "MediaSources":[{"Id":"ms1","Name":"Heat","Container":"mov,mp4,m4a,3gp,3g2,mj2","Size":24000000000,"Bitrate":18800000,
       "MediaStreams":[
         {"Type":"Video","Index":0,"Codec":"hevc","Width":3840,"Height":2160,"VideoRangeType":"HDR10"},
         {"Type":"Audio","Index":1,"Codec":"truehd","Language":"eng","Channels":8},
         {"Type":"Audio","Index":2,"Codec":"ac3","Language":"ita","Channels":6},
         {"Type":"Subtitle","Index":3,"Codec":"pgssub","Language":"eng","IsTextSubtitleStream":false},
         {"Type":"Subtitle","Index":4,"Codec":"subrip","Language":"eng","IsTextSubtitleStream":true},
         {"Type":"Subtitle","Index":5,"Codec":"subrip","Language":"eng","IsExternal":true,"IsTextSubtitleStream":true}]}]}
    """.trimIndent()

    @Test fun formatsBytes() {
        assertEquals("512 B", DownloadMath.formatBytes(512))
        assertEquals("1.5 MB", DownloadMath.formatBytes(1_500_000))
        assertEquals("24.0 GB", DownloadMath.formatBytes(24_000_000_000))
        assertEquals("120 GB", DownloadMath.formatBytes(120_000_000_000))
    }

    @Test fun estimatesSizes() {
        // 1 hour at 8 Mbps + 192 kbps audio = 3.69 GB
        assertEquals(3_686_400_000, DownloadMath.estimateBytes(8_192_000, 36_000_000_000))
        assertNull(DownloadMath.estimateBytes(8_000_000, null))
    }

    @Test fun offersOnlySmallerCopies() {
        val big = DownloadMath.offeredQualities(24_000_000_000, 18_800_000, 102_000_000_000)
        assertEquals(DownloadQuality.entries.toList(), big.map { it.quality })
        // A small 720p episode: only copies that save real space are offered.
        val small = DownloadMath.offeredQualities(700_000_000, 2_600_000, 25_200_000_000)
        assertEquals(listOf(DownloadQuality.Original, DownloadQuality.Small), small.map { it.quality })
        // Unknown size: work it out from the bitrate.
        val est = DownloadMath.offeredQualities(null, 10_000_000, 36_000_000_000)
        assertEquals(4_500_000_000, est.first().bytes)
    }

    @Test fun parsesJellyfinHls() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=8384000,AVERAGE-BANDWIDTH=8384000,VIDEO-RANGE=SDR,CODECS="hvc1.1.4.L120,mp4a.40.2",RESOLUTION=1920x800,FRAME-RATE=23.976
            main.m3u8?DeviceId=abc-dl&MediaSourceId=ms1&VideoCodec=hevc,h264&ApiKey=tok
        """.trimIndent()
        val masterUrl = "http://derek:8096/Videos/a1b2/master.m3u8?MediaSourceId=ms1&ApiKey=tok"
        val variant = DownloadMath.parseVariantUrl(master)!!
        val media = DownloadMath.resolve(masterUrl, variant)
        assertEquals("http://derek:8096/Videos/a1b2/main.m3u8?DeviceId=abc-dl&MediaSourceId=ms1&VideoCodec=hevc,h264&ApiKey=tok", media)
        val playlist = """
            #EXTM3U
            #EXT-X-PLAYLIST-TYPE:VOD
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:6
            #EXT-X-MEDIA-SEQUENCE:0
            #EXTINF:6.0000, nodesc
            hls1/main/0.ts?DeviceId=abc-dl&runtimeTicks=0&actualSegmentLengthTicks=60000000
            #EXTINF:6.0000, nodesc
            hls1/main/1.ts?DeviceId=abc-dl&runtimeTicks=60000000&actualSegmentLengthTicks=60000000
            #EXTINF:2.5000, nodesc
            hls1/main/2.ts?DeviceId=abc-dl&runtimeTicks=120000000&actualSegmentLengthTicks=25000000
            #EXT-X-ENDLIST
        """.trimIndent()
        val segs = DownloadMath.parseSegments(playlist).map { DownloadMath.resolve(media, it) }
        assertEquals(3, segs.size)
        assertEquals("http://derek:8096/Videos/a1b2/hls1/main/1.ts?DeviceId=abc-dl&runtimeTicks=60000000&actualSegmentLengthTicks=60000000", segs[1])
    }

    @Test fun neverPicksAnAudioOnlyVariant() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=192000,CODECS="mp4a.40.2"
            audio.m3u8?a=1
            #EXT-X-STREAM-INF:BANDWIDTH=4192000,AVERAGE-BANDWIDTH=9999999,RESOLUTION=1280x534,CODECS="avc1.640028,mp4a.40.2"
            main.m3u8?v=720
            #EXT-X-STREAM-INF:BANDWIDTH=2192000,RESOLUTION=854x356,CODECS="avc1.64001f,mp4a.40.2"
            main.m3u8?v=480
        """.trimIndent()
        assertEquals("main.m3u8?v=720", DownloadMath.parseVariantUrl(master))
        assertEquals("only.m3u8", DownloadMath.parseVariantUrl("#EXTM3U\nonly.m3u8"))
    }

    @Test fun findsTheFmp4InitPiece() {
        val media = "#EXTM3U\n#EXT-X-MAP:URI=\"hls1/main/-1.mp4?x=1\"\n#EXTINF:6.0,\nhls1/main/0.mp4?x=1\n#EXT-X-ENDLIST"
        assertEquals("hls1/main/-1.mp4?x=1", DownloadMath.parseInitSegment(media))
        assertEquals(listOf("hls1/main/0.mp4?x=1"), DownloadMath.parseSegments(media))
        assertNull(DownloadMath.parseInitSegment("#EXTM3U\n#EXTINF:6.0,\n0.ts"))
    }

    @Test fun resolvesOddAddresses() {
        assertEquals("http://derek:8096/Videos/a/hls1/main/0.ts?x=a|b", DownloadMath.resolve("http://derek:8096/Videos/a/main.m3u8?y=1", "hls1/main/0.ts?x=a|b"))
        assertEquals("http://derek:8096/x/0.ts?x=a|b", DownloadMath.resolve("http://derek:8096/Videos/a/main.m3u8?y=1", "/x/0.ts?x=a|b"))
    }

    @Test fun readsContentRange() {
        assertEquals(24_000_000_000, DownloadMath.contentRangeTotal("bytes 1000-23999999999/24000000000"))
        assertNull(DownloadMath.contentRangeTotal("bytes */*"))
        assertNull(DownloadMath.contentRangeTotal(null))
    }

    @Test fun picksTheNewerWatchSpot() {
        val server = DownloadMath.parseIsoMs("2026-12-20T03:04:05.1234567Z")!!
        // Watched on the plane after the server last heard: phone wins.
        assertEquals(1_800_000, DownloadMath.chooseResumeMs(36_000_000_000, server, 1_800_000, server + 60_000, false))
        // Watched on the TV since: server wins.
        assertEquals(3_600_000, DownloadMath.chooseResumeMs(36_000_000_000, server, 1_800_000, server - 60_000, false))
        // Finished on the phone: start over.
        assertEquals(0, DownloadMath.chooseResumeMs(36_000_000_000, server, 0, server + 1, true))
        // Never played on the phone: server.
        assertEquals(3_600_000, DownloadMath.chooseResumeMs(36_000_000_000, null, 0, null, false))
        assertTrue(DownloadMath.isPlayed(95_000, 100_000)); assertFalse(DownloadMath.isPlayed(50_000, 100_000))
    }

    @Test fun namesFiles() {
        assertEquals("mp4", DownloadMath.extensionFor("mov,mp4,m4a,3gp,3g2,mj2"))
        assertEquals("mkv", DownloadMath.extensionFor("mkv"))
        assertEquals("mkv", DownloadMath.extensionFor("matroska,webm"))
        assertEquals("avi", DownloadMath.extensionFor("avi"))
        assertEquals("Spider-Man Into the Spider-Verse (2018)", DownloadMath.safeName("Spider-Man: Into the Spider-Verse (2018)"))
        assertEquals("AC DC Live", DownloadMath.safeName("AC/DC: Live"))
    }

    @Test fun namesFilesForTheMoviesFolder() {
        assertEquals("Heat (1995).mkv", DownloadMath.publicName(false, "Heat", 1995, null, null, null, "mkv"))
        assertEquals("The Office S02E05 - Halloween.ts", DownloadMath.publicName(true, "Halloween", 2005, "The Office", 2, 5, "ts"))
        assertEquals("Mr. Robot S01E01 - eps1.0_hellofriend.mov.mp4",
            DownloadMath.publicName(true, "eps1.0_hellofriend.mov", null, "Mr. Robot", 1, 1, "mp4"))
    }

    @Test fun storeSurvivesARestart() {
        val dir = Files.createTempDirectory("cf").toFile()
        val f = File(dir, "downloads.json")
        val item = json.decodeFromString<Item>(movieJson)
        val store = DownloadStore(f, json)
        store.put(DownloadRecord(itemId = item.id, item = item, mediaSourceId = "ms1", file = "Heat (1995) - a1b2c3d4.mp4",
            expectedBytes = 24_000_000_000, addedAt = 1))
        store.update(item.id) { it.copy(status = DownloadStatus.Downloading, bytes = 5_000_000_000) }
        store.update(item.id, persist = false) { it.copy(bytes = 6_000_000_000) }   // not written yet

        val again = DownloadStore(f, json)
        val r = again[item.id]!!
        assertEquals(DownloadStatus.Queued, r.status, "a download cut off by the app closing goes back in the queue")
        assertEquals(5_000_000_000, r.bytes)
        assertEquals("Heat", r.item.name)
        assertEquals(6, r.item.mediaSources.first().streams.size)
        assertEquals("2026-12-20T03:04:05.1234567Z", r.item.userData?.lastPlayed)
        assertEquals(5f / 24f, r.fraction, 0.0001f)

        again.update(item.id) { null }
        assertTrue(DownloadStore(f, json).records().isEmpty())
    }

    @Test fun smallerCopyTellsThePlayerExactlyWhatsInTheFile() {
        val item = json.decodeFromString<Item>(movieJson)
        val rec = DownloadRecord(itemId = item.id, item = item, mediaSourceId = "ms1", quality = DownloadQuality.High,
            audioStreamIndex = 1, file = "x.ts", subs = listOf(LocalSub(4, "subrip", "x.4.srt"), LocalSub(5, "subrip", "x.5.srt")))
        val ms = Downloads.playableSource(rec, null)
        assertEquals(listOf("Video", "Audio", "Subtitle", "Subtitle"), ms.streams.map { it.type })
        assertEquals(1, ms.streams.first { it.type == "Audio" }.index)
        assertTrue(ms.streams.filter { it.type == "Subtitle" }.all { it.isExternal }, "saved subtitle files are loaded beside the video")
        assertEquals("ts", ms.container)

        // The original keeps every track; only the separate subtitle file it saved is listed as external.
        val orig = Downloads.playableSource(rec.copy(quality = DownloadQuality.Original, subs = listOf(LocalSub(5, "subrip", "x.5.srt"))), null)
        assertEquals(6, orig.streams.size)
        val none = Downloads.playableSource(rec.copy(quality = DownloadQuality.Original, subs = emptyList()), null)
        assertEquals(5, none.streams.size, "an external subtitle that wasn't saved isn't offered")
    }
}
