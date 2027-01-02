package app.cove

import android.os.Environment
import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun restoreBytes(rows: Collection<SnapshotChoice>): Long {
    var total = 0L
    for (row in rows) {
        if (row.size < 0 || Long.MAX_VALUE - total < row.size) return Long.MAX_VALUE
        total += row.size
    }
    return total
}

internal data class RestorePlan(val count: Int, val total: Long, val repeatedNames: Int, val repeatedContent: Int,
    val verified: Set<Int>, val available: Long?, val warning: String)

internal fun planRestore(rows: List<SnapshotChoice>, library: List<LibraryEntry>, available: Long?,
    shortage: (Long) -> String): RestorePlan {
    val known = library.asSequence().filter { it.health == "Verified" && it.sha256.isNotEmpty() }
        .map { it.sha256 to it.size }.toHashSet()
    val names = hashSetOf<String>()
    val contents = hashSetOf<Pair<String,Long>>()
    val matches = hashSetOf<Int>()
    for (row in rows) {
        names += row.name.lowercase()
        val key = row.sha to row.size
        contents += key
        if (key in known) matches.add(row.position)
    }
    val total = restoreBytes(rows)
    val warning = if (total == Long.MAX_VALUE) "This selection is too large. Choose fewer files." else shortage(total)
    return RestorePlan(rows.size,total,rows.size-names.size,rows.size-contents.size,matches,available,warning)
}

@Composable
internal fun ReviewRestore(rows: List<SnapshotChoice>, fullZip: Boolean,
    edit: () -> Unit, deselect: (Set<Int>) -> Unit, restore: () -> Unit) {
    val app = LocalContext.current.applicationContext as CoveApp
    val plan by produceState<RestorePlan?>(null,rows) {
        value = withContext(Dispatchers.IO) {
            val storage = TransferStorage(app,app.cacheDir,"")
            planRestore(rows,app.library.entries.value,availableBytes(Environment.getExternalStorageDirectory())) {
                storage.issue(0,it,0)
            }
        }
    }
    val current = plan
    fun bytes(value: Long) = Formatter.formatShortFileSize(app,value)
    AlertDialog(onDismissRequest = edit, title = { Text("Review restore") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (current == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else {
                Text("Selected files · ${current.count}",style = MaterialTheme.typography.titleMedium)
                if (current.total != Long.MAX_VALUE) Text("Space needed · ${bytes(current.total)}")
                Text(current.available?.let { "Available now · " + bytes(it) } ?: "Available space unknown.")
                if (current.warning.isNotEmpty()) Text(current.warning,color = colors.error)
                if (current.repeatedNames > 0) Text("Repeated names in this selection · ${current.repeatedNames}. Android can rename copies.")
                if (current.repeatedContent > 0) Text("Repeated content · ${current.repeatedContent}. Each entry takes up space.")
                if (current.verified.isNotEmpty()) {
                    Text("Verified library matches · ${current.verified.size}. Based on the last check. Files may have changed.")
                    OutlinedButton({ deselect(current.verified) }) { Text("Deselect library matches") }
                }
                if (fullZip) Text("Cove reads the full ZIP again. Remote storage may use data.")
                Text("Copies go to Downloads/Cove/Restored. Existing files and app settings stay in place.")
            }
        }
    }, confirmButton = {
        TextButton(restore,enabled = current != null && current.warning.isEmpty()) { Text("Restore copies") }
    }, dismissButton = { TextButton(edit) { Text("Edit selection") } })
}
