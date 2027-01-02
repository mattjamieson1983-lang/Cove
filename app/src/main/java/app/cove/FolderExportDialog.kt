package app.cove

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable
internal fun FolderExportDialog(app: CoveApp, rows: List<LibraryEntry>, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var work by remember { mutableStateOf<Job?>(null) }
    var status by remember { mutableStateOf("Checking selection…") }
    var done by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var plan by remember { mutableStateOf<FolderExport?>(null) }
    LaunchedEffect(Unit) {
        try {
            plan = withContext(Dispatchers.Default) { planFolderExport(rows) }
            status = ""
        } catch (issue: BackupIssue) {
            failed = true
            status = issue.message.orEmpty()
        }
    }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val selected = plan
        if (uri != null && selected != null && work == null) {
            status = "Creating a folder…"
            failed = false
            work = scope.launch {
                val owner = coroutineContext.job
                try {
                    val folder = withContext(Dispatchers.IO) {
                        BackupJobs.exclusive {
                            app.exportVerifiedFolder(uri,selected,{ owner.isActive }) { status = it }
                        }
                    }
                    val count = if (selected.files.size == 1) "1 file" else "${selected.files.size} files"
                    status = "Copied and verified $count in $folder."
                    done = true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (problem: Exception) {
                    failed = true
                    status = (problem as? BackupIssue)?.message ?: "Couldn’t finish the export. Check access and available space."
                } finally {
                    if (!isActive) status = "Export stopped."
                    work = null
                }
            }
        }
    }
    val leave: () -> Unit = { if (work != null) work?.cancel() else close() }
    AlertDialog(onDismissRequest = leave,title = { Text("Copy to folder") },text = {
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(10.dp)) {
            plan?.let { Text("Selected files · ${it.files.size} · ${Formatter.formatFileSize(app,it.bytes)}") }
            if (!done) {
                Text("Save unencrypted media in a new subfolder. Each name gets a number. Existing files stay in place.")
                Text("Cove reads each copy again and adds SHA256SUMS at the end. Cloud storage may use data. A stopped export can leave partial copies.")
            }
            if (status.isNotEmpty()) Text(status,color = if (failed) colors.error else colors.onSurface)
            if (work != null) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    },confirmButton = {
        if (!done && work == null && plan != null)
            TextButton({ choose.launch(null) }) { Text("Choose folder") }
        else TextButton(leave) { Text(if (work == null) "Close" else "Stop export") }
    },dismissButton = {
        if (!done && work == null && plan != null) TextButton(close) { Text("Cancel") }
    })
}
