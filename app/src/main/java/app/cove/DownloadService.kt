package app.cove

import android.app.*
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.annotation.Keep
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/** Called from the Python bridge on the single download worker. */
@Keep
class TransferListener(
    private val app: CoveApp, private val item: Transfer, private val folder: File,
    private val running: () -> Boolean
) {
    private val resolver get() = app.contentResolver
    private val tree by lazy {
        item.options.destination.takeIf { it.isNotEmpty() }?.let(Uri::parse)
    }
    private var details = JSONObject()
    private val storage by lazy { TransferStorage(app, folder, item.options.destination) }
    private var measured: List<LibraryEntry>? = null
    private var measuredBytes = 0L

    fun cancelled() = !running() || when (app.downloads.find(item.id)?.phase) {
        Phase.RUNNING, Phase.FINISHING -> false
        else -> true
    }
    fun metadata(encoded: String) { details = JSONObject(encoded) }
    fun discardRequested() = app.downloads.find(item.id)?.phase == Phase.STOPPING
    fun stopRequested() = app.downloads.find(item.id)?.phase == Phase.FINISHING
    fun progress(done: Long, total: Long) = app.downloads.progress(item.id, done, total)
    fun shouldSkip(key: String) = app.downloads.skip(item.id, key)
    fun storageIssue(incoming: Long, published: Long, mergeExtra: Long): String {
        val cap = app.getSharedPreferences("options", Context.MODE_PRIVATE).getLong("libraryLimit", 0)
        val entries = app.library.entries.value
        if (cap > 0 && measured !== entries) {
            measuredBytes = entries.storageBytes()
            measured = entries
        }
        val issue = if (cap > 0 && measuredBytes + published > cap)
            "Cove library size limit reached. Adjust it in Library."
        else storage.issue(incoming, published, mergeExtra)
        if (issue.isNotEmpty()) storageAlert(app, issue)
        return issue
    }

    fun save(paths: String, key: String) {
        val list = JSONArray(paths)
        val files = (0 until list.length()).map { index ->
            File(list.getString(index)).canonicalFile.also {
                require(it.parentFile == folder.canonicalFile && it.isFile)
            }
        }
        check(files.isNotEmpty())
        val staged = mutableListOf<SavedFile>()
        val records = mutableListOf<LibraryEntry>()
        val manifests = mutableListOf<SavedFile>()
        val options = item.options
        val meta = details.put("engine", details.optString("engine").ifBlank { options.backend.title })
        val base = files.first().nameWithoutExtension
        val sub = options.folderPattern.split('/').filter(String::isNotBlank).take(4)
            .map { item.expand(it, base, meta) }
        val archive = if (options.archiveMode) listOf(
            base.cleanPart(54) + "-" + java.util.UUID.randomUUID().toString().take(10)) else emptyList()
        val parent = item.folders + sub + archive
        val checks = StringBuilder()
        val outputs = JSONArray()
        try {
            files.forEachIndexed { i, file ->
                val (sha, length) = file.inputStream().use { fingerprint(it, ::cancelled) }
                val existing = if (options.deduplicate && !options.archiveMode && !options.isRecording)
                    app.library.duplicate(sha, options.destination, ::cancelled) else null
                val desc = JSONObject(meta.toString())
                val type = mime(file)
                analyze(file, type, desc)
                val child = when {
                    !options.archiveMode -> ""
                    i == 0 -> "media"
                    type.startsWith("image/") -> "thumbnails"
                    else -> "subtitles"
                }
                val name = if (options.pattern.isNotBlank() && i == 0)
                    item.expand(options.pattern, base, desc) + "." + file.extension.cleanPart(12)
                    else file.nameWithoutExtension.cleanPart(135) + "." + file.extension.cleanPart(12)
                val saved = if (existing != null) SavedFile(existing.uri, existing.name, existing.type)
                    else publish(file, name, type, if (child.isEmpty()) parent else parent + child).also(staged::add)
                val record = LibraryEntry.from(saved, item).copy(sha256 = sha, size = length,
                    metadata = desc.toString(), health = "Saved")
                records.add(record)
                if (options.archiveMode) {
                    checks.append(sha).append("  ").append(child).append('/').append(saved.name).append('\n')
                    outputs.put(record.json().put("path", "$child/${saved.name}"))
                }
            }
            if (options.archiveMode) {
                fun write(name: String, content: String, mime: String) {
                    val temp = File.createTempFile("cove-", ".txt", folder)
                    try {
                        temp.writeText(content)
                        val saved = publish(temp, name, mime, parent)
                        manifests.add(saved)
                        if (name != "SHA256SUMS") checks.append(temp.inputStream().use { fingerprint(it).first })
                            .append("  ").append(saved.name).append('\n')
                    } finally { temp.delete() }
                }
                write("metadata.json", JSONObject().put("files", outputs).toString(2), "application/json")
                write("source.json", JSONObject().put("url", safeSource(item.url)).put("captured",
                    java.time.Instant.ofEpochMilli(item.created).toString()).toString(2), "application/json")
                write("description.txt", meta.optString("description").ifBlank { meta.optString("title", base) }, "text/plain")
                write("SHA256SUMS", checks.toString(), "application/octet-stream")
            }
            check(!cancelled())
            app.downloads.saved(item.id, records.map { SavedFile(it.uri, it.name, it.type) }, key, records)
        } catch (e: Exception) {
            (staged + manifests).forEach { runCatching { delete(it.uri.toUri()) } }
            throw e
        }
    }

    private fun mime(file: File): String = when (file.extension.lowercase()) {
        "cbz" -> "application/vnd.comicbook+zip"
        "mka" -> "audio/x-matroska"
        "mkv" -> "video/x-matroska"
        "ts" -> "video/mp2t"
        "mhtml", "mht" -> "multipart/related"
        "vtt" -> "text/vtt"
        "srt" -> "application/x-subrip"
        else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase())
            ?: "application/octet-stream"
    }

    private fun publish(file: File, displayName: String, mime: String, folders: List<String>): SavedFile {
        check(!cancelled())
        val dir = tree?.let { documentDirectory(it, folders) }
        val uri = checkNotNull(if (dir != null) {
            DocumentsContract.createDocument(resolver, dir, mime, displayName)
        } else {
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, "Download/Cove/" + folders.joinToString("/") + if (folders.isEmpty()) "" else "/")
                put(MediaStore.Downloads.IS_PENDING, 1)
            })
        })
        try {
            checkNotNull(resolver.openOutputStream(uri, "w")).use { output ->
                file.inputStream().use { input ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        check(!cancelled())
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
            }
            if (dir == null) {
                val values = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                check(resolver.update(uri, values, null, null) == 1)
            }
            val name = resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: displayName
            return SavedFile(uri.toString(), name, mime)
        } catch (e: Exception) {
            runCatching { delete(uri) }
            throw e
        }
    }

    private fun delete(uri: Uri) {
        if (tree != null) DocumentsContract.deleteDocument(resolver, uri)
        else resolver.delete(uri, null, null)
    }

    private fun documentDirectory(tree: Uri, folders: List<String>): Uri {
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
        return folders.fold(root) { parent, name -> documentDirectory(tree, parent, name) }
    }

    private fun documentDirectory(tree: Uri, parent: Uri, name: String): Uri {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        resolver.query(children, columns, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                if (cursor.getString(1) == name && cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                    return DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0))
                }
            }
        }
        return checkNotNull(DocumentsContract.createDocument(resolver, parent,
            DocumentsContract.Document.MIME_TYPE_DIR, name))
    }
}

class TransferRunner(private val app: CoveApp) {
    private val lock = Mutex()

    suspend fun drain(unmetered: Boolean, schedule: Int = 0, current: (Long?) -> Unit = {}) {
        val job = currentCoroutineContext().job
        while (job.isActive) {
            val processed = lock.withLock {
                val item = app.downloads.next(unmetered, schedule) ?: return@withLock false
                current(item.id)
                try {
                    val error = withContext(Dispatchers.IO) { perform(item) { job.isActive } }
                    val phase = when {
                        app.downloads.find(item.id)?.phase == Phase.STOPPING -> Phase.CANCELLED
                        error.isNotBlank() -> Phase.FAILED
                        else -> Phase.COMPLETE
                    }
                    app.downloads.transition(item.id, phase, if (phase == Phase.FAILED) error else "")
                    if (phase == Phase.COMPLETE) app.downloads.partialDirectory(item.id).deleteRecursively()
                    if (phase == Phase.FAILED && schedule == 0) Maintenance.retryLater(app, item.id)
                } catch (e: CancellationException) {
                    when {
                        app.downloads.find(item.id)?.phase == Phase.STOPPING ->
                            app.downloads.transition(item.id, Phase.CANCELLED)
                        item.options.isRecording -> app.downloads.transition(item.id, Phase.FAILED,
                            "Recording interrupted. Retry to recover saved media.")
                        unmetered -> app.downloads.transition(item.id, Phase.QUEUED)
                        else -> app.downloads.transition(item.id, Phase.FAILED, "Interrupted. Retry to continue.")
                    }
                    throw e
                } finally {
                    current(null)
                }
                true
            }
            if (!processed) return
        }
    }

    private fun perform(item: Transfer, running: () -> Boolean): String {
        if (item.options.retired) return "This download engine is no longer available."
        val limit = app.downloads.remainingLimit(item)
        if (limit < 0) return ""
        val folder = File(app.cacheDir, "transfer")
        return try {
            folder.deleteRecursively()
            check(folder.mkdirs())
            app.engine.download(folder, app.downloads.partialDirectory(item.id), item, limit,
                TransferListener(app, item, folder, running))
        } catch (e: Exception) {
            if (e.message?.contains("Bundled engine restored") == true)
                "The module failed to load. Bundled engine restored. Retry the download."
            else "Download stopped. Check your connection, save folder and download engine."
        } finally {
            folder.deleteRecursively()
        }
    }
}

class DownloadService : Service() {
    private val app get() = application as CoveApp
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var worker: Job? = null
    private var current: Long? = null
    private val manager by lazy { getSystemService(NotificationManager::class.java) }

    override fun onBind(intent: Intent?) = null

    private fun notification(item: Transfer?): Notification {
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle(item?.host ?: "Cove")
            .setContentText(item?.let { "${it.status} · ${it.fileCount}" } ?: "Preparing download…")
            .setSmallIcon(R.drawable.ic_download)
            .setProgress(100, ((item?.fraction ?: 0f) * 100).toInt(), item?.fraction == null)
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
        if (item?.phase == Phase.RUNNING && item.options.isRecording) {
            val finish = PendingIntent.getService(this, 0, Intent(this, DownloadService::class.java)
                .setAction(FINISH_RECORDING).setData(Uri.fromParts("cove-recording", item.id.toString(), null)),
                PendingIntent.FLAG_IMMUTABLE)
            builder.addAction(R.drawable.ic_download, "Finish and save", finish)
        }
        return builder.build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == FINISH_RECORDING) {
            intent.data?.schemeSpecificPart?.toLongOrNull()?.let(app.downloads::finishRecording)
            if (worker?.isActive != true) stopSelf(startId)
            return START_NOT_STICKY
        }
        if (worker?.isActive == true) return START_NOT_STICKY
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, notification(null), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        worker = scope.launch {
            val notifier = launch {
                while (isActive) {
                    if (manager.areNotificationsEnabled()) {
                        manager.notify(1, notification(current?.let(app.downloads::find)))
                    }
                    delay(1000)
                }
            }
            try {
                app.runner.drain(unmetered = false) { current = it }
            } finally {
                notifier.cancel()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        app.downloads.items.value.filter { it.phase.active && !it.options.unmetered }.forEach {
            app.downloads.transition(it.id, Phase.FAILED, "Android’s background time limit was reached.")
        }
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val FINISH_RECORDING = "app.cove.finishRecording"

        fun enqueue(context: Context, urls: List<String>, options: Options) {
            if (urls.isEmpty() || options.retired) return
            val store = (context.applicationContext as CoveApp).downloads
            start(context, store, store.addBatch(urls, options))
        }

        fun retry(context: Context, ids: Set<Long>? = null) {
            val store = (context.applicationContext as CoveApp).downloads
            start(context, store, store.retry(ids, manual = true))
        }

        private fun start(context: Context, store: Downloads, items: List<Transfer>) {
            items.groupBy { it.options.unmetered }.forEach { (unmetered, group) ->
                try {
                    if (unmetered) UnmeteredDownloads.schedule(context)
                    else context.startForegroundService(Intent(context, DownloadService::class.java))
                } catch (_: Exception) {
                    group.forEach {
                        store.transition(it.id, Phase.FAILED, "Android couldn’t start this download. Try again.")
                    }
                }
            }
        }
    }
}

class UnmeteredDownloads : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var worker: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        worker = scope.launch {
            (application as CoveApp).runner.drain(unmetered = true)
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        worker?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val JOB_ID = 72

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (scheduler.getPendingJob(JOB_ID) != null) return
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, UnmeteredDownloads::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setPersisted(true)
                .build()
            check(scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS)
        }
    }
}
