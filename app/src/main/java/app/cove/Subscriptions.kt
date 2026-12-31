package app.cove

import android.app.*
import android.app.job.*
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.util.Xml
import androidx.core.app.NotificationCompat
import java.net.URL
import java.time.ZonedDateTime
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser

internal enum class SourceKind(val title: String) { PAGE("Gallery or playlist"), FEED("RSS or Atom"), LIVE("Recording") }

internal data class Watch(
    val id: Int, val url: String, val kind: SourceKind, val options: Options,
    val hours: Int, val charging: Boolean, val night: Boolean, val auto: Boolean,
    val due: Long, val enabled: Boolean = true, val report: String = "",
    val seen: Map<String, String> = emptyMap(), val attempt: Int = 0, val checked: Long = 0,
    val hosts: String = ""
) {
    fun json() = JSONObject().put("id", id).put("url", url).put("kind", kind.name)
        .put("options", options.json()).put("hours", hours).put("charging", charging)
        .put("night", night).put("auto", auto).put("due", due).put("enabled", enabled)
        .put("report", report).put("seen", JSONObject(seen)).put("attempt", attempt)
        .put("checked", checked).put("hosts", hosts)
    companion object {
        fun read(json: JSONObject): Watch {
            val seen = json.optJSONObject("seen") ?: JSONObject()
            return Watch(json.getInt("id"), checkNotNull(extractLink(json.getString("url"))),
                SourceKind.valueOf(json.getString("kind")), Options.read(json.getJSONObject("options").toString()),
                json.getInt("hours").coerceIn(0, 720), json.optBoolean("charging"),
                json.optBoolean("night"), json.optBoolean("auto"), json.optLong("due"),
                json.optBoolean("enabled"), json.optString("report").take(500),
                seen.keys().asSequence().take(200).associateWith { seen.optString(it).take(250) },
                json.optInt("attempt"), json.optLong("checked"), json.optString("hosts").take(500))
        }
    }
}

internal fun parseFeed(data: ByteArray, allowed: Set<String>): Map<String, String> {
    require(data.size <= 2_000_000)
    val text = data.decodeToString()
    require(!text.contains("<!DOCTYPE", true))
    val xml = Xml.newPullParser()
    xml.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
    xml.setInput(text.reader())
    val found = linkedMapOf<String, String>()
    var item = false
    var link = ""
    var enclosure = ""
    var stamp = ""
    var title = ""
    var field = ""
    var feed = false
    while (xml.next() != XmlPullParser.END_DOCUMENT && found.size < BATCH_LIMIT) {
        when (xml.eventType) {
            XmlPullParser.START_TAG -> {
                field = xml.name.substringAfter(':').lowercase()
                if (field in listOf("rss","feed","rdf")) feed = true
                if (field in listOf("entry","item")) {
                    item = true; link = ""; enclosure = ""; stamp = ""; title = ""
                } else if (item) {
                    val attr = { name: String -> xml.getAttributeValue(null, name).orEmpty() }
                    if (field == "enclosure" || field == "content" && attr("url").isNotEmpty()) enclosure = attr("url")
                    if (field == "link") when (attr("rel")) {
                        "enclosure" -> enclosure = attr("href")
                        "alternate", "" -> link = attr("href")
                    }
                }
            }
            XmlPullParser.TEXT -> if (item) when (field) {
                "title" -> title += xml.text.take(250)
                "updated", "pubdate" -> stamp = xml.text.take(80)
                "link" -> if (link.isBlank()) link = xml.text.trim()
            }
            XmlPullParser.END_TAG -> {
                if (xml.name in listOf("item","entry")) {
                    val url = extractLink(enclosure.ifBlank { link })
                    if (url != null && url.startsWith("https://") && Uri.parse(url).host?.lowercase() in allowed)
                        found[url] = "$stamp $title".take(250)
                    item = false
                }
                field = ""
            }
        }
    }
    require(feed)
    return found
}

private fun readFeed(watch: Watch): Map<String, String> {
    val link = URL(watch.url)
    val conn = link.openConnection() as HttpsURLConnection
    try {
        conn.connectTimeout = 15000; conn.readTimeout = 20000
        conn.instanceFollowRedirects = false
        require(conn.responseCode == 200 && conn.contentLengthLong <= 2_000_000)
        val bytes = conn.inputStream.use { input ->
            val buffer = ByteArray(2_000_001)
            var count = 0
            while (count < buffer.size) {
                val n = input.read(buffer, count, buffer.size - count)
                if (n < 0) break
                count += n
            }
            buffer.copyOf(count)
        }
        val allowed = watch.hosts.lowercase().split(',').map { it.trim() }.toSet() + link.host.lowercase()
        return parseFeed(bytes, allowed)
    } finally { conn.disconnect() }
}

internal fun windowTime(due: Long, night: Boolean): Long {
    if (!night) return due
    val date = java.time.Instant.ofEpochMilli(due).atZone(java.time.ZoneId.systemDefault())
    return if (date.hour < 6) due else date.plusDays(1).toLocalDate().atStartOfDay(date.zone).toInstant().toEpochMilli()
}

internal fun Context.preferences() = getSharedPreferences("options", Context.MODE_PRIVATE)
internal fun Context.retryCount() = preferences().getInt("retryCount", 2).coerceIn(0,5)
private const val HOUSEKEEPING = 83
private const val RETRIES = 84

class Subscriptions(private val app: CoveApp) {
    private val prefs = app.getSharedPreferences("subscriptions", Context.MODE_PRIVATE)
    private val jobs get() = app.getSystemService(JobScheduler::class.java)
    private val mutable = MutableStateFlow(load())
    internal val watches = mutable.asStateFlow()
    private fun load(): List<Watch> {
        val array = JSONArray(prefs.getString("list","[]"))
        return (0 until array.length()).mapNotNull { runCatching { Watch.read(array.getJSONObject(it)) }.getOrNull() }
    }
    internal fun optionsFor(url: String): Options? = prefs.getString("rule:" + Uri.parse(url).host?.lowercase(), null)?.let(Options::read)
    internal fun setRule(url: String, options: Options?) {
        prefs.edit().putString("rule:" + Uri.parse(url).host?.lowercase(), options?.json()?.toString()).apply()
    }
    @Synchronized private fun save(items: List<Watch>) {
        prefs.edit().putString("list", JSONArray(items.map { it.json() }).toString()).apply()
        mutable.value = items
    }
    @Synchronized internal fun add(watch: Watch): Watch {
        require(watches.value.size < 60)
        val next = prefs.getInt("next", 1000) + 1
        prefs.edit().putInt("next", next).apply()
        val stored = watch.copy(id = next, options = watch.options.copy(scheduled = next))
        save(listOf(stored) + watches.value)
        schedule(stored)
        return stored
    }
    @Synchronized internal fun change(watch: Watch, remove: Boolean = false) {
        if (watches.value.none { it.id == watch.id }) return
        jobs.cancel(watch.id)
        if (!watch.enabled || remove) app.downloads.items.value.filter {
            it.phase.active && it.options.scheduled == watch.id
        }.forEach { app.downloads.cancel(it.id) }
        save(watches.value.mapNotNull { if (it.id != watch.id) it else if (remove) null else watch })
        if (!remove) schedule(watch)
    }
    internal fun schedule(w: Watch) {
        if (!w.enabled) return
        val now = System.currentTimeMillis()
        val job = JobInfo.Builder(w.id, ComponentName(app, Maintenance::class.java))
            .setMinimumLatency((windowTime(maxOf(now, w.due), w.night) - now).coerceAtLeast(0))
            .setRequiredNetworkType(if (w.options.unmetered) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
            .setRequiresCharging(w.charging).setPersisted(true).build()
        check(jobs.schedule(job) == JobScheduler.RESULT_SUCCESS)
    }

    internal suspend fun process(id: Int): Watch? {
        val w = watches.value.firstOrNull { it.id == id && it.enabled } ?: return null
        if (w.night && ZonedDateTime.now().hour >= 6) return w
        var seen = w.seen
        var failed = false
        val report = try {
            var limited = false
            val snapshot = when (w.kind) {
                SourceKind.FEED -> readFeed(w).also { require(it.isNotEmpty()) }
                SourceKind.LIVE -> emptyMap()
                else -> {
                    val p = app.engine.preview(w.url, w.options)
                    require(p.error.isEmpty())
                    limited = p.limited
                    if (p.entries.isEmpty()) mapOf(w.url to p.title)
                    else p.entries.associate { it.key to it.title }
                }
            }
            val added = snapshot.keys - w.seen.keys
            val changed = snapshot.keys.filter { it in w.seen && w.seen[it] != snapshot[it] }
            val missing = w.seen.keys - snapshot.keys
            var count = 0
            if (w.auto || w.kind == SourceKind.LIVE) {
                val store = app.downloads
                val queued = store.items.value.filter { it.phase == Phase.QUEUED && it.options.scheduled == id }
                val tasks = if (queued.isNotEmpty()) queued else when (w.kind) {
                    SourceKind.FEED -> (added + changed).map { uri ->
                        store.add(uri, w.options.copy(skipExisting = uri !in changed))
                    }
                    else -> listOf(store.add(w.url, w.options))
                }
                app.runner.drain(w.options.unmetered, w.id)
                val results = tasks.mapNotNull { store.find(it.id) }
                failed = results.size != tasks.size || results.any { it.phase != Phase.COMPLETE }
                count = results.sumOf { it.count }
            }
            if (!failed) seen = snapshot
            when {
                failed -> "Transfer failed. Check Downloads."
                w.kind == SourceKind.LIVE -> "$count recording files saved"
                else -> buildString {
                    append("${added.size} new · ${changed.size} changed · ${missing.size} no longer listed")
                    if (w.auto) append(" · $count saved")
                    if (limited) append(" · Comparing first 100")
                    if (missing.isNotEmpty()) append("\nMissing from list: " + missing.take(3).joinToString { w.seen[it].orEmpty().take(50) })
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true; "Source unavailable. Check the link, feed hosts and connection." }
        currentCoroutineContext().ensureActive()
        val now = System.currentTimeMillis()
        val retry = failed && w.kind != SourceKind.LIVE && w.attempt < app.retryCount()
        val next = w.copy(report = report, checked = now, seen = seen,
            attempt = if (retry) w.attempt + 1 else 0, enabled = retry || w.hours != 0,
            due = now + if (retry) (60000L shl w.attempt) else w.hours * 3600000L)
        synchronized(this) {
            if (watches.value.none { it == w }) return null
            save(watches.value.map { if (it.id == id) next else it })
        }
        return next
    }
}

internal fun storageAlert(context: Context, message: String) {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    if (!manager.areNotificationsEnabled()) return
    manager.createNotificationChannel(NotificationChannel("storage", "Storage", NotificationManager.IMPORTANCE_DEFAULT))
    val notification = NotificationCompat.Builder(context,"storage").setSmallIcon(R.drawable.ic_download)
        .setContentTitle("Cove storage alert").setContentText(message).setOnlyAlertOnce(true)
        .setContentIntent(PendingIntent.getActivity(context,0,android.content.Intent(context,MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)).setAutoCancel(true).build()
    runCatching { manager.notify(82, notification) }
}

class Maintenance : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val workers = mutableMapOf<Int, Job>()
    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as CoveApp
        val id = params.jobId
        workers[id] = scope.launch {
            var next: Watch? = null
            var retry = false
            try {
                withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext().job
                    when (id) {
                        HOUSEKEEPING -> {
                            if (app.preferences().getBoolean("autoVerify", false))
                                app.library.verify(app.library.entries.value, { !job.isActive })
                            BackupJobs.run(app) { job.isActive }
                        }
                        RETRIES -> {
                            val retryPrefs = app.getSharedPreferences("retry", MODE_PRIVATE)
                            val now = System.currentTimeMillis()
                            val eligible = retryPrefs.all.keys.mapNotNull { it.toLongOrNull() }.filter {
                                val item = app.downloads.find(it)
                                val allowed = item?.phase == Phase.FAILED && item.options.scheduled == 0 &&
                                    !item.options.isRecording && retryPrefs.getInt(it.toString(),0) <= app.retryCount()
                                if (!allowed) retryPrefs.edit().remove(it.toString()).remove("due:$it").apply()
                                allowed && retryPrefs.getLong("due:$it",0L) <= now
                            }.toSet()
                            app.downloads.retry(eligible)
                            app.runner.drain(false)
                            if (eligible.any { app.downloads.find(it)?.options?.unmetered == true })
                                UnmeteredDownloads.schedule(app)
                        }
                        else -> next = app.subscriptions.process(id)
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { retry = true }
            finally {
                if (isActive) {
                    workers.remove(id)
                    jobFinished(params, retry)
                    if (id == RETRIES && !retry) scheduleRetry(app)
                    next?.let { app.subscriptions.schedule(it) }
                }
            }
        }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        workers.remove(params.jobId)?.cancel()
        return true
    }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
    companion object {
        fun schedule(context: Context) {
            val jobs = context.getSystemService(JobScheduler::class.java) ?: return
            if (!context.preferences().getBoolean("autoVerify", false) && !context.backupPreferences.contains("schedule")) {
                jobs.cancel(HOUSEKEEPING)
                return
            }
            if (jobs.getPendingJob(HOUSEKEEPING) == null) jobs.schedule(
                JobInfo.Builder(HOUSEKEEPING,ComponentName(context, Maintenance::class.java))
                    .setPeriodic(24 * 3600000L).setRequiresCharging(true)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).setPersisted(true).build())
        }
        @Synchronized fun retryLater(app: CoveApp, id: Long) {
            if (app.downloads.find(id)?.options?.isRecording != false) return
            val prefs = app.getSharedPreferences("retry", MODE_PRIVATE)
            val count = 1 + prefs.getInt(id.toString(),0)
            if (count > app.retryCount()) {
                prefs.edit().remove(id.toString()).remove("due:$id").apply()
                return
            }
            prefs.edit().putInt(id.toString(), count)
                .putLong("due:$id", System.currentTimeMillis() + (60000L shl (count - 1))).apply()
            val jobs = app.getSystemService(JobScheduler::class.java)
            if (jobs.getPendingJob(RETRIES) == null) scheduleRetry(app)
        }
        @Synchronized private fun scheduleRetry(app: CoveApp) {
            val prefs = app.getSharedPreferences("retry", MODE_PRIVATE)
            val due = prefs.all.keys.mapNotNull { it.toLongOrNull() }.mapNotNull { id ->
                if (app.downloads.find(id)?.phase == Phase.FAILED) prefs.getLong("due:$id",0L)
                else {
                    if (app.downloads.find(id)?.phase?.active != true)
                        prefs.edit().remove(id.toString()).remove("due:$id").apply()
                    null
                }
            }.minOrNull() ?: return
            val jobs = app.getSystemService(JobScheduler::class.java)
            jobs.schedule(JobInfo.Builder(RETRIES,ComponentName(app,Maintenance::class.java))
                .setMinimumLatency((due - System.currentTimeMillis()).coerceAtLeast(1000))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build())
        }
    }
}
