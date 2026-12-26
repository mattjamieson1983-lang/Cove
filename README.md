## Cove 1.1.0

- Choose **Wallpaper colors** in Settings → Appearance for Android 12+ dynamic colors. Turn on **OLED black** for a pure black background in dark mode.
- Choose **Auto**, **gallery-dl**, or **yt-dlp** in Download options. Auto uses yt-dlp when gallery-dl has no extractor for the link.
- yt-dlp 2026.12.12 handles supported public streams. The Android FFmpeg 8.1.4 build merges local audio and video tracks. Existing history and the gallery-dl updater are supported.

Use **Cove-1.1.0-arm64.apk** on most Android phones. The universal APK includes x86-64 for emulators. Both require Android 10 or newer and use the same development signing key as v1.0.0.

The source ZIP includes the Android Studio project and build instructions. The FFmpeg archive is the corresponding upstream source used by the supplied build script. The SHA256SUMS file covers both APKs and both source archives.
