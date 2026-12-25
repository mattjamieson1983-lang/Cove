package app.cove

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun Settings(
    engine: Engine, options: Options, theme: Appearance, change: (Appearance) -> Unit,
    configure: () -> Unit, back: () -> Unit
) {
    val context = LocalContext.current
    val status by engine.status.collectAsStateWithLifecycle()
    var showLicense by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { engine.manage("status") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        PageHeader("Settings", back)
        EnginePanel(status, engine::manage)
        Spacer(Modifier.height(26.dp))
        SectionTitle("Appearance")
        Spacer(Modifier.height(12.dp))
        Choices(Appearance.entries, theme, { it.name }, change)
        Spacer(Modifier.height(26.dp))
        SectionTitle("Downloads")
        Spacer(Modifier.height(4.dp))
        OptionRow(Icons.Rounded.Tune, "Download options", options.summary, configure)
        OptionRow(Icons.Outlined.Folder, "Save location",
            if (options.bySite) "Downloads/Cove by site" else "Downloads/Cove") {
            try {
                context.startActivity(android.content.Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS))
            } catch (_: android.content.ActivityNotFoundException) {
                context.message("Open Downloads/Cove in your file manager.")
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 16.dp), color = colors.outlineVariant)
        OptionRow(Icons.Outlined.Language, "Supported sites", "gallery-dl documentation", { context.view(SITES) })
        OptionRow(Icons.Outlined.Info, "About Cove", "Version 1.0.0  ·  Licenses", { showLicense = true })
        Spacer(Modifier.height(22.dp))
    }

    if (showLicense) {
        AlertDialog(onDismissRequest = { showLicense = false }, title = { Text("Cove 1.0.0") },
            text = {
                val license = remember {
                    context.assets.open("gallery-dl-LICENSE.txt").bufferedReader().use { it.readText() }
                }
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Cove is an independent Android interface for gallery-dl, inspired by Seal.")
                    Spacer(Modifier.height(14.dp))
                    Text("gallery-dl © Mike Fährmann and contributors. Distributed under the GNU GPL version 2.")
                    TextButton({ context.view("https://codeberg.org/mikf/gallery-dl") }) { Text("gallery-dl source") }
                    Text(license, fontSize = 12.sp, lineHeight = 17.sp)
                }
            }, confirmButton = { TextButton({ showLicense = false }) { Text("Close") } })
    }
}

@Composable
fun EnginePanel(state: EngineState, action: (String) -> Unit) {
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
                Text("gallery-dl", fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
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
        title = { Text("Restore gallery-dl?") },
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
fun OptionsSheet(options: Options, close: () -> Unit, save: (Options) -> Unit) {
    var media by rememberSaveable { mutableStateOf(options.media) }
    var maximum by rememberSaveable { mutableStateOf(options.limit.takeIf { it > 0 }?.toString().orEmpty()) }
    var bySite by rememberSaveable { mutableStateOf(options.bySite) }
    val valid = maximum.isEmpty() || (maximum.toIntOrNull() ?: 0) > 0
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp).imePadding()) {
            Text("Download options", fontWeight = FontWeight.SemiBold, fontSize = 24.sp)
            Text("Applies to new downloads until you change it.", Modifier.padding(top = 4.dp),
                fontSize = 14.sp, color = colors.onSurfaceVariant)
            Spacer(Modifier.height(24.dp))
            Text("Media type", fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(10.dp))
            Choices(Media.entries, media, { it.title }) { media = it }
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
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Organize by site", fontWeight = FontWeight.Medium)
                    Text(if (bySite) "Downloads/Cove/site" else "Downloads/Cove",
                        color = colors.onSurfaceVariant, fontSize = 14.sp)
                }
                Switch(bySite, { bySite = it })
            }
            Spacer(Modifier.height(24.dp))
            ActionButton("Save options", Icons.Rounded.Check,
                { save(Options(media, maximum.toIntOrNull() ?: 0, bySite)) }, valid)
            Spacer(Modifier.height(24.dp))
        }
    }
}
