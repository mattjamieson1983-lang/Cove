package app.cove

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun SnapshotCoverageDialog(report: SnapshotCoverage, close: () -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) { CoverageContents(report,close) }
    }
}

@Composable
internal fun CoverageContents(report: SnapshotCoverage, close: () -> Unit) {
    val context = LocalContext.current
    var query by remember(report) { mutableStateOf("") }
    var attention by remember(report) { mutableStateOf(false) }
    val results by produceState(report.rows,report,query,attention) {
        val text = query.trim()
        val limited = attention
        value = withContext(Dispatchers.Default) {
            report.rows.filter { (!limited || it.status != CoverageStatus.MATCH) &&
                (text.isEmpty() || it.entry.matches(text) || it.status.label.contains(text,ignoreCase = true)) }
        }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
        PageHeader("Snapshot coverage",close)
        OutlinedTextField(query,{ query = it.take(200) },Modifier.fillMaxWidth(),singleLine = true,
            label = { Text("Search files or status") })
        LazyColumn(Modifier.weight(1f),verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 12.dp)) {
            item {
                Text("Listed copies · ${report.matches} of ${report.rows.size} entries",
                    style = MaterialTheme.typography.titleMedium)
                Text("Unconfirmed · ${report.gaps}    Repair candidates · ${report.candidates}",
                    color = colors.onSurfaceVariant)
                Text(report.snapshot,style = MaterialTheme.typography.bodySmall,color = colors.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                Text("Matches use recorded checksums and listed sizes. Run Verify all in Library and Verify snapshot to check the actual files.",
                    style = MaterialTheme.typography.bodySmall)
                if (report.onlyInSnapshot > 0) Text(
                    "Unique files recorded only in this snapshot · ${report.onlyInSnapshot}. Open “Choose files to restore” to find them.",
                    style = MaterialTheme.typography.bodySmall)
                FilterChip(selected = attention,onClick = { attention = !attention },
                    label = { Text("Needs attention · ${report.attention}") })
                HorizontalDivider()
            }
            if (results.isEmpty()) item { Text(if (report.rows.isEmpty()) "Your library is empty." else "No matching entries.") }
            items(results,key = { it.entry.id }) { row ->
                val entry = row.entry
                Column {
                    Text(entry.name,fontWeight = FontWeight.Medium,maxLines = 2,overflow = TextOverflow.Ellipsis)
                    val localStatus = when (entry.health) {
                        "Unavailable" -> "Local access unavailable"
                        "Missing" -> "Missing locally"
                        "Changed" -> "Changed locally"
                        "Verified" -> "Verified locally"
                        "Saved" -> "Saved locally"
                        else -> "Local copy unchecked"
                    }
                    Text("${row.status.label} · $localStatus · " + Formatter.formatShortFileSize(context,entry.size),
                        color = if (row.status == CoverageStatus.MATCH) colors.onSurfaceVariant else colors.primary,
                        style = MaterialTheme.typography.labelLarge)
                    if (row.status != CoverageStatus.MATCH) Text(row.status.advice,
                        style = MaterialTheme.typography.bodySmall,color = colors.onSurfaceVariant)
                }
            }
        }
    }
}
