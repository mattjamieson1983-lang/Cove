package app.cove

import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

private fun Options.portable() = copy(destination = "", scheduled = 0, limit = limit.coerceIn(0,999999),
    subtitles = subtitles.take(180), selected = selected.take(100).toSet())

internal fun backupState(app: CoveApp): JSONObject {
    val prefs = app.preferences()
    val saved = app.downloads
    return JSONObject().put("schema", 1)
        .put("theme", prefs.getString("theme", "System"))
        .put("oledBlack", prefs.getBoolean("oledBlack", false))
        .put("wallpaperColors", prefs.getBoolean("wallpaperColors", false))
        .put("retryCount", app.retryCount())
        .put("libraryLimit", prefs.getLong("libraryLimit", 0))
        .put("defaults", Options.readDefaults(prefs.getString("defaults", "{}")!!).portable().json())
        .put("bookmarks", JSONArray(saved.bookmarks.value.map {
            JSONObject().put("url", it.url).put("label", it.label).put("options", it.options.portable().json())
        }))
        .put("history", JSONArray(saved.items.value.map {
            JSONObject().put("url", it.url).put("created", it.created).put("phase", it.phase.name)
                .put("options", it.options.portable().json())
        }))
        .put("subscriptions", JSONArray(app.subscriptions.watches.value.map {
            it.copy(options = it.options.portable(), seen = emptyMap(), revisions = emptyMap(), history = emptyList()).json()
        }))
}

private fun JSONObject.records(key: String, max: Int): List<JSONObject> {
    val rows = optJSONArray(key) ?: return emptyList()
    require(rows.length() <= max)
    return List(rows.length()) { rows.getJSONObject(it) }
}

internal fun restoreState(app: CoveApp, state: JSONObject) {
    require(state.getInt("schema") == 1)
    val theme = Appearance.valueOf(state.optString("theme", "System"))
    val defaults = Options.readDefaults(state.getJSONObject("defaults").toString()).portable()
    fun link(row: JSONObject) = checkNotNull(extractLink(row.getString("url")))
    fun options(row: JSONObject) = Options.read(row.getJSONObject("options").toString()).portable()
    val bookmarks = state.records("bookmarks", 10000).map {
        Bookmark(0, link(it), it.optString("label").take(300), options(it))
    }.filterNot { it.options.retired }
    val history = state.records("history", 50000).map {
        val phase = Phase.valueOf(it.getString("phase"))
        Transfer(0, link(it), options(it), it.getLong("created").coerceIn(0, System.currentTimeMillis()),
            if (phase.active) Phase.CANCELLED else phase)
    }
    val known = app.subscriptions.watches.value.map { it.url }.toSet()
    val watches = state.records("subscriptions",60).map {
        Watch.read(it).copy(enabled = false, options = options(it), attempt = 0,
            report = "Restored paused. Check the source before enabling.")
    }.filterNot { it.options.retired || it.url in known }
    require(watches.size + app.subscriptions.watches.value.size <= 60)
    app.downloads.restoreHistory(history)
    bookmarks.forEach { app.downloads.bookmark(it.url, it.label, it.options) }
    watches.forEach { app.subscriptions.add(it) }
    app.preferences().edit {
        putString("theme", theme.name)
        putBoolean("oledBlack", state.optBoolean("oledBlack"))
        putBoolean("wallpaperColors", state.optBoolean("wallpaperColors"))
        putInt("retryCount", state.optInt("retryCount", 2).coerceIn(0,5))
        putLong("libraryLimit", state.optLong("libraryLimit").coerceAtLeast(0))
        putString("defaults", defaults.json().toString())
    }
}
