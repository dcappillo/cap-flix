package com.derek.capflix.data.downloads

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.derek.capflix.CapFlixApp
import com.derek.capflix.data.ApiException
import com.derek.capflix.data.Item
import com.derek.capflix.data.MediaSource
import com.derek.capflix.ui.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit

/**
 * Works through the download queue one title at a time, so a whole season
 * doesn't start twenty conversions on the PC at once.
 *
 * Every download can pick up where it stopped: an original file continues
 * from the last byte saved (an HTTP range request), and a smaller copy from
 * the last piece saved. So a dropped connection, a phone restart or Android
 * pausing the work only costs the piece that was in flight.
 */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val api = CapFlixApp.api
    private val session = CapFlixApp.session
    private val store = Downloads.store

    /** The normal client, with more patience: the PC may need a while to convert a piece. */
    private val http: OkHttpClient = api.http.newBuilder()
        .readTimeout(2, TimeUnit.MINUTES)
        .build()

    private class Cancelled : Exception()
    private sealed class Outcome {
        data object Done : Outcome()
        data object Skipped : Outcome()
        data class Wait(val status: DownloadStatus, val message: String) : Outcome()
        data class Fail(val message: String, val stopQueue: Boolean = false) : Outcome()
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        createChannel(applicationContext)
        var finished = 0
        var lastName = ""
        while (true) {
            val rec = next() ?: break
            if (!session.isSignedIn) {
                failAll("Sign in again to finish this download.")
                break
            }
            if (session.wifiOnlyDownloads && !Downloads.onWifi()) {
                markWaiting(DownloadStatus.WaitingWifi, "Waiting for Wi-Fi")
                return@withContext Result.retry()
            }
            store.update(rec.itemId) { it.copy(status = DownloadStatus.Downloading, error = null) }
            lastPercent = -2
            showProgress(rec.item, null)

            when (val o = downloadOne(rec)) {
                Outcome.Done -> { finished++; lastName = title(rec.item) }
                Outcome.Skipped -> {}
                is Outcome.Wait -> {
                    if (runAttemptCount >= MAX_ATTEMPTS) {
                        failAll("Couldn't reach your PC. Check that it's awake, then tap retry.")
                        break
                    }
                    markWaiting(o.status, o.message)
                    return@withContext Result.retry()
                }
                is Outcome.Fail -> {
                    store.update(rec.itemId) { it.copy(status = DownloadStatus.Failed, error = o.message) }
                    if (o.stopQueue) break
                }
            }
        }
        if (finished > 0) notifyFinished(finished, lastName)
        Result.success()
    }

    private fun next(): DownloadRecord? = store.records().firstOrNull { it.isActive }

    private fun markWaiting(status: DownloadStatus, message: String) {
        store.records().filter { it.isActive }.forEach { r ->
            store.update(r.itemId, persist = false) { it.copy(status = status, error = message) }
        }
        store.flush()
    }

    private fun failAll(message: String) {
        store.records().filter { it.isActive }.forEach { r ->
            store.update(r.itemId, persist = false) { it.copy(status = DownloadStatus.Failed, error = message) }
        }
        store.flush()
    }

    // ---- one title ----------------------------------------------------------

    private suspend fun downloadOne(start: DownloadRecord): Outcome {
        val id = start.itemId
        try {
            // Fresh details from the server (the queue may be days old), falling back to what we saved.
            val item = try {
                api.item(id)
            } catch (e: ApiException) {
                if (e.code == 404) return Outcome.Fail("This title isn't on your server anymore.")
                if (e.code == 401) return Outcome.Fail("Sign in again to finish this download.", stopQueue = true)
                return Outcome.Wait(DownloadStatus.WaitingServer, "Waiting for your PC")
            } catch (e: IOException) {
                return Outcome.Wait(DownloadStatus.WaitingServer, "Waiting for your PC")
            }
            val ms = item.mediaSources.firstOrNull { it.id == start.mediaSourceId } ?: item.mediaSources.firstOrNull()
                ?: return Outcome.Fail("Jellyfin has no file for this title.")
            var rec = store.update(id) { it.copy(item = item, mediaSourceId = ms.id) } ?: throw Cancelled()

            rec = saveExtras(rec, item, ms)
            rec = prepareTarget(rec)

            if (rec.quality.isOriginal) downloadOriginal(rec, item, ms) else downloadCopy(rec, item, ms)

            rec = store[id] ?: throw Cancelled()
            val now = System.currentTimeMillis()
            val publicUri = rec.publicUri
            if (publicUri != null) {
                // Show it in the Movies folder and remember its path for the player.
                val uri = Uri.parse(publicUri)
                val path = PublicMovies.publish(applicationContext, uri, rec.item)
                    ?: return Outcome.Fail("Couldn't save the file in your Movies folder.")
                val size = File(path).length().takeIf { it > 0 } ?: PublicMovies.length(applicationContext, uri)
                store.update(id) {
                    it.copy(status = DownloadStatus.Done, error = null, publicPath = path, bytes = size, expectedBytes = size, completedAt = now)
                }
            } else {
                val part = Downloads.partFor(rec)
                val dest = Downloads.fileFor(rec)
                dest.delete()
                if (!part.renameTo(dest)) return Outcome.Fail("Couldn't save the file on the phone.")
                store.update(id) {
                    it.copy(status = DownloadStatus.Done, error = null, bytes = dest.length(), expectedBytes = dest.length(), completedAt = now)
                }
            }
            if (!rec.quality.isOriginal) api.stopTranscode(rec.playSessionId, api.downloadDeviceId)
            return Outcome.Done
        } catch (e: Cancelled) {
            // You cancelled or deleted it while it was downloading: clear out everything it saved.
            val stem = start.file.substringBeforeLast('.')
            Downloads.dir.listFiles()?.filter { it.name.startsWith(stem) }?.forEach { it.delete() }
            if (!start.quality.isOriginal) api.stopTranscode(start.playSessionId, api.downloadDeviceId)
            return Outcome.Skipped
        } catch (e: CancellationException) {
            store.flush()   // Android paused the work: keep the progress, it resumes later.
            throw e
        } catch (e: ApiException) {
            return when (e.code) {
                401 -> Outcome.Fail("Sign in again to finish this download.", stopQueue = true)
                403 -> Outcome.Fail("Jellyfin said no. Check that your Jellyfin user may play videos that need converting.")
                404 -> Outcome.Fail("This title isn't on your server anymore.")
                else -> Outcome.Wait(DownloadStatus.WaitingServer, "Your PC had a problem (HTTP ${e.code}). Trying again soon.")
            }
        } catch (e: IOException) {
            store.flush()
            val msg = e.message ?: ""
            if (msg.contains("ENOSPC") || msg.contains("No space", true)) {
                return Outcome.Fail("The phone ran out of space.", stopQueue = true)
            }
            return Outcome.Wait(DownloadStatus.WaitingServer, "Connection lost. It picks up where it stopped.")
        } catch (e: Exception) {
            store.flush()
            return Outcome.Fail("Something went wrong: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /**
     * Where the video goes. On Android 11+ that's a new, hidden entry in the
     * phone's Movies folder, which shows up once it's finished. A download an
     * older version started in the app's own folder finishes there.
     */
    private fun prepareTarget(rec: DownloadRecord): DownloadRecord {
        if (!PublicMovies.supported) return rec
        val old = rec.publicUri?.let { Uri.parse(it) }
        if (old != null && PublicMovies.length(applicationContext, old) >= 0) return rec   // still there: resume into it
        if (old == null && Downloads.partFor(rec).length() > 0) return rec
        val ext = rec.file.substringAfterLast('.', "mkv")
        val uri = PublicMovies.create(applicationContext, rec.item, ext)
        // Starting fresh (a file deleted mid-download starts over; if Android won't create one, use the app's folder).
        return store.update(rec.itemId) {
            it.copy(publicUri = uri?.toString(), bytes = if (old != null) 0 else it.bytes, segmentsDone = if (old != null) 0 else it.segmentsDone)
        } ?: run {
            uri?.let { PublicMovies.delete(applicationContext, it) }
            throw Cancelled()
        }
    }

    /** Where the bytes go: the entry in Movies, or the .part file in the app's folder. */
    private inner class Sink(rec: DownloadRecord) {
        private val uri = rec.publicUri?.let { Uri.parse(it) }
        private val part = Downloads.partFor(rec)
        fun length(): Long = if (uri != null) PublicMovies.length(applicationContext, uri).coerceAtLeast(0) else part.length()
        /** Cut back to [keep] bytes and open for adding to the end. */
        fun open(keep: Long): FileOutputStream = if (uri != null) PublicMovies.openAt(applicationContext, uri, keep) else {
            RandomAccessFile(part, "rw").use { it.setLength(keep) }
            FileOutputStream(part, true)
        }
    }

    /** Poster, episode still, subtitles and intro times: small things saved once. */
    private suspend fun saveExtras(rec: DownloadRecord, item: Item, ms: MediaSource): DownloadRecord {
        val stem = rec.file.substringBeforeLast('.')
        var poster = rec.poster
        var still = rec.still
        if (poster == null) poster = api.poster(item, 600)?.let { fetchTo(it, "$stem.poster.jpg") }
        if (still == null && item.isEpisode) still = api.landscape(item, 640)?.let { fetchTo(it, "$stem.still.jpg") }

        val subs = rec.subs.toMutableList()
        if (subs.isEmpty()) {
            // An original file already carries its own subtitles; only the separate .srt files need saving.
            // A smaller copy carries none, so every text subtitle is saved next to it.
            val wanted = ms.streams.filter { s ->
                s.type == "Subtitle" && (s.isExternal || (!rec.quality.isOriginal && s.isText))
            }
            for (s in wanted) {
                val fmt = when (s.codec?.lowercase()) { "ass", "ssa" -> "ass"; "vtt", "webvtt" -> "vtt"; else -> "srt" }
                val name = "$stem.${s.index}.$fmt"
                fetchTo(api.subtitleUrl(item.id, ms.id, s.index, fmt), name)?.let { subs += LocalSub(s.index, s.codec, it) }
            }
        }
        val segs = rec.segments.ifEmpty { api.segments(item.id) }
        return store.update(rec.itemId) { it.copy(poster = poster, still = still, subs = subs, segments = segs) } ?: throw Cancelled()
    }

    /** Save a small file; null if it couldn't be fetched (it's optional). */
    private fun fetchTo(address: String, name: String): String? = runCatching {
        http.newCall(Request.Builder().url(address).build()).execute().use { r ->
            if (!r.isSuccessful) return@runCatching null
            val f = Downloads.extraFile(name)
            r.body?.byteStream()?.use { input -> FileOutputStream(f).use { input.copyTo(it) } } ?: return@runCatching null
            name
        }
    }.getOrNull()

    // ---- the original file ------------------------------------------------------

    private suspend fun downloadOriginal(rec: DownloadRecord, item: Item, ms: MediaSource) {
        val sink = Sink(rec)
        var have = sink.length()
        val expected = ms.size?.takeIf { it > 0 } ?: rec.expectedBytes
        if (expected != null && have == expected) return   // finished last time, just not renamed

        val req = Request.Builder().url(api.directUrl(item.id, ms.id, ms.container))
            .apply { if (have > 0) header("Range", "bytes=$have-") }
            .build()
        http.newCall(req).execute().use { r ->
            if (r.code == 416) {   // the server says we already have it all (or the file changed)
                if (expected != null && have >= expected) return
                sink.open(0).close()
                throw IOException("Restarting download")
            }
            if (!r.isSuccessful) throw ApiException(r.code, "HTTP ${r.code}")
            val resumed = r.code == 206 && have > 0
            if (!resumed) have = 0
            val total = if (r.code == 206) DownloadMath.contentRangeTotal(r.header("Content-Range")) ?: expected
            else r.body?.contentLength()?.takeIf { it > 0 } ?: expected
            store.update(rec.itemId) { it.copy(expectedBytes = total, bytes = have) } ?: throw Cancelled()

            val body = r.body ?: throw IOException("Empty response")
            body.byteStream().use { input ->
                sink.open(if (resumed) have else 0).use { out ->
                    val buf = ByteArray(256 * 1024)
                    var lastUi = 0L
                    var lastSave = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        have += n
                        val now = System.currentTimeMillis()
                        if (now - lastUi > 750) {
                            lastUi = now
                            val save = now - lastSave > 5_000
                            if (save) lastSave = now
                            store.update(rec.itemId, persist = save) { it.copy(bytes = have) } ?: throw Cancelled()
                            showProgress(item, total?.let { (have * 100 / it).toInt() })
                        }
                    }
                }
            }
            if (total != null && have < total) throw IOException("Connection closed early")
        }
    }

    // ---- a smaller copy -----------------------------------------------------------

    private suspend fun downloadCopy(rec: DownloadRecord, item: Item, ms: MediaSource) {
        val q = rec.quality
        val master = api.downloadHlsUrl(item.id, ms.id, rec.playSessionId, q.maxWidth, q.videoBitrate, rec.audioStreamIndex)
        val variant = DownloadMath.parseVariantUrl(api.fetchText(master)) ?: throw IOException("The PC sent an empty playlist")
        val mediaUrl = DownloadMath.resolve(master, variant)
        val playlist = api.fetchText(mediaUrl)
        val pieces = DownloadMath.parseSegments(playlist).map { DownloadMath.resolve(mediaUrl, it) }
        // fMP4 playlists start with an init piece that says what the video and audio are.
        val init = DownloadMath.parseInitSegment(playlist)?.let { DownloadMath.resolve(mediaUrl, it) }
        if (pieces.isEmpty()) throw IOException("The PC sent an empty playlist")

        val sink = Sink(rec)
        var done = rec.segmentsDone
        var committed = rec.bytes
        // Same pieces as last time? Then keep what's saved, minus any half-written piece.
        if (rec.segmentsTotal != pieces.size || sink.length() < committed || done == 0) { done = 0; committed = 0 }
        store.update(rec.itemId) { it.copy(segmentsDone = done, segmentsTotal = pieces.size, bytes = committed) } ?: throw Cancelled()

        var lastSave = 0L
        sink.open(committed).use { out ->
            if (done == 0 && init != null) {
                val head = http.newCall(Request.Builder().url(init).build()).execute().use { r ->
                    if (!r.isSuccessful) throw ApiException(r.code, "HTTP ${r.code}")
                    r.body?.bytes() ?: throw IOException("Empty piece")
                }
                out.write(head)
                out.flush()
                committed = head.size.toLong()
            }
            for (i in done until pieces.size) {
                currentCoroutineContext().ensureActive()
                val bytes = http.newCall(Request.Builder().url(pieces[i]).build()).execute().use { r ->
                    if (!r.isSuccessful) throw ApiException(r.code, "HTTP ${r.code}")
                    r.body?.bytes() ?: throw IOException("Empty piece")
                }
                out.write(bytes)
                out.flush()
                committed += bytes.size
                val now = System.currentTimeMillis()
                val save = now - lastSave > 5_000 || i == pieces.size - 1
                if (save) lastSave = now
                // A size estimate that firms up as pieces arrive.
                val estimate = committed * pieces.size / (i + 1)
                store.update(rec.itemId, persist = save) {
                    it.copy(segmentsDone = i + 1, bytes = committed, expectedBytes = estimate)
                } ?: throw Cancelled()
                showProgress(item, (i + 1) * 100 / pieces.size)
            }
        }
    }

    // ---- notifications ----------------------------------------------------------

    private fun title(item: Item) = if (item.isEpisode) "${item.seriesName ?: ""} ${item.episodeCode}".trim() else item.name

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        applicationContext, 0,
        Intent(applicationContext, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN, "downloads")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private var lastPercent = -2

    /**
     * Keeps the download going while the screen is off (a foreground
     * notification). If Android won't allow that right now, the download keeps
     * going anyway and picks up later if it gets paused.
     */
    private suspend fun showProgress(item: Item, percent: Int?) {
        val p = percent ?: -1
        if (p == lastPercent) return
        lastPercent = p
        val left = store.records().count { it.isActive }
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading ${title(item)}")
            .setContentText(if (left > 1) "${left - 1} more after this" else if (percent != null) "$percent%" else "Starting")
            .setProgress(100, percent ?: 0, percent == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .build()
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ForegroundInfo(NOTIFY_PROGRESS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTIFY_PROGRESS, n)
        runCatching { setForeground(info) }
    }

    private fun notifyFinished(count: Int, name: String) {
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(if (count == 1) "$name is downloaded" else "$count downloads finished")
            .setContentText("Ready to watch with no connection")
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()
        runCatching { NotificationManagerCompat.from(applicationContext).notify(NOTIFY_DONE, n) }
    }

    companion object {
        private const val WORK = "capflix-downloads"
        private const val CHANNEL = "downloads"
        private const val NOTIFY_PROGRESS = 41
        private const val NOTIFY_DONE = 42
        /** About 4 hours of trying (the wait grows by 30 seconds each time). */
        private const val MAX_ATTEMPTS = 30

        private fun createChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL) != null) return
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Progress of movies and episodes downloading to this phone"
            })
        }

        /**
         * Start the queue now. If it's already running, a follow-up run is lined
         * up behind it, so a title added in the last second is never missed.
         */
        fun kick(context: Context) {
            val app = context.applicationContext
            CapFlixApp.appScope.launch {
                val wm = WorkManager.getInstance(app)
                val running = runCatching { wm.getWorkInfosForUniqueWork(WORK).get() }.getOrDefault(emptyList())
                    .any { it.state == WorkInfo.State.RUNNING }
                val request = OneTimeWorkRequestBuilder<DownloadWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
                    .build()
                wm.enqueueUniqueWork(WORK, if (running) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE, request)
            }
        }
    }
}
