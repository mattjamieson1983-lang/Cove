package app.cove

import android.os.Build
import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

private const val REPO = "mattjamieson1983-lang/Cove"
private const val RELEASES = "https://github.com/$REPO/releases"

internal data class CoveRelease(
    val version: String, val available: Boolean, val ffmpeg: String, val apk: String, val bytes: Long
)

/** Only offer canonical, stable, first-party releases. Never run downloaded native code. */
internal object CoveUpdates {
    private val client by lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .callTimeout(20, TimeUnit.SECONDS).build()
    }
    private val versionPattern = Regex("""[0-9]{1,6}\.[0-9]{1,6}\.[0-9]{1,6}""")
    private val bundlePattern = Regex("""(?m)^This release includes FFmpeg ([0-9]+(?:\.[0-9]+){1,3}) and ffprobe\.\s*$""")

    fun parse(data: JSONObject, current: String, arm64: Boolean): CoveRelease {
        require(!data.getBoolean("draft") && !data.getBoolean("prerelease"))
        val tag = data.getString("tag_name")
        val version = tag.removePrefix("v")
        require(tag == "v$version" && versionPattern.matches(version) && versionPattern.matches(current))
        val newest = version.split('.').map(String::toInt)
        val installed = current.split('.').map(String::toInt)
        val available = newest.indices.firstOrNull { newest[it] != installed[it] }
            ?.let { newest[it] > installed[it] } ?: false
        val ffmpeg = bundlePattern.find(data.optString("body"))?.groupValues?.get(1).orEmpty()
        if (!available) return CoveRelease(version, false, ffmpeg, "", 0)
        val assets = data.getJSONArray("assets")
        val variants = if (arm64) listOf("-arm64", "") else listOf("")
        for (suffix in variants) {
            val name = "Cove-$version$suffix.apk"
            val url = "$RELEASES/download/$tag/$name"
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                if (asset.optString("name") == name && asset.optString("state") == "uploaded" &&
                    asset.optString("browser_download_url") == url && asset.optLong("size") > 0)
                    return CoveRelease(version, true, ffmpeg, url, asset.getLong("size"))
            }
        }
        return CoveRelease(version, true, ffmpeg, "", 0)
    }

    fun check(): CoveRelease {
        val request = Request.Builder().url("https://api.github.com/repos/$REPO/releases/latest")
            .header("Accept", "application/vnd.github+json").header("User-Agent", "Cove/" + BuildConfig.VERSION_NAME).build()
        return client.newCall(request).execute().use { response ->
            check(response.code == 200)
            val source = checkNotNull(response.body).source()
            require(!source.request(1_048_577))
            parse(JSONObject(source.readUtf8()), BuildConfig.VERSION_NAME, Build.SUPPORTED_64_BIT_ABIS.firstOrNull() == "arm64-v8a")
        }
    }
}

@Composable
internal fun UpdateDialog(bundled: Boolean, known: CoveRelease? = null, close: () -> Unit) {
    val context = LocalContext.current
    var failed by remember { mutableStateOf(false) }
    val release by produceState(known,known) {
        if (known != null) return@produceState
        try {
            value = withContext(Dispatchers.IO) { CoveUpdates.check() }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            failed = true
        }
    }
    val update = release
    val apk = update?.apk.orEmpty()
    AlertDialog(onDismissRequest = close, title = { Text("Cove and FFmpeg") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Installed · Cove " + BuildConfig.VERSION_NAME +
                    if (bundled) " · FFmpeg " + BuildConfig.FFMPEG_VERSION else " · FFmpeg unavailable")
                when {
                    failed -> Text("Couldn’t check GitHub. You can still open the releases page.")
                    update == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    !update.available -> Text("No newer stable Cove release is available.")
                    else -> {
                        val tools = update.ffmpeg.takeIf { it.isNotBlank() }?.let { " · FFmpeg $it" }.orEmpty()
                        Text("Available · Cove ${update.version}$tools", style = MaterialTheme.typography.titleMedium)
                        if (apk.isNotBlank()) Text((if (apk.endsWith("-arm64.apk")) "ARM64" else "Universal") +
                            " · " + Formatter.formatShortFileSize(context, update.bytes))
                        else Text("Check the releases page for a compatible build.")
                    }
                }
                Text("FFmpeg and ffprobe update with the signed Cove APK. Android will ask before installing an update.",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton({ context.view(apk.ifEmpty { RELEASES }) }) {
            Text(if (apk.isEmpty()) "Releases" else "Download APK")
        } },
        dismissButton = { TextButton(close) { Text("Close") } })
}
