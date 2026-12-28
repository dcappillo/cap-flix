package com.derek.capflix.ui.downloads

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.derek.capflix.data.downloads.DownloadMath
import com.derek.capflix.data.downloads.DownloadRecord
import com.derek.capflix.data.downloads.DownloadStatus
import com.derek.capflix.data.downloads.Downloads
import com.derek.capflix.ui.components.Art
import com.derek.capflix.ui.components.ProgressBar
import com.derek.capflix.ui.components.formatMinutes
import com.derek.capflix.ui.theme.Bolt
import com.derek.capflix.ui.theme.Coral
import com.derek.capflix.ui.theme.Cream
import com.derek.capflix.ui.theme.Muted
import com.derek.capflix.ui.theme.Night

/**
 * Everything saved on the phone: tap to play (no connection needed), or
 * manage a download. Movies first, then each show with its episodes.
 */
@Composable
fun DownloadsScreen(play: (String) -> Unit) {
    val all by rememberDownloads()
    var manage by remember { mutableStateOf<DownloadRecord?>(null) }
    var deleteShow by remember { mutableStateOf<Pair<String, String>?>(null) }   // series id to name
    val online = remember { Downloads.isOnline() }

    // Send Jellyfin anything watched with no connection, and wake up waiting downloads.
    LaunchedEffect(Unit) {
        Downloads.syncPending()
        Downloads.resume()
    }

    val records = all.values.sortedBy { it.addedAt }
    val movies = records.filter { !it.item.isEpisode }
    val shows = records.filter { it.item.isEpisode }
        .groupBy { it.item.seriesId ?: it.item.seriesName ?: "" }
        .toList()
        .sortedBy { (_, eps) -> eps.first().item.seriesName ?: "" }
    val used = remember(all) { Downloads.usedBytes() }
    val free = remember(all) { Downloads.freeBytes() }

    Column(Modifier.fillMaxSize().background(Night).statusBarsPadding()) {
        Text("Downloads", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(start = 16.dp, top = 14.dp))
        Text(
            "${DownloadMath.formatBytes(used)} on this phone · ${DownloadMath.formatBytes(free)} free",
            style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.padding(start = 16.dp, top = 2.dp, bottom = 8.dp),
        )
        if (!online) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.CloudOff, null, tint = Cream, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("No connection. Your downloads still play.", style = MaterialTheme.typography.bodySmall, color = Cream)
            }
        }

        if (records.isEmpty()) {
            Empty()
        } else LazyColumn(Modifier.fillMaxSize()) {
            if (movies.isNotEmpty()) {
                item { Header("Movies") }
                items(movies, key = { it.itemId }) { r -> DownloadRow(r, onPlay = { play(r.itemId) }, onManage = { manage = r }) }
            }
            shows.forEach { (sid, eps) ->
                val name = eps.first().item.seriesName ?: "Show"
                item(key = "show-$sid") {
                    val size = eps.sumOf { if (it.isDone) it.bytes else 0L }
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                (if (eps.size == 1) "1 episode" else "${eps.size} episodes") + if (size > 0) " · ${DownloadMath.formatBytes(size)}" else "",
                                style = MaterialTheme.typography.bodySmall, color = Muted,
                            )
                        }
                        IconButton(onClick = { deleteShow = sid to name }) { Icon(Icons.Outlined.Delete, "Delete all of $name", tint = Muted) }
                    }
                }
                val sorted = eps.sortedWith(compareBy({ it.item.parentIndexNumber ?: 0 }, { it.item.indexNumber ?: 0 }))
                items(sorted, key = { it.itemId }) { r -> DownloadRow(r, onPlay = { play(r.itemId) }, onManage = { manage = r }) }
            }
            item { Spacer(Modifier.height(32.dp)) }
        }
    }

    manage?.let { r -> ManageDownloadDialog(all[r.itemId] ?: r) { manage = null } }
    deleteShow?.let { (sid, name) ->
        AlertDialog(
            onDismissRequest = { deleteShow = null }, containerColor = Night,
            title = { Text("Delete all of $name?") },
            text = { Text("This removes every downloaded episode of $name from your phone, and cancels any still downloading. They stay on your PC.", color = Cream) },
            confirmButton = {
                TextButton(onClick = {
                    // Shows grouped by name (no series id) are deleted one by one.
                    val ids = all.values.filter { (it.item.seriesId ?: it.item.seriesName ?: "") == sid }.map { it.itemId }
                    ids.forEach { Downloads.delete(it) }
                    deleteShow = null
                }) { Text("Delete", color = Coral, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { deleteShow = null }) { Text("Keep", color = Cream) } },
        )
    }
}

@Composable
private fun Header(text: String) {
    Text(text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp))
}

@Composable
private fun Empty() {
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Outlined.Download, null, tint = Muted, modifier = Modifier.size(48.dp))
        Spacer(Modifier.height(12.dp))
        Text("Nothing downloaded yet", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(6.dp))
        Text(
            "Tap Download on a movie, an episode or a whole season to watch it on your phone with no connection.",
            color = Muted, textAlign = TextAlign.Center,
        )
    }
}

private fun localImage(name: String?): String? =
    name?.let { Downloads.extraFile(it) }?.takeIf { it.exists() }?.let { Uri.fromFile(it).toString() }

@Composable
private fun DownloadRow(r: DownloadRecord, onPlay: () -> Unit, onManage: () -> Unit) {
    val item = r.item
    Row(
        Modifier.fillMaxWidth().clickable { if (r.isDone) onPlay() else onManage() }.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val thumb = Modifier.clip(RoundedCornerShape(5.dp))
        Box(if (item.isEpisode) thumb.width(120.dp).aspectRatio(16f / 9f) else thumb.width(60.dp).aspectRatio(2f / 3f)) {
            Art(localImage(if (item.isEpisode) r.still ?: r.poster else r.poster), item.name, Modifier.fillMaxSize())
            if (r.isDone) Icon(Icons.Filled.PlayArrow, null, tint = Color.White,
                modifier = Modifier.align(Alignment.Center).size(28.dp).background(Color.Black.copy(.45f), CircleShape).padding(3.dp))
            if (r.isDone && !r.played && r.positionMs > 0 && (item.runTimeTicks ?: 0) > 0) {
                ProgressBar((r.positionMs * 10_000f / item.runTimeTicks!!).coerceIn(0f, 1f), Modifier.align(Alignment.BottomCenter))
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            val title = if (item.isEpisode) "${item.episodeCode}  ${item.name}" else item.name
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val extra = if (item.isMovie) listOfNotNull(item.year?.toString(), item.runtimeMinutes?.let { formatMinutes(it) }).joinToString(" · ")
            else item.runtimeMinutes?.let { formatMinutes(it) } ?: ""
            if (extra.isNotEmpty()) Text(extra, style = MaterialTheme.typography.bodySmall, color = Muted)
            Text(
                statusLine(r), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = when (r.status) { DownloadStatus.Failed -> Coral; DownloadStatus.Downloading -> Bolt; else -> Muted },
            )
            if (r.status == DownloadStatus.Downloading && r.fraction > 0f) {
                Spacer(Modifier.height(5.dp))
                Box(Modifier.fillMaxWidth(.9f).clip(RoundedCornerShape(2.dp))) { ProgressBar(r.fraction) }
            }
        }
        IconButton(onClick = onManage) {
            if (r.isDone) Icon(Icons.Outlined.Delete, "Delete download", tint = Muted) else DownloadIcon(r, 22.dp)
        }
    }
}
