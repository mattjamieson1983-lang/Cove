package app.cove

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun SnapshotPicker(rows: List<SnapshotChoice>, close: () -> Unit, fullZip: Boolean = false,
    restore: (List<SnapshotChoice>) -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            SnapshotContents(rows, close, fullZip, restore)
        }
    }
}

@Composable
internal fun SnapshotContents(rows: List<SnapshotChoice>, close: () -> Unit, fullZip: Boolean = false,
    restore: (List<SnapshotChoice>) -> Unit) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    val chosen = remember(rows) { mutableStateMapOf<Int, SnapshotChoice>() }
    val results by produceState(rows, rows, query) {
        val text = query.trim()
        value = if (text.isEmpty()) rows else withContext(Dispatchers.Default) { rows.filter { it.matches(text) } }
    }
    val app = context.applicationContext as CoveApp
    val library by app.library.entries.collectAsState()
    val recovery by produceState<RecoverySelection?>(null,rows,library) {
        value = null
        value = withContext(Dispatchers.Default) { recoverySelection(rows,library) }
    }
    val total by remember(chosen) { derivedStateOf { restoreBytes(chosen.values) } }
    var review by remember(rows) { mutableStateOf<List<SnapshotChoice>?>(null) }
    review?.let { selection ->
        ReviewRestore(selection,fullZip,{ review = null },{ matches ->
            matches.forEach { chosen.remove(it) }
            review = null
        }) {
            review = null
            restore(selection)
        }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
        PageHeader(if (fullZip) "Backup files" else "Snapshot files", close)
        OutlinedTextField(query, { query = it.take(200) }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Search files, creators or collections") })
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("${results.size} of ${rows.size} files", Modifier.weight(1f), color = colors.onSurfaceVariant)
            TextButton({ chosen.clear() }, enabled = chosen.isNotEmpty()) { Text("Clear selection") }
        }
        LazyColumn(Modifier.weight(1f)) {
            item {
                ReportSelection(app,rows,chosen.values) { additions ->
                    chosen.putAll(additions.associateBy { it.position })
                    query = ""
                }
            }
            recovery?.takeIf { it.requested > 0 }?.let { plan ->
                item {
                    RecoverySuggestions(plan,chosen.values) { additions ->
                        chosen.putAll(additions.associateBy { it.position })
                        query = ""
                    }
                }
            }
            if (results.isEmpty()) item { Text("No matching files.", Modifier.padding(vertical = 16.dp)) }
            items(results, key = { it.position }) { row ->
                val checked = chosen.containsKey(row.position)
                Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox) {
                    if (it) chosen[row.position] = row else chosen.remove(row.position)
                }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked, onCheckedChange = null)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(row.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                        val info = listOf(Formatter.formatShortFileSize(context, row.size), row.creator, row.collection,
                            row.title.takeUnless { it == row.name }.orEmpty()).filter { it.isNotBlank() }
                        Text(info.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        HorizontalDivider()
        Text((if (fullZip) "Reads the full ZIP again. " else "") +
            "Adds copies to Downloads/Cove/Restored. App settings stay unchanged.",
            Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        Button({ review = chosen.values.toList() }, Modifier.fillMaxWidth().padding(bottom = 12.dp),
            enabled = chosen.isNotEmpty()) {
            Text(if (chosen.isEmpty()) "Review restore" else "Review ${chosen.size} · ${Formatter.formatShortFileSize(context, total)}")
        }
    }
}

@Composable
internal fun RecoverySuggestions(plan: RecoverySelection, selected: Collection<SnapshotChoice>,
    add: (List<SnapshotChoice>) -> Unit) {
    var show by remember(plan) { mutableStateOf(false) }
    OutlinedButton({ show = true },Modifier.fillMaxWidth()) {
        Text("Missing or changed · ${plan.requested}")
    }
    if (show) RecoveryReview(plan,selected,false,{ show = false },add)
}

@Composable
internal fun RecoveryReview(plan: RecoverySelection, selected: Collection<SnapshotChoice>, fromReport: Boolean,
    close: () -> Unit, add: (List<SnapshotChoice>) -> Unit) {
    val additions = plan.additions(selected)
    AlertDialog(onDismissRequest = close, title = { Text(if (fromReport) "Report matches" else "Find recovery copies") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (fromReport) {
                Text("Report entries · ${plan.requested}")
                Text("Cove uses names and checksums from the report to select backup copies. No files or settings are imported from the report.")
            } else {
                Text("Based on the last library check. Run Verify all first if files have moved or changed.")
                Text("Missing or changed entries · ${plan.requested}")
            }
            if (plan.noChecksum > 0) Text("No recorded checksum · ${plan.noChecksum}")
            if (plan.absent > 0) Text("No matching backup entry · ${plan.absent}")
            Text("Distinct matches · ${plan.candidates.size}")
            Text("Cove matches by SHA-256 and size across the whole backup. Each match adds at most one copy. Your selections stay checked.")
            Text("Review the selection before restoring. Copies are verified during restore. Original library entries stay unchanged.")
        }
    },confirmButton = {
        TextButton({ add(additions); close() },enabled = additions.isNotEmpty()) {
            Text("Add to selection · ${additions.size}")
        }
    },dismissButton = { TextButton(close) { Text("Cancel") } })
}
