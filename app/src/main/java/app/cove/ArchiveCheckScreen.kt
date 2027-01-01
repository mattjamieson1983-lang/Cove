package app.cove

import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable
internal fun ArchiveCheckDialog(app: CoveApp, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    var result by remember { mutableStateOf<ArchiveCheck?>(null) }
    var location by remember { mutableStateOf<Uri?>(null) }
    var review by remember { mutableStateOf<FolderReview?>(null) }
    var selection by remember { mutableStateOf<Set<String>>(emptySet()) }
    var status by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null || job != null) return@rememberLauncherForActivityResult
        job = scope.launch {
            val owner = coroutineContext.job
            val active = { owner.isActive }
            result = null
            location = uri
            status = "Reading folder…"
            try {
                result = withContext(Dispatchers.IO) {
                    val files = app.treeDocuments(uri,recursive = true, archive = true, active)
                    app.checkArchiveFolder(files,active) { i, total -> status = "Checking file $i of $total" }
                }
                status = ""
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                status = if (error is BackupIssue) error.message.orEmpty()
                    else "Couldn’t read the archive. Check the checksum list and folder access."
            } finally { job = null }
        }
    }
    val summary = result
    val plan = review
    fun recover(archive: VerifiedArchive, approved: FolderReview?) {
        if (job != null) return
        job = scope.launch {
            val owner = coroutineContext.job
            val active = { owner.isActive }
            try {
                status = "Checking archive metadata…"
                if (approved == null) {
                    val found = withContext(Dispatchers.IO) {
                        app.reviewArchive(archive, app.library.entries.value, active)
                    }
                    selection = found.additions.mapTo(mutableSetOf()) { it.uri }
                    review = found
                    status = ""
                } else {
                    val selected = approved.additions.filter { it.uri in selection }
                    val chosen = FolderReview(approved.before, emptyList(), selected, 0, 0)
                    val tree = checkNotNull(location)
                    withContext(Dispatchers.IO) {
                        app.recheckArchiveIndex(archive, active)
                        app.connectFolder(tree, chosen, true, active) { status = "Rechecking file $it of ${selected.size}" }
                    }
                    app.message("Linked ${selected.size} from archive")
                    close()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                review = null
                result = null
                status = if (error is BackupIssue) error.message.orEmpty()
                    else "Couldn’t link the archive. Check folder access and verify again."
            } finally { job = null }
        }
    }
    val working = job != null
    AlertDialog(onDismissRequest = { if (!working) close() },
        title = { Text(if (plan == null) "Verify archive folder" else "Link archive files") },
        text = {
            LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (working) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                else if (plan != null) {
                    item {
                        Text("${plan.additions.size} new · ${plan.duplicates} known or duplicate · ${plan.unreadable} unsupported")
                        if (plan.additions.isNotEmpty()) {
                            Text("Files stay here. Cove keeps read access to this folder. Linked files can be backed up and synced. Source details come from the archive.",
                                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            TextButton({
                                selection = if (selection.size == plan.additions.size) emptySet()
                                    else plan.additions.mapTo(mutableSetOf()) { it.uri }
                            }) { Text(if (selection.size == plan.additions.size) "Deselect all" else "Select all") }
                        }
                    }
                    items(plan.additions, key = { it.uri }) { entry ->
                        val selected = entry.uri in selection
                        Row(Modifier.fillMaxWidth().toggleable(selected, role = Role.Checkbox) {
                            selection = if (it) selection + entry.uri else selection - entry.uri
                        }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(selected, onCheckedChange = null)
                            Column(Modifier.padding(start = 12.dp)) {
                                Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(listOf(entry.creator,entry.host,Formatter.formatShortFileSize(app,entry.size))
                                    .filter { it.isNotBlank() }.joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            }
                        }
                    }
                } else if (summary == null) item {
                    Text("Choose the folder containing SHA256SUMS from an Archive mode download. Cove reads the listed files without changing them or adding them to your library.")
                    Spacer(Modifier.height(8.dp))
                    Text("Cloud providers may download files. A match confirms the contents agree with the list. It cannot prove the origin of either.",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                } else {
                    item {
                        Text("${summary.verified} verified · ${Formatter.formatShortFileSize(app, summary.bytes)}",
                            style = MaterialTheme.typography.titleMedium, color = colors.primary)
                        Text("${summary.failed} failed · ${summary.extras} unlisted",
                            color = if (summary.failed > 0) colors.error else colors.onSurfaceVariant)
                        if (summary.extras > 0) Text("Unlisted files have no recorded checksum and were skipped.",
                            style = MaterialTheme.typography.bodySmall)
                        if (summary.archive != null) {
                            Spacer(Modifier.height(8.dp))
                            FilledTonalButton({ recover(summary.archive,null) }) { Text("Review files to link") }
                        }
                    }
                    items(summary.issues) { issue ->
                        Column {
                            Text(issue.result, color = if (issue.result == "Unlisted") colors.onSurfaceVariant else colors.error,
                                style = MaterialTheme.typography.labelLarge)
                            Text(issue.path, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (status.isNotEmpty()) item { Text(status, color = if (working) colors.onSurfaceVariant else colors.error) }
            }
        },
        confirmButton = {
            if (!working && plan == null) TextButton({ picker.launch(null) }) {
                Text(if (summary == null) "Choose folder" else "Check another")
            } else if (!working && plan != null && plan.additions.isNotEmpty() && summary?.archive != null) {
                TextButton({ recover(summary.archive, plan) }, enabled = selection.isNotEmpty()) {
                    Text("Link ${selection.size}")
                }
            }
        },
        dismissButton = {
            TextButton({ job?.cancel(); close() }) {
                Text(if (working || summary == null || plan?.additions?.isNotEmpty() == true) "Cancel" else "Done")
            }
        })
}
