# Cove preservation roadmap

The goal is to keep a collection usable after a source disappears, a file moves or a device fails.

## Available now

| Release | What you can do |
| --- | --- |
| [2.3](https://github.com/mattjamieson1983-lang/Cove/releases/tag/v2.3.0) | [Find moved files](preservation.md#find-moved-files), link folders, export CSV or JSON reports and check an existing full backup without restoring it. |
| [2.2](https://github.com/mattjamieson1983-lang/Cove/releases/tag/v2.2.0) | [Sync new media](preservation.md#two-way-media-sync) through an encrypted shared folder or WebDAV and check for single-APK updates. |
| [2.1](https://github.com/mattjamieson1983-lang/Cove/releases/tag/v2.1.0) | Search a snapshot and [restore selected files](preservation.md#incremental-backups-and-repair). |
| [2.0](https://github.com/mattjamieson1983-lang/Cove/releases/tag/v2.0.0) | [Preserve source information](preservation.md#keep-the-context), verify library entries, monitor sources and create portable backups. |

## Next priorities

- **File history.** Show when a file last matched its original checksum, what changed and when Cove reconnected or repaired it.
- **Archive checks.** Verify an Archive mode folder on Android, including its metadata, descriptions, subtitles and thumbnails. List missing or altered files without changing the archive.
- **Backup health.** Make scheduled backup and sync failures easier to find, with private alerts and a clear path to retry.
- **Storage review.** Identify unused snapshot media and duplicate copies. Start with a read-only report that explains why a file was flagged.

These priorities can change as testing and user feedback reveal gaps. [Report an issue](https://github.com/mattjamieson1983-lang/Cove/issues) with your Cove version, Android version and storage provider. Leave out private URLs, passwords and backup contents.
