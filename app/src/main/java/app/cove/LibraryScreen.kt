package app.cove

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.ImageDecoderDecoder
import coil.decode.VideoFrameDecoder
import kotlinx.coroutines.*
import org.json.JSONObject

private enum class LibraryFilter(val label: String) {
    ALL("All"), FAVORITES("Favourites"), ISSUE("Needs attention"), IMAGE("Photos"), VIDEO("Videos"),
    AUDIO("Audio"), DUPLICATE("Duplicates"), RECORDINGS("Recordings")
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LibraryScreen(app: CoveApp, back: () -> Unit, seed: String = "", backup: (Set<Long>) -> Unit) {
    val rows by app.library.entries.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(LibraryFilter.ALL) }
    var selected by remember { mutableStateOf(setOf<Long>()) }
    var detail by remember { mutableStateOf<Long?>(null) }
    var similar by remember { mutableStateOf<Long?>(null) }
    var editing by remember { mutableStateOf(false) }
    var importing by rememberSaveable { mutableStateOf(false) }
    var exporting by remember { mutableStateOf<List<LibraryEntry>?>(null) }
    var removing by remember { mutableStateOf(false) }
    var limits by remember { mutableStateOf(false) }
    var dashboard by rememberSaveable { mutableStateOf(false) }
    var verification by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    val loader = remember { ImageLoader.Builder(app).components {
        add(ImageDecoderDecoder.Factory())
        add(VideoFrameDecoder.Factory())
    }.build() }
    DisposableEffect(loader) { onDispose { loader.shutdown() } }
    val used = remember(rows) { rows.storageBytes() }
    val damaged = remember(rows) { rows.count { it.damaged } }
    val active = remember(rows, selected) { rows.filter { it.id in selected } }
    val visible by produceState(rows, rows, query, filter, similar) {
        val search = query.trim()
        val mode = filter
        val reference = similar
        val catalog = rows
        value = withContext(Dispatchers.Default) {
            val matchingIds = if (mode == LibraryFilter.DUPLICATE)
                duplicateGroups(catalog).flatMap { it.files }.mapTo(hashSetOf()) { it.id } else emptySet()
            if (search.isBlank() && reference == null && mode == LibraryFilter.ALL) catalog else catalog.filter { e ->
                ensureActive()
                (search.isBlank() || e.matches(search)) && (reference?.let { hash ->
                    e.imageHash?.let { java.lang.Long.bitCount(it xor hash) <= 7 } == true
                } ?: true) && when (mode) {
                    LibraryFilter.ALL -> true
                    LibraryFilter.FAVORITES -> e.favorite
                    LibraryFilter.ISSUE -> e.damaged
                    LibraryFilter.IMAGE -> e.type.startsWith("image/")
                    LibraryFilter.VIDEO -> e.type.startsWith("video/")
                    LibraryFilter.AUDIO -> e.type.startsWith("audio/")
                    LibraryFilter.DUPLICATE -> e.id in matchingIds
                    LibraryFilter.RECORDINGS -> e.recording
                }
            }
        }
    }
    fun verify(list: List<LibraryEntry>) {
        if (verification != null) return
        progress = 0
        verification = scope.launch {
            val job = currentCoroutineContext().job
            try {
                withContext(Dispatchers.IO) { app.library.verify(list, { !job.isActive }) { progress = it } }
                context.message("Checked ${list.size} files")
            } finally { verification = null }
        }
    }
    BackHandler(selected.isNotEmpty()) { selected = emptySet() }
    if (dashboard) {
        fun show(mode: LibraryFilter, text: String = "") {
            filter = mode
            query = text
            similar = null
            dashboard = false
        }
        LibraryDashboard(app, rows, { dashboard = false }, { show(LibraryFilter.ISSUE) },
            { show(LibraryFilter.DUPLICATE) }, { show(LibraryFilter.ALL, it) },
            { limits = true }, { backup(emptySet()) })
        if (limits) LibrarySettings(app, rows) { limits = false }
        return
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().height(68.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (selected.isEmpty()) "Library" else "${selected.size} selected",
                fontWeight = FontWeight.SemiBold, fontSize = 25.sp, modifier = Modifier.weight(1f))
            if (selected.isNotEmpty()) {
                IconButton({ editing = true }) { Icon(Icons.Outlined.Edit, "Organize selection") }
                IconButton({ selected = emptySet() }) { Icon(Icons.Rounded.Close, "Clear selection") }
            } else {
                IconButton({ importing = true }) { Icon(Icons.Rounded.Add,"Link files or capture page") }
                IconButton({ dashboard = true }) { Icon(Icons.Outlined.BarChart,"Library health") }
            }
            IconButton({ backup(selected) }) { Icon(Icons.Outlined.Backup, "Backup and restore") }
        }
        if (selected.isEmpty()) {
            Column(Modifier.fillMaxWidth().clip(softCorners).background(colors.surfaceContainer).padding(15.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable { dashboard = true }) {
                        Text(Formatter.formatFileSize(context,used), fontWeight = FontWeight.Bold, fontSize = 22.sp)
                        Text("${rows.size} items · ${rows.count { it.health == "Verified" }} verified",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    FilledTonalButton({
                        if (verification == null) verify(rows) else verification?.cancel()
                    }, enabled = rows.isNotEmpty()) {
                        Text(if (verification == null) "Verify all" else "Stop · $progress")
                    }
                }
                if (verification != null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 10.dp))
                if (damaged > 0) TextButton({ filter = LibraryFilter.ISSUE }) {
                    Text("$damaged files need attention", color = colors.error)
                }
            }
            OutlinedTextField(query, { query = it.take(160) }, Modifier.fillMaxWidth().padding(top = 12.dp),
                placeholder = { Text("Search files, creators, dates or tags", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(Icons.Rounded.Search, null) }, singleLine = true, shape = softCorners,
                trailingIcon = { if (query.isNotBlank()) IconButton({ query = "" }) { Icon(Icons.Rounded.Close, "Clear") } })
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                if (similar != null) FilterChip(true,{ similar = null },{ Text("Similar ×") })
                LibraryFilter.entries.forEach { choice ->
                    FilterChip(filter == choice && similar == null, { filter = choice; similar = null }, { Text(choice.label) })
                }
            }
        } else Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton({ selected = visible.map { it.id }.toSet() }) { Text("Select all") }
            TextButton({ verify(active) }, enabled = verification == null) { Text("Verify") }
            TextButton({ exporting = active },enabled = verification == null && active.isNotEmpty()) { Text("Copy to folder") }
            TextButton({ val ids = selected; scope.launch(Dispatchers.IO) { app.library.edit(ids, favorite = true) } }) { Text("Favourite") }
            TextButton({ removing = true }) { Text("Remove") }
        }
        if (visible.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(top = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Outlined.Collections, null, tint = colors.primary, modifier = Modifier.size(40.dp))
                Text(if (rows.isEmpty()) "Your saved media will appear here" else "No matching files",
                    fontWeight = FontWeight.Medium, modifier = Modifier.padding(vertical = 12.dp))
                if (rows.isEmpty()) {
                    TextButton({ backup(emptySet()) }) { Text("Restore a backup") }
                    TextButton({ importing = true }) { Text("Link files or capture a page") }
                    TextButton(back) { Text("Add a download") }
                }
            }
        }
        LazyVerticalGrid(GridCells.Adaptive(132.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(15.dp), contentPadding = PaddingValues(bottom = 18.dp)) {
            items(visible, key = { it.id }) { e ->
                val chosen = e.id in selected
                val toggle = { selected = if (chosen) selected - e.id else selected + e.id }
                Column(Modifier.clip(RoundedCornerShape(14.dp)).combinedClickable(
                    onClick = { if (selected.isNotEmpty()) toggle() else detail = e.id }, onLongClick = toggle)) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1.25f).clip(RoundedCornerShape(14.dp))
                        .background(if (chosen) colors.primaryContainer else colors.surfaceContainerHigh),
                        contentAlignment = Alignment.Center) {
                        Icon(if (e.type.startsWith("audio")) Icons.Outlined.MusicNote else Icons.Outlined.Description,
                            null, tint = colors.onSurfaceVariant)
                        if (!chosen && (e.type.startsWith("image/") || e.type.startsWith("video/")))
                            AsyncImage(e.uri, null, loader, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        if (chosen) Icon(Icons.Rounded.CheckCircle, null, Modifier.size(43.dp), tint = colors.primary)
                        if (e.damaged || e.favorite) Icon(if (e.damaged) Icons.Rounded.Warning else Icons.Rounded.Favorite,
                            if (e.damaged) "Needs attention" else "Favourite", Modifier.align(Alignment.TopEnd)
                                .padding(6.dp).background(colors.surface, softCorners).padding(4.dp).size(18.dp),
                            tint = if (e.damaged) colors.error else colors.primary)
                    }
                    Text(e.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 5.dp))
                    val origin = e.host.ifBlank { e.collection }
                    Text(listOf(origin, Formatter.formatShortFileSize(context, e.size))
                        .filter { it.isNotBlank() }.joinToString(" · "),
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                }
            }
        }
    }
    val entry = rows.firstOrNull { it.id == detail }
    if (entry != null) MediaDetails(app.library, entry, loader, { detail = null }, {
        scope.launch(Dispatchers.IO) { app.library.edit(setOf(entry.id), favorite = !entry.favorite) }
    }, {
        selected = setOf(entry.id); editing = true; detail = null
    }, {
        query = ""; filter = LibraryFilter.ALL; similar = entry.imageHash; detail = null
    }, { verify(listOf(entry)) })
    if (editing) OrganizeDialog(active, { editing = false }) { collection, tags ->
        val ids = selected
        scope.launch(Dispatchers.IO) { app.library.edit(ids, collection = collection, tags = tags) }
        selected = emptySet()
        editing = false
    }
    if (importing) LibraryImport(app, seed) { importing = false }
    exporting?.let { FolderExportDialog(app,it) { exporting = null } }
    if (removing) AlertDialog(onDismissRequest = { removing = false }, title = { Text("Remove from library?") },
        text = { Text("Removes these entries from the catalog and future backups. The original files stay where they are.") },
        confirmButton = { TextButton({
            val ids = selected
            scope.launch(Dispatchers.IO) { app.library.removeEntries(ids) }
            selected = emptySet()
            removing = false
        }) { Text("Remove") } },dismissButton = { TextButton({ removing = false }) { Text("Keep") } })
}

@Composable
private fun OrganizeDialog(rows: List<LibraryEntry>, close: () -> Unit, save: (String?,String?) -> Unit) {
    var collection by remember { mutableStateOf(rows.singleOrNull()?.collection.orEmpty()) }
    var tags by remember { mutableStateOf(rows.singleOrNull()?.tags.orEmpty()) }
    AlertDialog(onDismissRequest = close, title = { Text("Organize files") }, text = {
        Column {
            OutlinedTextField(collection,{ collection = it.take(100) }, label = { Text("Collection") },singleLine=true)
            OutlinedTextField(tags,{ tags = it.take(500) }, label = { Text("Tags") })
            if (rows.size > 1) Text("Blank fields keep the current values.")
        }
    }, confirmButton = { TextButton({ save(collection.takeIf { rows.size == 1 || it.isNotBlank() },
        tags.takeIf { rows.size == 1 || it.isNotBlank() }) }) { Text("Save") } },
        dismissButton = { TextButton(close) { Text("Cancel") } })
}

@Composable
private fun LibrarySettings(app: CoveApp, rows: List<LibraryEntry>, close: () -> Unit) {
    val prefs = app.preferences()
    var limit by remember { mutableStateOf((prefs.getLong("libraryLimit",0) / 1000000).takeIf { it>0 }?.toString().orEmpty()) }
    var auto by remember { mutableStateOf(prefs.getBoolean("autoVerify", false)) }
    val stats = remember(rows) { rows.distinctBy { it.uri }.groupBy { it.type.substringBefore('/') } }
    AlertDialog(onDismissRequest = close, title = { Text("Storage and checks") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            stats.forEach { (type, list) -> Text("${type.replaceFirstChar(Char::uppercase)} · ${Formatter.formatFileSize(app, list.sumOf { it.size })}") }
            Spacer(Modifier.height(10.dp))
            remember(rows) { availableBytes(app.filesDir) }?.let {
                Text("${Formatter.formatFileSize(app, it)} free on device")
            }
            OutlinedTextField(limit,{ limit = it.filter(Char::isDigit).take(9) }, label = { Text("Library limit in MB") },
                placeholder = { Text("No limit") },singleLine=true)
            AppearanceSwitch("Daily integrity check", "While charging on an unmetered network",auto) { auto = it }
            Text("A first check establishes a baseline for files saved before Cove 2.0.", style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = { TextButton({
        prefs.edit {
            putLong("libraryLimit", (limit.toLongOrNull() ?: 0L) * 1000000L)
            putBoolean("autoVerify", auto)
        }
        Maintenance.schedule(app)
        close()
    }) { Text("Save") } }, dismissButton = { TextButton(close) { Text("Cancel") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MediaDetails(library: Library, e: LibraryEntry, loader: ImageLoader, close: () -> Unit, favorite: () -> Unit,
    edit: () -> Unit, similar: () -> Unit, verify: () -> Unit) {
    val context = LocalContext.current
    val meta = remember(e) { e.json() }
    var checks by remember(e.id) { mutableStateOf(false) }
    if (checks) CheckHistoryDialog(library, e) { checks = false }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberExpandedSheetState()) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=22.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionTitle(e.title)
            if (!e.damaged) when {
                e.type.startsWith("image/") -> AsyncImage(e.uri, e.name, loader, Modifier.fillMaxWidth().heightIn(max = 400.dp))
                e.type.startsWith("video/") || e.type.startsWith("audio/") -> MediaPlayer(e)
            }
            Text(e.name, fontWeight = FontWeight.Medium)
            Text(listOf(e.creator, e.host, e.date, e.collection, e.tags).filter { it.isNotBlank() }.joinToString(" · "))
            Text(buildList {
                add(e.type); add(Formatter.formatFileSize(context, e.size))
                if (meta.optInt("width") > 0) add("${meta.optInt("width")} × ${meta.optInt("height")}")
                if (meta.optLong("durationMs") > 0) add("${meta.optLong("durationMs") / 1000} s")
                if (meta.optLong("bitrate") > 0) add("${meta.optLong("bitrate") / 1000} kbps")
                if (meta.optString("codec").isNotBlank()) add(meta.optString("codec"))
                if (meta.optString("camera").isNotBlank()) add(meta.optString("camera"))
                if (meta.optString("taken").isNotBlank()) add(meta.optString("taken"))
                if (meta.optString("engine").isNotBlank()) add(meta.optString("engine"))
            }.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            Text(e.health + if (e.checked > 0) " · ${day(e.checked)}" else "",
                color = if (e.damaged) colors.error else colors.primary)
            TextButton({ checks = true }) { Text("File history") }
            if (e.sha256.isNotEmpty()) androidx.compose.foundation.text.selection.SelectionContainer {
                Text("SHA-256  ${e.sha256}", style = MaterialTheme.typography.bodySmall) }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                IconButton(favorite) { Icon(if (e.favorite) Icons.Rounded.Favorite else Icons.Outlined.FavoriteBorder,"Favourite") }
                TextButton(edit) { Text("Organize") }
                TextButton(verify) { Text("Verify") }
                if (e.imageHash != null) TextButton(similar) { Text("Similar") }
                TextButton({ context.view(e.uri,e.type) }) { Text("Open in…") }
            }
            if (e.damaged && !e.recording && meta.optString("engine") !in setOf("Android WebView", "Cyberdrop-DL") &&
                extractLink(e.source) != null && Options.read(e.settings).canRetry) {
                Text("Request a new copy from the original source. Existing files will be kept.")
                ActionButton("Download again",Icons.Outlined.Download,{
                    DownloadService.enqueue(context, listOf(e.source), Options.read(e.settings)
                        .copy(skipExisting = false, scheduled = 0, deduplicate = false))
                    close()
                })
            }
            if (e.source.isNotBlank()) TextButton({ context.view(e.source) }) { Text("Visit source") }
            if (meta.optString("description").isNotBlank()) Text(meta.optString("description"))
            Spacer(Modifier.height(30.dp))
        }
    }
}

@Composable
private fun MediaPlayer(e: LibraryEntry) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val player = remember(e.uri) { ExoPlayer.Builder(context).build().apply {
        setMediaItem(MediaItem.fromUri(e.uri.toUri()))
        prepare()
    } }
    DisposableEffect(player, owner) {
        val observer = LifecycleEventObserver { _,event -> if (event == Lifecycle.Event.ON_STOP) player.pause() }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); player.release() }
    }
    AndroidView(factory = { PlayerView(it).apply { this.player = player } },
        modifier = Modifier.fillMaxWidth().height(if (e.type.startsWith("audio/")) 110.dp else 240.dp))
}
