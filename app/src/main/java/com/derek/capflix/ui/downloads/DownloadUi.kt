package com.derek.capflix.ui.downloads

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.derek.capflix.CapFlixApp
import com.derek.capflix.data.Item
import com.derek.capflix.data.downloads.DownloadMath
import com.derek.capflix.data.downloads.DownloadQuality
import com.derek.capflix.data.downloads.DownloadRecord
import com.derek.capflix.data.downloads.DownloadStatus
import com.derek.capflix.data.downloads.Downloads
import com.derek.capflix.player.DeviceCaps
import com.derek.capflix.ui.theme.Bolt
import com.derek.capflix.ui.theme.Coral
import com.derek.capflix.ui.theme.Cream
import com.derek.capflix.ui.theme.Muted
import com.derek.capflix.ui.theme.Night

/** Every download, kept current as they progress. */
@Composable
fun rememberDownloads(): State<Map<String, DownloadRecord>> = Downloads.store.all.collectAsState()

/** The small icon that shows a title's download state. */
@Composable
fun DownloadIcon(rec: DownloadRecord?, size: Dp = 24.dp, idleTint: Color = Color.White) {
    when {
        rec == null -> Icon(Icons.Outlined.Download, "Download", tint = idleTint, modifier = Modifier.size(size))
        rec.isDone -> Icon(Icons.Filled.DownloadDone, "Downloaded", tint = Bolt, modifier = Modifier.size(size))
        rec.status == DownloadStatus.Failed -> Icon(Icons.Filled.ErrorOutline, "Download failed", tint = Coral, modifier = Modifier.size(size))
        rec.status == DownloadStatus.Downloading -> Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            val f = rec.fraction
            if (f > 0f) CircularProgressIndicator(progress = { f }, color = Bolt, strokeWidth = 2.5.dp, modifier = Modifier.size(size - 2.dp))
            else CircularProgressIndicator(color = Bolt, strokeWidth = 2.5.dp, modifier = Modifier.size(size - 2.dp))
        }
        else -> Icon(Icons.Filled.Schedule, "Waiting to download", tint = Muted, modifier = Modifier.size(size))
    }
}

/** Words under the icon on a movie's page. */
fun downloadLabel(rec: DownloadRecord?): String = when {
    rec == null -> "Download"
    rec.isDone -> "Downloaded"
    rec.status == DownloadStatus.Downloading -> "${(rec.fraction * 100).toInt()}%"
    rec.status == DownloadStatus.Failed -> "Retry"
    rec.status == DownloadStatus.WaitingWifi -> "Needs Wi-Fi"
    rec.status == DownloadStatus.WaitingServer -> "Waiting"
    else -> "Queued"
}

/** One line about a download, for the Downloads screen and dialogs. */
fun statusLine(r: DownloadRecord): String {
    val f = DownloadMath::formatBytes
    val about = if (r.quality.isOriginal) "" else "about "
    return when (r.status) {
        DownloadStatus.Done -> buildString {
            append(r.quality.short).append(" · ").append(f(r.bytes))
            if (r.played) append(" · Watched")
        }
        DownloadStatus.Downloading -> {
            val pct = (r.fraction * 100).toInt()
            if (r.expectedBytes != null && r.expectedBytes > 0) "$pct% · ${f(r.bytes)} of $about${f(r.expectedBytes)}"
            else "Downloading · ${f(r.bytes)}"
        }
        DownloadStatus.Queued -> "Queued" + (r.expectedBytes?.let { " · $about${f(it)}" } ?: "")
        DownloadStatus.WaitingWifi -> "Waiting for Wi-Fi"
        DownloadStatus.WaitingServer -> r.error ?: "Waiting for your PC"
        DownloadStatus.Failed -> r.error ?: "Download failed"
    }
}

/**
 * Asks once for permission to show the download progress notification
 * (Android 13+). Downloads work either way; this just lets you see them.
 */
@Composable
fun rememberNotificationAsk(): () -> Unit {
    val ctx = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    return remember(ctx) {
        {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) runCatching { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
    }
}

/**
 * Pick a size and download. [items] are titles with the version (media
 * source) to download; a whole season is several. Shows the size of each
 * choice and how much room the phone has.
 */
@Composable
fun DownloadDialog(title: String, items: List<Pair<Item, String?>>, onDismiss: () -> Unit, onQueued: () -> Unit = {}) {
    val askNotify = rememberNotificationAsk()
    val choices = remember(items) {
        val offered = DownloadQuality.entries.filter { q ->
            q.isOriginal || items.any { (it, ms) -> Downloads.options(it, ms).any { o -> o.quality == q } }
        }
        offered.map { q ->
            val bytes = items.map { (it, ms) -> Downloads.resolveQuality(it, ms, q).bytes }
            q to (if (bytes.any { it == null }) null else bytes.sumOf { it ?: 0L })
        }
    }
    val dolbyVision = remember(items) { items.any { (it, ms) -> Downloads.sourceFor(it, ms)?.let(DeviceCaps::needsDolbyVisionFix) == true } }
    val last = runCatching { DownloadQuality.valueOf(CapFlixApp.session.downloadQuality) }.getOrDefault(DownloadQuality.Original)
    var pick by remember {
        mutableStateOf(
            when {
                dolbyVision && choices.any { it.first == DownloadQuality.High } -> DownloadQuality.High
                choices.any { it.first == last } -> last
                else -> DownloadQuality.Original
            }
        )
    }
    var error by remember { mutableStateOf<String?>(null) }
    val free = remember { (Downloads.freeBytes() - Downloads.queuedBytes()).coerceAtLeast(0) }
    val total = choices.firstOrNull { it.first == pick }?.second
    val problem = total?.let { Downloads.spaceProblem(it) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Night,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column {
                choices.forEach { (q, bytes) ->
                    Row(
                        Modifier.fillMaxWidth().clickable { pick = q; error = null }.padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = pick == q, onClick = { pick = q; error = null },
                            colors = RadioButtonDefaults.colors(selectedColor = Bolt))
                        Column(Modifier.weight(1f)) {
                            Text(q.label, style = MaterialTheme.typography.titleSmall)
                            Text(
                                (bytes?.let { (if (q.isOriginal) "" else "About ") + DownloadMath.formatBytes(it) } ?: "Size unknown") +
                                    if (q.isOriginal) "" else " · converted by your PC",
                                style = MaterialTheme.typography.bodySmall, color = Muted,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                if (dolbyVision && pick.isOriginal) {
                    Text("The original is Dolby Vision, which this phone can't show in the right colors. A smaller copy fixes the colors.",
                        style = MaterialTheme.typography.bodySmall, color = Coral)
                    Spacer(Modifier.height(6.dp))
                }
                if (!pick.isOriginal && items.any { (it, ms) -> (Downloads.sourceFor(it, ms)?.streams?.count { s -> s.type == "Audio" } ?: 0) > 1 }) {
                    Text("A smaller copy keeps one audio track, in your language from Settings.", style = MaterialTheme.typography.bodySmall, color = Muted)
                    Spacer(Modifier.height(6.dp))
                }
                Text("${DownloadMath.formatBytes(free)} free on this phone", style = MaterialTheme.typography.bodySmall, color = Muted)
                if (CapFlixApp.session.wifiOnlyDownloads) {
                    Text("Downloads wait for Wi-Fi (change this in Settings).", style = MaterialTheme.typography.bodySmall, color = Muted)
                }
                (error ?: problem)?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall, color = Coral)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = problem == null, onClick = {
                val e = Downloads.enqueue(items, pick)
                if (e != null) error = e else { askNotify(); onQueued(); onDismiss() }
            }) { Text("Download", color = if (problem == null) Bolt else Muted, fontWeight = FontWeight.Bold) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = Cream) } },
    )
}

/** What tapping a title that's already downloading, downloaded or failed offers. */
@Composable
fun ManageDownloadDialog(rec: DownloadRecord, onDismiss: () -> Unit) {
    val name = if (rec.item.isEpisode) "${rec.item.seriesName ?: ""} ${rec.item.episodeCode}".trim() else rec.item.name
    when {
        rec.isDone -> AlertDialog(
            onDismissRequest = onDismiss, containerColor = Night,
            title = { Text("Delete download?") },
            text = { Text("This removes $name (${DownloadMath.formatBytes(rec.bytes)}) from your phone. It stays on your PC.", color = Cream) },
            confirmButton = { TextButton(onClick = { Downloads.delete(rec.itemId); onDismiss() }) { Text("Delete", color = Coral, fontWeight = FontWeight.Bold) } },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Keep", color = Cream) } },
        )
        rec.status == DownloadStatus.Failed -> AlertDialog(
            onDismissRequest = onDismiss, containerColor = Night,
            title = { Text("Download didn't finish") },
            text = { Text("$name: ${rec.error ?: "Something went wrong."}", color = Cream) },
            confirmButton = { TextButton(onClick = { Downloads.retry(rec.itemId); onDismiss() }) { Text("Try again", color = Bolt, fontWeight = FontWeight.Bold) } },
            dismissButton = { TextButton(onClick = { Downloads.delete(rec.itemId); onDismiss() }) { Text("Remove", color = Coral) } },
        )
        else -> AlertDialog(
            onDismissRequest = onDismiss, containerColor = Night,
            title = { Text("Cancel download?") },
            text = { Text("$name: ${statusLine(rec)}. What's downloaded so far is removed.", color = Cream) },
            confirmButton = { TextButton(onClick = { Downloads.delete(rec.itemId); onDismiss() }) { Text("Cancel download", color = Coral, fontWeight = FontWeight.Bold) } },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Keep downloading", color = Cream) } },
        )
    }
}
