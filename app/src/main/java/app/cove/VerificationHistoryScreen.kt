package app.cove

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun BackupHistoryDialog(prefs: SharedPreferences, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var records by remember { mutableStateOf<List<CheckRecord>?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    LaunchedEffect(prefs) { records = withContext(Dispatchers.IO) { VerificationHistory.read(prefs) } }
    Dialog(onDismissRequest = close,properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            BackupHistoryContents(records,error,{ confirm = true },close)
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Clear check history?") },
        text = { Text("This removes the check summaries on this device. Your backups, files and daily checks stay in place.") },
        confirmButton = {
            TextButton({
                confirm = false
                scope.launch {
                    error = !withContext(Dispatchers.IO) { VerificationHistory.clear(prefs) }
                    if (!error) records = emptyList()
                }
            }) { Text("Clear history") }
        }, dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } })
}

@Composable
internal fun BackupHistoryContents(records: List<CheckRecord>?, error: Boolean, clear: () -> Unit, close: () -> Unit) {
    val format = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT) }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
        PageHeader("Check history",close)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp),contentPadding = PaddingValues(vertical = 12.dp)) {
            item {
                Text("The latest 30 backup checks on this device. A scheduled check covers one batch. Run a new check after moving or changing files.",
                    color = colors.onSurfaceVariant)
            }
            if (error) item { Text("Couldn’t clear the history. Try again.",color = colors.error) }
            if (records == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            else if (records.isEmpty()) item { Text("No checks recorded yet.") }
            else {
                item { TextButton(clear) { Text("Clear check history") } }
                items(records) { record ->
                    Column {
                        Text(record.kind.label,style = MaterialTheme.typography.titleMedium)
                        Text(format.format(Date(record.time)),style = MaterialTheme.typography.bodySmall)
                        val verified = record.result == CheckResult.PASSED
                        Text(record.result.label,color = if (verified) colors.primary else colors.error)
                        if (verified || record.result == CheckResult.ISSUES) {
                            Text(when (record.kind) {
                                CheckKind.ZIP -> "Files checked · ${record.checked}"
                                CheckKind.SNAPSHOT -> "Media ZIPs verified · ${record.checked} of ${record.total}"
                                CheckKind.BATCH -> "Media ZIPs checked in this batch · ${record.checked}"
                            })
                        }
                        if (record.result == CheckResult.UNFINISHED)
                            Text("The check may still be running or may have been interrupted.",style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
