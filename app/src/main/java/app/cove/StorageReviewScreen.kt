package app.cove

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
internal fun StorageReviewDialog(report: StorageReview, close: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text("Backup storage") },
        text = { StorageReviewContents(report) },
        confirmButton = { TextButton(close) { Text("Done") } })
}

@Composable
internal fun StorageReviewContents(report: StorageReview) {
    val context = LocalContext.current
    fun bytes(size: Long) = Formatter.formatShortFileSize(context,size)
    var category by remember(report) { mutableStateOf<StorageFinding?>(null) }
    val visible = remember(report,category) {
        if (category == null) report.issues else report.issues.filter { it.kind == category }
    }
    val filters = remember(report) { report.issues.groupingBy { it.kind }.eachCount() }
    LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            val size = if (report.unknownSizes == 0) bytes(report.knownBytes) else "At least " + bytes(report.knownBytes)
            Text(size, style = MaterialTheme.typography.headlineSmall, color = colors.primary)
            Text("Media ZIPs · ${report.objects}   References · ${report.references}")
            Text("Snapshots · ${report.snapshots}   Sync records · ${report.batches}")
            if (report.unknownSizes > 0) Text("Unknown sizes · ${report.unknownSizes}")
        }
        item {
            Text(if (report.broken > 0) "Missing or unexpected size · ${report.broken}"
                else if (report.references == 0L) "No media references in these records."
                else "All referenced ZIPs were listed.", color = if (report.broken > 0) colors.error else colors.primary)
            Text("Checks names and available sizes. Use Verify snapshot to check media contents.",
                style = MaterialTheme.typography.bodySmall)
        }
        if (report.additional > 0) item {
            Text("Files without a visible reference may belong to an unfinished transfer, a hidden record or another device. Keep them until you can confirm their origin.",
                style = MaterialTheme.typography.bodySmall)
        }
        if (report.copies > 0) item {
            Text("Separate copies have the same recorded contents. Each is still required by a record.",
                style = MaterialTheme.typography.bodySmall)
        }
        if (filters.isNotEmpty()) item {
            HorizontalDivider()
            for ((kind,count) in filters) {
                FilterChip(selected = category == kind, onClick = { category = kind.takeIf { it != category } },
                    label = { Text("${kind.title} · $count") }, modifier = Modifier.fillMaxWidth())
            }
        }
        items(visible, key = { it.name }) { row ->
            Column {
                Text(row.kind.title + (row.bytes?.let { " · " + bytes(it) } ?: ""),
                    style = MaterialTheme.typography.labelLarge)
                SelectionContainer { Text(row.name, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}
