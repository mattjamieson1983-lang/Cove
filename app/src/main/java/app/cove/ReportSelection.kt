package app.cove

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.*

@Composable
internal fun ReportSelection(app: CoveApp, rows: List<SnapshotChoice>, selected: Collection<SnapshotChoice>,
    add: (List<SnapshotChoice>) -> Unit) {
    val scope = rememberCoroutineScope()
    var task by remember { mutableStateOf<Job?>(null) }
    var review by remember(rows) { mutableStateOf<RecoverySelection?>(null) }
    var message by remember { mutableStateOf("") }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && task == null) {
            message = ""
            task = scope.launch {
                try {
                    val work = coroutineContext.job
                    review = withContext(Dispatchers.IO) {
                        val items = app.openBackup(uri).use { parseFileReport(it) { work.isActive } }
                        reportSelection(rows,items)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (isActive) message = (error as? BackupIssue)?.message ?: "Couldn’t read this file report."
                } finally {
                    task = null
                }
            }
        }
    }
    Column(Modifier.fillMaxWidth()) {
        if (task == null) {
            OutlinedButton({ choose.launch(arrayOf("application/json","text/plain","application/octet-stream")) },
                Modifier.fillMaxWidth()) { Text("Select from JSON report") }
        } else {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton({ task?.cancel() }) { Text("Cancel report check") }
        }
        if (message.isNotEmpty()) Text(message,color = colors.error)
    }
    review?.let { plan ->
        RecoveryReview(plan,selected,true,{ review = null },add)
    }
}
