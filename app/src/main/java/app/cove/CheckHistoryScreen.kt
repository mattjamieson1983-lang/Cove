package app.cove

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun CheckHistoryDialog(library: Library, entry: LibraryEntry, dismiss: () -> Unit) {
    val rows by produceState<List<FileCheck>?>(null, entry.id, entry.checked) {
        value = withContext(Dispatchers.IO) { library.checkHistory(entry.id) }
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text("File history") },
        text = {
            val history = rows
            when {
                history == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                history.isEmpty() -> Text("No checks recorded yet. Choose Verify to check this file.")
                else -> CheckHistoryList(entry, history)
            }
        },
        confirmButton = { TextButton(dismiss) { Text("Done") } })
}

@Composable
internal fun CheckHistoryList(entry: LibraryEntry, rows: List<FileCheck>) {
    val date = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT) }
    val number = remember { NumberFormat.getIntegerInstance() }
    val lastMatch = rows.firstOrNull { it.result in setOf("Verified","Repaired","Reconnected") }
    LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            if (lastMatch != null) Text("Last verified · " + date.format(Date(lastMatch.latest)),
                style = MaterialTheme.typography.bodySmall, color = colors.primary)
            if (entry.sha256.isNotEmpty()) {
                Text("Original · ${number.format(entry.size)} bytes", style = MaterialTheme.typography.bodySmall)
                SelectionContainer { Text(entry.sha256, style = MaterialTheme.typography.bodySmall) }
            }
        }
        items(rows) { row ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                HorizontalDivider()
                val label = when (row.result) {
                    "Baseline" -> "First checksum recorded"
                    "Repaired" -> "Repaired from snapshot"
                    "Reconnected" -> "Reconnected in folder"
                    "Changed" -> if (row.observedSize == entry.size) "Changed · same size" else "Changed"
                    else -> row.result
                }
                val issue = row.result in setOf("Missing","Unavailable","Changed")
                Text(label, color = if (issue) colors.error else colors.primary,
                    style = MaterialTheme.typography.titleSmall)
                Text(date.format(Date(row.latest)), style = MaterialTheme.typography.bodySmall)
                if (row.count > 1) Text("${number.format(row.count)} checks since " + date.format(Date(row.first)),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                if (row.observedSha != null && row.observedSize != null) {
                    Text("Observed · ${number.format(row.observedSize)} bytes", style = MaterialTheme.typography.bodySmall)
                    SelectionContainer { Text(row.observedSha, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        item {
            Text("Up to $CHECK_HISTORY_LIMIT recent results on this device. Identical checks are grouped. Removing the library entry clears its history.",
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}
