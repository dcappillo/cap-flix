package com.derek.capflix.data.downloads

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import com.derek.capflix.data.Item
import java.io.File
import java.io.FileOutputStream

/**
 * Saves downloaded videos in the phone's normal Movies folder
 * (Movies/Cap Flix, with a folder per show), where file apps and other video
 * players can see them, and where they stay if Cap Flix is uninstalled.
 *
 * Android 11 and newer let an app add its own videos there with no storage
 * permission. Older phones keep downloads in the app's own folder.
 */
object PublicMovies {
    const val FOLDER = "Cap Flix"

    val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    private fun collection(): Uri = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    /** Movies/Cap Flix/ for a movie, Movies/Cap Flix/<Show>/ for an episode. */
    fun relativePath(item: Item): String {
        val base = Environment.DIRECTORY_MOVIES + "/" + FOLDER + "/"
        return if (item.isEpisode) base + DownloadMath.safeName(item.seriesName ?: "Show") + "/" else base
    }

    fun displayName(item: Item, ext: String): String = DownloadMath.publicName(
        isEpisode = item.isEpisode, name = item.name, year = item.year, seriesName = item.seriesName,
        season = item.parentIndexNumber, episode = item.indexNumber, ext = ext,
    )

    private fun mime(ext: String) = when (ext) {
        "mp4" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "avi" -> "video/x-msvideo"
        "ts" -> "video/mp2t"
        else -> "video/x-matroska"
    }

    /** A new, hidden (pending) entry to download into. Null if Android said no. */
    fun create(context: Context, item: Item, ext: String): Uri? {
        if (!supported) return null
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName(item, ext))
            put(MediaStore.MediaColumns.MIME_TYPE, mime(ext))
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath(item))
            put(MediaStore.MediaColumns.IS_PENDING, 1)   // hidden from galleries until it's finished
        }
        return runCatching { context.contentResolver.insert(collection(), values) }.getOrNull()
    }

    /** Bytes saved so far, or -1 if the entry is gone (deleted in a file app). */
    fun length(context: Context, uri: Uri): Long =
        runCatching { context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull() ?: -1L

    /** Open for writing, cut back to [keep] bytes, positioned at the end. */
    fun openAt(context: Context, uri: Uri, keep: Long): FileOutputStream {
        val pfd = context.contentResolver.openFileDescriptor(uri, "rw") ?: throw java.io.IOException("Couldn't open the file in Movies")
        val out = ParcelFileDescriptor.AutoCloseOutputStream(pfd)
        out.channel.truncate(keep)
        out.channel.position(keep)
        return out
    }

    /** Make it visible to other apps, and return its path for the player. */
    fun publish(context: Context, uri: Uri, item: Item): String? {
        context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return pathOf(context, uri, item)
    }

    @Suppress("DEPRECATION")
    private fun pathOf(context: Context, uri: Uri, item: Item): String? {
        val cols = arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH)
        return runCatching {
            context.contentResolver.query(uri, cols, null, null, null)?.use { c ->
                if (!c.moveToFirst()) return@use null
                c.getString(0)?.takeIf { it.isNotBlank() }
                    ?: File(Environment.getExternalStorageDirectory(), (c.getString(2) ?: relativePath(item)) + c.getString(1)).path
            }
        }.getOrNull()
    }

    fun delete(context: Context, uri: Uri) {
        runCatching { context.contentResolver.delete(uri, null, null) }
    }
}
