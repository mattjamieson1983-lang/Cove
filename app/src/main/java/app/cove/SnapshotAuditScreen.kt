package app.cove

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.*

@Composable
internal fun SnapshotAuditDialog(app: CoveApp, report: SnapshotAudit, close: () -> Unit, rebuild: () -> Unit) {
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri == null || saving) return@rememberLauncherForActivityResult
        saving = true
        error = false
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val owner = currentCoroutineContext().job
                    checkNotNull(app.contentResolver.openOutputStream(uri,"wt")).use {
                        writeAuditCsv(it,report) { owner.isActive }
                    }
                }
                app.message("Exported verification report")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = true
            } finally {
                saving = false
            }
        }
    }
    val leave: () -> Unit = { if (!saving) close() }
    Dialog(onDismissRequest = leave,properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            AuditContents(app,report,saving,error,leave,rebuild) {
                export.launch(report.snapshot.removeSuffix(".zip") + "-verification.csv")
            }
        }
    }
}

@Composable
internal fun AuditContents(app: CoveApp, report: SnapshotAudit, saving: Boolean, error: Boolean,
    close: () -> Unit, rebuild: () -> Unit, export: () -> Unit) {
    var issues by remember(report) { mutableStateOf(report.issues.isNotEmpty()) }
    var query by remember(report) { mutableStateOf("") }
    val rows by produceState(if (issues) report.issues else report.entries,report,issues,query) {
        val files = if (issues) report.issues else report.entries
        val text = query.trim()
        value = if (text.isEmpty()) files else withContext(Dispatchers.Default) {
            files.filter { it.name.contains(text,true) || it.zip.contains(text,true) || it.sha.startsWith(text,true) }
        }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
        PageHeader("Verification report",close)
        OutlinedTextField(query,{ query = it.take(200) },Modifier.fillMaxWidth(),singleLine = true,
            label = { Text("Search files or hashes") })
        LazyColumn(Modifier.weight(1f),verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 12.dp)) {
            item {
                Text(report.summary,style = MaterialTheme.typography.titleMedium)
                Text(report.snapshot,style = MaterialTheme.typography.bodySmall,color = colors.onSurfaceVariant)
                if (report.skipped > 0) Text("Skipped entries · ${report.skipped}. Reconnect and verify again.",
                    color = colors.error)
                if (report.issues.isNotEmpty()) {
                    if (report.canRebuild) {
                        Text("If the matching originals are still in your library, create a new snapshot with verified replacements.",
                            style = MaterialTheme.typography.bodySmall)
                        Button(rebuild,enabled = !saving) { Text("Rebuild backup") }
                    } else Text("Restore access and verify again before rebuilding. Multiple entries can share one ZIP.",
                        style = MaterialTheme.typography.bodySmall)
                    FilterChip(issues,{ issues = !issues },label = { Text("Needs attention · ${report.issues.size}") })
                }
                Text("The CSV includes all file names, backup ZIP names, expected checksums and check results. Keep it private.",
                    style = MaterialTheme.typography.bodySmall)
                if (saving) LinearProgressIndicator(Modifier.fillMaxWidth()) else
                    OutlinedButton(export) { Text("Export CSV") }
                if (error) Text("Couldn’t save the report. Check folder access and available space.",color = colors.error)
                HorizontalDivider()
            }
            if (rows.isEmpty()) item { Text(if (report.entries.isEmpty()) "This snapshot contains no media." else "No matching entries.") }
            items(rows,key = { it.position }) { file ->
                Column {
                    Text(file.name,fontWeight = FontWeight.Medium,maxLines = 2,overflow = TextOverflow.Ellipsis)
                    Text(file.result.label + " · " + Formatter.formatShortFileSize(app,file.size),
                        color = if (file.result == AuditResult.VERIFIED) colors.primary else colors.error,
                        style = MaterialTheme.typography.labelLarge)
                    Text(file.zip,style = MaterialTheme.typography.bodySmall,color = colors.onSurfaceVariant)
                }
            }
        }
    }
}
