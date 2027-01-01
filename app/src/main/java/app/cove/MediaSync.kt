package app.cove

import androidx.core.net.toUri
import java.io.InterruptedIOException

/** No mutable central index. Each device publishes a new encrypted batch after all its
 * media is verified. Concurrent uploads are reconciled by content on the next scan. */
internal class SyncPlan(
    val local: List<LibraryEntry>,
    val batches: List<String>,
    val upload: List<LibraryEntry>,
    val incoming: Map<String, List<SnapshotChoice>>,
    val shared: Int,
    val skipped: Int
) {
    val downloads = incoming.values.sumOf { it.size }
    val downloadBytes = incoming.values.sumOf { rows -> rows.sumOf { it.size } }
    val uploadBytes = upload.sumOf { it.size }
    val hasChanges get() = upload.isNotEmpty() || downloads > 0
    val summary get() = if (hasChanges) "${upload.size} sent · $downloads received · $skipped skipped"
        else "No new files · $shared shared · $skipped skipped"
}

internal object MediaSync {
    private fun checkSettings(settings: BackupSettings) {
        require(settings.incremental && !settings.includeState && !settings.repair && !settings.fresh)
        if (settings.password.length < 12) throw BackupIssue("Use the same passphrase of at least 12 characters on both devices.")
        settings.checkExport()
    }

    internal fun scan(local: List<LibraryEntry>, folder: BackupFolder, password: String,
        active: () -> Boolean, status: (String) -> Unit): SyncPlan {
        require(password.length >= 12)
        val batches = folder.syncBatches().distinct().sorted()
        val remote = mutableMapOf<String, Long>()
        val incoming = linkedMapOf<String, List<SnapshotChoice>>()
        val known = local.mapTo(hashSetOf()) { it.sha256 }
        val vault = IncrementalBackup(folder, password, active, status)
        for ((i, name) in batches.withIndex()) {
            if (!active()) throw InterruptedIOException()
            require(syncBatchName.matches(name))
            status("Reading sync list ${i + 1} of ${batches.size}")
            val rows = try {
                vault.browse(name)
            } catch (error: Exception) {
                if (!active()) throw InterruptedIOException()
                throw BackupIssue("Couldn’t read $name. Check the sync passphrase and folder before trying again.")
            }
            val next = rows.filter { row ->
                val size = remote.put(row.sha, row.size)
                require(size == null || size == row.size)
                size == null && row.sha !in known
            }
            if (next.isNotEmpty()) incoming[name] = next
            if (remote.size > 50_000) throw BackupIssue("This sync folder exceeds the 50,000 file limit.")
        }
        val verified = local.filter { it.health == "Verified" && it.sha256.isNotEmpty() }
        val unique = verified.distinctBy { it.sha256 }
        val upload = unique.filter { it.sha256 !in remote }
        if (remote.size + upload.size > 50_000) throw BackupIssue("This sync would exceed 50,000 unique files.")
        return SyncPlan(local, batches, upload, incoming, unique.size - upload.size, local.size - verified.size)
    }

    private fun inspect(app: CoveApp, settings: BackupSettings, active: () -> Boolean, status: (String) -> Unit): SyncPlan {
        checkSettings(settings)
        val entries = app.library.entries.value
        status("Checking local files…")
        app.library.verify(entries, { !active() }) { status("Checking local file ${it + 1} of ${entries.size}") }
        if (!active()) throw InterruptedIOException()
        return scan(app.library.entries.value, settings.folder(app), settings.password, active, status)
    }

    fun preview(app: CoveApp, settings: BackupSettings, active: () -> Boolean, status: (String) -> Unit) =
        BackupJobs.exclusive { inspect(app, settings, active, status) }

    internal fun transfer(app: CoveApp, settings: BackupSettings, plan: SyncPlan,
        active: () -> Boolean, status: (String) -> Unit, folder: BackupFolder = settings.folder(app)): String {
        checkSettings(settings)
        if (!active()) throw InterruptedIOException()
        if (app.library.entries.value != plan.local || folder.syncBatches().distinct().sorted() != plan.batches)
            throw BackupIssue("The library or sync folder changed. Review the changes again.")
        if (plan.incoming.isNotEmpty()) {
            val shortage = TransferStorage(app, app.cacheDir, "").issue(0, plan.downloadBytes, 0)
            if (shortage.isNotEmpty()) throw BackupIssue(shortage)
            app.restoreBackup(null, settings, active, status, folder = folder, incoming = plan.incoming)
        }
        if (plan.upload.isNotEmpty()) {
            val items = plan.upload.map { entry ->
                BackupItem(entry.json(), entry.size, entry.sha256) { app.openBackup(entry.uri.toUri()) }
            }
            try {
                IncrementalBackup(folder, settings.password, active, status).save(items, null, null, sync = true)
            } catch (error: Exception) {
                if (plan.downloads == 0 || !active()) throw error
                throw BackupIssue("${plan.downloads} received. Upload interrupted. Review changes to retry.")
            }
        }
        return plan.summary
    }

    fun apply(app: CoveApp, settings: BackupSettings, plan: SyncPlan, active: () -> Boolean, status: (String) -> Unit) =
        BackupJobs.exclusive { transfer(app, settings, plan, active, status) }

    fun schedule(app: CoveApp, settings: BackupSettings?) {
        app.backupPreferences.commitChecked {
            remove("syncTime").remove(DailyTask.SYNC.failed)
            if (settings == null) remove("syncSchedule").remove("syncOutcome")
            else {
                checkSettings(settings)
                putString("syncSchedule", ScheduleKey.store(settings))
                    .putString("syncOutcome", "Waiting for the first daily sync.")
            }
        }
        DailyTask.SYNC.clear(app)
        Maintenance.schedule(app)
    }

    fun runScheduled(app: CoveApp, manual: Boolean = false, active: () -> Boolean) {
        val prefs = app.backupPreferences
        val schedule = prefs.getString("syncSchedule", null) ?: return
        val now = System.currentTimeMillis()
        if (!manual && now - prefs.getLong("syncTime", 0) in 0 until 86_400_000L) return
        val running = { active() && prefs.getString("syncSchedule", null) == schedule }
        try {
            BackupJobs.exclusive {
                val settings = ScheduleKey.load(schedule)
                val plan = inspect(app, settings, running) {}
                val result = transfer(app, settings, plan, running, {})
                if (running()) DailyTask.SYNC.success(app,result)
            }
        } catch (error: Exception) {
            if (running()) DailyTask.SYNC.failure(app,error)
        }
    }
}
