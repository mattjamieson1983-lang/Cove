package app.cove

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CoveUpdatesTest {
    private val repo = "https://github.com/mattjamieson1983-lang/Cove"
    private fun release(version: String): JSONObject {
        val assets = JSONArray()
        for (suffix in listOf("", "-arm64")) {
            val name = "Cove-$version$suffix.apk"
            assets.put(JSONObject().put("name", name).put("state","uploaded").put("size",123)
                .put("browser_download_url","$repo/releases/download/v$version/$name"))
        }
        return JSONObject().put("tag_name","v$version").put("draft",false).put("prerelease",false)
            .put("assets",assets).put("body","This release includes FFmpeg 8.1.4 and ffprobe.\n")
    }

    @Test fun stableReleasesUseNumericOrderingAndDeviceAbi() {
        val release = release("2.10.0")
        val phone = CoveUpdates.parse(release,"2.9.9",true)
        assertTrue(phone.available)
        assertEquals("8.1.4",phone.ffmpeg)
        assertEquals("$repo/releases/download/v2.10.0/Cove-2.10.0-arm64.apk",phone.apk)
        assertEquals("$repo/releases/download/v2.10.0/Cove-2.10.0.apk",
            CoveUpdates.parse(release,"2.9.9",false).apk)
        assertFalse(CoveUpdates.parse(release,"2.10.0",true).available)
        assertFalse(CoveUpdates.parse(release,"3.0.0",true).available)
    }

    @Test fun unusableAssetsAndForeignLinksAreNeverOffered() {
        val release = release("2.10.0")
        val assets = release.getJSONArray("assets")
        assets.getJSONObject(1).put("browser_download_url","https://example.com/Cove-2.10.0-arm64.apk")
        assertTrue(CoveUpdates.parse(release,"2.9.9",true).apk.endsWith("/Cove-2.10.0.apk"))
        assets.getJSONObject(0).put("state","starter")
        assertEquals("",CoveUpdates.parse(release,"2.9.9",true).apk)
        assets.getJSONObject(1).put("browser_download_url","$repo/releases/download/v2.10.0/Cove-2.10.0-arm64.apk")
        assertEquals("",CoveUpdates.parse(release,"2.9.9",false).apk)
    }

    @Test fun excludesDraftsAndUnstableTags() {
        for (field in listOf("draft","prerelease")) {
            assertThrows(IllegalArgumentException::class.java) {
                CoveUpdates.parse(release("3.0.0").put(field,true),"2.0.0",true)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            CoveUpdates.parse(release("3.0.0-beta"),"2.0.0",true)
        }
    }
}
