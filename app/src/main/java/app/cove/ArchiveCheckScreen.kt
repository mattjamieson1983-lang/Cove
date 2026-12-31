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
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable
internal fun ArchiveCheckDialog(app: CoveApp, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    var result by remember { mutableStateOf<ArchiveCheck?>(null) }
    var status by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null || job != null) return@rememberLauncherForActivityResult
        job = scope.launch {
            val owner = coroutineContext.job
            val active = { owner.isActive }
            result = null
            status = "Reading folder…"
            try {
                result = withContext(Dispatchers.IO) {
                    val files = app.treeDocuments(uri,recursive = true, archive = true, active)
                    app.checkArchiveFolder(files,active) { i, total -> status = "Checking file $i of $total" }
                }
                status = ""
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                status = if (error is BackupIssue) error.message.orEmpty()
                    else "Couldn’t read the archive. Check the checksum list and folder access."
            } finally { job = null }
        }
    }
    val working = job != null
    val summary = result
    AlertDialog(onDismissRequest = { if (!working) close() },
        title = { Text("Verify archive folder") },
        text = {
            LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (working) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                else if (summary == null) item {
                    Text("Choose the folder containing SHA256SUMS from an Archive mode download. Cove reads the listed files without changing them or adding them to your library.")
                    Spacer(Modifier.height(8.dp))
                    Text("Cloud providers may download files. A match confirms the contents agree with the list. It cannot prove the origin of either.",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                } else {
                    item {
                        Text("${summary.verified} verified · ${Formatter.formatShortFileSize(app, summary.bytes)}",
                            style = MaterialTheme.typography.titleMedium, color = colors.primary)
                        Text("${summary.failed} failed · ${summary.extras} unlisted",
                            color = if (summary.failed > 0) colors.error else colors.onSurfaceVariant)
                        if (summary.extras > 0) Text("Unlisted files have no recorded checksum and were skipped.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    items(summary.issues) { issue ->
                        Column {
                            Text(issue.result, color = if (issue.result == "Unlisted") colors.onSurfaceVariant else colors.error,
                                style = MaterialTheme.typography.labelLarge)
                            Text(issue.path, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (status.isNotEmpty()) item { Text(status, color = if (working) colors.onSurfaceVariant else colors.error) }
            }
        },
        confirmButton = {
            if (!working) TextButton({ picker.launch(null) }) { Text(if (summary == null) "Choose folder" else "Check another") }
        },
        dismissButton = {
            TextButton({ job?.cancel(); close() }) { Text(if (summary == null) "Cancel" else "Done") }
        })
}
