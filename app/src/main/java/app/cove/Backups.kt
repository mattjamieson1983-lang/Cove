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
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.*

internal enum class BackupMode(val label: String) { FULL("Full ZIP"), SNAPSHOT("Incremental"), SYNC("Sync") }

@Composable
private fun SecretField(label: String, state: TextFieldState) {
    OutlinedSecureTextField(state, Modifier.fillMaxWidth(), label = { Text(label) },
        inputTransformation = InputTransformation.maxLengthReject(512),
        textObfuscationMode = TextObfuscationMode.Hidden)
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
    // Credentials must not enter saved instance state.
    val secret = remember { TextFieldState() }
    val passphrase = remember { TextFieldState() }
    val confirmation = remember { TextFieldState() }
    val password = passphrase.text.toString()
    var includeState by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf(BackupMode.FULL) }
    val sync = mode == BackupMode.SYNC
    val incremental = mode == BackupMode.SNAPSHOT
    var plan by remember { mutableStateOf<SyncPlan?>(null) }
    var syncScheduled by remember { mutableStateOf(prefs.contains("syncSchedule")) }
    var scheduleAfterReview by remember { mutableStateOf(false) }
    var verifyMedia by remember { mutableStateOf(prefs.getBoolean(DAILY_MEDIA_ENABLED,false)) }
    var autoRepair by remember { mutableStateOf(false) }
    var fresh by remember { mutableStateOf(false) }
    var snapshots by remember { mutableStateOf(emptyList<String>()) }
    var choosing by remember { mutableStateOf(false) }
    var snapshot by remember { mutableStateOf("") }
    var catalog by remember { mutableStateOf(emptyList<SnapshotChoice>()) }
    var zipCatalog by remember { mutableStateOf<FullZipCatalog?>(null) }
    var audit by remember(mode,remote,tree,endpoint,username,snapshot) { mutableStateOf<SnapshotAudit?>(null) }
    var history by remember { mutableStateOf(false) }
    var showAudit by remember { mutableStateOf(false) }
    var coverage by remember { mutableStateOf<SnapshotCoverage?>(null) }
    var storage by remember { mutableStateOf<StorageReview?>(null) }
    var remoteName by remember { mutableStateOf(prefs.getString("lastRemote", "").orEmpty()) }
    var scheduled by remember { mutableStateOf(prefs.contains("schedule")) }
    var status by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf("") }
    var work by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val protected = password.isNotEmpty()
    LaunchedEffect(protected) {
        if (!protected) {
            includeState = false
            confirmation.clearText()
        }
    }
    val validPassword = !protected || (password.length >= 12 && password == confirmation.text.toString())
    val exportable = (if (remote) endpoint.isNotBlank() else tree.isNotBlank()) &&
        validPassword && (!includeState || protected) && (files.isNotEmpty() || includeState)
    val settings = BackupSettings(if (remote) "" else tree, if (remote) endpoint.trim() else "",
        if (remote) username else "", if (remote) secret.text.toString() else "", password, protected && !sync && includeState,
        incremental || sync, incremental && autoRepair, incremental && fresh, incremental && verifyMedia)
    val ready = if (remote) endpoint.isNotBlank() else tree.isNotBlank()
    val key = remember(remote, tree, endpoint, username) { settings.snapshotKey() }
    LaunchedEffect(key, incremental) {
        snapshot = prefs.latestSnapshot(key)
        snapshots = emptyList()
        fresh = false
    }

    fun launch(action: String, document: Uri? = null, selection: List<SnapshotChoice> = emptyList(),
        reviewed: SyncPlan? = null, archive: FullZipCatalog? = null) {
        if (work != null) return
        val review = audit
        audit = null
        showAudit = false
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
                        "coverage" -> {
                            val report = BackupJobs.exclusive {
                                val records = app.library.entries.value
                                val result = IncrementalBackup(settings.folder(app),settings.password,active,update)
                                    .coverage(snapshot.trim(),records)
                                if (app.library.entries.value !== records)
                                    throw BackupIssue("The library changed during review. Try again.")
                                result
                            }
                            withContext(Dispatchers.Main) { coverage = report }
                            ""
                        }
                        "reviewStorage" -> {
                            val report = BackupJobs.exclusive {
                                IncrementalBackup(settings.folder(app),settings.password,active,update).reviewStorage()
                            }
                            withContext(Dispatchers.Main) { storage = report }
                            ""
                        }
                        "retryBackup", "retrySync" -> {
                            val task = if (action == "retrySync") DailyTask.SYNC else DailyTask.BACKUP
                            if (!prefs.contains(task.key)) throw BackupIssue("This schedule was turned off.")
                            if (task == DailyTask.SYNC) MediaSync.runScheduled(app, true, active)
                            else BackupJobs.run(app, true, active)
                            if (prefs.contains(task.failed)) throw BackupIssue(
                                prefs.getString(task.outcome, null) ?: "The retry failed.")
                            prefs.getString(task.outcome, null).orEmpty()
                        }
                        "previewSync", "previewDaily" -> {
                            val result = MediaSync.preview(app, settings, active, update)
                            withContext(Dispatchers.Main) {
                                scheduleAfterReview = action == "previewDaily"
                                plan = result
                            }
                            ""
                        }
                        "sync" -> MediaSync.apply(app, settings, checkNotNull(reviewed), active, update)
                        "dailySync", "disableSync" -> {
                            MediaSync.schedule(app, settings.takeIf { action == "dailySync" })
                            if (action == "dailySync") "Daily sync enabled." else "Daily sync disabled."
                        }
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
                        "chooseZip" -> {
                            val index = BackupJobs.browseZip(app,settings,document,remoteName.trim(),active,update)
                            if (index.rows.isEmpty()) "This archive has no media to select." else {
                                withContext(Dispatchers.Main) { zipCatalog = index }
                                ""
                            }
                        }
                        "restoreZipSelection" -> BackupJobs.restoreZipSelection(app,settings,checkNotNull(archive),
                            selection,active,update)
                        "verifyZip" -> {
                            val summary = BackupJobs.verifyZip(app, settings, document, remoteName.trim(), active, update)
                            val size = Formatter.formatShortFileSize(app, summary.bytes)
                            val count = if (summary.files == 1) "1 file" else "${summary.files} files"
                            "ZIP verified · $count · $size" + if (summary.includesState) " · App data included" else ""
                        }
                        "rebuild" -> {
                            val report = checkNotNull(review)
                            require(snapshot.trim() == report.snapshot)
                            val result = BackupJobs.rebuild(app,settings,report,active,update)
                            withContext(Dispatchers.Main) { snapshot = result.name }
                            "Snapshot rebuilt · ${result.uploaded} uploaded · ${result.reused} reused\n${result.name}"
                        }
                        "verify" -> {
                            val report = BackupJobs.verify(app, settings, snapshot.trim(), active, update)
                            withContext(Dispatchers.Main) {
                                audit = report
                                failed = report.issues.isNotEmpty()
                                showAudit = failed
                            }
                            ""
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
                syncScheduled = prefs.contains("syncSchedule")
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
                prefs.edit { putString("tree", tree) }
            } catch (_: SecurityException) {
                app.message("Cove needs persistent read and write access to verify backups.")
            }
        }
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) launch("restore", uri)
    }
    val verifyPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) launch("verifyZip", uri)
    }
    val browsePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) launch("chooseZip",uri)
    }
    val leave: () -> Unit = { if (work == null) back() else confirm = "cancel" }
    BackHandler(enabled = work != null, onBack = leave)

    Column(Modifier.fillMaxSize().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PageHeader("Backups", leave)
        val currentStatus = audit?.summary ?: status
        if (currentStatus.isNotEmpty()) {
            Surface(shape = softCorners, color = if (failed) colors.errorContainer else colors.secondaryContainer) {
                Text(currentStatus, Modifier.fillMaxWidth().padding(16.dp))
            }
        }
        if (work == null && audit != null) TextButton({ showAudit = true }) {
            Text("View verification report")
        }
        if (work != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Keep this screen open until verification finishes.", color = colors.onSurfaceVariant)
            OutlinedButton({ confirm = "cancel" }, Modifier.fillMaxWidth()) { Text("Cancel") }
            return@Column
        }
        if (selected.isEmpty() && (scheduled || syncScheduled)) {
            ScheduleSummary(app) { confirm = if (it == DailyTask.SYNC) "retrySync" else "retryBackup" }
        }
        SectionTitle(if (selected.isEmpty()) "Your library" else "Selected items")
        val size = remember(files) { Formatter.formatShortFileSize(app, files.sumOf { it.size }) }
        Text("${files.size} files · $size", color = colors.onSurfaceVariant)
        if (selected.isEmpty()) {
            Choices(BackupMode.entries, mode, { it.label }) { mode = it; status = "" }
        }
        Text(when (mode) {
            BackupMode.SYNC -> "Share media both ways. Choose the same dedicated folder and passphrase on each device. Cove keeps different versions and never syncs deletions."
            BackupMode.SNAPSHOT -> "Each snapshot reuses media in this folder. Keep the snapshot and all cove-media ZIPs together."
            BackupMode.FULL -> "A complete BagIt ZIP with media, metadata and checksums. Cove verifies the saved copy."
        },
            color = colors.onSurfaceVariant)
        Choices(listOf(false, true), remote, { if (it) "WebDAV" else "Folder" }) { remote = it }
        if (remote) {
            OutlinedTextField(endpoint, {
                if (endpoint != it) { username = ""; secret.clearText() }
                endpoint = it.take(2048)
            }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("HTTPS folder address") },
                placeholder = { Text("https://nas.example.org/backups/") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            OutlinedTextField(username, { username = it.take(256) }, Modifier.fillMaxWidth(),
                label = { Text("WebDAV username") }, singleLine = true)
            SecretField("WebDAV app password", secret)
            LocalNetworkOption()
        } else {
            OptionRow(Icons.Outlined.FolderOpen, if (sync) "Choose sync folder" else "Choose backup folder",
                if (tree.isBlank()) "Device, SD card or cloud provider" else tree.toUri().lastPathSegment.orEmpty()) {
                folderPicker.launch(null)
            }
        }

        SectionTitle("Protection")
        Text(if (sync) "Sync requires a shared passphrase of at least 12 characters. Keep a copy somewhere safe."
            else "Use a unique passphrase for AES-256 encryption. Keep it somewhere safe. " +
            "Leave it blank to export an unencrypted ZIP.", color = colors.onSurfaceVariant)
        SecretField(if (sync) "Sync passphrase" else "Archive passphrase", passphrase)
        if (protected) {
            SecretField(if (sync) "Repeat passphrase" else "Repeat for export", confirmation)
            if (!validPassword) Text(if (sync) "Enter the same 12 or more characters twice." else "For export, enter the same 12 or more characters twice.",
                color = colors.onSurfaceVariant)
        }
        if (sync) {
            val canSync = ready && protected && validPassword
            ActionButton("Review changes", Icons.Rounded.Sync, { launch("previewSync") }, canSync)
            Text("Checks local files and reads encrypted lists before transferring media. Existing tags and favourites stay local.",
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            OutlinedButton({ confirm = "reviewStorage" }, Modifier.fillMaxWidth(), enabled = ready && password.length >= 12) {
                Text("Review backup storage")
            }
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            SectionTitle("Daily sync")
            Text("Sync new files while charging on an unmetered network. Your backup schedule stays separate.",
                color = colors.onSurfaceVariant)
            OutlinedButton({ launch("previewDaily") }, Modifier.fillMaxWidth(), enabled = canSync) {
                Text(if (syncScheduled) "Change daily sync" else "Set up daily sync")
            }
            if (syncScheduled) TextButton({ confirm = "disableSync" }) { Text("Turn off daily sync") }
            Spacer(Modifier.height(20.dp))
            return@Column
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
            if (incremental) AppearanceSwitch("Verify backup media daily",
                "Read up to 16 media ZIPs per check, aiming for 256 MiB. A larger ZIP runs by itself. Resume after each verified file.",
                verifyMedia) { verifyMedia = it }
            if (incremental) AppearanceSwitch("Repair from the last snapshot",
                "Verify daily. Recover changed or missing files with matching checksums into Downloads/Cove/Restored. Keep originals.",
                autoRepair) { autoRepair = it }
            OutlinedButton({ confirm = "schedule" }, Modifier.fillMaxWidth(), enabled = exportable && !fresh) {
                Text(if (scheduled) "Replace schedule with these settings" else "Enable daily checks")
            }
            if (scheduled) TextButton({ launch("disable") }) { Text("Turn off automatic backups") }
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            TextButton({ history = true }) { Text("Check history") }
            SectionTitle("Verify or restore")
            Text("Open a trusted Cove backup to add copies to Downloads/Cove/Restored. " +
                "Use the archive passphrase above if encrypted.", color = colors.onSurfaceVariant)
            if (incremental) {
                OutlinedButton({ launch("list") }, Modifier.fillMaxWidth(), enabled = ready) { Text("Browse snapshots") }
                OutlinedButton({ confirm = "reviewStorage" }, Modifier.fillMaxWidth(), enabled = ready) {
                    Text("Review backup storage")
                }
                OutlinedTextField(snapshot, { snapshot = it.take(120) }, Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text("Snapshot file name") })
                OutlinedButton({ launch("coverage") }, Modifier.fillMaxWidth(),
                    enabled = ready && snapshotName.matches(snapshot.trim())) { Text("Compare with library") }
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
            if (!incremental) OutlinedButton({ confirm = "chooseZip" }, Modifier.fillMaxWidth(),
                enabled = !remote || (ready && remoteName.isNotBlank())) { Text("Choose files to restore") }
            if (!incremental) OutlinedButton({ confirm = "verifyZip" }, Modifier.fillMaxWidth(),
                enabled = !remote || (ready && remoteName.isNotBlank())) {
                Text(if (remote) "Verify WebDAV ZIP" else "Choose ZIP to verify")
            }
            ActionButton(if (incremental) "Restore snapshot" else if (remote) "Restore from WebDAV" else "Choose ZIP to restore",
                Icons.Rounded.Restore, { confirm = "restore" }, if (incremental) ready && snapshotName.matches(snapshot.trim())
                    else !remote || (endpoint.isNotBlank() && remoteName.isNotBlank()))
        }
        Spacer(Modifier.height(20.dp))
    }

    if (history) BackupHistoryDialog(prefs) { history = false }
    if (work == null && showAudit) audit?.let { result ->
        SnapshotAuditDialog(app,result,{ showAudit = false }) {
            showAudit = false
            confirm = "rebuild"
        }
    }
    if (work == null) coverage?.let { result -> SnapshotCoverageDialog(result) { coverage = null } }
    if (work == null) storage?.let { result -> StorageReviewDialog(result) { storage = null } }
    if (work == null) plan?.let { reviewed ->
        AlertDialog(onDismissRequest = { plan = null },
            title = { Text(if (scheduleAfterReview) "Enable daily sync?" else "Review changes") },
            text = { SyncReview(reviewed, scheduleAfterReview) },
            confirmButton = {
                TextButton({
                    plan = null
                    if (scheduleAfterReview) launch("dailySync")
                    else if (reviewed.hasChanges) launch("sync", reviewed = reviewed)
                }) {
                    Text(if (scheduleAfterReview) "Enable" else if (reviewed.hasChanges) "Sync now" else "Done")
                }
            },
            dismissButton = { TextButton({ plan = null }) { Text("Cancel") } })
    }
    if (work == null) zipCatalog?.let { zip ->
        SnapshotPicker(zip.rows, close = { zipCatalog = null }, fullZip = true) { selectedRows ->
            zipCatalog = null
            launch("restoreZipSelection",selection = selectedRows,archive = zip)
        }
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
            "chooseZip" -> "Browse a full backup?" to
                "Cove checks the entire ZIP before listing files. Restoring a selection reads the archive a second time. Cloud backups may use significant data. App settings stay unchanged."
            "reviewStorage" -> "Review backup storage?" to
                "Cove will read all snapshot and sync records in this folder. They must share a passphrase. A remote review can use data. No files are added, changed or removed."
            "retryBackup" -> "Retry daily backup?" to
                "Use the saved schedule now, including any automatic repairs. This can transfer files on your current network."
            "retrySync" -> "Retry daily sync?" to
                "Use the saved schedule now to send and receive new files on your current network. Removed files can return."
            "disableSync" -> "Turn off daily sync?" to "Your library and shared files will stay in place."
            "verifyZip" -> "Verify a full backup?" to
                "Cove reads the entire ZIP and checks media and manifests without restoring files or settings. Cloud backups may use significant data."
            "rebuild" -> "Rebuild this backup?" to buildString {
                append("Use only a trusted backup folder. Cove will recheck this snapshot and upload matching local media for the affected files. ")
                append("A new snapshot retains the original metadata and any saved app data. Existing backups and local files stay in place. ")
                append(if (protected) "New files will be encrypted. " else "New files will be unencrypted. ")
                append("This may use significant data and temporary space.")
            }
            "verify" -> "Verify the entire snapshot?" to
                "This reads all the backed-up media and checks the hashes. For remote backups it may use significant bandwidth."
            "repair" -> "Repair changed and missing files?" to
                "Cove will link affected library entries to verified copies in Downloads/Cove/Restored. Existing files stay in place."
            "schedule" -> "Enable automatic backups?" to buildString {
                append("Cove will store these settings and any passwords using Android Keystore. ")
                append(if (protected) "Scheduled archives will be encrypted." else "Scheduled ZIPs will be unencrypted.")
                if (settings.verifyMedia) append(" Daily checks will also read backup media, including large files.")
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
            text = { Text(prompt.second,Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton({
                val action = confirm
                confirm = ""
                when {
                    action == "cancel" -> work?.cancel()
                    action == "verifyZip" && !remote -> verifyPicker.launch(arrayOf("application/zip", "application/octet-stream"))
                    action == "chooseZip" && !remote -> browsePicker.launch(arrayOf("application/zip", "application/octet-stream"))
                    action == "restore" && !remote && !incremental -> filePicker.launch(arrayOf("application/zip", "application/octet-stream"))
                    else -> launch(action)
                }
            }) { Text(if (confirm == "cancel") "Stop" else "Continue") } },
            dismissButton = { TextButton({ confirm = "" }) { Text("Go back") } })
    }
}

@Composable
internal fun SyncReview(plan: SyncPlan, daily: Boolean) {
    val context = androidx.compose.ui.platform.LocalContext.current
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (daily) Text("Cove will sync the whole library daily, including future additions. Android Keystore protects the saved credentials.")
        else if (!plan.hasChanges) Text("No new files to transfer.")
        SyncDirection("Send", plan.upload.size, Formatter.formatShortFileSize(context, plan.uploadBytes),
            plan.upload.take(3).map { it.name })
        SyncDirection("Receive", plan.downloads, Formatter.formatShortFileSize(context, plan.downloadBytes),
            plan.incoming.values.asSequence().flatten().take(3).map { it.name }.toList())
        Text("${plan.shared} already shared", color = colors.onSurfaceVariant)
        if (plan.skipped > 0) Text("${plan.skipped} local items need attention. Check Library before syncing them.", color = colors.error)
        Text("New files include their saved metadata. Only share this folder and passphrase with devices you trust. Removed files can return on the next sync.",
            style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SyncDirection(label: String, count: Int, size: String, names: List<String>) {
    Surface(shape = softCorners, color = colors.surfaceContainerHighest) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Text("$label $count · $size", style = MaterialTheme.typography.titleSmall)
            for (name in names) Text(name, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            if (count > names.size) Text("+ ${count - names.size} more", style = MaterialTheme.typography.bodySmall)
        }
    }
}
