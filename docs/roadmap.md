# Cove preservation roadmap

The goal is to keep a collection usable after a source disappears, a file moves or a device fails.

## Available now

| Release | What you can do |
| --- | --- |
| [2.16](https://github.com/mattjamieson1983-lang/Cove/releases/tag/v2.16.0) | [Copy selected media](preservation.md#export-verified-copies-to-a-folder) into a new folder, verify each copy and save portable checksums. |
| [2.15](https://github.com/mattjamieson1983-lang/Cove/releases/tag/v2.15.0) | [Restore from a file report](preservation.md#restore-from-a-file-report) without the original device or library. |
| [2.14](https://github.com/mattjamieson1983-lang/Cove/releases/tag/v2.14.0) | [Review backup checks](preservation.md#review-backup-check-history) on this device and identify interrupted checks. |
| [2.13](https://github.com/mattjamieson1983-lang/Cove/releases/tag/v2.13.0) | [Review restore space](preservation.md#review-a-restore) and [select copies of missing or changed files](preservation.md#select-copies-of-missing-or-changed-files). |
| [2.12](https://github.com/mattjamieson1983-lang/Cove/releases/tag/v2.12.0) | [Verify a folder against a file report](preservation.md#check-files-on-another-device) by size and checksum, even after renaming files. |
| [2.11](https://github.com/mattjamieson1983-lang/Cove/releases/tag/v2.11.0) | [Rebuild a damaged backup](preservation.md#rebuild-a-damaged-backup-from-local-files) from local originals without overwriting prior snapshots. |
| [2.10](https://github.com/mattjamieson1983-lang/Cove/releases/tag/v2.10.0) | [Find affected files](preservation.md#review-snapshot-verification-results) after a backup check and export the report. |
| [2.9](https://github.com/mattjamieson1983-lang/Cove/releases/tag/v2.9.0) | [Check stored media daily](preservation.md#verify-backup-media-on-a-schedule) in resumable batches as part of scheduled incremental backups. |
| [2.8](https://github.com/mattjamieson1983-lang/Cove/releases/tag/v2.8.0) | [Compare a snapshot with your library](preservation.md#compare-a-snapshot-with-your-library) to find gaps and repair candidates without reading media. |
| [2.7](https://github.com/mattjamieson1983-lang/Cove/releases/tag/v2.7.0) | [Link files from Archive mode](preservation.md#link-a-verified-archive) with verified content and source details. |
| [2.6](https://github.com/mattjamieson1983-lang/Cove/releases/tag/v2.6.0) | Search a portable ZIP and [restore selected files](preservation.md#restore-selected-files-from-a-full-zip) with verification before and after selection. Check whole-file SHA-256 values for new snapshot and sync media ZIPs. |
| [2.5](https://github.com/mattjamieson1983-lang/Cove/releases/tag/v2.5.0) | [Update all engines](../README.md#updating-download-engines) in Settings. [Review storage](preservation.md#review-storage) for local duplicates, shared file references and missing backup media. |
| [2.4](https://github.com/mattjamieson1983-lang/Cove/releases/tag/v2.4.0) | See [file history](preservation.md#read-a-files-history), [check archive folders](preservation.md#verify-an-archive-folder) and review [scheduled job failures](preservation.md#check-scheduled-jobs). |
| [2.3](https://github.com/mattjamieson1983-lang/Cove/releases/tag/v2.3.0) | [Find moved files](preservation.md#find-moved-files), link folders, export CSV or JSON reports and check an existing full backup without restoring it. |
| [2.2](https://github.com/mattjamieson1983-lang/Cove/releases/tag/v2.2.0) | [Sync new media](preservation.md#two-way-media-sync) through an encrypted shared folder or WebDAV and check for single-APK updates. |
| [2.1](https://github.com/mattjamieson1983-lang/Cove/releases/tag/v2.1.0) | Search a snapshot and [restore selected files](preservation.md#incremental-backups-and-repair). |
| [2.0](https://github.com/mattjamieson1983-lang/Cove/releases/tag/v2.0.0) | [Preserve source information](preservation.md#keep-the-context), verify library entries, monitor sources and create portable backups. |

## Next priorities

- **Media viewer.** Open images, video and audio full-screen inside Cove. Support video in picture-in-picture and optional Chromecast playback while keeping local viewing fast and lightweight.

These priorities can change as testing and user feedback reveal gaps. [Report an issue](https://github.com/mattjamieson1983-lang/Cove/issues) with your Cove version, Android version and storage provider. Leave out private URLs, passwords and backup contents.
