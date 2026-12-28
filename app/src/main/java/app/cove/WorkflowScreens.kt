package app.cove

import android.content.Context
import android.net.Uri
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PreviewSheet(url: String, defaults: Options, engine: Engine, close: () -> Unit,
    download: (Options) -> Unit, save: (String, Options) -> Unit) {
    var encoded by rememberSaveable(url) { mutableStateOf(defaults.json().toString()) }
    val options = remember(encoded) { Options.read(encoded) }
    var configure by rememberSaveable { mutableStateOf(false) }
    var retry by rememberSaveable { mutableIntStateOf(0) }
    val media = if (options.cbz) Media.IMAGES else options.media
    var selected by rememberSaveable(url, options.backend, media) { mutableStateOf<ArrayList<String>?>(null) }
    val preview by produceState<MediaPreview?>(null, url, Triple(options.backend, media, options.quality), retry) {
        value = null
        value = engine.preview(url, options.copy(media = media))
    }
    val info = preview
    val entries = info?.entries.orEmpty()
    val checked = selected?.toSet() ?: entries.mapTo(linkedSetOf()) { it.key }
    val selection = options.copy(selected = checked)
    if (configure) {
        OptionsSheet(options, { configure = false }, perDownload = true, languages = info?.languages.orEmpty()) {
            encoded = it.json().toString()
            configure = false
        }
        return
    }

    val context = LocalContext.current
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp)) {
            LazyColumn(Modifier.weight(1f, fill = false)) {
                item {
                    SectionTitle("Preview")
                    Spacer(Modifier.height(10.dp))
                    if (info == null) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Loading media information…", Modifier.padding(vertical = 10.dp))
                    } else if (info.error.isNotEmpty()) {
                        Text(info.error, color = colors.error)
                        TextButton({ retry += 1 }) { Text("Try again") }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (info.thumbnail.isNotEmpty()) {
                                PreviewThumbnail(info.thumbnail)
                                Spacer(Modifier.width(12.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(info.title, fontWeight = FontWeight.SemiBold, maxLines = 2,
                                    overflow = TextOverflow.Ellipsis)
                                val detail = listOf(info.uploader,
                                    info.duration.takeIf { it > 0 }?.let(DateUtils::formatElapsedTime).orEmpty(),
                                    info.size.takeIf { it > 0 }?.let { "~" + Formatter.formatFileSize(context, it) }.orEmpty())
                                    .filter(String::isNotEmpty).joinToString(" · ")
                                if (detail.isNotEmpty()) Text(detail, color = colors.onSurfaceVariant, fontSize = 14.sp)
                            }
                        }
                    }
                    OptionRow(Icons.Rounded.Tune, "Download options", options.summary) { configure = true }
                    if (entries.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("${checked.size} of ${entries.size} selected", Modifier.weight(1f),
                                color = colors.onSurfaceVariant)
                            TextButton({
                                selected = if (checked.size == entries.size) arrayListOf()
                                    else ArrayList(entries.map { it.key })
                            }) { Text(if (checked.size == entries.size) "Deselect all" else "Select all shown") }
                        }
                    }
                    if (info?.limited == true) Text("Showing the first ${entries.size} items.",
                        color = colors.onSurfaceVariant, fontSize = 14.sp)
                }
                items(entries, key = { it.key }) { entry ->
                    val isChecked = entry.key in checked
                    Row(Modifier.fillMaxWidth().toggleable(isChecked, role = Role.Checkbox, onValueChange = { include ->
                        selected = ArrayList(if (include) checked + entry.key else checked - entry.key)
                    }).padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(isChecked, onCheckedChange = null)
                        Spacer(Modifier.width(8.dp))
                        PreviewThumbnail(entry.thumbnail)
                        Column(Modifier.padding(start = 12.dp).weight(1f)) {
                            Text(entry.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (entry.detail.isNotEmpty()) Text(entry.detail, color = colors.onSurfaceVariant, fontSize = 13.sp)
                        }
                    }
                }
            }
            Column(Modifier.padding(top = 8.dp, bottom = 16.dp)) {
                val ready = entries.isEmpty() || checked.isNotEmpty()
                ActionButton(if (entries.isEmpty()) "Download" else "Download selected", Icons.Rounded.FileDownload,
                    { download(selection) }, enabled = ready)
                if (info?.limited == true) {
                    TextButton({ download(options.copy(selected = emptySet())) }, Modifier.fillMaxWidth()) {
                        Text("Download entire collection")
                    }
                }
                TextButton({ save(info?.title.orEmpty(), selection) }, Modifier.fillMaxWidth(), enabled = ready) {
                    Text("Save for later")
                }
            }
        }
    }
}

@Composable
private fun PreviewThumbnail(thumbnail: String) {
    Box(Modifier.size(48.dp).clip(RoundedCornerShape(9.dp)).background(colors.surfaceContainer),
        contentAlignment = Alignment.Center) {
        if (thumbnail.isEmpty()) Icon(Icons.Outlined.Image, null, tint = colors.onSurfaceVariant)
        else AsyncImage(thumbnail, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BatchSheet(defaults: Options, close: () -> Unit, download: (List<String>, Options) -> Unit) {
    var text by remember { mutableStateOf("") }
    var encoded by rememberSaveable { mutableStateOf(defaults.json().toString()) }
    val options = remember(encoded) { Options.read(encoded) }
    var configure by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val urls = remember(text) { extractLinks(text).distinct().take(BATCH_LIMIT + 1).toList() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            loading = true
            try {
                text = withContext(Dispatchers.IO) { readBatchText(context, uri) }
                error = ""
            } catch (e: IllegalArgumentException) {
                error = e.message.orEmpty()
            } catch (_: IOException) {
                error = "Couldn’t read that file."
            } catch (_: SecurityException) {
                error = "Cove doesn’t have access to that file."
            } finally {
                loading = false
            }
        }
    }

    if (configure) {
        OptionsSheet(options, { configure = false }, perDownload = true) {
            encoded = it.json().toString()
            configure = false
        }
        return
    }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp).imePadding()) {
            SectionTitle("Batch downloads")
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(text, {
                text = it.take(BATCH_TEXT_LIMIT)
                error = if (it.length > BATCH_TEXT_LIMIT) "The pasted text exceeds 256 KB." else ""
            }, Modifier.fillMaxWidth(), label = { Text("Paste links") },
                minLines = 3, maxLines = 5, isError = error.isNotEmpty(), shape = softCorners)
            TextButton({ filePicker.launch(arrayOf("text/plain", "application/octet-stream")) }, enabled = !loading) {
                Icon(Icons.Outlined.FolderOpen, null)
                Spacer(Modifier.width(8.dp))
                Text(if (loading) "Reading file…" else "Import .txt file")
            }
            val status = when {
                error.isNotEmpty() -> error
                urls.size > BATCH_LIMIT -> "Use up to $BATCH_LIMIT links per batch."
                urls.isEmpty() && text.isNotBlank() -> "No HTTP or HTTPS links found."
                else -> "${urls.size} ${if (urls.size == 1) "link" else "links"}"
            }
            Text(status, color = colors.onSurfaceVariant)
            OptionRow(Icons.Rounded.Tune, "Batch options", options.summary) { configure = true }
            ActionButton("Queue downloads", Icons.Rounded.FileDownload, { download(urls, options) },
                !loading && error.isEmpty() && urls.size in 1..BATCH_LIMIT)
            Spacer(Modifier.height(24.dp))
        }
    }
}

private fun readBatchText(context: Context, uri: Uri): String {
    val buffer = ByteArray(BATCH_TEXT_LIMIT + 1)
    val stream = context.contentResolver.openInputStream(uri) ?: throw IOException("Couldn’t open that file.")
    val size = stream.use { input ->
        var offset = 0
        while (offset < buffer.size) {
            val size = input.read(buffer, offset, buffer.size - offset)
            if (size <= 0) break
            offset += size
        }
        offset
    }
    require(size <= BATCH_TEXT_LIMIT) { "Choose a text file up to 256 KB." }
    return String(buffer, 0, size, Charsets.UTF_8)
}

@Composable
fun SavedScreen(bookmarks: List<Bookmark>, back: () -> Unit, start: (Bookmark) -> Unit, remove: (Bookmark) -> Unit) {
    Column(Modifier.fillMaxSize()) {
        PageHeader("Saved for later", back)
        LazyColumn(contentPadding = PaddingValues(bottom = 20.dp)) {
            if (bookmarks.isEmpty()) item {
                Text("Save a link from Preview to download it later.", color = colors.onSurfaceVariant)
            }
            items(bookmarks, key = { it.id }) { bookmark ->
                Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(bookmark.label.ifBlank { bookmark.url }, fontWeight = FontWeight.SemiBold,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(bookmark.options.summary, color = colors.onSurfaceVariant, fontSize = 14.sp)
                    }
                    IconButton({ start(bookmark) }) { Icon(Icons.Rounded.FileDownload, "Download saved link") }
                    IconButton({ remove(bookmark) }) { Icon(Icons.Outlined.DeleteOutline, "Remove saved link") }
                }
                HorizontalDivider(color = colors.outlineVariant)
            }
        }
    }
}
