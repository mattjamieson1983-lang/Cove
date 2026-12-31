package app.cove

import android.text.format.Formatter
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import android.content.ClipData
import android.content.ClipboardManager
import android.text.format.DateUtils
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import coil.compose.SubcomposeAsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class Filter(val label: String) { ALL("All"), ACTIVE("Active"), FAILED("Failed"), FINISHED("Finished") }

private fun Transfer.statusText(): String {
    val statusText = if (phase == Phase.QUEUED && options.unmetered) "Queued for unmetered network" else status
    val previouslySaved = if (skipped > 0) " · $skipped skipped" else ""
    return "$statusText · $fileCount$previouslySaved"
}

@Composable
fun History(rows: List<Transfer>, back: () -> Unit, select: (Long) -> Unit,
    retryFailed: () -> Unit, clearCancelled: () -> Unit) {
    var filter by rememberSaveable { mutableStateOf(Filter.ALL) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    val visible = rows.filter {
        when (filter) {
            Filter.ALL -> true
            Filter.ACTIVE -> it.phase.active
            Filter.FAILED -> it.phase == Phase.FAILED
            Filter.FINISHED -> !it.phase.active
        }
    }.sortedWith(urgentFirst)
    val failed = rows.count { it.phase == Phase.FAILED && it.options.canRetry }
    val cancelled = rows.count { it.phase == Phase.CANCELLED }
    Column(Modifier.fillMaxSize()) {
        PageHeader("Downloads", back)
        Choices(Filter.entries, filter, { it.label }) { filter = it }
        if (failed > 0 || cancelled > 0) {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (failed > 0) FilledTonalButton(retryFailed) { Text("Retry failed ($failed)") }
                if (cancelled > 0) TextButton({ confirmClear = true }) { Text("Clear cancelled ($cancelled)") }
            }
        }
        Spacer(Modifier.height(20.dp))
        LazyColumn(contentPadding = PaddingValues(bottom = 20.dp)) {
            if (visible.isEmpty()) item { EmptyHistory(if (filter == Filter.ALL) null else filter.label.lowercase()) }
            items(visible, key = { it.id }) { item -> TransferRow(item) { select(item.id) } }
        }
    }
    if (confirmClear && cancelled > 0) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("Clear cancelled downloads?") },
        text = { Text("This removes cancelled entries and their partial downloads.") },
        dismissButton = { TextButton({ confirmClear = false }) { Text("Keep") } },
        confirmButton = {
            TextButton({ confirmClear = false; clearCancelled() }) { Text("Clear cancelled", color = colors.error) }
        }
    )
}

@Composable
fun EmptyHistory(filter: String? = null) {
    Row(Modifier.fillMaxWidth().background(colors.surfaceContainerLow, softCorners).padding(18.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(62.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(44.dp, 38.dp).rotate(-14f).offset((-4).dp, (-3).dp)
                .background(colors.primary.copy(alpha = .23f), RoundedCornerShape(8.dp)))
            Box(Modifier.size(46.dp, 40.dp).rotate(9f).offset(3.dp, 4.dp)
                .background(colors.primaryContainer, RoundedCornerShape(8.dp))
                .border(1.5.dp, colors.primary, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Landscape, null, Modifier.size(32.dp), tint = colors.primary)
            }
        }
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(if (filter == null) "No downloads yet" else "No $filter downloads", fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            if (filter == null) Text("Saved media will appear in your library.", color = colors.onSurfaceVariant,
                fontSize = 14.sp, lineHeight = 19.sp)
        }
    }
}

@Composable
private fun Thumbnail(uri: String, size: Dp = 54.dp) {
    Box(Modifier.size(size).clip(RoundedCornerShape(14.dp)).background(colors.surfaceContainer),
        contentAlignment = Alignment.Center) {
        val icon: @Composable () -> Unit = {
            Icon(Icons.Outlined.PhotoLibrary, null, Modifier.size(25.dp), tint = colors.primary)
        }
        if (uri.isEmpty()) icon()
        else SubcomposeAsyncImage(uri, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
            error = { Box(contentAlignment = Alignment.Center) { icon() } })
    }
}

@Composable
private fun Progress(item: Transfer, chart: Boolean = false) {
    val context = LocalContext.current
    val speed = item.samples.takeLast(8).average().takeIf { it.isFinite() }?.toLong() ?: 0L
    if (chart && item.samples.size > 1) {
        val ink = colors.primary
        Canvas(Modifier.fillMaxWidth().height(44.dp).padding(bottom = 6.dp)) {
            val max = item.samples.max().coerceAtLeast(1)
            val step = size.width / (item.samples.size - 1)
            fun point(i: Int) = Offset(step * i, size.height * (1f - item.samples[i].toFloat() / max))
            for (i in 1 until item.samples.size) drawLine(ink, point(i-1), point(i), 2.dp.toPx())
        }
    }
    if (speed > 0 || item.bytes > 0) Text(buildList {
        add(Formatter.formatShortFileSize(context,item.bytes))
        if (speed > 0) {
            add(Formatter.formatShortFileSize(context,speed) + "/s")
            if (item.total > item.bytes) add(DateUtils.formatElapsedTime((item.total - item.bytes) / speed) + " left")
        }
    }.joinToString(" · "), style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(bottom = 5.dp))
    val progress = item.fraction
    if (progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    else LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
}

@Composable
fun TransferRow(item: Transfer, click: () -> Unit) {
    val tint = when (item.phase) {
        Phase.FAILED -> colors.error
        Phase.QUEUED, Phase.CANCELLED, Phase.STOPPING -> colors.onSurfaceVariant
        else -> colors.primary
    }
    val context = LocalContext.current
    val open by rememberUpdatedState(click)
    val latest by rememberUpdatedState(item)
    val swipe = Modifier.pointerInput(item.id) {
        var distance = 0f
        detectHorizontalDragGestures(onDragStart = { distance = 0f }, onDragEnd = {
            if (distance < -80.dp.toPx()) open()
            if (distance > 80.dp.toPx()) {
                val entry = latest
                if (entry.options.canRetry && entry.phase in listOf(Phase.CANCELLED, Phase.FAILED))
                    DownloadService.retry(context, setOf(entry.id))
                else open()
            }
        }) { change, amount -> change.consume(); distance += amount }
    }
    Row(Modifier.fillMaxWidth().clip(softCorners).then(swipe).clickable(onClick = click).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Thumbnail(item.cover)
        Column(Modifier.padding(horizontal = 14.dp).weight(1f)) {
            Text(item.host, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            val percent = item.fraction?.let { " · ${(it * 100).toInt()}%" }.orEmpty()
            Text(item.statusText() + percent, color = tint, fontSize = 14.sp)
            if (item.phase == Phase.RUNNING) {
                Spacer(Modifier.height(6.dp))
                Progress(item)
            }
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = colors.onSurfaceVariant)
    }
    HorizontalDivider(color = colors.outlineVariant)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Details(item: Transfer, downloads: Downloads, close: () -> Unit, again: () -> Unit) {
    val context = LocalContext.current
    val files by produceState(emptyList<SavedFile>(), item.id, item.count) {
        value = withContext(Dispatchers.IO) { downloads.files(item.id) }
    }
    var confirm by rememberSaveable { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface) {
        LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 22.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        SectionTitle(item.host)
                        Text(DateUtils.getRelativeTimeSpanString(item.created).toString(), color = colors.onSurfaceVariant,
                            fontSize = 14.sp)
                    }
                    IconButton({
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("Gallery link", item.url))
                        if (android.os.Build.VERSION.SDK_INT < 33) context.message("Link copied")
                    }) { Icon(Icons.Outlined.ContentCopy, "Copy link") }
                    if (!item.phase.active) IconButton({ confirm = true }) {
                        Icon(Icons.Outlined.DeleteOutline, "Remove from history")
                    }
                }
                Text(item.url, Modifier.padding(vertical = 12.dp), color = colors.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                Column(Modifier.fillMaxWidth().background(colors.surfaceContainer, softCorners).padding(16.dp)) {
                    Text(item.statusText(), fontWeight = FontWeight.SemiBold)
                    Text(item.options.summary, fontSize = 14.sp)
                    Text(if (item.options.retired) "Removed engine" else item.options.backend.title, fontSize = 14.sp)
                    Text(folderLabel(item.options).let { label ->
                        if (item.folders.isNotEmpty()) label.removeSuffix("/site") + "/" + item.folders.joinToString("/")
                        else label
                    }, fontSize = 14.sp)
                    if (item.reason.isNotBlank()) Text(item.reason, Modifier.padding(top = 8.dp),
                        color = colors.error, style = MaterialTheme.typography.bodyMedium)
                    if (item.phase == Phase.RUNNING) {
                        Spacer(Modifier.height(12.dp))
                        Progress(item, chart = true)
                    }
                }
                Spacer(Modifier.height(18.dp))
                if (item.phase.active) {
                    if (item.options.isRecording && item.phase in listOf(Phase.RUNNING, Phase.FINISHING)) {
                        ActionButton(if (item.phase == Phase.FINISHING) "Saving recording…" else "Finish and save",
                            Icons.Rounded.Check, { downloads.finishRecording(item.id) }, item.phase == Phase.RUNNING)
                        TextButton({ downloads.cancel(item.id) }, Modifier.fillMaxWidth()) { Text(if (item.count > 0 || item.options.segmentSeconds > 0) "Discard unfinished part" else "Discard recording") }
                    } else {
                        ActionButton(if (item.phase == Phase.STOPPING) "Stopping…" else "Cancel download",
                            Icons.Rounded.Close, { downloads.cancel(item.id) }, item.phase != Phase.STOPPING)
                    }
                } else if (item.options.retired) {
                    Text("Saved files are still available in Library.")
                } else if (item.options.isWebSnapshot) {
                    Text("To capture the page again, use Add to library.")
                } else {
                    ActionButton(if (item.phase == Phase.COMPLETE) "Download again" else "Retry",
                        Icons.Rounded.Refresh, again)
                }
                if (files.isNotEmpty()) {
                    Spacer(Modifier.height(20.dp))
                    SectionTitle("Saved files")
                }
            }
            itemsIndexed(files, key = { index, file -> "$index:${file.uri}" }) { _, file ->
                Row(Modifier.fillMaxWidth().clickable { context.view(file.uri, file.type) }.padding(vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Thumbnail(file.uri, 42.dp)
                    Text(file.name, Modifier.weight(1f).padding(horizontal = 12.dp),
                        maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp)
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, "Open file", Modifier.size(20.dp), tint = colors.primary)
                }
            }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Remove from history?") },
        text = { Text("Saved files will stay in their folders.") },
        dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } },
        confirmButton = { TextButton({ downloads.forget(item.id); close() }) { Text("Remove", color = colors.error) } })
}
