package app.cove

import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable
internal fun FolderRecoveryDialog(app: CoveApp, close: () -> Unit) {
    var recursive by rememberSaveable { mutableStateOf(true) }
    var include by remember { mutableStateOf(false) }
    var location by remember { mutableStateOf<Uri?>(null) }
    var review by remember { mutableStateOf<FolderReview?>(null) }
    var status by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    fun run(tree: Uri, approved: FolderReview?) {
        if (job != null) return
        job = scope.launch {
            val owner = coroutineContext.job
            val active = { owner.isActive }
            try {
                if (approved == null) {
                    status = "Checking library…"
                    val result = withContext(Dispatchers.IO) {
                        val existing = app.library.entries.value
                        app.library.verify(existing, { !active() }) { status = "Checking library · $it of ${existing.size}" }
                        ensureActive()
                        val files = app.folderFiles(tree, recursive, active)
                        app.scanLibraryFolder(app.library.entries.value, files, active) { status = "Scanning folder · $it" }
                    }
                    location = tree
                    include = result.matches.isEmpty() && result.additions.isNotEmpty()
                    review = result
                    status = ""
                } else {
                    val add = include
                    withContext(Dispatchers.IO) {
                        app.connectFolder(tree, approved, add, active) { status = "Rechecking file $it" }
                    }
                    val added = if (add) approved.additions.size else 0
                    app.message("${approved.reconnectCount} reconnected · $added added")
                    close()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                status = if (error is BackupIssue) error.message.orEmpty()
                    else "Couldn’t read this folder. Check access and scan again."
                review = null
                location = null
            } finally {
                job = null
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) run(uri, null)
    }
    val plan = review
    val working = job != null
    AlertDialog(onDismissRequest = { if (!working) close() },
        title = { Text(if (plan == null) "Scan a folder" else "Review folder") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (working) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else if (plan == null) {
                    Text("Cove will check your library, then look for moved files and new media in the folder you choose.")
                    Text("Files stay where they are. Cloud providers may download content to check it. Review the results before linking.",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    AppearanceSwitch("Include subfolders", "Scan nested folders too", recursive) { recursive = it }
                } else FolderSummary(plan, include) { include = it }
                if (status.isNotBlank()) Text(status, color = if (working) colors.onSurfaceVariant else colors.error)
            }
        },
        confirmButton = {
            if (!working) when {
                plan == null -> TextButton({ picker.launch(null) }) { Text("Choose folder") }
                plan.matches.isEmpty() && plan.additions.isEmpty() -> TextButton(close) { Text("Done") }
                else -> TextButton({ run(checkNotNull(location), plan) }, enabled = plan.matches.isNotEmpty() || include) {
                    Text("Apply changes")
                }
            }
        },
        dismissButton = { TextButton({ job?.cancel(); close() }) { Text("Cancel") } })
}

@Composable
internal fun FolderSummary(plan: FolderReview, include: Boolean, toggle: (Boolean) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    Text(if (plan.reconnectCount == 1) "1 entry to reconnect" else "${plan.reconnectCount} entries to reconnect",
        style = MaterialTheme.typography.titleMedium)
    if (plan.matches.isNotEmpty()) {
        Text("Exact matches keep their original names, tags and favourites.", style = MaterialTheme.typography.bodySmall)
        for ((file, originals) in plan.matches.take(3)) {
            Text("${originals.first().name} → ${file.name}", maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (plan.matches.size > 3) Text("+ ${plan.matches.size-3} more")
    }
    if (plan.additions.isNotEmpty()) {
        val files = if (plan.additions.size == 1) "1 file" else "${plan.additions.size} files"
        AppearanceSwitch("Link new files", "$files · ${Formatter.formatShortFileSize(context,plan.additionalBytes)}",
            include, change = toggle)
        Text(plan.additions.take(3).joinToString(" · ") { it.name }, style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
    Text("${plan.duplicates} already known or duplicate · ${plan.unreadable} unreadable", color = colors.onSurfaceVariant)
    if (plan.matches.isNotEmpty() || plan.additions.isNotEmpty()) {
        Text("Cove will keep read access to this folder. Linked files can be included in backups and sync.",
            style = MaterialTheme.typography.bodySmall)
    }
}
