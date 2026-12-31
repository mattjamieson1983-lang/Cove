package app.cove

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal class DuplicateGroup(val files: List<LibraryEntry>) {
    val sha = files.first().sha256
    val size = files.first().size
    val locations = files.map { it.uri }.distinct().size
    val extraBytes = (locations - 1) * size
}

internal fun duplicateGroups(entries: List<LibraryEntry>): List<DuplicateGroup> =
    entries.filter { !it.damaged && it.sha256.isNotBlank() }
        .groupBy { it.sha256 to it.size }.values
        .filter { it.size > 1 }.map(::DuplicateGroup)
        .sortedWith(compareByDescending<DuplicateGroup> { it.extraBytes }.thenBy { it.sha })

@Composable
internal fun DuplicateGroupsDialog(groups: List<DuplicateGroup>, showAll: () -> Unit, search: (String) -> Unit,
    close: () -> Unit) {
    val context = LocalContext.current
    var separate by remember { mutableStateOf(false) }
    val visible = remember(groups, separate) { if (separate) groups.filter { it.locations > 1 } else groups }
    AlertDialog(onDismissRequest = close, title = { Text("Duplicate files") },
        text = {
            LazyColumn(Modifier.fillMaxWidth(),verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Text("Groups use recorded checksums and sizes. Flagged entries are excluded. Verify all for current results.")
                    Spacer(Modifier.height(8.dp))
                    Text("Several locations can refer to the same physical file. Sizes are estimates. Tap a group to search by checksum.",
                        style = MaterialTheme.typography.bodySmall,color = colors.onSurfaceVariant)
                    AppearanceSwitch("Separate locations only","Hide groups sharing one file",separate) { separate = it }
                }
                if (visible.isEmpty()) item { Text("No groups to show.") }
                items(visible, key = { it.sha + "-" + it.size }) { group ->
                    Column(Modifier.fillMaxWidth().clickable { search(group.sha) }.padding(vertical = 6.dp)) {
                        HorizontalDivider()
                        Text(group.files.take(3).joinToString(" · ") { it.name },maxLines = 2,
                            overflow = TextOverflow.Ellipsis,style = MaterialTheme.typography.titleSmall)
                        Text(if (group.locations == 1) "${group.files.size} entries share one file"
                            else "${group.files.size} entries · ${group.locations} locations")
                        if (group.locations > 1) Text(Formatter.formatShortFileSize(context,group.extraBytes) +
                            " in additional copies",color = colors.primary)
                    }
                }
            }
        },
        confirmButton = { TextButton(showAll) { Text("Show all") } },
        dismissButton = { TextButton(close) { Text("Done") } })
}
