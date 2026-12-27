# Cove

Cove is a native Android interface for [gallery-dl](https://codeberg.org/mikf/gallery-dl) and [yt-dlp](https://github.com/yt-dlp/yt-dlp). It takes design cues from [Seal](https://github.com/JunkFood02/Seal) and uses original artwork. The Kotlin and Jetpack Compose app embeds Python 3.12 through Chaquopy. Downloads run on the device.

<p>
  <img src="docs/screenshots/home.png" width="30%" alt="Cove home with its clipboard shortcut">
  <img src="docs/screenshots/dark.png" width="30%" alt="Cove in dark mode">
  <img src="docs/screenshots/oled.png" width="30%" alt="Wallpaper colors with an OLED black background">
</p>

## Install and use

Use Android 10 or newer. Choose one installer from the release files.

| File | Intended device |
| --- | --- |
| `Cove-1.2.0-arm64.apk` | Most recent Android phones and tablets |
| `Cove-1.2.0.apk` | ARM64 and x86-64 devices, including emulators |
| `Cove-FFmpeg-8.1.4.apk` | Optional, separately installable FFmpeg module |

Open the APK on the phone, or install it with `adb install -r Cove-1.2.0-arm64.apk`. The release APKs use the same development key as earlier Cove builds. Use your own persistent signing key for distribution. Changing the app signing key generally requires uninstalling the previous build and removes its private history and module.

1. Share a link to Cove, paste one from the clipboard, or type it in the Gallery link field. Sharing fills the field for review.
2. Choose a media type and engine in **Download options**. **Auto** starts with gallery-dl and uses yt-dlp if gallery-dl has no extractor for a compatible link. Choose **yt-dlp** directly for a video page or stream manifest. A blank maximum saves all matching files.
3. Tap **Download**. You can queue more links while the foreground service works. Notification permission is optional.
4. Tap a transfer to see its status, open its files, copy the link, cancel or retry. Files go to **Downloads/Cove**, grouped by host by default. Removing history leaves saved files in place.

When the link field is empty, **Download clipboard link** queues the first supported URL from the clipboard using your current options. The existing **Paste** button lets you review the link before starting. The shortcut is inspired by [Gabi’s clipboard action](https://github.com/Hotaro26/gabi#instant-clipboard-action).

In **Settings → Appearance**, turn on **Wallpaper colors** to use the Android 12+ dynamic palette. **OLED black** sets the app background to pure black whenever dark mode is active and can be combined with wallpaper colors.

### Video streams

- yt-dlp handles accessible direct audio and video, HLS, and DASH. Cove uses the downloader's native HTTP support for segments.
- The bundled FFmpeg 8.1.4 tools merge separate streams and remux common containers such as MP4, WebM and Matroska. The Android build is configured for local files. When the executables are unavailable, Cove uses a single compatible stream.
- Cove bundles yt-dlp 2026.12.12 with its `default` Python extra. Deno's upstream releases have no Android build. Cove uses the standard HTTP clients and does not offer browser impersonation, site challenge bypasses, a sign-in flow or DRM playback. Some otherwise listed sites need capabilities outside this build.

See supported sites for [gallery-dl](https://gdl-org.github.io/docs/supportedsites.html) and [yt-dlp](https://github.com/yt-dlp/yt-dlp/blob/master/supportedsites.md). File type filtering uses extensions. A retry starts from the beginning and may save additional copies. Cancellation is cooperative and may wait for an in-flight request or local merge. Android can limit long background transfers. Interrupted work stays visible for manual retry.

## Updating download engines

Open **Settings → Download engines** and select **Check for updates** under **gallery-dl** or **yt-dlp**. Choose **Install** when a compatible version appears. Each engine can independently **Restore bundled version**. Changes apply after active downloads finish. Cove ships with gallery-dl 1.32.23 and yt-dlp 2026.12.12.

- The updater contacts the corresponding PyPI project over HTTPS on request. It accepts stable, non-yanked pure-Python wheels served by files.pythonhosted.org. It checks runtime and dependency compatibility, download size, the SHA-256 digest published by PyPI and the wheel structure.
- A verified wheel stays in app-private, non-backed-up storage. Python imports it directly. The updater checks the package version, module path and basic extractor API before atomically switching the active manifest. The switch waits for the current job. A failed preflight keeps the old installation.
- The bundled copy always remains in the APK. A newer bundled release supersedes an older installed wheel. Corrupt installations are deactivated and can be checked again in Settings.
- This model trusts PyPI and the gallery-dl publisher. A package digest checks integrity against PyPI metadata. It is not an independent publisher signature. Updated Python code runs with Cove’s privileges. New native dependencies or Python changes require an APK update.

For **FFmpeg**, select **Find FFmpeg module updates** to open Cove's GitHub releases. Download a Cove FFmpeg Module APK, then choose **Install a module APK** in Cove. Cove checks the package identity, signing certificate, version and device ABI before passing it to Android’s installer. Android may ask permission to install from Cove. With a matching module installed, the FFmpeg panel lets you switch between it and the bundled copy. Native executables are installed by Android as a separate signed package.

## Data and permissions

The app stores URLs, status, options and file references in a private SQLite database. Treat URLs with access tokens as sensitive. Completed media goes into shared storage using MediaStore. Temporary files live in app cache. The app reads clipboard text only on Paste. Internet access is used for the selected media sources and manual update checks. There is no analytics service.

## Build

Install JDK 17, Python 3.12, Android SDK platform 35, platform-tools and build-tools 35.0.0. Set `ANDROID_HOME` or create `local.properties` with `sdk.dir`. Use Android Studio to open this folder, or run the Gradle wrapper. The initial build needs repository and Python package access.

For stream merging, install Android NDK r29 on Linux x86-64 and set `ANDROID_NDK_HOME`. Run `./tools/build-ffmpeg.sh` to build both ABIs or pass `arm64-v8a` for an ARM64-only build. The script checks the upstream source archive before compiling it. Gradle packages the executables from `app/src/main/jniLibs`. Builds without those files can download single streams.

```sh
./tools/build-ffmpeg.sh
./gradlew :app:assembleDebug :app:testDebugUnitTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease :ffmpeg-module:assembleRelease
```

For the smaller phone build, use `./gradlew :app:assembleRelease -Parm64Only=true`. This omits the x86-64 runtime. Both app builds use the same output path. Copy the first output elsewhere before building the second.

Sign `app/build/outputs/apk/release/app-release-unsigned.apk` and `ffmpeg-module/build/outputs/apk/release/ffmpeg-module-release-unsigned.apk` with the same key. Future FFmpeg modules use an increased `-PffmpegModuleCode` and a matching `-PffmpegModuleVersion`. Rebuild the native tools from the matching FFmpeg source before packaging an update.

## Verification

Robolectric tests cover the queue, history recovery and rendering at two phone sizes. Rendered PNG files are written to `app/build/screenshots`. For the Python bridge tests use a Python 3.12 virtual environment.

```sh
python3.12 -m venv .venv
. .venv/bin/activate
python -m pip install gallery-dl==1.32.23 requests==2.32.5 packaging==25.0 'yt-dlp[default]==2026.12.12'
PYTHONPATH=app/src/main/python python -m unittest discover -s tests -v
```

The suite uses local HTTP fixtures for gallery-dl and yt-dlp. With host FFmpeg and ffprobe installed, it also verifies that Auto downloads a DASH manifest and merges its audio and video tracks. For an optional end-to-end PyPI upgrade, start with an earlier gallery-dl version in that virtual environment and enable the live test. This downloads and imports the current release in a temporary directory and checks rollback.

```sh
python -m pip install gallery-dl==1.32.22
COVE_TEST_PYPI=1 PYTHONPATH=app/src/main/python python -m unittest discover -s tests -v
```

## Project layout and licensing

- `app/src/main/java/app/cove` contains the Compose screens, SQLite queue, foreground service, MediaStore publishing and Python bindings.
- `app/src/main/python/downloader.py` runs media downloads with the selected engine and relays file and progress events to Kotlin.
- `app/src/main/python/engine.py` controls package selection, verification, activation and rollback.
- `app/src/main/res/drawable` contains the original vector illustrations and icons.

Cove is provided under GPL-2.0-only. See [LICENSE](LICENSE). gallery-dl is copyright Mike Fährmann and contributors under GPL-2.0-only. Its license is included in the app, and the unmodified Python sources are packaged in the APK under `assets/chaquopy/requirements-common.imy` (ZIP format). Other dependencies retain their respective licenses.

FFmpeg and ffprobe are separate executables built from unmodified [FFmpeg 8.1.4 source](https://ffmpeg.org/releases/ffmpeg-8.1.4.tar.xz) under LGPL-2.1-or-later. The build configuration is in [tools/build-ffmpeg.sh](tools/build-ffmpeg.sh). The LGPL text is included in the APK.
