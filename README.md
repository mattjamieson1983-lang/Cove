## Cove 1.2.0

- **yt-dlp updates** now have their own Check for updates, Install, and Restore bundled version controls under Settings → Download engines.
- **FFmpeg modules** can be installed independently. Download the signed module APK and use **Install a module APK** in Cove. Switch back with **Use bundled FFmpeg**. Cove validates the module’s package name, signature, version and architecture before opening Android’s installer.
- The home screen opens directly to the URL field. **Download clipboard link** queues the clipboard URL with your current download options, inspired by Gabi’s clipboard action.

Cove requires Android 10 or newer. Use the ARM64 installer on most phones or the universal installer for ARM64 and x86-64. The FFmpeg module is optional. Its initial release contains FFmpeg and ffprobe 8.1.4, the same version bundled in Cove. All three APKs share the previous Cove development signing key.
