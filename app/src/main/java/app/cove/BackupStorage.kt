package app.cove

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.core.content.edit
import androidx.core.net.toUri
import java.io.*
import java.net.URI
import java.security.DigestOutputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

data class RestoredMedia(val file: SavedFile, val metadata: JSONObject, val size: Long, val sha256: String)

internal data class VerifiedZip(val files: Int, val bytes: Long, val includesState: Boolean)

/** Verify the full stream without allocating storage for any of its media. */
internal object VerificationSink : OutputStream() {
    override fun write(b: Int) = Unit
    override fun write(b: ByteArray, off: Int, len: Int) = Unit
}

internal class BackupSettings(
    val tree: String, val endpoint: String, val username: String, val secret: String,
    val password: String, val includeState: Boolean,
    val incremental: Boolean = false, val repair: Boolean = false, val fresh: Boolean = false,
    val verifyMedia: Boolean = false
) {
    val remote get() = endpoint.isNotEmpty()
    fun checkExport() {
        if (password.isNotEmpty() && password.length < 12)
            throw BackupIssue("Choose an archive passphrase with at least 12 characters.")
        if (includeState && password.isEmpty())
            throw BackupIssue("Protect private links and settings with an archive passphrase.")
        if (remote) davLocation(endpoint, "backup.zip")
        else if (tree.isEmpty() || !DocumentsContract.isTreeUri(tree.toUri()))
            throw BackupIssue("Choose a backup folder first.")
    }
}

/** Only plain file names are accepted. Do not follow DAV redirects or send credentials to a new host. */
internal fun davLocation(endpoint: String, name: String): URI {
    val directory = runCatching { URI(endpoint) }.getOrNull()
    if (directory == null || !directory.scheme.equals("https", true) || directory.host.isNullOrBlank() ||
        directory.userInfo != null || directory.fragment != null || directory.query != null ||
        directory.port !in -1..65535 || directory.path.split('/').any { it == ".." || it == "." } ||
        directory.path.any { it.isISOControl() || it == '\\' } ||
        !name.matches(Regex("""[A-Za-z0-9_-][A-Za-z0-9._-]{0,160}\.zip"""))) {
        throw BackupIssue("Enter an HTTPS folder address and a ZIP file name without slashes.")
    }
    return URI(directory.toASCIIString().trimEnd('/') + "/" + name)
}

internal class DavTarget(private val settings: BackupSettings, private val name: String) {
    private fun <T> connect(method: String, block: (HttpsURLConnection) -> T): T {
        val connection = davLocation(settings.endpoint, name).toURL().openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 15_000
            connection.readTimeout = 45_000
            connection.requestMethod = method
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (settings.username.isNotEmpty() || settings.secret.isNotEmpty()) {
                require(':' !in settings.username)
                val value = "${settings.username}:${settings.secret}".toByteArray()
                connection.setRequestProperty("Authorization", "Basic " + Base64.encodeToString(value, Base64.NO_WRAP))
            }
            return block(connection)
        } finally {
            connection.disconnect()
        }
    }

    fun size(): Long? = connect("HEAD") { connection ->
        when (connection.responseCode) {
            200 -> connection.contentLengthLong
            404 -> null
            else -> throw BackupIssue("WebDAV could not check existing media. Check HEAD support and credentials.")
        }
    }

    fun save(write: (OutputStream) -> Unit) = connect("PUT") { connection ->
        connection.doOutput = true
        connection.setChunkedStreamingMode(128 * 1024)
        connection.setRequestProperty("Content-Type", "application/zip")
        connection.setRequestProperty("If-None-Match", "*")
        connection.outputStream.use(write)
        if (connection.responseCode !in 200..299)
            throw BackupIssue("The WebDAV server rejected the upload. Check the folder and write access.")
    }

    fun <T> read(consume: (InputStream) -> T) = connect("GET") { connection ->
        if (connection.responseCode != 200)
            throw BackupIssue("Couldn’t read the ZIP from WebDAV. Check the name and credentials.")
        connection.inputStream.use(consume)
    }
}

internal fun Context.openBackup(uri: Uri): InputStream {
    require(uri.scheme == "content")
    return checkNotNull(contentResolver.openInputStream(uri))
}

internal fun backupName(): String {
    val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC).format(Instant.now())
    return "cove-$stamp-${UUID.randomUUID().toString().take(8)}.zip"
}

private fun CoveApp.saveBackup(
    settings: BackupSettings, entries: List<LibraryEntry>, state: JSONObject?, wholeLibrary: Boolean,
    active: () -> Boolean, status: (String) -> Unit
): String {
    settings.checkExport()
    val items = entries.map { entry ->
        BackupItem(entry.json(), entry.size, entry.sha256) { openBackup(entry.uri.toUri()) }
    }
    if (items.isEmpty() && state == null && !settings.incremental) throw BackupIssue("There are no library files to back up.")
    if (items.any { it.sha256.isEmpty() }) throw BackupIssue("Verify the library before backing up older files.")
    if (settings.incremental) {
        val key = settings.snapshotKey()
        val previous = when {
            settings.fresh -> null
            wholeLibrary -> backupPreferences.getString(key,null)
            else -> backupPreferences.getString(key,null) ?: backupPreferences.latestSnapshot(key)
        }
        val result = IncrementalBackup(settings.folder(this), settings.password, active, status)
            .save(items, state, previous)
        if (!active()) throw InterruptedIOException()
        backupPreferences.recordSnapshot(key,result,wholeLibrary)
        return result.name
    }
    val filename = backupName()
    val digest = MessageDigest.getInstance("SHA-256")
    val archive = BackupArchive(settings.password, active) { i, n -> status("Writing file $i of $n") }
    fun write(output: OutputStream) {
        archive.write(DigestOutputStream(output, digest), items, state)
    }
    fun verify(input: InputStream) {
        status("Verifying saved ZIP…")
        val sha = fingerprint(input) { !active() }.first
        if (sha != digest.hexDigest()) throw BackupIssue("Backup verification failed. Keep the previous copy.")
    }
    if (settings.remote) {
        val dav = DavTarget(settings, filename)
        dav.save(::write)
        dav.read(::verify)
        return filename
    }
    val tree = settings.tree.toUri()
    require(tree.scheme == "content")
    val dir = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    val file = checkNotNull(DocumentsContract.createDocument(contentResolver, dir, "application/zip", filename))
    try {
        checkNotNull(contentResolver.openOutputStream(file, "w")).use(::write)
        openBackup(file).use(::verify)
    } catch (error: Exception) {
        runCatching { DocumentsContract.deleteDocument(contentResolver, file) }
        throw error
    }
    return displayName(file, filename)
}

private fun Context.displayName(uri: Uri, fallback: String) = runCatching {
    contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }
}.getOrNull() ?: fallback

internal fun CoveApp.restoreBackup(
    input: InputStream?, settings: BackupSettings, active: () -> Boolean, status: (String) -> Unit,
    snapshot: String = "", repair: Boolean = false, folder: BackupFolder? = null,
    selection: List<SnapshotChoice>? = null,
    incoming: Map<String, List<SnapshotChoice>>? = null, fullCatalog: FullZipCatalog? = null
): String {
    require(selection == null || !repair)
    require((fullCatalog != null) == (!settings.incremental && selection != null))
    require(incoming == null || (settings.incremental && selection == null && !repair && !settings.includeState))
    val targets = if (repair) library.entries.value.filter {
        it.health in listOf("Missing", "Changed") && it.sha256.isNotBlank()
    }.groupBy { it.sha256 } else null
    if (targets != null && targets.isEmpty()) return "No changed or missing files with a known checksum."
    val pending = mutableListOf<RestoredMedia>()
    val storage = TransferStorage(this, cacheDir, "")
    if (selection != null) {
        val bytes = restoreBytes(selection)
        if (bytes == Long.MAX_VALUE) throw BackupIssue("Choose fewer files for this restore.")
        val issue = storage.issue(0,bytes,0)
        if (issue.isNotEmpty()) throw BackupIssue(issue)
    }
    val archive = BackupArchive(settings.password, active) { i, n -> status("Checking file $i of $n") }
    val state: JSONObject?
    try {
        fun stage(info: JSONObject, size: Long, sha: String): OutputStream {
            val shortage = storage.issue(0, size, 0)
            if (shortage.isNotEmpty()) throw BackupIssue(shortage)
            val original = if (targets != null) targets.getValue(sha).first().name else info.getString("name")
            require(original.isNotEmpty() && '/' !in original && '\\' !in original && original !in listOf(".", ".."))
            val extension = original.substringAfterLast('.', "").lowercase()
                .takeIf { it.matches(Regex("[a-z0-9]{1,12}")) }
            val name = if (extension == null) original.cleanPart() else
                original.substringBeforeLast('.').cleanPart() + "." + extension
            val type = when (extension) {
                "cbz" -> "application/vnd.comicbook+zip"
                "mka" -> "audio/x-matroska"
                "srt" -> "application/x-subrip"
                "vtt" -> "text/vtt"
                else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension.orEmpty())
                    ?.takeIf { it.startsWith("image/") || it.startsWith("audio/") || it.startsWith("video/") }
                    ?: "application/octet-stream"
            }
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, type)
                put(MediaStore.Downloads.RELATIVE_PATH, "Download/Cove/Restored/")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = checkNotNull(contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
            pending += RestoredMedia(SavedFile(uri.toString(), displayName(uri, name), type), info, size, sha)
            return checkNotNull(contentResolver.openOutputStream(uri, "w"))
        }
        state = if (settings.incremental) {
            val vault = IncrementalBackup(folder ?: settings.folder(this), settings.password, active, status)
            if (incoming != null) {
                for ((batch, rows) in incoming) {
                    require(syncBatchName.matches(batch))
                    vault.restoreSelected(batch, rows, ::stage)
                }
                null
            } else if (selection == null) vault.restore(snapshot, targets?.keys, ::stage) else {
                vault.restoreSelected(snapshot, selection, ::stage)
                null
            }
        } else if (fullCatalog != null) {
            archive.readSelected(checkNotNull(input),fullCatalog,checkNotNull(selection),::stage)
            null
        } else {
            require(!repair)
            archive.read(checkNotNull(input), createPending = ::stage)
        }
        pending.forEachIndexed { index, media ->
            status("Verifying file ${index + 1} of ${pending.size}")
            val actual = openBackup(media.file.uri.toUri()).use { fingerprint(it) { !active() } }
            if (actual.first != media.sha256 || actual.second != media.size)
                throw BackupIssue("A restored file failed verification.")
        }
        if (!active()) throw InterruptedIOException()
        val values = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
        pending.forEach {
            check(contentResolver.update(it.file.uri.toUri(), values, null, null) == 1)
        }
        if (targets != null) {
            val count = library.repairBatch(pending, targets)
            return "Repaired $count of ${targets.values.sumOf { it.size }} files. Original copies were kept."
        }
        library.restoreBatch(pending)
    } catch (error: Exception) {
        pending.forEach { runCatching { contentResolver.delete(it.file.uri.toUri(), null, null) } }
        throw error
    }
    val media = when (pending.size) {
        0 -> ""
        1 -> "Restored 1 file to Downloads/Cove/Restored."
        else -> "Restored ${pending.size} files to Downloads/Cove/Restored."
    }
    if (state != null && settings.includeState) {
        return try {
            restoreState(this, state)
            "$media Restored app data. Reopen Cove to refresh settings.".trim()
        } catch (_: Exception) {
            "$media Couldn’t restore app data.".trim()
        }
    }
    return media.ifEmpty { "No media in this archive. Enable app data to restore settings." }
}

/** Schedule credentials are saved only on explicit opt-in and wrapped with an Android Keystore key. */
internal object ScheduleKey {
    private const val ALIAS = "cove-scheduled-backup"
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        return generator.generateKey()
    }

    fun store(settings: BackupSettings): String {
        val data = JSONObject().put("tree", settings.tree).put("dav", settings.endpoint)
            .put("user", settings.username).put("secret", settings.secret)
            .put("password", settings.password).put("state", settings.includeState)
            .put("incremental", settings.incremental).put("repair", settings.incremental && settings.repair)
            .put("verifyMedia",settings.incremental && settings.verifyMedia)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        check(cipher.iv.size == 12)
        val protected = cipher.doFinal(data.toString().toByteArray())
        return Base64.encodeToString(cipher.iv + protected, Base64.NO_WRAP)
    }

    fun load(value: String): BackupSettings {
        val data = Base64.decode(value, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12))
        return decode(JSONObject(cipher.doFinal(data, 12, data.size - 12).toString(Charsets.UTF_8)))
    }

    internal fun decode(settings: JSONObject): BackupSettings {
        val incremental = settings.optBoolean("incremental")
        return BackupSettings(settings.getString("tree"), settings.getString("dav"),
            settings.getString("user"), settings.getString("secret"), settings.getString("password"),
            settings.getBoolean("state"), incremental, incremental && settings.optBoolean("repair"),
            verifyMedia = incremental && settings.optBoolean("verifyMedia"))
    }
}

internal val Context.backupPreferences get() = getSharedPreferences("cove-backups", Context.MODE_PRIVATE)

object BackupJobs {
    private val busy = AtomicBoolean(false)

    internal fun <T> exclusive(block: () -> T): T {
        if (!busy.compareAndSet(false, true)) throw BackupIssue("Another backup or restore is running.")
        try { return block() } finally { busy.set(false) }
    }

    internal fun save(app: CoveApp, settings: BackupSettings, selection: Set<Long>,
        active: () -> Boolean, status: (String) -> Unit) = exclusive {
        val all = app.library.entries.value
        val entries = if (selection.isEmpty()) all else all.filter { it.id in selection }
        require(selection.isEmpty() || entries.size == selection.size)
        val state = if (settings.includeState) backupState(app) else null
        val filename = app.saveBackup(settings, entries, state, selection.isEmpty(), active, status)
        if (settings.remote && !settings.incremental) app.backupPreferences.edit { putString("lastRemote", filename) }
        filename
    }

    internal fun restore(app: CoveApp, settings: BackupSettings, local: Uri?, remote: String,
        active: () -> Boolean, status: (String) -> Unit) = exclusive {
        fun restore(input: InputStream) = app.restoreBackup(input, settings, active, status)
        if (settings.incremental) app.restoreBackup(null, settings, active, status, remote)
        else if (local != null) app.openBackup(local).use(::restore)
        else DavTarget(settings, remote).read(::restore)
    }

    internal fun verifyZip(app: CoveApp, settings: BackupSettings, local: Uri?, remote: String,
        active: () -> Boolean, status: (String) -> Unit) = exclusive {
        require(!settings.incremental)
        fun verify(input: InputStream): VerifiedZip {
            var count = 0
            var total = 0L
            val archive = BackupArchive(settings.password, active) { i, n -> status("Checking file $i of $n") }
            val state = archive.read(input) { _, length, _ ->
                total = Math.addExact(total, length)
                count++
                VerificationSink
            }
            return VerifiedZip(count, total, state != null)
        }
        VerificationHistory.track(app.backupPreferences,CheckKind.ZIP,active,
            { start, result: VerifiedZip ->
                start.copy(result=CheckResult.PASSED,checked=result.files,total=result.files)
            }) {
            if (local != null) app.openBackup(local).use(::verify)
            else DavTarget(settings, remote).read(::verify)
        }
    }

    internal fun browse(app: CoveApp, settings: BackupSettings, snapshot: String,
        active: () -> Boolean): List<SnapshotChoice> = exclusive {
        IncrementalBackup(settings.folder(app), settings.password, active) {}.browse(snapshot)
    }

    internal fun browseZip(app: CoveApp, settings: BackupSettings, local: Uri?, remote: String,
        active: () -> Boolean, status: (String) -> Unit): FullZipCatalog = exclusive {
        require(!settings.incremental)
        val archive = BackupArchive(settings.password,active) { i,n -> status("Checking file $i of $n") }
        fun browse(input: InputStream) = archive.catalog(input,local,remote)
        if (local != null) app.openBackup(local).use(::browse)
        else DavTarget(settings,remote).read(::browse)
    }

    internal fun restoreZipSelection(app: CoveApp, settings: BackupSettings, archive: FullZipCatalog,
        rows: List<SnapshotChoice>, active: () -> Boolean, status: (String) -> Unit): String = exclusive {
        require(!settings.incremental && rows.isNotEmpty())
        fun save(input: InputStream) = app.restoreBackup(input,settings,active,status,selection=rows,fullCatalog=archive)
        if (archive.document != null) app.openBackup(archive.document).use(::save)
        else DavTarget(settings,archive.remoteName).read(::save)
    }

    internal fun restoreSelected(app: CoveApp, settings: BackupSettings, snapshot: String,
        selection: List<SnapshotChoice>, active: () -> Boolean, status: (String) -> Unit) = exclusive {
        app.restoreBackup(null, settings, active, status, snapshot, selection = selection)
    }

    internal fun repair(app: CoveApp, settings: BackupSettings, snapshot: String,
        active: () -> Boolean, status: (String) -> Unit) = exclusive {
        require(settings.incremental)
        app.restoreBackup(null, settings, active, status, snapshot, repair = true)
    }

    internal fun rebuild(app: CoveApp, settings: BackupSettings, review: SnapshotAudit,
        active: () -> Boolean, status: (String) -> Unit) = exclusive {
        require(settings.incremental)
        settings.checkExport()
        val originals = app.library.entries.value.map { row ->
            BackupItem(JSONObject(),row.size,row.sha256) { app.openBackup(row.uri.toUri()) }
        }
        val result = IncrementalBackup(settings.folder(app),settings.password,active,status)
            .rebuild(review,originals,app.cacheDir)
        if (!active()) throw InterruptedIOException()
        val key = settings.snapshotKey()
        val prefs = app.backupPreferences
        prefs.recordSnapshot(key,result,prefs.getString(key,null) == review.snapshot)
        result
    }

    internal fun verify(app: CoveApp, settings: BackupSettings, snapshot: String,
        active: () -> Boolean, status: (String) -> Unit) = exclusive {
        VerificationHistory.track(app.backupPreferences,CheckKind.SNAPSHOT,active,
            { start, report: SnapshotAudit ->
                start.copy(result=if (report.issues.isEmpty()) CheckResult.PASSED else CheckResult.ISSUES,
                    checked=report.unique-report.affected,total=report.unique)
            }) {
            IncrementalBackup(settings.folder(app), settings.password, active, status).audit(snapshot)
        }
    }

    internal fun schedule(app: CoveApp, settings: BackupSettings?) {
        app.backupPreferences.commitChecked {
            if (settings?.incremental == true && settings.verifyMedia) putBoolean(DAILY_MEDIA_ENABLED,true)
            else remove(DAILY_MEDIA_ENABLED)
            remove(MEDIA_CURSOR).remove("signature").remove(SCHEDULED_SNAPSHOT).remove("lastCheck").remove(DailyTask.BACKUP.failed)
            if (settings == null) remove("schedule").remove("outcome")
            else {
                settings.checkExport()
                putString("schedule", ScheduleKey.store(settings)).putString("outcome", "Waiting for the next check.")
            }
        }
        DailyTask.BACKUP.clear(app)
        Maintenance.schedule(app)
    }

    /** Called by Cove's periodic maintenance job. A failed backup is retried on a later check. */
    fun run(app: CoveApp, manual: Boolean = false, active: () -> Boolean = { true }) {
        val prefs = app.backupPreferences
        val schedule = prefs.getString("schedule", null) ?: return
        val now = System.currentTimeMillis()
        if (!manual && (now - prefs.getLong("lastCheck", 0) in 0 until 86_400_000L || busy.get())) return
        try {
            exclusive {
                val settings = ScheduleKey.load(schedule)
                val previous = if (settings.incremental) prefs.getString(settings.snapshotKey(), null) else null
                val running = { active() && prefs.getString("schedule", null) == schedule }
                var outcome = ""
                if (settings.incremental && settings.repair) {
                    if (previous != null) {
                        if (manual || !app.preferences().getBoolean("autoVerify", false))
                            app.library.verify(app.library.entries.value, { !running() })
                        if (!running()) return@exclusive
                        if (app.library.entries.value.any { it.health == "Missing" || it.health == "Changed" })
                            outcome = app.restoreBackup(null, settings, running, {}, previous, repair = true)
                    }
                }
                val entries = app.library.entries.value
                val state = if (settings.includeState) backupState(app) else null
                if (entries.isEmpty() && state == null && (!settings.incremental || previous == null)) {
                    if (running()) DailyTask.BACKUP.success(app, "No files to back up.")
                    return@exclusive
                }
                val digest = MessageDigest.getInstance("SHA-256")
                entries.forEach { digest.update(it.json().toString().toByteArray()) }
                state?.let { digest.update(it.toString().toByteArray()) }
                val signature = digest.hexDigest()
                val unchanged = if (settings.incremental) prefs.dailySnapshotUnchanged(signature,previous)
                    else signature == prefs.getString("signature", null)
                val available = !settings.incremental || (previous != null &&
                    (!unchanged || IncrementalBackup(settings.folder(app),settings.password,running,{}).available(previous)))
                if (!running()) return@exclusive
                val snapshot = if (unchanged && available) {
                    if (outcome.isEmpty()) outcome = "No library changes."
                    previous
                } else {
                    val name = app.saveBackup(settings, entries, state, true, running) {}
                    if (!running()) return@exclusive
                    // A verification failure should retry the media instead of creating another index.
                    prefs.commitChecked {
                        putString("signature", signature)
                        if (settings.incremental) putString(SCHEDULED_SNAPSHOT,name)
                        if (settings.remote && !settings.incremental) putString("lastRemote", name)
                    }
                    outcome = (outcome + " Saved $name").trim()
                    name
                }
                if (settings.incremental && settings.verifyMedia && running()) {
                    val vault = IncrementalBackup(settings.folder(app),settings.password,running,{})
                    outcome += " " + prefs.checkBackupMedia(vault,checkNotNull(snapshot),running)
                }
                if (running()) DailyTask.BACKUP.success(app,outcome)
            }
        } catch (error: Exception) {
            if (active() && prefs.getString("schedule", null) == schedule)
                DailyTask.BACKUP.failure(app,error)
        }
    }
}

internal fun Exception.backupMessage() = when (this) {
    is BackupIssue -> message.orEmpty()
    is FileNotFoundException, is SecurityException -> "Check that the files are available and Cove still has folder access."
    else -> "Couldn’t finish. Check the folder, free space, archive and passphrase."
}
