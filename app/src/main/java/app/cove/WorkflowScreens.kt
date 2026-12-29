package app.cove

import android.content.Context
import android.net.Uri
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FiberManualRecord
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
    var chooseFormat by rememberSaveable { mutableStateOf(false) }
    var retry by rememberSaveable { mutableIntStateOf(0) }
    val media = if (options.cbz) Media.IMAGES else options.media
    val streamlink = options.backend == Backend.STREAMLINK
    val cyberdrop = options.backend == Backend.CYBERDROP
    val providerEndpoint by engine.cyberdropEndpoint.collectAsStateWithLifecycle(engine.cyberdropCredentials().endpoint)
    var selected by rememberSaveable(url, options.backend, media) { mutableStateOf<ArrayList<String>?>(null) }
    val preview by produceState<MediaPreview?>(null, url, Triple(options.backend, media, options.quality), retry) {
        value = null
        value = engine.preview(url, options.copy(media = media))
    }
    val info = preview
    val entries = info?.entries.orEmpty()
    val checked = selected?.toSet() ?: entries.mapTo(linkedSetOf()) { it.key }
    val record = options.isRecording || (streamlink && info?.live == true)
    val selection = options.copy(selected = checked, recording = record, skipExisting = options.skipExisting && !record)
    if (configure) {
        OptionsSheet(options, { configure = false }, perDownload = true, languages = info?.languages.orEmpty(),
            aria2Available = engine.hasAria2, cyberdropConfigured = providerEndpoint.isNotEmpty()) {
            encoded = it.json().toString()
            configure = false
        }
        return
    }
    if (chooseFormat && info?.formats?.isNotEmpty() == true) {
        ModalBottomSheet(onDismissRequest = { chooseFormat = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = colors.surface) {
            FormatChoices(info.formats, options.stream, engine.hasFfmpeg, streamlink = streamlink) { choice ->
                val next = if (choice == null) options.copy(stream = null) else
                    options.copy(stream = choice, backend = if (streamlink) Backend.STREAMLINK else Backend.VIDEO,
                        quality = Quality.BEST)
                encoded = next.json().toString()
                chooseFormat = false
            }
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
                                val detail = listOf(if (info.live) "Live" else "", info.uploader,
                                    info.duration.takeIf { it > 0 }?.let(DateUtils::formatElapsedTime).orEmpty(),
                                    info.size.takeIf { it > 0 }?.let { "~" + Formatter.formatFileSize(context, it) }.orEmpty())
                                    .filter(String::isNotEmpty).joinToString(" · ")
                                if (detail.isNotEmpty()) Text(detail, color = colors.onSurfaceVariant, fontSize = 14.sp)
                            }
                        }
                    }
                    OptionRow(Icons.Rounded.Tune, "Download options", options.summary) { configure = true }
                    if (info?.formats?.isNotEmpty() == true) {
                        OptionRow(Icons.Outlined.VideoLibrary, if (streamlink) "Stream quality" else "Video format",
                            options.stream?.label ?: "Automatic · ${options.quality.title}") { chooseFormat = true }
                    }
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
                val ready = (entries.isEmpty() || checked.isNotEmpty()) && (!cyberdrop || info?.error == "")
                val action = when {
                    record -> "Record stream"
                    cyberdrop -> "Import selected"
                    entries.isNotEmpty() -> "Download selected"
                    else -> "Download"
                }
                ActionButton(action, if (record) Icons.Rounded.FiberManualRecord else Icons.Rounded.FileDownload,
                    { download(selection) }, enabled = ready)
                if (info?.limited == true) {
                    TextButton({ download(options.copy(selected = emptySet())) }, Modifier.fillMaxWidth()) {
                        Text(if (cyberdrop) "Import entire collection" else "Download entire collection")
                    }
                }
                TextButton({ save(info?.title.orEmpty(), selection) }, Modifier.fillMaxWidth(), enabled = ready) {
                    Text("Save for later")
                }
            }
        }
    }
}

private enum class FormatFilter(val title: String) { ALL("All"), VIDEO("Video"), AUDIO("Audio") }

@Composable
internal fun FormatChoices(formats: List<PreviewFormat>, selected: StreamChoice?, ffmpeg: Boolean, streamlink: Boolean = false,
    choose: (StreamChoice?) -> Unit) {
    val context = LocalContext.current
    var filter by rememberSaveable { mutableStateOf(FormatFilter.ALL) }
    val visible = formats.filter {
        when (filter) {
            FormatFilter.ALL -> true
            FormatFilter.VIDEO -> it.choice.kind != StreamKind.AUDIO
            FormatFilter.AUDIO -> it.choice.kind == StreamKind.AUDIO
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp)) {
        SectionTitle(if (streamlink) "Stream quality" else "Video formats")
        Spacer(Modifier.height(12.dp))
        Choices(FormatFilter.entries, filter, { it.title }) { filter = it }
        Spacer(Modifier.height(12.dp))
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                FormatRow("Automatic", "Use your download options", "", selected == null) { choose(null) }
            }
            if (visible.isEmpty()) item {
                Text("No ${filter.title.lowercase()} streams available.", color = colors.onSurfaceVariant)
            }
            items(visible, key = { it.choice.id }) { format ->
                val choice = format.choice
                val kind = if (streamlink && choice.kind != StreamKind.AUDIO) "" else when (choice.kind) {
                    StreamKind.MUXED -> "Video and audio"
                    StreamKind.VIDEO -> if (ffmpeg) "Adds best available audio" else "Video only"
                    StreamKind.AUDIO -> "Audio only"
                }
                val detail = listOf(format.container, format.codecs, format.language,
                    format.fps.takeIf { it > 0 }?.let { "$it fps" }.orEmpty(), kind)
                    .filter(String::isNotBlank).joinToString(" · ")
                val size = format.size.takeIf { it > 0 }?.let {
                    (if (format.estimate) "≈ " else "") + Formatter.formatShortFileSize(context, it)
                }.orEmpty()
                FormatRow(choice.label, detail, size, selected?.id == choice.id) {
                    val label = listOf(choice.label, format.container).filter(String::isNotBlank).joinToString(" · ")
                    choose(choice.copy(label = label))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CyberdropLibrarySheet(engine: Engine, close: () -> Unit, select: (CyberdropCollection) -> Unit) {
    var retry by remember { mutableIntStateOf(0) }
    val library by produceState<CyberdropLibrary?>(null, retry) {
        value = null
        value = engine.cyberdropCollections()
    }
    val result = library
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface) {
        LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 22.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                SectionTitle("Cyberdrop-DL library")
                Spacer(Modifier.height(10.dp))
                when {
                    result == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    result.error.isNotEmpty() -> {
                        Text(result.error, color = colors.error)
                        TextButton({ retry += 1 }) { Text("Try again") }
                    }
                    result.collections.isEmpty() -> Text("No collections are available.", color = colors.onSurfaceVariant)
                }
            }
            items(result?.collections.orEmpty(), key = { it.url }) { collection ->
                ListItem(headlineContent = { Text(collection.title) },
                    leadingContent = { Icon(Icons.Outlined.FolderOpen, null) },
                    modifier = Modifier.fillMaxWidth().clickable { select(collection) })
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun FormatRow(title: String, detail: String, size: String, selected: Boolean, click: () -> Unit) {
    Surface(selected = selected, onClick = click, modifier = Modifier.fillMaxWidth(), shape = softCorners,
        color = if (selected) colors.primaryContainer else colors.surfaceContainerLow) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected, null)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(detail, color = colors.onSurfaceVariant, fontSize = 13.sp)
            }
            if (size.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                Text(size, color = colors.onSurfaceVariant, fontSize = 13.sp)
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
fun BatchSheet(defaults: Options, close: () -> Unit, aria2Available: Boolean,
    cyberdropConfigured: Boolean = false, download: (List<String>, Options) -> Unit) {
    var text by remember { mutableStateOf("") }
    var encoded by rememberSaveable { mutableStateOf(defaults.json().toString()) }
    val options = remember(encoded) { Options.read(encoded) }
    var configure by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val urls = remember(text) { extractLinks(text).distinct().take(BATCH_LIMIT + 1).toList() }
    val canQueue = options.backend != Backend.CYBERDROP || cyberdropConfigured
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
        OptionsSheet(options, { configure = false }, perDownload = true, aria2Available = aria2Available,
            cyberdropConfigured = cyberdropConfigured) {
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
                !canQueue -> CYBERDROP_SETUP
                urls.size > BATCH_LIMIT -> "Use up to $BATCH_LIMIT links per batch."
                urls.isEmpty() && text.isNotBlank() -> "No HTTP or HTTPS links found."
                else -> "${urls.size} ${if (urls.size == 1) "link" else "links"}"
            }
            Text(status, color = colors.onSurfaceVariant)
            OptionRow(Icons.Rounded.Tune, "Batch options", options.summary) { configure = true }
            ActionButton("Queue downloads", Icons.Rounded.FileDownload, { download(urls, options) },
                !loading && canQueue && error.isEmpty() && urls.size in 1..BATCH_LIMIT)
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
