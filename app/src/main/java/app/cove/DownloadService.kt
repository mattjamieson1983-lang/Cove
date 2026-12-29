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
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray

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
    private val documentDir by lazy { tree?.let(::documentDirectory) }
    private val storage by lazy { TransferStorage(app, folder, item.options.destination) }

    fun cancelled() = !running() || when (app.downloads.find(item.id)?.phase) {
        Phase.RUNNING, Phase.FINISHING -> false
        else -> true
    }
    fun stopRequested() = app.downloads.find(item.id)?.phase == Phase.FINISHING
    fun progress(done: Long, total: Long) = app.downloads.progress(item.id, done, total)
    fun shouldSkip(key: String) = app.downloads.skip(item.id, key)
    fun storageIssue(incoming: Long, published: Long, mergeExtra: Long) =
        storage.issue(incoming, published, mergeExtra)

    fun save(paths: String, key: String) {
        val list = JSONArray(paths)
        val files = (0 until list.length()).map { index ->
            File(list.getString(index)).canonicalFile.also {
                require(it.parentFile == folder.canonicalFile && it.isFile)
            }
        }
        check(files.isNotEmpty())
        val staged = mutableListOf<SavedFile>()
        try {
            files.forEach { staged.add(publish(it)) }
            check(!cancelled())
            app.downloads.saved(item.id, staged, key)
        } catch (e: Exception) {
            staged.forEach { runCatching { delete(Uri.parse(it.uri)) } }
            throw e
        }
    }

    private fun publish(file: File): SavedFile {
        check(!cancelled())
        val mime = when (file.extension.lowercase()) {
            "cbz" -> "application/vnd.comicbook+zip"
            "mka" -> "audio/x-matroska"
            "vtt" -> "text/vtt"
            "srt" -> "application/x-subrip"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase())
                ?: "application/octet-stream"
        }
        val dir = documentDir
        val uri = checkNotNull(if (dir != null) {
            DocumentsContract.createDocument(resolver, dir, mime, file.name)
        } else {
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, file.name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, item.directory)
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
                ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: file.name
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

    private fun documentDirectory(tree: Uri): Uri {
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
        return item.folders.fold(root) { parent, name -> documentDirectory(tree, parent, name) }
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

    suspend fun drain(unmetered: Boolean, current: (Long?) -> Unit = {}) {
        val job = currentCoroutineContext().job
        while (job.isActive) {
            val processed = lock.withLock {
                val item = app.downloads.next(unmetered) ?: return@withLock false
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
                } catch (e: CancellationException) {
                    when {
                        app.downloads.find(item.id)?.phase == Phase.STOPPING ->
                            app.downloads.transition(item.id, Phase.CANCELLED)
                        unmetered && !item.options.isRecording -> app.downloads.transition(item.id, Phase.QUEUED)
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
            if (urls.isEmpty()) return
            val store = (context.applicationContext as CoveApp).downloads
            start(context, store, store.addBatch(urls, options))
        }

        fun retry(context: Context, ids: Set<Long>? = null) {
            val store = (context.applicationContext as CoveApp).downloads
            start(context, store, store.retry(ids))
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
