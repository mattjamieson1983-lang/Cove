package app.cove

import android.content.Context
import androidx.annotation.Keep
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File

data class EngineState(
    val version: String = "", val bundled: String = "", val available: String = "",
    val message: String = "", val busy: String = "", val failed: Boolean = false
)

enum class PythonEngine(val project: String) { GALLERY("gallery-dl"), VIDEO("yt-dlp") }

@Keep
class PreviewControl(private val job: Job) {
    fun cancelled() = !job.isActive
}

data class PreviewItem(val key: String, val title: String, val thumbnail: String, val detail: String)
data class PreviewFormat(val choice: StreamChoice, val container: String, val codecs: String, val language: String,
    val size: Long, val estimate: Boolean, val fps: Int)

data class MediaPreview(val kind: String, val title: String, val thumbnail: String, val uploader: String,
    val duration: Long, val size: Long, val languages: List<String>, val entries: List<PreviewItem>,
    val limited: Boolean, val error: String, val formats: List<PreviewFormat> = emptyList()) {
    companion object {
        fun parse(info: JSONObject): MediaPreview {
            val entries = info.optJSONArray("entries")
            val languages = info.optJSONArray("languages")
            val formats = info.optJSONArray("formats")
            return MediaPreview(
                info.optString("kind"), info.optString("title"), info.optString("thumbnail"),
                info.optString("uploader"), info.optLong("duration"), info.optLong("size"),
                List(languages?.length() ?: 0) { languages!!.getString(it) },
                List(entries?.length() ?: 0) {
                    val entry = entries!!.getJSONObject(it)
                    PreviewItem(entry.getString("key"), entry.getString("title"),
                        entry.optString("thumbnail"), entry.optString("detail"))
                }, info.optBoolean("limited"), info.optString("error"),
                List(formats?.length() ?: 0) {
                    val format = formats!!.getJSONObject(it)
                    PreviewFormat(StreamChoice.read(format), format.optString("container"),
                        format.optString("codecs"), format.optString("language"), format.optLong("size"),
                        format.optBoolean("estimate"), format.optInt("fps"))
                }
            )
        }

        fun failed() = parse(JSONObject().put("error", "Couldn’t preview this link. Try again after the current download."))
    }
}

class Engine(private val context: Context) {
    private val nativeLibraries = File(context.applicationInfo.nativeLibraryDir)
    private val ffmpeg = File(nativeLibraries, "libffmpeg.so")
    private val ffprobe = File(nativeLibraries, "libffprobe.so")
    private val aria2 = File(nativeLibraries, "libaria2c.so")
    val hasFfmpeg get() = ffmpeg.canExecute() && ffprobe.canExecute()
    val hasAria2 get() = aria2.canExecute() && File(nativeLibraries, "libcove_aria2_deps.so").isFile
    private fun directory(engine: PythonEngine) = File(context.noBackupFilesDir, engine.project).absolutePath
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val python by lazy {
        if (!Python.isStarted()) Python.start(AndroidPlatform(context))
        Python.getInstance()
    }
    private val states = PythonEngine.entries.associateWith { MutableStateFlow(EngineState()) }
    private val views = states.mapValues { it.value.asStateFlow() }
    fun status(engine: PythonEngine) = views.getValue(engine)

    @Synchronized fun manage(engine: PythonEngine, action: String) {
        val state = states.getValue(engine)
        val old = state.value
        if (old.busy.isNotEmpty()) return
        val label = when (action) {
            "check" -> "Checking PyPI…"
            "install" -> "Verifying update…"
            "reset" -> "Restoring…"
            else -> "Loading…"
        }
        state.value = old.copy(busy = label, message = "", failed = false)
        scope.launch {
            state.value = try {
                val result = python.getModule("engine")
                    .callAttr("manage", directory(engine), action, old.available, engine.project)
                val data = JSONObject(result.toString())
                EngineState(data.getString("version"), data.getString("bundled"),
                    data.optString("available"), data.optString("note"))
            } catch (e: Exception) {
                val message = e.message.orEmpty().substringBefore('\n')
                val info = when {
                    message.startsWith("ValueError:") -> message.substringAfter(": ")
                    action == "check" -> "Couldn’t reach PyPI. Check your connection and try again."
                    action == "install" -> "Couldn’t install this release. Your current engine is unchanged."
                    else -> "Couldn’t load " + engine.project + ". Try restoring the bundled version."
                }
                old.copy(message = info, failed = true)
            }
        }
    }

    fun download(folder: File, partials: File, item: Transfer, limit: Int, listener: TransferListener): String =
        python.getModule("downloader").callAttr("download", directory(PythonEngine.GALLERY), folder.absolutePath,
            item.url, item.options.media.name, limit, listener,
            item.options.backend.name, if (hasFfmpeg) ffmpeg.absolutePath else "",
            item.options.json().toString(), partials.absolutePath,
            if (item.options.aria2 && hasAria2) aria2.absolutePath else "",
            File(context.noBackupFilesDir, "aria2").absolutePath).toString()

    suspend fun preview(url: String, options: Options): MediaPreview = withContext(Dispatchers.IO) {
        val control = PreviewControl(currentCoroutineContext().job)
        val ffmpegPath = if (hasFfmpeg) ffmpeg.absolutePath else ""
        try {
            val response = python.getModule("preview").callAttr("inspect", directory(PythonEngine.GALLERY),
                url, options.backend.name, options.media.name, control, ffmpegPath, options.json().toString())
            MediaPreview.parse(JSONObject(response.toString()))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            MediaPreview.failed()
        }
    }
}
