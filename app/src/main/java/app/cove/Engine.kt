package app.cove

import android.content.Context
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

class Engine(private val context: Context) {
    private val nativeLibraries = File(context.applicationInfo.nativeLibraryDir)
    private val ffmpeg = File(nativeLibraries, "libffmpeg.so")
    private val ffprobe = File(nativeLibraries, "libffprobe.so")
    val hasFfmpeg get() = ffmpeg.canExecute() && ffprobe.canExecute()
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

    fun download(folder: File, item: Transfer, listener: TransferListener): String =
        python.getModule("downloader").callAttr("download", directory(PythonEngine.GALLERY), folder.absolutePath,
            item.url, item.options.media.name, item.options.limit, listener,
            item.options.backend.name, if (hasFfmpeg) ffmpeg.absolutePath else "").toString()
}
