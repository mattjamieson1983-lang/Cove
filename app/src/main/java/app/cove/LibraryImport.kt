package app.cove

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.File
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

private val allowedDocuments = setOf("html","htm","mht","mhtml","cbz","vtt","srt","mka","mkv","ts","webm")

internal fun libraryMime(name: String, provided: String?): String {
    if (!provided.isNullOrBlank() && provided != "application/octet-stream") return provided
    val ext = name.substringAfterLast('.', "").lowercase()
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
}

internal fun isLibraryDocument(name: String, type: String) =
    type.substringBefore('/') in setOf("video","audio","image") ||
        name.substringAfterLast('.').lowercase() in allowedDocuments

internal fun linkDocument(app: CoveApp, uri: Uri, active: () -> Boolean): LibraryEntry {
    val resolver = app.contentResolver
    require(uri.scheme == "content")
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null,null,null)?.use {
        check(it.moveToFirst())
        it.getString(0)
    } ?: error("Missing file name")
    val type = libraryMime(name, resolver.getType(uri))
    require(isLibraryDocument(name, type))
    resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    val (hash, size) = checkNotNull(resolver.openInputStream(uri)).use { fingerprint(it) { !active() } }
    val now = System.currentTimeMillis()
    return LibraryEntry(0, uri.toString(), name, type, size, hash, "", now, "{}",
        JSONObject().put("engine","Linked file").put("collection","Linked files").toString(), "Verified", now)
}

@Composable
internal fun LibraryImport(app: CoveApp, initial: String, close: () -> Unit) {
    var link by remember { mutableStateOf(initial) }
    var folder by rememberSaveable { mutableStateOf(false) }
    var capturing by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        job = scope.launch {
            val imported = withContext(Dispatchers.IO) {
                val owner = currentCoroutineContext().job
                val pending = mutableListOf<LibraryEntry>()
                val known = app.library.entries.value.mapTo(mutableSetOf()) { it.uri }
                for ((index, uri) in uris.withIndex()) {
                    ensureActive()
                    message = "Checking ${index + 1} of ${uris.size}"
                    if (known.add(uri.toString()))
                        runCatching { linkDocument(app, uri) { owner.isActive } }.getOrNull()?.let(pending::add)
                }
                ensureActive()
                runCatching { app.library.importLinked(pending); pending.size }.getOrDefault(0)
            }
            app.message("Linked $imported of ${uris.size} selected files")
            close()
        }
    }
    if (folder) {
        FolderRecoveryDialog(app, close)
        return
    }
    val url = extractLink(link)?.takeIf { it == link.trim() && it.startsWith("https://") }
    AlertDialog(onDismissRequest = { if (job == null) close() }, title = { Text("Add to library") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (job == null && capturing == null) {
                    OptionRow(Icons.Outlined.FolderOpen,"Link existing files","Images, videos, audio, CBZ and saved web pages") {
                        picker.launch(arrayOf("*/*"))
                    }
                    OptionRow(Icons.Outlined.FolderCopy, "Scan a folder", "Find moved files and link new media") {
                        folder = true
                    }
                    Text("Linked files stay in their original folder. Include them in a backup to make a separate copy.",
                        style = MaterialTheme.typography.bodySmall)
                    HorizontalDivider()
                    Text("Save a web page", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(link, { link = it.take(8192) }, singleLine = true,
                        label = { Text("HTTPS page address") }, modifier = Modifier.fillMaxWidth())
                    Text("Capture a static MHTML copy with Android WebView. JavaScript is off. Some pages may be incomplete.",
                        style = MaterialTheme.typography.bodySmall)
                }
                val source = capturing
                if (source != null && job == null) {
                    SnapshotView(source, failed = {
                        capturing = null
                        message = "Couldn’t save this page. Check the URL and WebView."
                    }) { path, title ->
                        job = scope.launch {
                            message = "Saving page…"
                            val saved = withContext(Dispatchers.IO) {
                                val owner = currentCoroutineContext().job
                                val t = app.downloads.add(source, Options(archiveMode = true, scheduled = -1))
                                app.downloads.transition(t.id, Phase.RUNNING)
                                val listener = TransferListener(app, t, path.parentFile!!) { owner.isActive }
                                try {
                                    check(path.length() > 0 && listener.storageIssue(0, path.length(), 0).isBlank())
                                    listener.metadata(JSONObject().put("title",title).put("engine","Android WebView").toString())
                                    listener.save(JSONArray(listOf(path.path)).toString(), "")
                                    app.downloads.transition(t.id, Phase.COMPLETE)
                                    true
                                } catch (_: Exception) {
                                    app.downloads.transition(t.id, Phase.FAILED, "Web snapshot failed. Open Library to capture again.")
                                    false
                                } finally { path.delete() }
                            }
                            app.message(if (saved) "Page saved" else "Couldn’t save page")
                            close()
                        }
                    }
                }
                if (message.isNotBlank()) Text(message)
                if (job != null) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = { if (job == null && capturing == null)
            TextButton({ capturing = url; message = "" }, enabled = url != null) { Text("Capture page") }
        },
        dismissButton = { TextButton({ job?.cancel(); close() }) { Text("Cancel") } })
}

@Composable
private fun SnapshotView(url: String, failed: () -> Unit, ready: (File,String) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var complete by remember { mutableStateOf(false) }
    var disposed by remember { mutableStateOf(false) }
    val dir = remember { File(context.cacheDir, "snapshots").apply { mkdirs() } }
    val file = remember { File(dir, "Page-" + System.currentTimeMillis() + ".mhtml") }
    var view by remember { mutableStateOf<WebView?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            disposed = true
            view?.stopLoading()
            view?.destroy()
            if (!complete) file.delete()
        }
    }
    LaunchedEffect(Unit) { delay(45000); if (!complete) failed() }
    AndroidView(modifier = Modifier.fillMaxWidth().height(235.dp), factory = { ctx ->
        WebView(ctx).apply {
            view = this
            settings.apply {
                javaScriptEnabled = false
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                setSupportMultipleWindows(false)
            }
            webViewClient = object : WebViewClient() {
                private var writing = false
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                    request.url.scheme != "https" || request.hasGesture()
                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) { writing = true; failed() }
                }
                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, error: WebResourceResponse) {
                    if (request.isForMainFrame) { writing = true; failed() }
                }
                override fun onPageFinished(view: WebView, current: String) {
                    if (disposed || writing || !current.startsWith("https://")) return
                    writing = true
                    val title = view.title.orEmpty().take(300)
                    view.saveWebArchive(file.absolutePath, false) { path ->
                        if (disposed) file.delete()
                        else if (path != file.absolutePath || !file.isFile) failed()
                        else { complete = true; ready(file, title) }
                    }
                }
            }
            loadUrl(url)
        }
    })
}
