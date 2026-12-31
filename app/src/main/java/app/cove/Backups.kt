package app.cove

import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.*

@Composable
private fun SecretField(label: String, value: String, change: (String) -> Unit) {
    OutlinedTextField(value, { change(it.take(512)) }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(label) }, visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
}

@Composable
fun Backups(app: CoveApp, back: () -> Unit, selected: Set<Long> = emptySet()) {
    val prefs = remember { app.backupPreferences }
    val entries by app.library.entries.collectAsStateWithLifecycle()
    val files = remember(entries, selected) {
        if (selected.isEmpty()) entries else entries.filter { it.id in selected }
    }
    var tree by remember { mutableStateOf(prefs.getString("tree", "").orEmpty()) }
    var remote by remember { mutableStateOf(false) }
    var endpoint by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var repeatPassword by remember { mutableStateOf("") }
    var includeState by remember { mutableStateOf(false) }
    var incremental by remember { mutableStateOf(false) }
    var autoRepair by remember { mutableStateOf(false) }
    var fresh by remember { mutableStateOf(false) }
    var snapshots by remember { mutableStateOf(emptyList<String>()) }
    var choosing by remember { mutableStateOf(false) }
    var snapshot by remember { mutableStateOf("") }
    var catalog by remember { mutableStateOf(emptyList<SnapshotChoice>()) }
    var remoteName by remember { mutableStateOf(prefs.getString("lastRemote", "").orEmpty()) }
    var scheduled by remember { mutableStateOf(prefs.contains("schedule")) }
    var status by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf("") }
    var work by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val protected = password.isNotEmpty()
    val validPassword = !protected || (password.length >= 12 && password == repeatPassword)
    val exportable = (if (remote) endpoint.isNotBlank() else tree.isNotBlank()) &&
        validPassword && (!includeState || protected) && (files.isNotEmpty() || includeState)
    val settings = BackupSettings(if (remote) "" else tree, if (remote) endpoint.trim() else "",
        if (remote) username else "", if (remote) secret else "", password, includeState,
        incremental, incremental && autoRepair, incremental && fresh)
    val ready = if (remote) endpoint.isNotBlank() else tree.isNotBlank()
    val key = remember(remote, tree, endpoint, username) { settings.snapshotKey() }
    LaunchedEffect(key, incremental) {
        snapshot = prefs.getString(key, "").orEmpty()
        snapshots = emptyList()
        fresh = false
    }

    fun launch(action: String, document: Uri? = null, selection: List<SnapshotChoice> = emptyList()) {
        if (work != null) return
        status = "Preparing…"
        failed = false
        work = scope.launch {
            try {
                scroll.scrollTo(0)
                val owner = coroutineContext.job
                val active = { owner.isActive }
                val update: (String) -> Unit = { text -> status = text }
                status = withContext(Dispatchers.IO) {
                    when (action) {
                        "schedule", "disable" -> {
                            BackupJobs.schedule(app, settings.takeIf { action == "schedule" })
                            if (action == "schedule") "Daily checks enabled." else "Automatic backups disabled."
                        }
                        "list" -> {
                            snapshots = settings.folder(app).snapshots()
                            choosing = snapshots.isNotEmpty()
                            if (choosing) "" else "No Cove snapshots found in this folder."
                        }
                        "browse" -> {
                            val rows = BackupJobs.browse(app, settings, snapshot.trim(), active)
                            withContext(Dispatchers.Main) { catalog = rows }
                            if (rows.isEmpty()) "This snapshot contains no media." else ""
                        }
                        "restoreSelected" -> BackupJobs.restoreSelected(app, settings, snapshot.trim(), selection, active, update)
                        "verify" -> {
                            val count = BackupJobs.verify(app, settings, snapshot.trim(), active, update)
                            if (count == 1) "Snapshot verified · 1 unique media file" else "Snapshot verified · $count unique media files"
                        }
                        "repair" -> BackupJobs.repair(app, settings, snapshot.trim(), active, update)
                        "restore" -> BackupJobs.restore(app, settings, document,
                            if (incremental) snapshot.trim() else remoteName.trim(), active, update)
                        else -> {
                            val filename = BackupJobs.save(app, settings, selected, active, update)
                            if (incremental) {
                                snapshot = filename
                                fresh = false
                                "Snapshot saved · " + prefs.getString("lastSummary", "") + "\n" + filename
                            } else {
                                if (remote) remoteName = filename
                                "Saved and verified $filename"
                            }
                        }
                    }
                }
                scheduled = prefs.contains("schedule")
            } catch (cancelled: CancellationException) {
                status = "Cancelled."
                throw cancelled
            } catch (error: Exception) {
                failed = true
                status = error.backupMessage()
            } finally {
                work = null
            }
        }
    }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                app.contentResolver.takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                tree = uri.toString()
                prefs.edit().putString("tree", tree).apply()
            } catch (_: SecurityException) {
                app.message("Cove needs persistent read and write access to verify backups.")
            }
        }
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) launch("restore", uri)
    }
    val leave: () -> Unit = { if (work == null) back() else confirm = "cancel" }
    BackHandler(enabled = work != null, onBack = leave)

    Column(Modifier.fillMaxSize().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PageHeader("Backups", leave)
        if (status.isNotEmpty()) {
            Surface(shape = softCorners, color = if (failed) colors.errorContainer else colors.secondaryContainer) {
                Text(status, Modifier.fillMaxWidth().padding(16.dp))
            }
        }
        if (work != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Keep this screen open until verification finishes.", color = colors.onSurfaceVariant)
            OutlinedButton({ confirm = "cancel" }, Modifier.fillMaxWidth()) { Text("Cancel") }
            return@Column
        }
        SectionTitle(if (selected.isEmpty()) "Your library" else "Selected items")
        val size = remember(files) { Formatter.formatShortFileSize(app, files.sumOf { it.size }) }
        Text("${files.size} files · $size", color = colors.onSurfaceVariant)
        if (selected.isEmpty()) {
            Choices(listOf(false, true), incremental, { if (it) "Incremental" else "Full ZIP" }) { incremental = it }
        }
        Text(if (incremental) "Each snapshot reuses media in this folder. Keep the snapshot and all cove-media ZIPs together."
            else "A complete BagIt ZIP with media, metadata and checksums. Cove verifies the saved copy.",
            color = colors.onSurfaceVariant)
        Choices(listOf(false, true), remote, { if (it) "WebDAV" else "Folder" }) { remote = it }
        if (remote) {
            OutlinedTextField(endpoint, {
                if (endpoint != it) { username = ""; secret = "" }
                endpoint = it.take(2048)
            }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("HTTPS folder address") },
                placeholder = { Text("https://nas.example.org/backups/") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            OutlinedTextField(username, { username = it.take(256) }, Modifier.fillMaxWidth(),
                label = { Text("WebDAV username") }, singleLine = true)
            SecretField("WebDAV app password", secret) { secret = it }
        } else {
            OptionRow(Icons.Outlined.FolderOpen, "Choose backup folder",
                if (tree.isBlank()) "Device, SD card or cloud provider" else Uri.parse(tree).lastPathSegment.orEmpty()) {
                folderPicker.launch(null)
            }
        }

        SectionTitle("Protection")
        Text("Use a unique passphrase for AES-256 encryption. Keep it somewhere safe. " +
            "Leave it blank to export an unencrypted ZIP.", color = colors.onSurfaceVariant)
        SecretField("Archive passphrase", password) {
            password = it
            if (it.isEmpty()) { includeState = false; repeatPassword = "" }
        }
        if (protected) {
            SecretField("Repeat for export", repeatPassword) { repeatPassword = it }
            if (!validPassword) Text("For export, enter the same 12 or more characters twice.",
                color = colors.onSurfaceVariant)
        }
        if (selected.isEmpty()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text("Include app data")
                    Text("Settings, links, history and subscriptions require encryption.",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                Switch(includeState, { includeState = it }, enabled = protected)
            }
        }
        if (incremental && prefs.contains(key)) {
            AppearanceSwitch("Start a new set", "Upload every file again if you changed passphrase or lost the previous index.", fresh) { fresh = it }
        }
        ActionButton(if (incremental) "Create snapshot" else "Create backup", Icons.Rounded.Archive, {
            if (protected) launch("save") else confirm = "plain"
        }, exportable)
        if (selected.isEmpty()) {
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            SectionTitle("Automatic backups")
            Text("Check daily while charging on an unmetered network. Previous backups are kept.",
                color = colors.onSurfaceVariant)
            if (incremental) AppearanceSwitch("Repair from the last snapshot",
                "Verify daily. Recover changed or missing files with matching checksums into Downloads/Cove/Restored. Keep originals.",
                autoRepair) { autoRepair = it }
            if (scheduled) Text(prefs.getString("outcome", "").orEmpty())
            OutlinedButton({ confirm = "schedule" }, Modifier.fillMaxWidth(), enabled = exportable && !fresh) {
                Text(if (scheduled) "Replace schedule with these settings" else "Enable daily checks")
            }
            if (scheduled) TextButton({ launch("disable") }) { Text("Turn off automatic backups") }
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            SectionTitle("Restore")
            Text("Open a trusted Cove backup to add copies to Downloads/Cove/Restored. " +
                "Use the archive passphrase above if encrypted.", color = colors.onSurfaceVariant)
            if (incremental) {
                OutlinedButton({ launch("list") }, Modifier.fillMaxWidth(), enabled = ready) { Text("Browse snapshots") }
                OutlinedTextField(snapshot, { snapshot = it.take(120) }, Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text("Snapshot file name") })
                OutlinedButton({ launch("browse") }, Modifier.fillMaxWidth(),
                    enabled = ready && snapshotName.matches(snapshot.trim())) { Text("Choose files to restore") }
                OutlinedButton({ confirm = "verify" }, Modifier.fillMaxWidth(),
                    enabled = ready && snapshotName.matches(snapshot.trim())) { Text("Verify snapshot") }
                OutlinedButton({ confirm = "repair" }, Modifier.fillMaxWidth(),
                    enabled = ready && snapshotName.matches(snapshot.trim()) && entries.any { it.damaged }) {
                    Text("Repair from snapshot")
                }
            } else if (remote) OutlinedTextField(remoteName, { remoteName = it.take(180) },
                Modifier.fillMaxWidth(), singleLine = true, label = { Text("Backup file name") })
            ActionButton(if (incremental) "Restore snapshot" else if (remote) "Restore from WebDAV" else "Choose ZIP to restore",
                Icons.Rounded.Restore, { confirm = "restore" }, if (incremental) ready && snapshotName.matches(snapshot.trim())
                    else !remote || (endpoint.isNotBlank() && remoteName.isNotBlank()))
        }
        Spacer(Modifier.height(20.dp))
    }

    if (catalog.isNotEmpty() && work == null) SnapshotPicker(catalog, close = { catalog = emptyList() }) { selection ->
        catalog = emptyList()
        launch("restoreSelected", selection = selection)
    }
    if (choosing) AlertDialog(onDismissRequest = { choosing = false }, title = { Text("Recent snapshots") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            snapshots.take(60).forEach { name ->
                TextButton({ snapshot = name; choosing = false }) { Text(name) }
            }
        } }, confirmButton = { TextButton({ choosing = false }) { Text("Close") } })
    if (confirm.isNotEmpty()) {
        val prompt = when (confirm) {
            "verify" -> "Verify the entire snapshot?" to
                "This reads all the backed-up media and checks the hashes. For remote backups it may use significant bandwidth."
            "repair" -> "Repair changed and missing files?" to
                "Cove will link affected library entries to verified copies in Downloads/Cove/Restored. Existing files stay in place."
            "schedule" -> "Enable automatic backups?" to buildString {
                append("Cove will store these settings and any passwords using Android Keystore. ")
                append(if (protected) "Scheduled archives will be encrypted." else "Scheduled ZIPs will be unencrypted.")
                if (settings.repair) append(" Daily checks will link changed and missing files to verified replacement copies.")
            }
            "restore" -> "Restore this backup?" to
                ("Restoring adds new files, including copies of files already on this device. " +
                    if (includeState) "Included app data can change your settings." else "App settings will stay unchanged.")
            "cancel" -> "Cancel this operation?" to "An incomplete upload may remain on a remote server."
            else -> "Save an unencrypted copy?" to
                "Anyone with access to this ZIP can read your files and metadata, including source links."
        }
        AlertDialog(onDismissRequest = { confirm = "" }, title = { Text(prompt.first) },
            text = { Text(prompt.second) },
            confirmButton = { TextButton({
                val action = confirm
                confirm = ""
                when {
                    action == "cancel" -> work?.cancel()
                    action == "restore" && !remote && !incremental -> filePicker.launch(arrayOf("application/zip", "application/octet-stream"))
                    else -> launch(action)
                }
            }) { Text(if (confirm == "cancel") "Stop" else "Continue") } },
            dismissButton = { TextButton({ confirm = "" }) { Text("Go back") } })
    }
}
