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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun Settings(
    engine: Engine, options: Options, theme: AppearanceSettings, change: (AppearanceSettings) -> Unit,
    configure: () -> Unit, back: () -> Unit
) {
    val context = LocalContext.current
    var showLicense by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        PageHeader("Settings", back)
        SectionTitle("Download engines")
        Spacer(Modifier.height(12.dp))
        PythonEngine.entries.forEach { backend ->
            val state by engine.status(backend).collectAsStateWithLifecycle()
            LaunchedEffect(backend) { engine.manage(backend, "status") }
            EnginePanel(backend.project, state) { engine.manage(backend, it) }
            Spacer(Modifier.height(12.dp))
        }
        OptionRow(Icons.Outlined.VideoLibrary, "FFmpeg " + BuildConfig.FFMPEG_VERSION,
            if (engine.hasFfmpeg) "Bundled · Updates with Cove" else "Single-stream downloads",
            { context.view("https://github.com/mattjamieson1983-lang/Cove/releases") })
        if (engine.hasAria2) OptionRow(Icons.Outlined.Speed, "aria2 1.37.0",
            "Parallel downloads · Configure in Download options", configure)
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
private fun AppearanceSwitch(title: String, subtitle: String, checked: Boolean, enabled: Boolean = true,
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
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        items.forEach { item ->
            val selected = current == item
            Surface(selected = selected, onClick = { select(item) }, modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                shape = CircleShape,
                border = BorderStroke(1.dp, if (selected) colors.primary else colors.outlineVariant),
                color = if (selected) colors.primaryContainer else Color.Transparent,
                contentColor = if (selected) colors.onPrimaryContainer else colors.onSurface) {
                Box(Modifier.padding(horizontal = 4.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                    Text(title(item), fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, fontSize = 14.sp)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OptionsSheet(options: Options, close: () -> Unit, perDownload: Boolean = false,
    languages: List<String> = emptyList(), aria2Available: Boolean = false, save: (Options) -> Unit) {
    val context = LocalContext.current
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
    val valid = maximum.isEmpty() || (maximum.toIntOrNull() ?: 0) > 0
    val compatible = media != Media.IMAGES || backend != Backend.VIDEO
    val useVideo = backend != Backend.GALLERY && media != Media.IMAGES && !cbz
    val codes = subtitles.split(',').map(String::trim).filter(String::isNotEmpty)
    val validLanguages = !useVideo || codes.all { it.matches(Regex("[A-Za-z0-9-]{1,24}")) }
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
            Choices(Backend.entries, backend, { it.title }) {
                backend = it
                if (it == Backend.VIDEO) cbz = false
            }
            if (!compatible) {
                Text("Choose Auto or gallery-dl for images.", color = colors.error)
            } else if (backend == Backend.AUTO) {
                Text("Auto uses yt-dlp when gallery-dl has no extractor for a link.",
                    Modifier.padding(top = 6.dp), color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
            }
            if (useVideo) {
                Spacer(Modifier.height(22.dp))
                Text("yt-dlp quality", fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                Choices(Quality.entries, quality, { it.title }) { quality = it }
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
            OutlinedTextField(maximum, { value -> maximum = value.filter { it in '0'..'9' }.take(6) },
                Modifier.fillMaxWidth(), label = { Text("Maximum files") },
                placeholder = { Text("No limit") }, singleLine = true, isError = !valid,
                trailingIcon = {
                    if (maximum.isNotEmpty()) IconButton({ maximum = "" }) { Icon(Icons.Rounded.Close, "Remove limit") }
                },
                supportingText = { Text(if (valid) "Leave blank to save every matching file." else "Enter a number greater than zero.") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), shape = softCorners)
            Spacer(Modifier.height(12.dp))
            SectionTitle("Saving")
            OptionRow(Icons.Outlined.Folder, "Choose folder",
                folderLabel(options.copy(destination = destination, bySite = bySite))) {
                folderPicker.launch(destination.takeIf { it.isNotEmpty() }?.let(Uri::parse))
            }
            if (destination.isNotEmpty()) TextButton({ destination = "" }) { Text("Use Downloads/Cove") }
            AppearanceSwitch("Organize by site", "Create a folder for each site", bySite) { bySite = it }
            AppearanceSwitch("Skip already downloaded", "Remember files saved to this destination",
                skipExisting) { skipExisting = it }
            AppearanceSwitch("Unmetered network only", "Queue until Android reports an unmetered connection",
                unmetered) { unmetered = it }
            if (backend != Backend.VIDEO) {
                AppearanceSwitch("Save as CBZ", "Package the gallery’s images into one comic archive", cbz) {
                    cbz = it
                    if (it) media = Media.IMAGES
                }
            }
            Spacer(Modifier.height(24.dp))
            ActionButton("Save options", Icons.Rounded.Check, {
                save(options.copy(media = media, limit = maximum.toIntOrNull() ?: 0, bySite = bySite,
                    backend = backend, destination = destination, quality = if (useVideo) quality else Quality.BEST,
                    subtitles = if (useVideo) codes.distinct().sorted().joinToString(",") else "",
                    skipExisting = skipExisting, unmetered = unmetered, cbz = cbz,
                    aria2 = aria2 && useVideo && aria2Available,
                    stream = options.stream.takeIf {
                        useVideo && backend == options.backend && media == options.media && quality == options.quality
                    }))
            }, valid && compatible && validLanguages)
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
