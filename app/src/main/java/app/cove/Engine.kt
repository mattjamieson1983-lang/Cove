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

class Engine(private val context: Context) {
    private val directory = File(context.noBackupFilesDir, "gallery-dl").absolutePath
    private val ffmpeg = File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so")
    val hasFfmpeg get() = ffmpeg.canExecute()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val python by lazy {
        if (!Python.isStarted()) Python.start(AndroidPlatform(context))
        Python.getInstance()
    }
    private val state = MutableStateFlow(EngineState())
    val status = state.asStateFlow()

    @Synchronized fun manage(action: String) {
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
                    .callAttr("manage", directory, action, old.available)
                val data = JSONObject(result.toString())
                EngineState(data.getString("version"), data.getString("bundled"),
                    data.optString("available"), data.optString("note"))
            } catch (e: Exception) {
                val message = e.message.orEmpty().substringBefore('\n')
                val info = when {
                    message.startsWith("ValueError:") -> message.substringAfter(": ")
                    action == "check" -> "Couldn’t reach PyPI. Check your connection and try again."
                    action == "install" -> "Couldn’t install this release. Your current engine is unchanged."
                    else -> "Couldn’t load gallery-dl. Try restoring the bundled version."
                }
                old.copy(message = info, failed = true)
            }
        }
    }

    fun download(folder: File, item: Transfer, listener: TransferListener): String =
        python.getModule("downloader").callAttr("download", directory, folder.absolutePath,
            item.url, item.options.media.name, item.options.limit, listener,
            item.options.backend.name, if (hasFfmpeg) ffmpeg.absolutePath else "").toString()
}
