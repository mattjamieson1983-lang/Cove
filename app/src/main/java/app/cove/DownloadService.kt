package app.cove

import android.app.*
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.annotation.Keep
import androidx.core.app.NotificationCompat
import java.io.File
import kotlinx.coroutines.*

/** Called by the Python output adapter on the single download worker. */
@Keep
class TransferListener(
    private val app: CoveApp, private val item: Transfer, private val folder: File
) {
    fun cancelled() = app.downloads.find(item.id)?.phase != Phase.RUNNING

    fun progress(done: Long, total: Long) = app.downloads.progress(item.id, done, total)

    fun save(path: String) {
        val file = File(path).canonicalFile
        require(file.parentFile == folder.canonicalFile && file.isFile && !cancelled())
        val resolver = app.contentResolver
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase())
            ?: "application/octet-stream"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, item.directory)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { output ->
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
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            check(resolver.update(uri, values, null, null) == 1)
            val name = resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: file.name
            app.downloads.saved(item.id, SavedFile(uri.toString(), name, mime))
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }
}

class DownloadService : Service() {
    private val app get() = application as CoveApp
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var worker: Job? = null
    private val manager by lazy { getSystemService(NotificationManager::class.java) }

    override fun onBind(intent: Intent?) = null

    private fun notification(item: Transfer?): Notification {
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle(item?.host ?: "Cove")
            .setContentText(item?.let { "${it.phase.title} · ${it.fileCount}" } ?: "Preparing download…")
            .setSmallIcon(R.drawable.ic_download)
            .setProgress(100, ((item?.fraction ?: 0f) * 100).toInt(), item?.fraction == null)
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (worker?.isActive == true) return START_NOT_STICKY
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, notification(null), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        worker = scope.launch {
            while (true) {
                val item = app.downloads.items.value.lastOrNull { it.phase == Phase.QUEUED } ?: break
                app.downloads.transition(item.id, Phase.RUNNING)
                val notifier = launch {
                    while (isActive) {
                        if (manager.areNotificationsEnabled()) manager.notify(1, notification(app.downloads.find(item.id)))
                        delay(1000)
                    }
                }
                try {
                    val error = withContext(Dispatchers.IO) { perform(item) }
                    val phase = when {
                        app.downloads.find(item.id)?.phase == Phase.STOPPING -> Phase.CANCELLED
                        error.isNotBlank() -> Phase.FAILED
                        else -> Phase.COMPLETE
                    }
                    app.downloads.transition(item.id, phase, if (phase == Phase.FAILED) error else "")
                } finally {
                    notifier.cancel()
                }
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun perform(item: Transfer): String {
        val folder = File(cacheDir, "transfer")
        return try {
            folder.deleteRecursively()
            check(folder.mkdirs())
            app.engine.download(folder, item, TransferListener(app, item, folder))
        } catch (e: Exception) {
            if (e.message?.contains("Bundled engine restored") == true)
                "The module failed to load. Bundled engine restored. Retry the download."
            else "Download stopped. Check your connection, storage and gallery-dl version."
        } finally {
            folder.deleteRecursively()
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        app.downloads.items.value.filter { it.phase.active }.forEach {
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
        fun enqueue(context: Context, url: String, options: Options) {
            val store = (context.applicationContext as CoveApp).downloads
            val item = store.add(url, options)
            try {
                context.startForegroundService(Intent(context, DownloadService::class.java))
            } catch (e: Exception) {
                store.transition(item.id, Phase.FAILED, "Android couldn’t start this download. Try again.")
            }
        }
    }
}
