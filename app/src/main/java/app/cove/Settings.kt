package app.cove

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun Settings(
    engine: Engine, options: Options, theme: AppearanceSettings, change: (AppearanceSettings) -> Unit,
    configure: () -> Unit, back: () -> Unit, backup: () -> Unit = {}
) {
    val context = LocalContext.current
    var showLicense by rememberSaveable { mutableStateOf(false) }
    var showProvider by rememberSaveable { mutableStateOf(false) }
    val providerEndpoint by engine.cyberdropEndpoint.collectAsStateWithLifecycle(engine.cyberdropCredentials().endpoint)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        PageHeader("Settings", back)
        OptionRow(Icons.Outlined.Backup, "Backup and restore", "Verified ZIP, cloud folders and WebDAV", backup)
        Spacer(Modifier.height(16.dp))
        SectionTitle("Download engines")
        Spacer(Modifier.height(12.dp))
        PythonEngine.entries.forEach { backend ->
            val state by engine.status(backend).collectAsStateWithLifecycle()
            LaunchedEffect(backend) { engine.manage(backend, "status") }
            EnginePanel(if (backend == PythonEngine.STREAMLINK) "Streamlink" else backend.project, state) { engine.manage(backend, it) }
            Spacer(Modifier.height(12.dp))
        }
        OptionRow(Icons.Outlined.VideoLibrary, "FFmpeg " + BuildConfig.FFMPEG_VERSION,
            if (engine.hasFfmpeg) "Bundled · Updates with Cove" else "Single-stream downloads",
            { context.view("https://github.com/mattjamieson1983-lang/Cove/releases") })
        if (engine.hasAria2) OptionRow(Icons.Outlined.Speed, "aria2 1.37.0",
            "Parallel downloads · Configure in Download options", configure)
        OptionRow(Icons.Outlined.VideoLibrary, "Streamlink sites",
            "Live streams and recordings") {
            context.view("https://streamlink.github.io/plugins.html")
        }
        OptionRow(Icons.Outlined.FolderOpen, "Cyberdrop-DL library",
            providerEndpoint.ifBlank { "Configure a library provider" }) { showProvider = true }
        Spacer(Modifier.height(26.dp))
        SectionTitle("Appearance")
        Spacer(Modifier.height(12.dp))
        Choices(Appearance.entries, theme.mode, { it.name }) { change(theme.copy(mode = it)) }
        Spacer(Modifier.height(8.dp))
        val dynamicSupported = Build.VERSION.SDK_INT >= 31
        AppearanceSwitch("Wallpaper colors", if (dynamicSupported) "Use Android's dynamic palette" else "Requires Android 12 or newer",
            theme.wallpaperColors && dynamicSupported, enabled = dynamicSupported) {
            change(theme.copy(wallpaperColors = it))
        }
        AppearanceSwitch("OLED black", "Use a pure black background in dark mode", theme.oledBlack) {
            change(theme.copy(oledBlack = it))
        }
        Spacer(Modifier.height(26.dp))
        SectionTitle("Downloads")
        Spacer(Modifier.height(4.dp))
        OptionRow(Icons.Rounded.Tune, "Download options", options.summary, configure)
        OptionRow(Icons.Outlined.Folder, "Default save folder", folderLabel(options), configure)
        HorizontalDivider(Modifier.padding(vertical = 16.dp), color = colors.outlineVariant)
        OptionRow(Icons.Outlined.Language, "Supported sites", "gallery-dl documentation", { context.view(SITES) })
        OptionRow(Icons.Outlined.Info, "About Cove", "Version " + BuildConfig.VERSION_NAME + "  ·  Licenses", { showLicense = true })
        Spacer(Modifier.height(22.dp))
    }

    if (showProvider) CyberdropProviderDialog(engine) { showProvider = false }
    if (showLicense) {
        AlertDialog(onDismissRequest = { showLicense = false }, title = { Text("Cove " + BuildConfig.VERSION_NAME) },
            text = {
                val license = remember {
                    context.assets.open("gallery-dl-LICENSE.txt").bufferedReader().use { it.readText() }
                }
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Cove is an independent Android interface for gallery-dl, inspired by Seal.")
                    Spacer(Modifier.height(14.dp))
                    Text("gallery-dl © Mike Fährmann and contributors. Distributed under the GNU GPL version 2.")
                    TextButton({ context.view("https://codeberg.org/mikf/gallery-dl") }) { Text("gallery-dl source") }
                    TextButton({ context.view("https://github.com/yt-dlp/yt-dlp") }) { Text("yt-dlp source and licenses") }
                    TextButton({ context.view("https://github.com/srikanth-lingala/zip4j") }) { Text("Zip4j · Apache 2.0") }
                    TextButton({ context.view("https://github.com/androidx/media") }) { Text("Media3 · Apache 2.0") }
                    Text("Streamlink is distributed under the BSD 2-Clause License.")
                    TextButton({ context.view("https://github.com/streamlink/streamlink/blob/8.7.0/LICENSE") }) {
                        Text("Streamlink license")
                    }
                    if (engine.hasFfmpeg) {
                        Text("FFmpeg is distributed under the GNU LGPL v2.1 or later.")
                        TextButton({ context.view("https://ffmpeg.org/releases/ffmpeg-8.1.4.tar.xz") }) {
                            Text("FFmpeg 8.1.4 source")
                        }
                    }
                    if (engine.hasAria2) {
                        Text("aria2 © Tatsuhiro Tsujikawa and contributors. Distributed under GPL version 2 or later.")
                        TextButton({
                            context.view("https://github.com/mattjamieson1983-lang/Cove/blob/main/docs/aria2.md")
                        }) { Text("aria2 and dependency sources") }
                    }
                    Text(license, fontSize = 12.sp, lineHeight = 17.sp)
                }
            }, confirmButton = { TextButton({ showLicense = false }) { Text("Close") } })
    }
}

@Composable
private fun CyberdropProviderDialog(engine: Engine, close: () -> Unit) {
    val initial = remember { engine.cyberdropCredentials() }
    var endpoint by remember { mutableStateOf(initial.endpoint) }
    var token by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val origin = cyberdropOrigin(endpoint)
    val canKeepToken = origin == initial.endpoint
    val accessToken = token.trim().ifEmpty { initial.token.takeIf { canKeepToken }.orEmpty() }
    val validToken = validCyberdropToken(accessToken)
    val save = { disconnect: Boolean ->
        saving = true
        error = ""
        scope.launch {
            try {
                if (disconnect) engine.clearCyberdropProvider()
                else if (origin != null) engine.setCyberdropProvider(origin, accessToken)
                close()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "Couldn’t save library settings. Try again."
            } finally {
                saving = false
            }
        }
        Unit
    }

    AlertDialog(onDismissRequest = { if (!saving) close() }, title = { Text("Cyberdrop-DL library") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Use a library provider that serves your completed Cyberdrop-DL downloads.")
                OutlinedTextField(endpoint, { endpoint = it.take(512) }, Modifier.fillMaxWidth(),
                    enabled = !saving, singleLine = true, label = { Text("Provider address") },
                    placeholder = { Text("https://library.example.com") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    isError = endpoint.isNotBlank() && origin == null,
                    supportingText = { Text("Use the HTTPS origin of the provider.") })
                OutlinedTextField(token, { token = it.take(256) }, Modifier.fillMaxWidth(),
                    enabled = !saving, singleLine = true, label = { Text("Access token") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    isError = token.isNotBlank() && !validToken,
                    supportingText = { Text(if (canKeepToken) "Leave blank to keep the current token."
                        else "Enter the 32–256 character token from your provider.") })
                if (error.isNotEmpty()) Text(error, color = colors.error)
                if (initial.endpoint.isNotEmpty()) TextButton({ save(true) }, enabled = !saving) {
                    Text("Remove provider", color = colors.error)
                }
            }
        },
        confirmButton = { TextButton({ save(false) }, enabled = !saving && origin != null && validToken) { Text("Save") } },
        dismissButton = { TextButton(close, enabled = !saving) { Text("Cancel") } })
}

@Composable
fun AppearanceSwitch(title: String, subtitle: String, checked: Boolean, enabled: Boolean = true,
    change: (Boolean) -> Unit
) {
    Row(Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = change)
        .padding(horizontal = 5.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontWeight = FontWeight.Medium, fontSize = 16.sp)
            Text(subtitle, fontSize = 14.sp, color = colors.onSurfaceVariant)
        }
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
fun EnginePanel(name: String, state: EngineState, action: (String) -> Unit) {
    val busy = state.busy.isNotEmpty()
    val upgrade = state.available.isNotEmpty()
    val custom = state.bundled != state.version
    var reset by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().background(colors.surfaceContainer, softCorners).padding(18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(46.dp).background(colors.primary, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Extension, null, tint = colors.onPrimary)
            }
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(name, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                val origin = if (custom) "Installed from PyPI" else "Bundled with Cove"
                Text(if (state.version.isEmpty()) "Download engine" else "${state.version}  ·  $origin",
                    fontSize = 13.sp, color = colors.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(when {
            state.message.isNotEmpty() -> state.message
            busy && state.busy != "Checking PyPI…" -> "Changes apply after the current download finishes."
            upgrade -> "Version ${state.available} is available from PyPI. Cove checks its SHA-256 before installation."
            else -> "Update site support independently of the app. Updates come from PyPI."
        }, style = MaterialTheme.typography.bodyMedium,
            color = if (state.failed) colors.error else colors.onSurfaceVariant)
        Spacer(Modifier.height(14.dp))
        Button({ action(if (upgrade) "install" else "check") }, Modifier.fillMaxWidth().heightIn(min = 48.dp),
            enabled = !busy, shape = softCorners) {
            if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else Icon(if (upgrade) Icons.Rounded.Download else Icons.Rounded.Refresh, null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(when {
                busy -> state.busy
                upgrade -> "Install ${state.available}"
                else -> "Check for updates"
            })
        }
        if (custom || (state.failed && state.version.isBlank())) {
            TextButton({ reset = true }, Modifier.fillMaxWidth(), enabled = !busy) {
                Text("Restore bundled version ${state.bundled}")
            }
        }
    }
    if (reset) AlertDialog(onDismissRequest = { reset = false },
        title = { Text("Restore " + name + "?") },
        text = { Text("Cove will remove the downloaded module. Saved files and history will stay on your device.") },
        dismissButton = { TextButton({ reset = false }) { Text("Cancel") } },
        confirmButton = { TextButton({ reset = false; action("reset") }) { Text("Restore") } })
}

@Composable
fun <T> Choices(items: List<T>, current: T, title: (T) -> String, select: (T) -> Unit) {
    if (items.isEmpty()) return
    val measurer = rememberTextMeasurer()
    val style = LocalTextStyle.current.copy(fontSize = 14.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    // Reserve the width of the bold label so a selection never moves the other choices.
    val widest = items.maxOf { measurer.measure(title(it), style, softWrap = false).size.width }
    val gap = 8.dp
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val cell = with(androidx.compose.ui.platform.LocalDensity.current) { widest.toDp() } + 20.dp
        val columns = (items.size downTo 2).firstOrNull { count ->
            items.size % count == 0 && cell * count + gap * (count - 1) <= maxWidth
        } ?: 1
        Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(gap)) {
            items.chunked(columns).forEach { group ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    group.forEach { item ->
                        val selected = current == item
                        Surface(selected = selected, onClick = { select(item) },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            shape = RoundedCornerShape(24.dp),
                            border = BorderStroke(1.dp, if (selected) colors.primary else colors.outlineVariant),
                            color = if (selected) colors.primaryContainer else Color.Transparent,
                            contentColor = if (selected) colors.onPrimaryContainer else colors.onSurface) {
                            Box(Modifier.padding(horizontal = 9.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                                Text(title(item), style = style, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun QualityChoices(streamlink: Boolean, quality: Quality, select: (Quality) -> Unit) {
    Text(if (streamlink) "Stream quality" else "yt-dlp quality", fontWeight = FontWeight.Medium)
    Spacer(Modifier.height(8.dp))
    Choices(Quality.entries, quality, { it.title }, select)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OptionsSheet(options: Options, close: () -> Unit, perDownload: Boolean = false,
    languages: List<String> = emptyList(), aria2Available: Boolean = false,
    cyberdropConfigured: Boolean = false, siteUrl: String? = null, save: (Options) -> Unit) {
    val context = LocalContext.current
    val rules = (context.applicationContext as CoveApp).subscriptions
    var siteOnly by rememberSaveable { mutableStateOf(siteUrl != null && rules.optionsFor(siteUrl) != null) }
    var media by rememberSaveable { mutableStateOf(options.media) }
    var backend by rememberSaveable { mutableStateOf(options.backend) }
    var maximum by rememberSaveable { mutableStateOf(options.limit.takeIf { it > 0 }?.toString().orEmpty()) }
    var bySite by rememberSaveable { mutableStateOf(options.bySite) }
    var destination by rememberSaveable { mutableStateOf(options.destination) }
    var quality by rememberSaveable { mutableStateOf(options.quality) }
    var subtitles by rememberSaveable { mutableStateOf(options.subtitles) }
    var skipExisting by rememberSaveable { mutableStateOf(options.skipExisting) }
    var unmetered by rememberSaveable { mutableStateOf(options.unmetered) }
    var cbz by rememberSaveable { mutableStateOf(options.cbz) }
    var aria2 by rememberSaveable { mutableStateOf(options.aria2) }
    var archiveMode by rememberSaveable { mutableStateOf(options.archiveMode) }
    var deduplicate by rememberSaveable { mutableStateOf(options.deduplicate) }
    var pattern by rememberSaveable { mutableStateOf(options.pattern) }
    var folderPattern by rememberSaveable { mutableStateOf(options.folderPattern) }
    var segment by rememberSaveable { mutableStateOf((options.segmentSeconds / 60).takeIf { it > 0 }?.toString().orEmpty()) }
    var recording by rememberSaveable { mutableStateOf(options.isRecording) }
    var recordMinutes by rememberSaveable {
        mutableStateOf((options.recordSeconds / 60).takeIf { it > 0 }?.toString().orEmpty())
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                destination = uri.toString()
            } catch (_: SecurityException) {
                context.message("Couldn’t keep access to that folder. Choose another folder.")
            }
        }
    }
    val useStreamlink = backend == Backend.STREAMLINK
    val useCyberdrop = backend == Backend.CYBERDROP
    val canSaveComic = backend == Backend.AUTO || backend == Backend.GALLERY || useCyberdrop
    val valid = useStreamlink || maximum.isEmpty() || (maximum.toIntOrNull() ?: 0) > 0
    val compatible = media != Media.IMAGES || (backend != Backend.VIDEO && !useStreamlink)
    val useYtDlp = (backend == Backend.AUTO || backend == Backend.VIDEO) && media != Media.IMAGES && !cbz
    val validSegment = !useStreamlink || !recording || segment.isBlank() || (segment.toIntOrNull() ?: 0) in 1..360
    val validDuration = !useStreamlink || !recording || recordMinutes.isEmpty() ||
        (recordMinutes.toIntOrNull() ?: 0) in 1..MAX_RECORD_MINUTES
    val codes = subtitles.split(',').map(String::trim).filter(String::isNotEmpty)
    val validLanguages = !useYtDlp || codes.all { it.matches(Regex("[A-Za-z0-9-]{1,24}")) }
    val chooseBackend = { selected: Backend ->
        backend = selected
        if (selected == Backend.VIDEO || selected == Backend.STREAMLINK) cbz = false
    }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp).imePadding()) {
            Text("Download options", fontWeight = FontWeight.SemiBold, fontSize = 24.sp)
            Text(if (perDownload) "These settings apply to this selection." else "Applies to new downloads until you change it.",
                Modifier.padding(top = 4.dp),
                fontSize = 14.sp, color = colors.onSurfaceVariant)
            Spacer(Modifier.height(24.dp))
            Text("Media type", fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(10.dp))
            Choices(Media.entries, media, { it.title }) {
                media = it
                if (it != Media.IMAGES) cbz = false
            }
            Spacer(Modifier.height(22.dp))
            Text("Download engine", fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(10.dp))
            Choices(listOf(Backend.AUTO, Backend.GALLERY, Backend.VIDEO), backend, { it.title }, chooseBackend)
            Spacer(Modifier.height(7.dp))
            Choices(listOf(Backend.STREAMLINK, Backend.CYBERDROP), backend, { it.title }, chooseBackend)
            if (!compatible) {
                Text("Choose a gallery engine for images.", color = colors.error)
            } else if (backend == Backend.AUTO) {
                Text("Auto uses yt-dlp when gallery-dl has no extractor for a link.",
                    Modifier.padding(top = 6.dp), color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
            }
            if (useCyberdrop && !cyberdropConfigured) {
                Text(CYBERDROP_SETUP, Modifier.padding(top = 6.dp), color = colors.onSurfaceVariant)
            }
            if (useYtDlp || useStreamlink) {
                Spacer(Modifier.height(22.dp))
                QualityChoices(useStreamlink, quality) { quality = it }
            }
            if (useYtDlp) {
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(subtitles, { subtitles = it.take(180) }, Modifier.fillMaxWidth(),
                    label = { Text("Subtitle languages") }, placeholder = { Text("en, fr") },
                    singleLine = true, isError = !validLanguages, shape = softCorners,
                    supportingText = {
                        Text(when {
                            !validLanguages -> "Use language codes separated by commas."
                            languages.isNotEmpty() -> "Available: " + languages.take(10).joinToString(", ")
                            else -> "Optional. Saved alongside the video when available."
                        })
                    })
                if (aria2Available) AppearanceSwitch("Use aria2",
                    "Use up to four connections for direct yt-dlp files", aria2) { aria2 = it }
            }
            Spacer(Modifier.height(22.dp))
            if (useStreamlink) {
                AppearanceSwitch("Record live stream", "Finish and save from the download details", recording) {
                    recording = it
                }
                if (recording) OutlinedTextField(segment, { segment = it.filter(Char::isDigit).take(3) },
                    Modifier.fillMaxWidth(), label = { Text("Split every (minutes)") },
                    singleLine = true, isError = !validSegment, shape = softCorners,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    supportingText = { Text("1–360 minutes per part, or blank for one file") })
                if (recording) OutlinedTextField(recordMinutes, { value -> recordMinutes = value.filter { it in '0'..'9' }.take(3) },
                    Modifier.fillMaxWidth(), label = { Text("Recording length in minutes") },
                    placeholder = { Text("Until stopped") }, singleLine = true, isError = !validDuration,
                    supportingText = { Text(if (validDuration) "Leave blank to end the recording yourself."
                        else "Enter a duration from 1 to $MAX_RECORD_MINUTES minutes.") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), shape = softCorners)
            } else {
                OutlinedTextField(maximum, { value -> maximum = value.filter { it in '0'..'9' }.take(6) },
                    Modifier.fillMaxWidth(), label = { Text("Maximum files") },
                    placeholder = { Text("No limit") }, singleLine = true, isError = !valid,
                    trailingIcon = {
                        if (maximum.isNotEmpty()) IconButton({ maximum = "" }) { Icon(Icons.Rounded.Close, "Remove limit") }
                    },
                    supportingText = { Text(if (valid) "Leave blank to save every matching file." else "Enter a number greater than zero.") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), shape = softCorners)
            }
            Spacer(Modifier.height(12.dp))
            SectionTitle("Preservation")
            if (siteUrl != null) AppearanceSwitch("Use only for " + Uri.parse(siteUrl).host,
                "Remember these settings for this site. Turn off to return to global defaults.",siteOnly) { siteOnly = it }
            AppearanceSwitch("Archive mode", "Keep source details, descriptions, original media and SHA-256 checksums in separate folders.", archiveMode) { archiveMode = it }
            if (!archiveMode) AppearanceSwitch("Reuse identical files", "Reference verified copies across sites in this storage location.", deduplicate) { deduplicate = it }
            OutlinedTextField(pattern, { pattern = it.take(100) }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("File name template") }, placeholder = { Text("{name}") }, shape = softCorners)
            OutlinedTextField(folderPattern, { folderPattern = it.take(100) }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Subfolder template") }, placeholder = { Text("{creator}/{date}") }, shape = softCorners)
            Text("Use {name}, {creator}, {title}, {site}, {date} or {id}. Leave blank for defaults.", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(16.dp))
            SectionTitle("Saving")
            OptionRow(Icons.Outlined.Folder, "Choose folder",
                folderLabel(options.copy(destination = destination, bySite = bySite))) {
                folderPicker.launch(destination.takeIf { it.isNotEmpty() }?.let(Uri::parse))
            }
            if (destination.isNotEmpty()) TextButton({ destination = "" }) { Text("Use Downloads/Cove") }
            AppearanceSwitch("Organize by site", "Create a folder for each site", bySite) { bySite = it }
            if (!(useStreamlink && recording)) {
                AppearanceSwitch("Skip already downloaded", "Remember files saved to this destination",
                    skipExisting) { skipExisting = it }
            }
            AppearanceSwitch("Unmetered network only", "Queue until Android reports an unmetered connection",
                unmetered) { unmetered = it }
            if (canSaveComic) {
                AppearanceSwitch("Save as CBZ", "Package the gallery’s images into one comic archive", cbz) {
                    cbz = it
                    if (it) media = Media.IMAGES
                }
            }
            Spacer(Modifier.height(24.dp))
            ActionButton("Save options", Icons.Rounded.Check, {
                val result = options.copy(media = media, limit = if (useStreamlink) 0 else maximum.toIntOrNull() ?: 0, bySite = bySite,
                    backend = backend, destination = destination,
                    quality = if (useYtDlp || useStreamlink) quality else Quality.BEST,
                    subtitles = if (useYtDlp) codes.distinct().sorted().joinToString(",") else "",
                    skipExisting = skipExisting && !(useStreamlink && recording), unmetered = unmetered, cbz = cbz,
                    aria2 = aria2 && useYtDlp && aria2Available,
                    recording = useStreamlink && recording,
                    segmentSeconds = if (useStreamlink && recording) (segment.toIntOrNull() ?: 0) * 60 else 0,
                    archiveMode = archiveMode, deduplicate = deduplicate && !archiveMode,
                    pattern = pattern.trim(), folderPattern = folderPattern.trim(),
                    recordSeconds = if (useStreamlink && recording) (recordMinutes.toIntOrNull() ?: 0) * 60 else 0,
                    stream = options.stream.takeIf {
                        (useYtDlp || useStreamlink) && backend == options.backend && media == options.media && quality == options.quality
                    })
                if (siteUrl != null) rules.setRule(siteUrl, result.takeIf { siteOnly })
                save(result)
            }, valid && compatible && validLanguages && validDuration && validSegment && (!useCyberdrop || cyberdropConfigured))
            Spacer(Modifier.height(24.dp))
        }
    }
}

fun folderLabel(options: Options): String {
    val folder = if (options.destination.isEmpty()) "Downloads/Cove" else {
        runCatching { DocumentsContract.getTreeDocumentId(Uri.parse(options.destination)) }
            .getOrDefault("").substringAfterLast('/').substringAfterLast(':').ifEmpty { "Selected folder" }
    }
    return if (options.bySite) "$folder/site" else folder
}
