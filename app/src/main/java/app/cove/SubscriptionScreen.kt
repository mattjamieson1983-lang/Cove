package app.cove

import android.net.Uri
import android.text.format.DateUtils
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.DateFormat
import java.util.Date

@Composable
internal fun SubscriptionsScreen(app: CoveApp, seed: String, defaults: Options) {
    val store = app.subscriptions
    val watches by store.watches.collectAsStateWithLifecycle()
    val transfers by app.downloads.items.collectAsStateWithLifecycle()
    var creating by rememberSaveable { mutableStateOf(false) }
    var removing by remember { mutableStateOf<Watch?>(null) }
    var history by remember { mutableStateOf<Watch?>(null) }
    var retries by remember { mutableIntStateOf(app.retryCount()) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Spacer(Modifier.height(20.dp))
            Text("Subscriptions", fontWeight = FontWeight.SemiBold, fontSize = 25.sp)
            Text("Watch a gallery, channel, feed or playlist for changes, or schedule a recording.",
                color = colors.onSurfaceVariant, modifier = Modifier.padding(vertical = 10.dp))
            ActionButton("Add source", Icons.Rounded.Add, { creating = true }, watches.size < 60)
        }
        items(watches, key = { it.id }) { w ->
            val active = transfers.any { it.options.scheduled == w.id && it.phase.active }
            Column(Modifier.fillMaxWidth().clip(softCorners).background(colors.surfaceContainer).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(Uri.parse(w.url).host.orEmpty(), Modifier.weight(1f), fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Switch(w.enabled, { value ->
                        store.change(w.copy(enabled = value, due = maxOf(w.due, System.currentTimeMillis()), attempt = 0))
                    }, enabled = !active)
                }
                Text(safeSource(w.url), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                Text(w.kind.title + " · " + if (w.hours == 0) "Once" else "Every ${w.hours} h",
                    color = colors.primary)
                if (w.enabled) Text("Next window · " + DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT)
                    .format(Date(windowTime(w.due, w.night))), style = MaterialTheme.typography.bodySmall)
                Text(buildList {
                    add(if (w.auto) "Save media" else "Monitor only")
                    if (w.options.unmetered) add("Unmetered")
                    if (w.charging) add("Charging")
                    if (w.night) add("Overnight")
                }.joinToString(" · "),style = MaterialTheme.typography.bodySmall)
                if (w.checked > 0) Text("Checked " + DateUtils.getRelativeTimeSpanString(w.checked),
                    style = MaterialTheme.typography.bodySmall)
                if (w.report.isNotEmpty()) Text(w.report, color = colors.onSurfaceVariant)
                if (w.history.isNotEmpty()) TextButton({ history = w }) {
                    Text("Change history (${w.history.size})")
                }
                if (w.auto && w.kind == SourceKind.PAGE && !active)
                    AppearanceSwitch("Save edited items", "Keep a new copy when listing details change.",w.refreshEdits) {
                        store.change(w.copy(refreshEdits = it))
                    }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ store.change(w.copy(enabled = true, due = System.currentTimeMillis(), attempt = 0)) },
                        enabled = !active) {
                        Text(if (w.kind == SourceKind.LIVE) "Request recording" else "Check when ready")
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton({ removing = w }) { Icon(Icons.Outlined.DeleteOutline, "Remove source") }
                }
            }
        }
        item {
            SectionTitle("Automatic retries")
            Text("Retry failed downloads and scheduled checks with increasing delays. Live captures need manual recovery.",
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp))
            Choices(listOf(0, 1, 2, 3, 5), retries, { if (it == 0) "Off" else it.toString() }) {
                retries = it
                app.preferences().edit().putInt("retryCount", it).apply()
            }
        }
    }
    if (creating) AddWatch(app, seed, defaults) { creating = false }
    history?.let { watch ->
        AlertDialog({ history = null }, title = { Text("Change history") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Last 20 listing changes. Unlisted items may have moved outside the preview. Local copies stay in your library.",
                    style = MaterialTheme.typography.bodySmall)
                watch.history.forEach { change ->
                    HorizontalDivider()
                    Text(change)
                }
            }
        }, confirmButton = { TextButton({ history = null }) { Text("Close") } })
    }
    removing?.let { watch ->
        AlertDialog({ removing = null }, title = { Text("Remove subscription?") },
            text = { Text("This stops checks and cancels any active transfer for this source. Saved files stay in your library.") },
            confirmButton = { TextButton({ store.change(watch, remove = true); removing = null }) { Text("Remove") } },
            dismissButton = { TextButton({ removing = null }) { Text("Keep") } })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddWatch(app: CoveApp, seed: String, defaults: Options, close: () -> Unit) {
    var raw by rememberSaveable { mutableStateOf(seed) }
    val url = extractLink(raw.trim())?.takeIf { it == raw.trim() }
    var name by rememberSaveable { mutableStateOf(if (defaults.isRecording) SourceKind.LIVE else SourceKind.PAGE) }
    var hosts by rememberSaveable { mutableStateOf("") }
    var auto by rememberSaveable { mutableStateOf(true) }
    var night by rememberSaveable { mutableStateOf(false) }
    var charging by rememberSaveable { mutableStateOf(false) }
    var hours by rememberSaveable { mutableIntStateOf(if (defaults.isRecording) 0 else 24) }
    var delay by rememberSaveable { mutableStateOf("") }
    var encoded by rememberSaveable { mutableStateOf(defaults.json().toString()) }
    var configure by rememberSaveable { mutableStateOf(false) }
    val isLive = name == SourceKind.LIVE
    val settings = Options.read(encoded).let { current ->
        if (isLive) current.copy(backend = Backend.STREAMLINK, recording = true, cbz = false,
            media = Media.ALL, skipExisting = false, stream = null, limit = 0, aria2 = false)
        else current.copy(recording = false, selected = emptySet(), skipExisting = true,
            segmentSeconds = 0, recordSeconds = 0, stream = null)
    }
    if (configure) {
        OptionsSheet(settings, { configure = false }, perDownload = true, aria2Available = app.engine.hasAria2,
            cyberdropConfigured = app.engine.cyberdropCredentials().endpoint.isNotEmpty()) {
            encoded = it.json().toString(); configure = false
        }
        return
    }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding()
            .padding(horizontal = 22.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionTitle("Add source")
            OutlinedTextField(raw, { raw = it.take(8192) }, Modifier.fillMaxWidth(), label = { Text("Source URL") },
                singleLine = true, shape = softCorners, isError = raw.isNotBlank() && url == null)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SourceKind.entries.forEach { kind ->
                    FilterChip(name == kind, { name = kind; hours = if (kind == SourceKind.LIVE) 0 else 24 },
                        { Text(kind.title) })
                }
            }
            if (name == SourceKind.FEED) {
                Text("Use an HTTPS feed. Cove accepts up to 200 entries from the feed host and any hosts you allow.",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(hosts,{ hosts = it.take(500) }, Modifier.fillMaxWidth(), label = { Text("Other media hosts, comma separated") })
            }
            OptionRow(Icons.Rounded.Tune, "Download options", settings.summary) { configure = true }
            Text("Repeat", fontWeight = FontWeight.Medium)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0,1,6,12,24,168).forEach { h ->
                    FilterChip(hours == h, { hours = h }, { Text(when(h) {
                        0 -> "Once"; 24 -> "Daily"; 168 -> "Weekly"; else -> "$h h"
                    }) })
                }
            }
            OutlinedTextField(delay, { delay = it.filter(Char::isDigit).take(5) }, Modifier.fillMaxWidth(),
                label = { Text("Start after (minutes)") }, placeholder = { Text("As soon as possible") }, singleLine = true)
            if (!isLive) AppearanceSwitch("Save new items", "Includes existing media on the first check", auto) { auto = it }
            AppearanceSwitch("Only while charging", "Wait until external power is connected",charging) { charging = it }
            AppearanceSwitch("Overnight starts", "Between midnight and 6 am, local time",night) { night = it }
            Text("Android schedules background jobs and may delay or interrupt them. Use a manual recording for time-critical events.",
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            ActionButton("Schedule",Icons.Outlined.Schedule,{
                val due = System.currentTimeMillis() + (delay.toLongOrNull() ?: 0) * 60000
                if (url != null) runCatching {
                    app.subscriptions.add(Watch(0,url,name,settings,hours,charging,night, auto || isLive,due,hosts=hosts))
                }.onSuccess { close() }.onFailure { app.message("Android couldn’t schedule this source.") }
            },url != null && (name != SourceKind.FEED || url.startsWith("https://")))
            Spacer(Modifier.height(20.dp))
        }
    }
}
