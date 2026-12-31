package app.cove

import android.content.Context
import androidx.annotation.Keep
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File

data class EngineState(
    val version: String = "", val bundled: String = "", val available: String = "",
    val message: String = "", val busy: String = "", val failed: Boolean = false
)

enum class PythonEngine(val project: String) {
    GALLERY("gallery-dl"), VIDEO("yt-dlp"), STREAMLINK("streamlink")
}

@Keep
class PreviewControl(private val job: Job) {
    fun cancelled() = !job.isActive
}

data class PreviewItem(val key: String, val title: String, val thumbnail: String, val detail: String,
    val revision: String = "")
data class PreviewFormat(val choice: StreamChoice, val container: String, val codecs: String, val language: String,
    val size: Long, val estimate: Boolean, val fps: Int)

data class MediaPreview(val kind: String, val title: String, val thumbnail: String, val uploader: String,
    val duration: Long, val size: Long, val languages: List<String>, val entries: List<PreviewItem>,
    val limited: Boolean, val error: String, val formats: List<PreviewFormat> = emptyList(), val live: Boolean = false,
    val revision: String = "") {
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
                        entry.optString("thumbnail"), entry.optString("detail"), entry.optString("revision"))
                }, info.optBoolean("limited"), info.optString("error"),
                List(formats?.length() ?: 0) {
                    val format = formats!!.getJSONObject(it)
                    PreviewFormat(StreamChoice.read(format), format.optString("container"),
                        format.optString("codecs"), format.optString("language"), format.optLong("size"),
                        format.optBoolean("estimate"), format.optInt("fps"))
                }, info.optBoolean("live"), info.optString("revision")
            )
        }

        fun failed(message: String = "Couldn’t preview this link. Try again after the current download.") =
            parse(JSONObject().put("error", message))
    }
}

class Engine(private val context: Context) {
    private val nativeLibraries = context.applicationInfo.nativeLibraryDir?.let(::File)
    private val ffmpeg = nativeLibraries?.resolve("libffmpeg.so")
    private val ffprobe = nativeLibraries?.resolve("libffprobe.so")
    private val aria2 = nativeLibraries?.resolve("libaria2c.so")
    private val aria2Dependencies = nativeLibraries?.resolve("libcove_aria2_deps.so")
    private val ffmpegPath get() =
        if (ffmpeg?.canExecute() == true && ffprobe?.canExecute() == true) ffmpeg.absolutePath else ""
    private val aria2Path get() =
        if (aria2?.canExecute() == true && aria2Dependencies?.isFile == true) aria2.absolutePath else ""
    val hasFfmpeg get() = ffmpegPath.isNotEmpty()
    val hasAria2 get() = aria2Path.isNotEmpty()
    private fun directory(engine: PythonEngine) = File(context.noBackupFilesDir, engine.project).absolutePath
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val python by lazy {
        if (!Python.isStarted()) Python.start(AndroidPlatform(context))
        Python.getInstance()
    }
    internal val updates = EngineUpdates(scope, ::manage, CoveUpdates::check)

    private fun manage(engine: PythonEngine, action: String, wanted: String): EngineState {
        val result = python.getModule("engine")
            .callAttr("manage", directory(engine), action, wanted, engine.project)
        val data = JSONObject(result.toString())
        return EngineState(data.getString("version"), data.getString("bundled"),
            data.optString("available"), data.optString("note"))
    }

    fun download(folder: File, partials: File, item: Transfer, limit: Int, listener: TransferListener): String {
        return python.getModule("downloader").callAttr("download", directory(PythonEngine.GALLERY), folder.absolutePath,
            item.url, item.options.media.name, limit, listener,
            item.options.backend.name, ffmpegPath,
            item.options.json().toString(), partials.absolutePath,
            if (item.options.aria2) aria2Path else "",
            File(context.noBackupFilesDir, "aria2").absolutePath).toString()
    }

    suspend fun preview(url: String, options: Options): MediaPreview = withContext(Dispatchers.IO) {
        val control = PreviewControl(currentCoroutineContext().job)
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
