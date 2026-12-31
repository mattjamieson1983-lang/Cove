package app.cove

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlinx.coroutines.*

@Composable
internal fun ReportDialog(app: CoveApp, rows: List<LibraryEntry>, close: () -> Unit) {
    var format by rememberSaveable { mutableStateOf(ReportFormat.CSV) }
    var details by rememberSaveable { mutableStateOf(false) }
    var flagged by rememberSaveable { mutableStateOf(false) }
    val selected = remember(rows, flagged) { if (flagged) rows.filter { it.damaged } else rows }
    val scope = rememberCoroutineScope()
    var requested by remember { mutableStateOf<List<LibraryEntry>?>(null) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    fun save(uri: Uri?, kind: ReportFormat) {
        val selection = requested
        requested = null
        if (uri == null) return
        if (selection == null) {
            failed = true
            return
        }
        val extra = details
        saving = true
        failed = false
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val writer = currentCoroutineContext().job
                    checkNotNull(app.contentResolver.openOutputStream(uri, "wt")).use {
                        writeLibraryReport(it, selection, kind, extra) { writer.isActive }
                    }
                }
                app.message(if (selection.size == 1) "Exported 1 entry" else "Exported ${selection.size} entries")
                close()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                saving = false
            }
        }
    }
    val csv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ReportFormat.CSV.mime)) { save(it, ReportFormat.CSV) }
    val json = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ReportFormat.JSON.mime)) { save(it, ReportFormat.JSON) }
    AlertDialog(onDismissRequest = { if (!saving) close() }, title = { Text("Export file report") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val count = if (selected.size == 1) "1 entry" else "${selected.size} entries"
                Text("$count · file names, types, sizes, original SHA-256 values and latest check results")
                if (saving) LinearProgressIndicator(Modifier.fillMaxWidth()) else {
                    Choices(ReportFormat.entries, format, { it.label }) { format = it }
                    AppearanceSwitch("Only flagged files", "Changed, missing or unavailable", flagged) { flagged = it }
                    AppearanceSwitch("Include more details", "Creator, collection, tags and source host", details) { details = it }
                    Text("Use Verify all first for up-to-date results. The report is unencrypted. It omits file locations, full links and media.",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    if (failed) Text("Couldn’t finish writing. The report may be incomplete. Choose another location.", color = colors.error)
                }
            }
        },
        confirmButton = { TextButton({
            requested = selected
            val name = "Cove-report-${LocalDate.now()}.${format.extension}"
            if (format == ReportFormat.CSV) csv.launch(name) else json.launch(name)
        }, enabled = !saving && selected.isNotEmpty()) { Text("Save report") } },
        dismissButton = { TextButton(close, enabled = !saving) { Text("Cancel") } })
}
