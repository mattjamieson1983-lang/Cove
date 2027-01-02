package app.cove

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.*

@Composable
internal fun PortableReportDialog(app: CoveApp, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var work by remember { mutableStateOf<Job?>(null) }
    var expected by remember { mutableStateOf<List<ReportItem>?>(null) }
    var review by remember { mutableStateOf<ReportCheck?>(null) }
    var status by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    fun runTask(message: String, block: suspend (() -> Boolean) -> Unit) {
        if (work != null) return
        review = null
        failed = false
        status = message
        work = scope.launch {
            try {
                val owner = coroutineContext.job
                block { owner.isActive }
                status = ""
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isActive) {
                    failed = true
                    status = (error as? BackupIssue)?.message ?: "Couldn’t check the files. Check access and try again."
                }
            } finally {
                if (!isActive) status = "Check cancelled."
                work = null
            }
        }
    }
    val reportPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            expected = null
            runTask("Reading report…") { active ->
                expected = withContext(Dispatchers.IO) { app.openBackup(uri).use { parseFileReport(it,active) } }
            }
        }
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val rows = expected
        if (uri != null && rows != null) runTask("Reading folder…") { active ->
            review = withContext(Dispatchers.IO) {
                compareReport(rows,app.folderFiles(uri,true,active),active,{ number ->
                    if (number == 1 || number % 10 == 0) status = "Checking file $number…"
                }) { app.openBackup(it.uri) }
            }
        }
    }
    val leave: () -> Unit = { if (work != null) work?.cancel() else close() }
    Dialog(onDismissRequest = leave,properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
                PageHeader("Check a file report",leave)
                val result = review
                if (result != null) PortableMatches(result) { review = null }
                else LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item {
                        Text("Choose a Cove JSON file report from Library health. Compare it with a folder of media on this device or in cloud storage.")
                    }
                    item {
                        Text("Cove checks the contents of supported media in this folder and its subfolders. Names can change. Cloud files may use data. Your files and library stay unchanged.",
                            style = MaterialTheme.typography.bodyMedium,color = colors.onSurfaceVariant)
                    }
                    if (status.isNotEmpty()) item {
                        Text(status,color = if (failed) colors.error else colors.onSurface)
                    }
                    if (work == null) {
                        item {
                            OutlinedButton({ reportPicker.launch(arrayOf("application/json","text/plain","application/octet-stream")) },
                                Modifier.fillMaxWidth()) { Text("Choose JSON report") }
                        }
                        expected?.let { rows ->
                            val unchecked = rows.count { it.sha.isEmpty() }
                            item {
                                Text("Report entries · ${rows.size}")
                                Text("Without checksums · $unchecked")
                            }
                            item {
                                if (unchecked == rows.size)
                                    Text("This report has no checksums. Use Verify all in the original library and export a new report.",
                                        color = colors.error)
                                else Button({ folderPicker.launch(null) },Modifier.fillMaxWidth()) { Text("Check media folder") }
                            }
                        }
                    } else item {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        TextButton({ work?.cancel() }) { Text("Cancel check") }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ColumnScope.PortableMatches(result: ReportCheck, another: () -> Unit) {
    var onlyIssues by remember(result) { mutableStateOf(result.issues.isNotEmpty()) }
    var query by remember(result) { mutableStateOf("") }
    val shown by produceState(if (onlyIssues) result.issues else result.rows,query,onlyIssues,result) {
        val rows = if (onlyIssues) result.issues else result.rows
        val search = query.trim()
        value = if (search.isEmpty()) rows else withContext(Dispatchers.Default) {
            rows.filter { it.item.name.contains(search,true) || it.found.orEmpty().contains(search,true) ||
                it.item.sha.startsWith(search,true) }
        }
    }
    OutlinedTextField(query,{ query = it.take(200) },Modifier.fillMaxWidth(),singleLine = true,
        label = { Text("Search files or hashes") })
    LazyColumn(Modifier.weight(1f),verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(vertical = 12.dp)) {
        item {
            Text("Matched ${result.matches} of ${result.rows.size} entries",style = MaterialTheme.typography.titleMedium)
            Text("Files scanned · ${result.scanned}    Different names · ${result.renamed}")
            if (result.inaccessible > 0) Text("Couldn’t read ${result.inaccessible} files. Some matches may be missing.",
                color = colors.error)
            Text("Matches use SHA-256 and file size. One file can match several report entries.",
                style = MaterialTheme.typography.bodySmall,color = colors.onSurfaceVariant)
            if (result.issues.isNotEmpty()) FilterChip(onlyIssues,{ onlyIssues = !onlyIssues },
                label = { Text("Needs attention · ${result.issues.size}") })
            TextButton(another) { Text("Check another folder") }
            HorizontalDivider()
        }
        if (shown.isEmpty()) item { Text("No results for this search.") }
        items(shown) { row ->
            Column {
                Text(row.item.name,fontWeight = FontWeight.Medium)
                Text(row.status,color = if (row.found == null) colors.error else colors.primary)
                if (row.found != null && row.found != row.item.name)
                    Text(row.found,style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
