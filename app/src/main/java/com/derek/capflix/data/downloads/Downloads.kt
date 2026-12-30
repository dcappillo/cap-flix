package com.derek.capflix.data.downloads

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import com.derek.capflix.CapFlixApp
import com.derek.capflix.data.Item
import com.derek.capflix.data.MediaSource
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

/**
 * Everything the screens and the player need about downloads: start one,
 * cancel or delete it, find the file for a title, save where you stopped
 * watching. The actual downloading happens in [DownloadWorker], one title at
 * a time.
 */
object Downloads {
    private lateinit var app: Context
    lateinit var store: DownloadStore
        private set

    fun init(context: Context) {
        app = context.applicationContext
        store = DownloadStore(File(app.filesDir, "downloads.json"), CapFlixApp.api.json)
    }

    /**
     * Subtitles, posters and in-progress downloads on phones older than
     * Android 11 live in the app's own folder. Finished videos on Android 11+
     * go to the phone's Movies folder (see [PublicMovies]).
     */
    val dir: File
        get() = (app.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: app.filesDir).resolve("downloads").apply { mkdirs() }

    /** The finished video: in Movies if it was saved there, else in the app's folder. */
    fun fileFor(r: DownloadRecord): File = r.publicPath?.let { File(it) } ?: File(dir, r.file)
    fun partFor(r: DownloadRecord) = File(dir, r.file + ".part")
    fun extraFile(name: String) = File(dir, name)

    /** The finished download for this title, if the file is really there. */
    fun completed(itemId: String): DownloadRecord? =
        store[itemId]?.takeIf { it.isDone && fileFor(it).exists() }

    fun hasCompleted(): Boolean = store.records().any { it.isDone }

    // ---- storage -------------------------------------------------------------

    fun freeBytes(): Long = runCatching { StatFs(dir.path).availableBytes }.getOrDefault(0L)

    fun usedBytes(): Long = store.records().sumOf { r ->
        when {
            r.isDone -> fileFor(r).length()
            r.publicUri != null -> PublicMovies.length(app, Uri.parse(r.publicUri)).coerceAtLeast(0)
            else -> partFor(r).length()
        }
    }

    /** Space the queue still needs on top of what's already on the phone. */
    fun queuedBytes(): Long = store.records().filter { it.isActive }.sumOf { it.remainingBytes }

    /** Null if it fits, else a sentence saying why not. */
    fun spaceProblem(newBytes: Long): String? {
        val free = freeBytes()
        val need = newBytes + queuedBytes() + DownloadMath.RESERVE_BYTES
        if (need <= free) return null
        return "This needs about ${DownloadMath.formatBytes(newBytes)}, and the phone has " +
            "${DownloadMath.formatBytes((free - queuedBytes()).coerceAtLeast(0))} free after what's already downloading. " +
            "Pick a smaller size or delete something first."
    }

    // ---- network -------------------------------------------------------------

    /** True when the phone has Wi-Fi (or a cable) with internet, Tailscale on or off. */
    fun onWifi(): Boolean {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return false
        @Suppress("DEPRECATION")
        return cm.allNetworks.any { n ->
            val c = cm.getNetworkCapabilities(n) ?: return@any false
            !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) &&
                c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
    }

    fun isOnline(): Boolean {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return false
        val c = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    // ---- starting and stopping ------------------------------------------------

    /** The file to download for a title: the version picked on the detail screen, else the first. */
    fun sourceFor(item: Item, mediaSourceId: String?): MediaSource? =
        item.mediaSources.firstOrNull { it.id == mediaSourceId } ?: item.mediaSources.firstOrNull()

    fun options(item: Item, mediaSourceId: String?): List<QualityOption> {
        val ms = sourceFor(item, mediaSourceId)
        return DownloadMath.offeredQualities(ms?.size, ms?.bitrate, ms?.runTimeTicks ?: item.runTimeTicks)
    }

    /** The size this title will actually use: the one picked, or the original if that size isn't offered for it. */
    fun resolveQuality(item: Item, mediaSourceId: String?, wanted: DownloadQuality): QualityOption {
        val opts = options(item, mediaSourceId)
        return opts.firstOrNull { it.quality == wanted } ?: opts.first()
    }

    /**
     * Queue titles for download. Returns a sentence if they won't fit on the
     * phone (nothing is queued then), or null once they're queued.
     */
    fun enqueue(items: List<Pair<Item, String?>>, wanted: DownloadQuality): String? {
        val fresh = items.filter { (it, _) -> store[it.id].let { r -> r == null || r.status == DownloadStatus.Failed } }
        if (fresh.isEmpty()) return null
        val plans = fresh.mapNotNull { (item, msId) ->
            val ms = sourceFor(item, msId) ?: return@mapNotNull null
            Triple(item, ms, resolveQuality(item, ms.id, wanted))
        }
        if (plans.isEmpty()) return "Jellyfin has no file for this title."
        spaceProblem(plans.sumOf { it.third.bytes ?: 0L })?.let { return it }

        val now = System.currentTimeMillis()
        plans.forEachIndexed { i, (item, ms, opt) ->
            store[item.id]?.let { deleteFiles(it) }
            val name = if (item.isEpisode) "${item.seriesName ?: "Show"} ${item.episodeCode.replace(" ", "")} ${item.name}"
            else listOfNotNull(item.name, item.year?.let { "($it)" }).joinToString(" ")
            val ext = if (opt.quality.isOriginal) DownloadMath.extensionFor(ms.container) else "ts"
            val audio = if (opt.quality.isOriginal) null else preferredAudio(ms)
            store.put(
                DownloadRecord(
                    itemId = item.id, item = item, mediaSourceId = ms.id, quality = opt.quality,
                    audioStreamIndex = audio,
                    file = DownloadMath.safeName(name) + " - " + item.id.take(8) + "." + ext,
                    expectedBytes = opt.bytes, playSessionId = UUID.randomUUID().toString(),
                    addedAt = now + i,   // keeps a season in episode order
                )
            )
        }
        CapFlixApp.session.downloadQuality = wanted.name
        DownloadWorker.kick(app)
        return null
    }

    /** The audio track a smaller copy keeps: your language if the file has it, else its default. */
    private fun preferredAudio(ms: MediaSource): Int? {
        val audio = ms.streams.filter { it.type == "Audio" }
        val pref = CapFlixApp.session.audioLanguage
        return (audio.firstOrNull { pref.isNotEmpty() && (it.language ?: "").equals(pref, true) } ?: audio.firstOrNull())?.index
    }

    fun retry(itemId: String) {
        store.update(itemId) { it.copy(status = DownloadStatus.Queued, error = null) }
        DownloadWorker.kick(app)
    }

    /** Try waiting downloads again right away (network came back, a setting changed). */
    fun resume() {
        if (store.records().any { it.isActive }) DownloadWorker.kick(app)
    }

    /** Cancel a download or delete a finished one. Only the copy on the phone is removed. */
    fun delete(itemId: String) {
        val r = store.remove(itemId) ?: return
        deleteFiles(r)
    }

    fun deleteSeries(seriesId: String) {
        store.records().filter { it.item.seriesId == seriesId }.forEach { delete(it.itemId) }
    }

    fun deleteAll() {
        store.records().forEach { deleteFiles(it) }
        store.clear()
        dir.listFiles()?.forEach { it.delete() }
    }

    fun deleteFiles(r: DownloadRecord) {
        r.publicUri?.let { PublicMovies.delete(app, Uri.parse(it)) }
        File(dir, r.file).delete()
        partFor(r).delete()
        r.subs.forEach { extraFile(it.file).delete() }
        r.poster?.let { extraFile(it).delete() }
        r.still?.let { extraFile(it).delete() }
    }

    // ---- playing -------------------------------------------------------------

    /**
     * The file description the player should use for a download. A smaller copy
     * only has one audio track and its subtitles sit next to it as files, so
     * the player is told exactly that, and its menus line up with what VLC sees.
     */
    fun playableSource(r: DownloadRecord, fresh: Item?): MediaSource {
        val base = fresh?.mediaSources?.firstOrNull { it.id == r.mediaSourceId }
            ?: r.item.mediaSources.firstOrNull { it.id == r.mediaSourceId }
            ?: r.item.mediaSources.firstOrNull()
            ?: MediaSource(id = r.mediaSourceId)
        val saved = r.subs.map { it.index }.toSet()
        val streams = if (r.quality.isOriginal) {
            base.streams.filter { it.type != "Subtitle" || !it.isExternal || it.index in saved }
        } else {
            val video = base.streams.filter { it.type == "Video" }.take(1)
            val audio = base.streams.filter { it.type == "Audio" }
                .let { a -> a.filter { it.index == r.audioStreamIndex }.ifEmpty { a.take(1) } }
            val subs = base.streams.filter { it.type == "Subtitle" && it.index in saved }.map { it.copy(isExternal = true) }
            video + audio + subs
        }
        return base.copy(streams = streams, container = if (r.quality.isOriginal) base.container else "ts")
    }

    /** The next downloaded episode of the same show, for autoplay with no connection. */
    fun nextEpisode(after: Item): DownloadRecord? {
        val sid = after.seriesId ?: return null
        val here = (after.parentIndexNumber ?: 0) * 10_000 + (after.indexNumber ?: 0)
        return store.records()
            .filter { it.isDone && it.item.seriesId == sid && fileFor(it).exists() }
            .map { it to (it.item.parentIndexNumber ?: 0) * 10_000 + (it.item.indexNumber ?: 0) }
            .filter { it.second > here }
            .minByOrNull { it.second }?.first
    }

    /** Remember where you stopped in a download. [synced] says whether Jellyfin heard it too. */
    fun savePosition(itemId: String, positionMs: Long, lengthMs: Long, synced: Boolean) {
        val played = DownloadMath.isPlayed(positionMs, lengthMs)
        store.update(itemId) {
            it.copy(
                positionMs = if (played) 0 else positionMs, played = played,
                positionAt = System.currentTimeMillis(), needsSync = !synced,
            )
        }
    }

    /** Send Jellyfin anything you watched with no connection. Safe to call any time. */
    fun syncPending() {
        if (!CapFlixApp.session.isSignedIn) return
        val pending = store.records().filter { it.needsSync && it.positionAt != null }
        if (pending.isEmpty()) return
        CapFlixApp.appScope.launch {
            for (r in pending) {
                runCatching {
                    CapFlixApp.api.updateUserData(r.itemId, r.positionMs * 10_000, r.played, DownloadMath.isoUtc(r.positionAt!!))
                }.onSuccess { store.update(r.itemId) { cur -> if (cur.positionAt == r.positionAt) cur.copy(needsSync = false) else cur } }
            }
        }
    }
}
