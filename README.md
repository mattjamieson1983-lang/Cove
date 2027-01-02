<p align="center">
  <img src="docs/branding/cove-banner.png" width="100%" alt="Cove">
</p>

Save galleries, playlists, live streams and web pages on Android. Search your collection, verify files, sync media across devices and recover from local or WebDAV backups.

Cove runs **gallery-dl**, **yt-dlp**, **Streamlink** and **FFmpeg** on your device in one APK.

**Android 10+ · ARM64 and x86-64**

[**Download for ARM64 phones**](https://github.com/mattjamieson1983-lang/Cove/releases/download/v2.16.0/Cove-2.16.0-arm64.apk) · [Universal APK](https://github.com/mattjamieson1983-lang/Cove/releases/download/v2.16.0/Cove-2.16.0.apk) · [All releases](https://github.com/mattjamieson1983-lang/Cove/releases) · [Report an issue](https://github.com/mattjamieson1983-lang/Cove/issues)

<p align="center">
  <img src="docs/screenshots/home.png" width="31%" alt="Cove home with media input, batch actions, and recent downloads">
  <img src="docs/screenshots/formats.png" width="31%" alt="Video formats showing resolution, codec, container, and size">
  <img src="docs/screenshots/queue.png" width="31%" alt="Download queue with retry and clear cancelled actions">
</p>

## Preserve a collection

1. **Save the originals.** In **Download options**, turn on **Archive mode** to save media alongside source details, descriptions, metadata and a SHA-256 manifest. Choose **Best video** for the highest available quality or select a specific format in Preview.
2. **Organize and verify.** Open **Library** to search by title, creator, tag or date. Long-press to select files. Choose **Verify all** to find changed, missing or inaccessible copies. Tap the chart icon for **Library health**, storage by type and recent activity. Clearing the queue keeps your library.
3. **Watch for changes.** Open **Sources** to follow a gallery, playlist or RSS/Atom feed, or to schedule a recording. Review recent listing changes and optionally keep new copies of edited items.
4. **Keep a second copy.** [Export verified files](docs/preservation.md#export-verified-copies-to-a-folder) to a new folder or use a backup. Open **Settings → Backup and restore**. Use **Full ZIP** for a portable copy or **Incremental** to reuse media in an Android folder or on a WebDAV server. Each new upload is verified. Optionally [check stored media daily](docs/preservation.md#verify-backup-media-on-a-schedule) in small batches. [Review recent checks](docs/preservation.md#review-backup-check-history) on this device. Set a passphrase to encrypt the backup and optionally include app data.
5. **Recover files.** Search a full ZIP or incremental snapshot with **Choose files to restore** and [review space and duplicates](docs/preservation.md#review-a-restore) before saving copies. [Compare a snapshot with your library](docs/preservation.md#compare-a-snapshot-with-your-library) to see which files have a matching backup. [Review verification results](docs/preservation.md#review-snapshot-verification-results) to identify damaged copies and save a CSV. [Rebuild a backup](docs/preservation.md#rebuild-a-damaged-backup-from-local-files) from matching local files. [Select backup copies](docs/preservation.md#select-copies-of-missing-or-changed-files) of missing or changed media or [choose copies using a file report](docs/preservation.md#restore-from-a-file-report). Use **Repair from snapshot** to recover exact matches for missing or changed files. For scheduled repairs, enable **Repair from the last snapshot** before saving the schedule.
6. **Sync between devices.** In **Backup and restore → Sync**, use the same dedicated folder and passphrase on each device. Review what will move in each direction, then sync once or turn on daily sync. Files with different contents are kept separately.
7. **Find moved files.** Choose **Library → + → Scan a folder** to reconnect missing entries by their original size and SHA-256 value. Review new files before linking them. Export a CSV or JSON file report from **Library health**. Use JSON to [check copies on another device](docs/preservation.md#check-files-on-another-device).
8. **Investigate changes.** Open a file’s history to see previous checks, repairs and recorded differences. Choose **Library health → Verify archive folder** to include sidecars in an archive check. [Link verified files](docs/preservation.md#link-a-verified-archive) to recover their original source and creator details. Turn on optional **Failure alerts** in **Backup and restore** to catch scheduled backup or sync failures.
9. **Review storage.** Compare duplicate groups in **Library health**. In **Backup and restore**, review media ZIPs against all visible snapshot and sync records without changing any files.

[Preservation guide](docs/preservation.md) · [Storage review](docs/preservation.md#review-storage) · [Folder recovery](docs/preservation.md#find-moved-files) · [Two-way media sync](docs/preservation.md#two-way-media-sync) · [Roadmap](docs/roadmap.md) · [Release notes](https://github.com/mattjamieson1983-lang/Cove/releases/tag/v2.16.0)

<p align="center">
  <img src="docs/screenshots/dashboard.png" width="31%" alt="Library health showing verification, storage, weekly additions and top sources">
  <img src="docs/screenshots/subscriptions.png" width="31%" alt="Subscription status, network and charging requirements and retries">
  <img src="docs/screenshots/backup.png" width="31%" alt="Backups to a folder or WebDAV with optional encryption">
</p>

## Download workflow

| Feature | What it does |
| --- | --- |
| **Preview and choose** | Select gallery files or playlist entries. For individual videos, pick an available format by resolution, codec, container, language, and size. |
| **Batch and archive** | Paste links, import a text list, or package a gallery as CBZ. Skip items Cove has already saved to the destination. |
| **Recover transfers** | Retry failed jobs in place. Cove checks the server’s file validator before reusing partial bytes for eligible direct links. |
| **Save on your terms** | Choose a folder, save links for later, or wait for an unmetered connection. Cove checks local space for downloads, merges, and file saving. |
| **Record live streams** | Preview available Streamlink qualities and set a recording length, split into parts, or finish and save from the queue. |
| **Keep engines current** | Use **Update all engines** in Settings or update and roll back individual modules. FFmpeg, ffprobe and optional aria2 acceleration ship with Cove. |

## Install and use

Install **one APK**. Choose ARM64 for most phones or universal for ARM64 and x86-64. For [Obtainium](https://github.com/ImranR98/Obtainium), add `https://github.com/mattjamieson1983-lang/Cove` as a GitHub source. To select the smaller build, filter APK assets with `-arm64\.apk$`.

Open the APK on the phone, or use `adb install -r path/to/Cove.apk`. Cove’s published APKs share its development signing key. Use a persistent signing key for your own distribution.

1. Share a link to Cove, paste one from the clipboard, or type it in the Media link field. Sharing fills the field for review.
2. Choose a media type and engine in **Download options**. **Auto** starts with gallery-dl and uses yt-dlp if gallery-dl has no extractor for a compatible link. Choose **yt-dlp** directly for a video page or stream manifest. A blank maximum saves all matching files.
3. Tap **Download**. You can queue more links while the foreground service works. Notification permission is optional.
4. Tap a transfer to see its status, open its files, copy the link, cancel or retry. Files go to **Downloads/Cove**, grouped by host by default.

### Preview, batch, and save

- **Preview** shows gallery or playlist items, along with thumbnails and video details when available. Select items individually or download the entire collection when it exceeds the 100-item preview. Use **Save for later** to store a link with its options and selection.
- **Video format** in a yt-dlp preview lists individual video and audio formats that the source reports. Choose a stream or use **Automatic**. A video-only stream can be paired with available audio by bundled FFmpeg. Sizes refer to the listed stream and estimates are marked.
- **Batch links** takes pasted URLs or a .txt file. Cove queues up to 200 distinct links with one set of options. Text files can be up to 256 KB.
- **Choose folder** in Download options opens Android’s folder picker. Set a default folder or pick one for a preview or batch. Cove remembers access to the selected folder for queued items and saved links.
- **Unmetered network only** lets Android run the download when an unmetered connection is available. Android can defer the job. Queued entries are kept across app restarts.
- **Save as CBZ** puts selected gallery images into a single comic archive in extraction order. Use a comic reader to open it.

**Skip already downloaded** remembers individual files successfully saved in the selected destination. Retrying a gallery skips saved items. **Download again** in a finished transfer overrides the archive for that transfer. You can also turn off skipping in Download options.

### Recover downloads

- **Retry failed** requeues failed entries with their options and saved items. Open a cancelled entry to retry it individually. Active work and failures appear first.
- **Clear cancelled** removes cancelled entries and their partial files. **Clear recent downloads** removes all finished entries and associated partials from the home screen.
- For eligible direct HTTP or HTTPS file links handled by gallery-dl, Cove keeps partial bytes in private storage excluded from Android backups. It resumes when the server confirms the same strong ETag, content length, and byte range. A changed response starts the transfer over.
- Cove checks available space for working files and for Android storage volumes it can measure. Third-party storage providers manage their own quotas.

When the link field is empty, **Download clipboard link** queues the first supported URL from the clipboard using your current options. The existing **Paste** button lets you review the link before starting. The shortcut is inspired by [Gabi’s clipboard action](https://github.com/Hotaro26/gabi#instant-clipboard-action).

### Appearance

In **Settings → Appearance**, turn on **Wallpaper colors** to use the Android 12+ dynamic palette. **OLED black** sets the app background to pure black whenever dark mode is active and can be combined with wallpaper colors.

Cove’s outline launcher icon follows your wallpaper when **Themed icons** is enabled on a supported Android 13+ launcher. The line art draws inspiration from [Arcticons](https://github.com/Arcticons-Team/Arcticons).

<p>
  <img src="docs/screenshots/oled.png" width="31%" alt="Cove with the OLED black and wallpaper colors theme">
  <img src="docs/screenshots/themed-icon.png" width="15%" alt="Example of Cove's wallpaper-tinted outline launcher icon">
</p>

### Video streams

- yt-dlp handles accessible direct audio and video, HLS, and DASH. Cove uses the downloader's native HTTP support for segments.
- Turn on **Use aria2** in **Download options** to use multiple connections for eligible direct HTTP(S) transfers through yt-dlp. Select **yt-dlp** explicitly to accelerate a direct file link. Hosts that serve a single stream can still download through one connection. [aria2 build and source](docs/aria2.md)
- Choose **Best video**, **Up to 1080p**, **Up to 720p**, or **Audio only** for yt-dlp. Quality controls adapt to the available width and your Android text size. Audio only saves an original audio stream where available or extracts the original track into a Matroska audio file. Enter subtitle language codes to save available subtitles beside the video.
- The bundled FFmpeg 8.1.4 tools merge separate streams and remux common containers such as MP4, WebM and Matroska. The Android build is configured for local files. When the executables are unavailable, Cove uses a single compatible stream.
- Cove bundles yt-dlp 2026.12.12 with its `default` Python extra. Deno's upstream releases have no Android build. Cove uses the standard HTTP clients and does not offer browser impersonation, site challenge bypasses, a sign-in flow or DRM playback. Some otherwise listed sites need capabilities outside this build.

File type filtering uses extensions. A retry checks the source again for missing items. Cancellation is cooperative and may wait for an in-flight request or local merge. Android can limit long background transfers. Interrupted work stays visible for manual retry. [gallery-dl supported sites](https://gdl-org.github.io/docs/supportedsites.html) · [yt-dlp supported sites](https://github.com/yt-dlp/yt-dlp/blob/master/supportedsites.md)

### Streamlink recording

1. Select **Streamlink** in **Download options**. Open **Preview** to select an available quality for the stream.
2. For a live capture, enable **Record live stream** or use **Record stream** in a live preview. You can enter a recording length in minutes.
3. Open the active transfer or its notification to **Finish and save**. **Discard recording** discards the unfinished capture. If you split recordings, completed parts stay saved. See [recording recovery](docs/preservation.md#record-and-recover).

Streamlink 8.7.0 uses its HTTP, HLS, and DASH readers. Cove uses its bundled FFmpeg when a stream needs separate tracks merged. Live captures save as distinct files, even when they share a source URL. [Streamlink documentation](https://streamlink.github.io/)

## Updating download engines

<img src="docs/screenshots/engine-updates.png" alt="Update all engines with a summary and separate controls for each module" width="34%">

Tap **Settings → Download engines → Update all engines** to check and install compatible updates for gallery-dl, yt-dlp and Streamlink. Cove works through the engines in order. If one fails, the others still get checked. You can leave Settings and come back to see the results while Cove is running. Review a failed engine’s message and retry it individually.

The same button checks for a stable Cove release on GitHub. FFmpeg, ffprobe and aria2 update with the signed Cove APK. Review an available release before downloading it. Android asks before installing the app update.

To update one engine, select **Check for updates** on its card and choose **Install** when a compatible version appears. Each engine can independently **Restore bundled version**. Changes apply after active downloads finish. Cove ships with gallery-dl 1.32.23, yt-dlp 2026.12.12 and Streamlink 8.7.0.

- The updater contacts the corresponding PyPI project over HTTPS on request. It accepts stable, non-yanked pure-Python wheels served by files.pythonhosted.org. It checks runtime and dependency compatibility, download size, the SHA-256 digest published by PyPI and the wheel structure.
- A verified wheel stays in app-private, non-backed-up storage. Python imports it directly. The updater checks the package version, module path and basic extractor API before atomically switching the active manifest. The switch waits for the current job. A failed preflight keeps the old installation.
- The bundled copy always remains in the APK. A newer bundled release supersedes an older installed wheel. Corrupt installations are deactivated and can be checked again in Settings.
- This model trusts PyPI and each project’s publisher. A package digest checks integrity against PyPI metadata. It is not an independent publisher signature. Updated Python code runs with Cove’s privileges. New native dependencies or Python changes require an APK update.

The Cove APK includes **FFmpeg and ffprobe**. Tap **Settings → FFmpeg** to check for a newer stable Cove release on GitHub. Cove offers a compatible APK for your device. Open the download and confirm the update in Android, or use Obtainium. The three Python engines update independently in Settings.

## Data and permissions

On Android 17 and newer, tap **Settings → Local network access** to allow connections to media servers or WebDAV on your home network. You can also find the control in WebDAV settings. Public internet downloads work without this grant.

Cove excludes app-private files from Android’s automatic cloud backup and device-transfer rules. To move your collection to a new phone, create a [verified backup](docs/preservation.md#back-up-and-restore) or set up [two-way sync](docs/preservation.md#two-way-media-sync). Keep a separate copy of your passphrase.

Cove stores URLs, subscriptions, settings, file references, duplicate records and metadata in app-private storage. Treat source URLs, archives and snapshots as sensitive. Archive manifests omit URL queries and fragments, but media, web pages, descriptions and file names can still contain private information. Encrypted app-data backups can contain full URLs.

Cove uses MediaStore or folders you grant through Android’s picker. Unfinished recordings and eligible partial downloads stay in private storage for recovery. Cove reads the clipboard when you tap Paste or Download clipboard link. Network access covers selected sources, updates, web captures and configured providers. Android can resume scheduled jobs after reboot. There is no analytics service.

## Build

Install JDK 17, Python 3.12, Android SDK platform 37.2, platform-tools and build-tools 36.0.0. Set `ANDROID_HOME` or create `local.properties` with `sdk.dir`. Use Android Studio to open this folder, or run the Gradle wrapper. The initial build needs repository and Python package access.

For stream merging, install Android NDK r29 on Linux x86-64 and set `ANDROID_NDK_HOME`. Run `./tools/build-ffmpeg.sh` to build both ABIs or pass `arm64-v8a` for an ARM64-only build. The script checks the upstream source archive before compiling it. Gradle packages the executables from `app/src/main/jniLibs`. Builds without those files can download single streams.

Run `python3 tools/prepare-aria2.py` to include the pinned JunkFood02 native build. Pass `--abi arm64-v8a` to prepare only the files for an ARM64-only APK. [aria2 build details](docs/aria2.md)

Run `python3 tools/build-streamlink-wheels.py` with the same Linux Android NDK r29 setup before assembling the APK. It verifies the libxml2 and libxslt source archives and builds the wheels with 16 KB page alignment. Pass `--abi arm64-v8a` to prepare only the phone architecture.

```sh
./tools/build-ffmpeg.sh
python3 tools/prepare-aria2.py
python3 tools/build-streamlink-wheels.py
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintRelease
adb install -r app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease
```

For the smaller phone build, use `./gradlew :app:assembleRelease -Parm64Only=true`. This omits the x86-64 runtime. Both app builds use the same output path. Copy the first output elsewhere before building the second.

Sign `app/build/outputs/apk/release/app-release-unsigned.apk` with your release key. For an FFmpeg update, update the pinned version and source checksum in `tools/build-ffmpeg.sh` and the version displayed by the app, then rebuild the native tools before assembling the Cove APK.

## Verification

Robolectric tests cover queue recovery, file verification, feed parsing, scheduling, encrypted backup and restore, snapshot reuse and repair, two-way sync, update selection, storage estimates and rendering at multiple display and font sizes. Screenshot examples use synthetic entries rendered from Cove’s Compose screens. The test PNGs are written to `app/build/screenshots`.

After the unit tests, run `./tools/test-webdav.sh` with Bash, Python 3, OpenSSL and JDK tools on your path. This starts a temporary HTTPS server on loopback, checks two-client sync, partial WebDAV responses and storage review, and restores a single file from an encrypted WebDAV ZIP. The test JVM uses a temporary trust store. No WebDAV account is required.

To test startup, install the universal APK on an unlocked Android emulator with a test library. Run `python3 tools/test-startup.py emulator-5554` with the serial shown by `adb devices`. This force-stops Cove three times, so finish any active downloads first. It checks for a fresh process, the home screen and Android crash or hang events on each launch.

For the Python bridge tests use a Python 3.12 virtual environment.

```sh
python3.12 -m venv .venv
. .venv/bin/activate
python -m pip install gallery-dl==1.32.23 requests==2.32.5 packaging==25.0 'yt-dlp[default]==2026.12.12' streamlink==8.7.0
PYTHONPATH=app/src/main/python python -m unittest discover -s tests -v
```

The suite uses local HTTP fixtures for resume validation and download engines. With host FFmpeg and ffprobe installed, it verifies HLS quality selection, separate DASH tracks, and recording controls. For an optional end-to-end PyPI upgrade, start with an earlier gallery-dl version in that virtual environment and enable the live test. This downloads and imports the current release in a temporary directory and checks rollback.

```sh
python -m pip install gallery-dl==1.32.22
COVE_TEST_PYPI=1 PYTHONPATH=app/src/main/python python -m unittest discover -s tests -v
```

## Project layout and licensing

- `app/src/main/java/app/cove` contains the Compose screens, SQLite queue, foreground service, MediaStore publishing and Python bindings.
- `app/src/main/python/downloader.py` runs media downloads with the selected engine and relays file and progress events to Kotlin.
- `app/src/main/python/resume.py` validates direct HTTP transfers and records checkpoints for resuming them.
- `app/src/main/python/aria2_bridge.py` connects the optional native downloader to yt-dlp and Cove’s queue.
- `app/src/main/python/streamlink_bridge.py` resolves streams and records or saves them through Cove’s queue.
- `app/src/main/python/recording.py` handles local recording recovery and segmented capture.
- `Library.kt`, `Subscriptions.kt`, `MediaSync.kt` and the `Backup*.kt` files implement the catalog, background checks, media sync and portable backups.
- `app/src/main/python/engine.py` controls package selection, verification, activation and rollback.
- `app/src/main/res/drawable` contains the original vector illustrations and icons.

Cove is provided under GPL-2.0-only. See [LICENSE](LICENSE). gallery-dl is copyright Mike Fährmann and contributors under GPL-2.0-only. Its license is included in the app, and the unmodified Python sources are packaged in the APK under `assets/chaquopy/requirements-common.imy` (ZIP format). Other dependencies retain their respective licenses.

Streamlink is copyright Christopher Rosell and the Streamlink Team under BSD-2-Clause. The license is bundled with Cove. [Streamlink license](app/src/main/assets/streamlink-LICENSE.txt)

FFmpeg and ffprobe are bundled executables built from unmodified FFmpeg 8.1.4 source under LGPL-2.1-or-later. The LGPL text is included in the APK. [FFmpeg source](https://ffmpeg.org/releases/ffmpeg-8.1.4.tar.xz) · [Build configuration](tools/build-ffmpeg.sh)

Cove uses Kotlin, Jetpack Compose, and Python 3.12 through Chaquopy. Interface and workflow references include [Seal](https://github.com/JunkFood02/Seal), [Gabi](https://github.com/Hotaro26/gabi), and [Sleeve](https://github.com/Burry071/sleeve). The bundled aria2 binary and its supporting libraries come from [JunkFood02’s youtubedl-android distribution](https://github.com/JunkFood02/youtubedl-android#aria2c).
