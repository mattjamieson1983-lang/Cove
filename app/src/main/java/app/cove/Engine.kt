package app.cove

import android.content.Context
import android.util.AtomicFile
import androidx.annotation.Keep
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.Locale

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

internal class CyberdropCredentials(val endpoint: String = "", val token: String = "")
internal data class CyberdropCollection(val title: String, val url: String)
internal data class CyberdropLibrary(val collections: List<CyberdropCollection> = emptyList(), val error: String = "")

internal fun cyberdropOrigin(input: String): String? = runCatching {
    val uri = URI(input.trim())
    require(uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrEmpty())
    require(uri.userInfo == null && uri.rawQuery == null && uri.rawFragment == null)
    require(uri.rawPath.isNullOrEmpty() || uri.rawPath == "/")
    require(uri.port == -1 || uri.port in 1..65535)
    URI("https", null, uri.host.lowercase(Locale.ROOT), uri.port.takeUnless { it == 443 } ?: -1, null, null, null)
        .toASCIIString()
}.getOrNull()

internal fun validCyberdropToken(token: String) = token.matches(Regex("[A-Za-z0-9._~-]{32,256}"))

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
    private val states = PythonEngine.entries.associateWith { MutableStateFlow(EngineState()) }
    private val views = states.mapValues { it.value.asStateFlow() }
    fun status(engine: PythonEngine) = views.getValue(engine)

    private val providerFile = AtomicFile(File(context.noBackupFilesDir, "cyberdrop.json"))
    private val credentials = MutableStateFlow(runCatching {
        val data = JSONObject(providerFile.readFully().decodeToString())
        val endpoint = checkNotNull(cyberdropOrigin(data.getString("endpoint")))
        val token = data.getString("token")
        check(validCyberdropToken(token))
        CyberdropCredentials(endpoint, token)
    }.getOrElse { CyberdropCredentials() })
    val cyberdropEndpoint = credentials.map { it.endpoint }.distinctUntilChanged()
    internal fun cyberdropCredentials() = credentials.value

    internal suspend fun setCyberdropProvider(endpoint: String, token: String) = withContext(Dispatchers.IO) {
        val origin = checkNotNull(cyberdropOrigin(endpoint))
        check(validCyberdropToken(token))
        val stream = providerFile.startWrite()
        try {
            stream.write(JSONObject().put("endpoint", origin).put("token", token).toString().encodeToByteArray())
            providerFile.finishWrite(stream)
        } catch (e: Exception) {
            providerFile.failWrite(stream)
            throw e
        }
        credentials.value = CyberdropCredentials(origin, token)
    }

    internal suspend fun clearCyberdropProvider() = withContext(Dispatchers.IO) {
        providerFile.delete()
        credentials.value = CyberdropCredentials()
    }

    internal suspend fun cyberdropCollections(): CyberdropLibrary = withContext(Dispatchers.IO) {
        val provider = credentials.value
        if (provider.endpoint.isEmpty()) return@withContext CyberdropLibrary(error = CYBERDROP_SETUP)
        try {
            val response = python.getModule("cyberdrop_bridge")
                .callAttr("collections_json", provider.endpoint, provider.token)
            val data = JSONObject(response.toString())
            val entries = data.optJSONArray("collections")
            CyberdropLibrary(List(entries?.length() ?: 0) {
                val entry = entries!!.getJSONObject(it)
                CyberdropCollection(entry.getString("title"), entry.getString("url"))
            }, data.optString("error"))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            CyberdropLibrary(error = "Couldn’t open the Cyberdrop-DL library. Check the provider address and token.")
        }
    }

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

    fun download(folder: File, partials: File, item: Transfer, limit: Int, listener: TransferListener): String {
        val provider = if (item.options.backend == Backend.CYBERDROP) credentials.value else CyberdropCredentials()
        if (item.options.backend == Backend.CYBERDROP && provider.endpoint.isEmpty()) return CYBERDROP_SETUP
        return python.getModule("downloader").callAttr("download", directory(PythonEngine.GALLERY), folder.absolutePath,
            item.url, item.options.media.name, limit, listener,
            item.options.backend.name, ffmpegPath,
            item.options.json().toString(), partials.absolutePath,
            if (item.options.aria2) aria2Path else "",
            File(context.noBackupFilesDir, "aria2").absolutePath, provider.endpoint, provider.token).toString()
    }

    suspend fun preview(url: String, options: Options): MediaPreview = withContext(Dispatchers.IO) {
        val control = PreviewControl(currentCoroutineContext().job)
        val provider = if (options.backend == Backend.CYBERDROP) credentials.value else CyberdropCredentials()
        if (options.backend == Backend.CYBERDROP && provider.endpoint.isEmpty()) {
            return@withContext MediaPreview.failed(CYBERDROP_SETUP)
        }
        try {
            val response = python.getModule("preview").callAttr("inspect", directory(PythonEngine.GALLERY),
                url, options.backend.name, options.media.name, control, ffmpegPath, options.json().toString(),
                provider.endpoint, provider.token)
            MediaPreview.parse(JSONObject(response.toString()))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            MediaPreview.failed()
        }
    }
}

internal const val CYBERDROP_SETUP = "Configure a Cyberdrop-DL provider in Settings to browse its collections."
