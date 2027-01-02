# Preserving media with Cove

## Start with one collection

Paste a link, open **Download options**, turn on **Archive mode**, and select **Preview** from Home. Choose one item, save it and open **Library**. Verify the file before adding the rest of a large collection. If you are updating from an older version, run **Verify all** first. Cove imports the files still listed in download history. The first check of an older file records its current contents as the baseline.

For a second copy, open **Settings → Backup and restore**. Choose a destination on another device, an SD card or a cloud provider. Test restoring a small selection before relying on a new destination.

## Keep the context

Archive mode creates a folder per saved item or group. An example video folder could contain the following files.

```text
Lake-at-dawn-36ac718d4a/
  media/Lake at dawn.mp4
  thumbnails/Lake at dawn.jpg
  subtitles/Lake at dawn.en.vtt
  metadata.json
  source.json
  description.txt
  SHA256SUMS
```

- **Best video** asks for the best available source streams. When possible, Cove copies the original tracks and FFmpeg merges them without re-encoding. A site may only offer a processed copy.
- For yt-dlp, Archive mode requests a thumbnail and available subtitles. Enter specific subtitle language codes to narrow the selection. With no selection, the request includes available subtitle languages and excludes live chat.
- Metadata depends on the source and file. It can include a creator, title, description, date, dimensions, duration, codec, camera and original capture time. The source link in exported metadata omits its query and fragment. Paths, descriptions, files and web pages can still reveal private information.
- On Android, use [Verify archive folder](#verify-an-archive-folder). On Linux, open its folder and run `sha256sum -c SHA256SUMS`. Cove’s library checks the cataloged media. Keep the entire archive folder if you want the original sidecar files as well. Library backups export their own metadata and manifests.

**File name template** and **Subfolder template** accept `{name}`, `{creator}`, `{title}`, `{site}`, `{date}` and `{id}`. For example, use `{creator}/{date}` for the folders and `{title} - {id}` for the file name. Cove retains the extension. The date and ID belong to the transfer. Folder templates support up to four levels. With a link on Home, enable **Use only for** to remember options for that host.

**Skip already downloaded** uses the source item and destination to avoid another download. Changing the template or enabling Archive mode starts a separate record of saved items. **Reuse identical files** checks the bytes of an existing copy in the same storage location before sharing its file reference. Reuse is off for recordings and Archive mode. Removing a shared file outside Cove affects every reference to it.

## Choose a video quality

Cove measures each label with the current Android font scale. The yt-dlp and Streamlink controls can use two columns on phones, a single column for larger text, or a single row on wide screens. Selecting a quality keeps the positions stable.

<p>
  <img src="screenshots/quality.png" width="38%" alt="Two rows of quality controls at phone width">
  <img src="screenshots/quality-large.png" width="26%" alt="Quality buttons at 170 percent text scale">
</p>

## Check and organize

Open **Library** to search by words in a name, title, creator, host, date, collection, tags or checksum. Tap an item to play or view supported media, inspect details, mark a favorite or edit tags. Long-press to select several items. **Similar** compares small image fingerprints when available. Similarity can produce false matches and never deletes anything.

- **Verify all** reads files again and compares their sizes and SHA-256 values. A changed file keeps its original baseline. An unavailable file may need a storage grant or a connected provider. A checksum records byte changes. It cannot establish that a source was authentic.
- **Download again** on an eligible damaged item requests another copy using the saved source. This can fetch a collection or a newer version. Old links can expire. To recover exact bytes, restore a verified backup. Live events cannot be recreated from a URL.
- Tap the chart icon for **Library health**. Review flagged files, see cataloged bytes by media type and inspect the past seven days of additions. The duplicate estimate counts separate file references with identical checksums, excluding known damaged files. A shared URI counts once. Tap a source to filter the library.
- **Library health → Storage and checks** lets you set a library size limit in MB or schedule daily verification. The limit applies to download estimates for cataloged media. Temporary files, metadata and backups need additional space. Android can display storage alerts if notifications are allowed.
- Clearing download history removes associated partial files. **Remove** in Library forgets the selected entries and excludes them from future backups. Neither action deletes finished originals.

Use **Library → +** to link files through Android’s document picker. Linked files stay where they are, and Cove needs continued read access. You can also enter an HTTPS address to save a static MHTML snapshot through Android WebView. JavaScript, local files and content access are disabled. Dynamic pages, sign-in flows and embedded media may be incomplete.

## Read a file’s history

Tap a library entry and choose **File history**. The most recent result appears first. If a file has changed, compare its recorded and observed sizes and SHA-256 values. Changes can have the same size as the original. **Verify** reads the file again while keeping the original baseline.

- **First checksum recorded** establishes a baseline when an older entry had none. **Verified** means the bytes matched the recorded checksum and size at the time of the check.
- **Missing** means the provider could not find the file. **Unavailable** can mean a permission, connection or storage problem. Reconnect the provider or use [Find moved files](#find-moved-files).
- **Reconnected in folder** and **Repaired from snapshot** record successful changes to the link for that entry. The previous file is left alone.
- Cove stores up to 20 recent results per entry on this device. Repeated identical results share a row with a count and dates. After upgrading, only the latest previously dated check can be carried over. Removing a library entry clears its history. Backups, sync and file reports omit this timeline.

## Export verified copies to a folder

Use this when you want plain media files for a computer, another app or an external drive. Copies are **unencrypted**. For a protected backup with library metadata, use [Backup and restore](#back-up-and-restore).

1. In **Library**, press and hold a file and select the entries to export. Use **Select all** to include every file in the current view.
2. Tap **Verify** and wait for the check to finish. Fix missing or changed files before exporting, or clear them from the selection.
3. Tap **Copy to folder** and check the total size. Pick an Android folder with enough space. Cove creates a new subfolder and numbers each file to keep duplicates separate. It checks the source as it copies, then reads the destination and checks its length and SHA-256. Reading remote copies again may use data.
4. Wait for the success message. After every copy passes, Cove writes and checks **SHA256SUMS**. To check the folder later, use **Library health → Verify archive folder** or run `sha256sum -c SHA256SUMS` inside it on a computer. Some providers name the file `SHA256SUMS.bin`.

A stopped or failed export can leave files in the new folder. Keep your originals and treat an incomplete folder as unverified. Each selection can contain up to 10,000 verified files. Library metadata, settings and sidecar files are excluded.

## Verify an archive folder

Choose **Library health → Verify archive folder** and select one Archive mode folder, at the level containing `SHA256SUMS`. This is a read-only check. It uses the files listed by the Android storage provider and keeps no new folder permission. A cloud provider may need to transfer the full contents.

Cove compares the listed SHA-256 values for media, descriptions, source details, thumbnails and subtitles. **Missing** files were absent from the listing. **Unreadable** files were listed but could not be read. **Changed** files had different contents. **Unlisted** files are extra and remain unchecked. Keep an independent copy of the manifest. A modified file and a modified manifest can agree.

This tool accepts plain UTF-8 lists with relative names in the format Cove writes, up to 4 MiB or 50,000 listed files. For a backup ZIP or an incremental snapshot, use [Backup and restore](#back-up-and-restore).

<p>
  <img src="screenshots/file-history.png" width="34%" alt="First checksum recorded for a file imported from an older version of Cove">
  <img src="screenshots/archive-check.png" width="34%" alt="Android archive check distinguishing a changed description, missing source and unlisted file">
</p>

## Link a verified archive

If you moved an Archive mode folder to another phone, you can rebuild library entries from its media and sidecars without returning to the original site. Linking keeps the files in place. A cloud provider may transfer the files for verification.

<img src="screenshots/link-archive.png" width="34%" alt="Choosing Harbour.png from two verified archive files before linking it in Cove">

1. Open **Library health → Verify archive folder** and select the folder containing `SHA256SUMS`. Wait for verification to finish.
2. Choose **Review files to link**. This appears when every listed checksum matches and the manifest includes `metadata.json`. Unlisted files are ignored.
3. Check the file names, creators and source sites. Tap a row to include or exclude it. Cove skips existing file references, identical copies and unsupported types. To reconnect existing missing entries, use [Find moved files](#find-moved-files).
4. Tap **Link** with the selected count. Cove checks the checksum list and metadata again, then re-reads each selected file. If the library or the checked contents changed, verify the folder again. Linking adds entries and leaves their original files in place.

Cove retains read access to the chosen folder only when linking. Keep it available. Linked files can be included in backups and sync. Cove retains the original capture time, title, creator and source where available. Only HTTP and HTTPS addresses without embedded credentials are eligible. Query strings and fragments are removed. The archive cannot supply storage locations or app settings.

The metadata limit for linking is 4 MiB. If the metadata is unavailable or inconsistent, you can still use **Scan a folder** to link supported media without recovering the original metadata. Checksums confirm agreement with the manifest. They cannot establish ownership, authenticity or the safety of a source link.

## Find moved files

When you rename a folder, switch SD cards or reconnect a storage account, **Library → + → Scan a folder** can find the original bytes. After verification flags an entry as missing or unavailable, **Library health → Find moved files** opens the same scan.

1. Choose whether to include subfolders, then tap **Choose folder**. Prefer the smallest folder that contains your collection. Cove verifies the library, then reads supported files in the selected folder. A cloud provider may download each file. Large scans can take time and use data.
2. Review the number of matches, new files, duplicates and unreadable files. Matching requires the original SHA-256 value and byte count. A name alone cannot reconnect a file. Changed entries keep their current link so you can investigate. Entries without a recorded checksum cannot be matched.
3. Check **Link new files** before applying. Turn it off to reconnect only missing files. If there are only new files, it starts enabled. Review the choice carefully if you have scheduled backups or sync.
4. Tap **Apply changes**. Cove reads the chosen files again and saves read access to the folder. Reconnected entries keep their names, sources, tags, favourites and collections. Multiple entries with identical contents can share one file. The scan never moves or deletes media. If the library or files changed during review, scan again.

## Check files on another device

1. On your original device, choose **Library → Library health → Export file report → JSON**. Include all entries for a full review. Save the report somewhere safe. Even without optional details it contains file names, sizes and checksums.
2. On the other device, choose **Library → Library health → Check a file report**. This works with an empty library. Select the original JSON report and then the folder containing the copied media.
3. Wait for Cove to read the supported files in the folder and its subfolders. Cloud providers may download files as Cove checks them. This is a read-only comparison. It does not add files to the library, change the report or move media.
4. Use **Needs attention** to see entries with no matches or no recorded checksum. Turn the filter off to review the matching files too. You can search by original name, current name or the beginning of a recorded SHA-256.

<img src="screenshots/file-report-check.png" width="34%" alt="Cove compares a copied collection against a JSON file report and recognizes a renamed video">

A match requires the same byte count and SHA-256. The original path is irrelevant, and one file can match several entries. A missing match means Cove could not confirm those bytes among the files it could read. Check access and the selected folder before assuming the copy is lost.

Use a trusted report exported from Cove. Reports are limited to 50,000 entries and 32 MiB. Use **Verify archive folder** for Archive mode folders with SHA256SUMS instead. Use **Backup and restore** for ZIPs.

## Export a file report

Run **Verify all**, then open **Library health → Export file report**. Select CSV for a spreadsheet or JSON for scripts. **Only flagged files** limits the export to changed, missing and unavailable entries. The default report covers the whole library, regardless of search filters.

Each row includes the local entry ID, name, media type, recorded byte count and SHA-256, latest check result, and UTC dates for addition and verification when known. A changed entry shows the original checksum. **Include more details** adds the creator, collection, tags and source host. Cove omits the source URL and storage URI fields. Names and tags can still contain sensitive information. Reports are unencrypted and contain no media.

JSON uses a top-level `schema` version and an `items` array. Choose JSON when you need exact text. CSV replaces control characters with spaces and prefixes formula-like cells with an apostrophe to prevent spreadsheet evaluation.

<p>
  <img src="screenshots/folder-review.png" width="34%" alt="Reviewing two new files and a skipped duplicate">
  <img src="screenshots/file-report.png" width="34%" alt="Choosing CSV or JSON and deciding which details to include">
</p>

## Follow a source

Choose **Sources → Add source** and paste a gallery, playlist, RSS/Atom feed or stream URL. Pick a one-time delay or repeat interval. You can require charging, an unmetered network or an overnight start between midnight and 6 am local time.

- Disable **Save new items** to monitor only. When saving is on, the first check includes existing items. Gallery and playlist checks compare up to 100 preview entries by identity, title and available metadata. Depending on the source this can include dimensions, duration, publication dates, size, creator and description. Saving uses the download engine and its duplicate tracking.
- Feed checks accept up to 200 entries from an HTTPS feed up to 2 MB. The feed host is allowed by default. Add trusted enclosure hosts explicitly. Use the final feed URL because the feed reader rejects redirects.
- Open **Change history** to review up to 20 recent changes. Each entry includes totals and sample titles. An unlisted item might have moved outside the preview. Cove keeps your local copies. Changes to the underlying bytes may go undetected if listing details stay the same.
- On a gallery or playlist with automatic saving enabled, turn on **Save edited items** to request a fresh copy when details change. A title edit alone may trigger a download. A comic archive is saved as a whole. Feed checks already follow edited entries when saving is on.
- Automatic retries use increasing delays. Set them to **Off** in Sources to disable them. Android controls when background jobs run and can interrupt them. For time-sensitive captures, start a manual recording.

## Record and recover

Choose **Streamlink → Record live stream** in Download options. Set the total duration, a part length, both or neither. A blank duration leaves the recording running until the stream ends or you finish it manually. Use **Finish and save** in the queue or notification.

When splitting is enabled, Cove copies compatible streams into MPEG-TS parts. Video cuts follow keyframes, so part lengths can vary. Reconnects can create separate files and gaps. Cove attempts up to three reconnects for an interrupted live source. If a codec cannot be split, try recording without a part length.

After an interruption, use **Retry** before clearing history. Cove checks for a local capture first and attempts to save complete media packets. Recovery depends on the bytes already written. Discarding the unfinished part leaves earlier completed parts intact.

## Back up and restore

For a WebDAV server on your home network, Android 17 and newer require local network access. Select **Settings → Local network access** before running a backup or scheduling a job. The permission is optional for servers on the public internet.

For a self-contained backup, select **Full ZIP**. This format also opens existing Cove 2.0 backups.

1. Select items in Library and tap the backup icon, or use **Settings → Backup and restore** for the full library.
2. Choose an Android folder or an existing HTTPS WebDAV directory. WebDAV uses a new file name, a streamed PUT and a GET for verification. Use the final directory URL and an app password. Redirects are disabled. Allow for the extra read traffic.
3. Enter a unique passphrase of at least 12 characters twice for AES-256 ZIP encryption. Store it separately. Without a passphrase the archive is readable by anyone with access. Encryption leaves entry counts, sizes and extensions visible.
4. For an encrypted full backup, **Include app data** adds appearance, download defaults, retry and library limits, saved links, history and subscriptions. This can include full URLs with private parameters. Provider credentials, folder grants, site rules, partial files and installed engine updates are excluded.
5. Tap **Create backup** and keep the screen open through verification. Cove checks source bytes and reads the saved ZIP back. Keep the previous known-good backup if verification fails.
6. To check an existing full backup, enter its passphrase if encrypted. Select **Choose ZIP to verify** or enter the WebDAV file name and select **Verify WebDAV ZIP**. Cove streams the whole archive, checks media against their recorded hashes and validates the manifests. It reports the file count, media size and presence of app data. This check writes no media and applies no settings. Keep a second copy and test an actual restore periodically.
7. To restore a trusted Cove ZIP, provide its passphrase if needed, then choose the file or enter its WebDAV file name. Cove verifies the manifests and adds copies in **Downloads/Cove/Restored**. Restoring can duplicate existing files. Imported subscriptions start paused. Review settings and grant access to folders again.

Cove uses a [BagIt 1.0](https://www.rfc-editor.org/rfc/rfc8493) layout with SHA-256 payload and tag manifests. The ZIP includes numbered media files in `data/media/` and matching JSON in `data/metadata/`. The reader expects Cove’s layout. A backup is limited to 50,000 entries and 16 MiB of combined item metadata. Split very large collections into smaller selections.

## Restore selected files from a full ZIP

<img src="screenshots/zip-browser.png" width="34%" alt="Selecting one file to restore from a full ZIP">

1. In **Settings → Backup and restore**, choose **Full ZIP**. For WebDAV, specify the directory and ZIP file name. Enter the archive passphrase if encrypted.
2. Tap **Choose files to restore**. Confirm the read, then choose the local ZIP if prompted. Cove verifies the whole archive before showing its media. If there is only app data, use the full restore action instead.
3. Search by file name, title, creator or collection. Tap rows to select them. Changing the search keeps your choices. Check the count and total media size at the bottom, including selections hidden by the current search.
4. Tap **Review**, [check space and duplicates](#review-a-restore), then choose **Restore copies**. Cove reads the entire archive a second time and compares it with the version you reviewed. If the backup changed, review it again. Only selected files are published to **Downloads/Cove/Restored** and added to Library. App settings are left alone, even if the ZIP contains app data.

For a remote backup, budget for two full reads of the ZIP. The displayed size covers the selected media. For frequent selective restores, [incremental backups](#incremental-backups-and-repair) can read only the required media objects.

## Review a restore

<img src="screenshots/restore-plan.png" width="32%" alt="Review storage and deselect verified library matches before restoring">

In **Backup and restore**, choose **Choose files to restore** for a full ZIP or an incremental snapshot. Select files, then tap **Review**. The estimate includes every copy you select, even if several entries share a backup ZIP.

- Check the expanded size and the current free space. If Cove detects a shortage, edit the selection or free up space first. Leave some extra room for system storage and other apps.
- **Repeated names** counts additional selections with the same original name ignoring case. **Repeated content** counts extra copies with the same size and SHA-256.
- **Deselect library matches** removes files matching library entries marked verified at their last check. This uses stored results. If you have moved or edited files, run **Verify all** first. No file is skipped automatically.
- Tap **Restore copies** to add the selected files to Downloads/Cove/Restored. Existing files and app settings stay in place. Android may adjust names for files that already exist. A full ZIP is read again during restore, including files you did not select.

## Select copies of missing or changed files

<img src="screenshots/recovery.png" width="32%" alt="Select matching backup files using results from the last library check">

1. Run **Library → Verify all**. If a folder is unavailable, reconnect it and check again. Cove keeps unavailable entries separate from missing files.
2. In **Backup and restore**, open a full ZIP or an incremental snapshot with **Choose files to restore**. If the library has missing or changed entries, tap **Missing or changed** above the list.
3. Review the counts. Cove looks for matching SHA-256 and size across the entire catalog, including entries hidden by a search. An entry without a checksum cannot be matched by name alone. A catalog match still needs to pass verification during restore.
4. Tap **Add to selection**. Cove keeps your manual choices, clears the search and adds at most one copy per distinct match. It prefers the original name when several backup entries share a checksum and size.
5. Adjust the checked rows, tap **Review**, then **Restore copies**. Cove verifies each new file and adds it to the library. Existing originals and library entries stay unchanged. To reconnect existing library entries instead, use **Repair from snapshot** with an incremental backup.

## Restore from a file report

<img src="screenshots/report-selection.png" width="32%" alt="Review distinct report matches and missing entries before selecting backup copies">

A Cove JSON file report can serve as a selection list for an existing backup. This works on a new device without the original library.

1. On the original device, run **Library → Verify all**. Open **Library health → Export file report** and save a JSON report somewhere you can access on the new phone. Keep the actual backup too. The JSON file contains no media.
2. On the new phone, open **Backup and restore**. Locate your full ZIP or incremental snapshot, provide its passphrase if needed and choose **Choose files to restore**.
3. Tap **Select from JSON report** and choose the report. Check the number of distinct matches and the counts for missing checksums or absent entries. Cove matches SHA-256 and size across the entire backup. One selected copy can cover several report entries.
4. Tap **Add to selection** to keep existing choices and add the matching files. Adjust the selection, then tap **Review** to check the space needed. If everything looks right, tap **Restore copies**.

The report never tells Cove where to read or write files. Names and metadata for restored copies come from the backup. Cove checks every restored file before adding it to the library. The report limits are the same as for [checking files on another device](#check-files-on-another-device).

## Incremental backups and repair

Use **Settings → Backup and restore → Incremental** for a growing collection. A dedicated folder per device makes it easier to keep all the files together.

1. Choose an Android folder or enter an HTTPS WebDAV directory. If you want encryption, set a passphrase before the first snapshot. Keep using the same passphrase for that set.
2. Tap **Create snapshot**. Cove writes a media ZIP for each unique checksum and a dated snapshot ZIP containing the catalog. Later snapshots compare against the last successful index recorded on this device. Editing tags or renaming a file does not require another upload of its media.
3. To recover on another phone, select the same folder, enter the passphrase if used, then **Browse snapshots** or type a snapshot file name. The browser lists up to 60 recent indexes. Each index describes a complete point in time, so earlier indexes are unnecessary for restoring a later one.
4. Tap **Choose files to restore** to see names and sizes before downloading media. Search by name, title, creator or collection. Selections stay checked across searches. Tap **Review** to [check space and duplicates](#review-a-restore), then **Restore copies**. This adds verified copies and leaves app settings unchanged. To recover everything, use **Restore snapshot** instead.
5. Choose **Verify snapshot** for a full read and SHA-256 check of the referenced media. This downloads remote media for verification without adding it to your library. Routine updates check availability and size where supported and verify new writes. Same-size corruption requires a full read to detect. For media uploaded by Cove 2.6 or later, verification and recovery also check the entire media ZIP, including headers and directory bytes. Objects reused from older snapshots keep their original media checksum. To record ZIP checksums for every file, choose **Start a new set** when creating a new snapshot and allow space for a second full copy.
6. To recover damaged library entries, run **Library → Verify all**. Select a snapshot in **Backups**, then **Repair from snapshot**. Only changed or missing entries with a known matching SHA-256 and length can be repaired. Cove checks the replacement in **Downloads/Cove/Restored** and updates the library reference, preserving your tags and favorites. Existing originals stay where they are. For unavailable documents, reconnect the provider or restore access first.

<img src="screenshots/snapshot-files.png" width="32%" alt="Search a snapshot by file, creator or collection and select individual copies to restore">

**Keep the entire backup folder together.** A snapshot ZIP refers to shared `cove-media-*.zip` files. Deleting one media ZIP can break many snapshots. Removing an item from Library leaves earlier snapshots intact. New or interrupted uploads can leave unreferenced files. Use **Start a new set** to re-upload the library after losing the previous index or changing the passphrase. Keep the old set until you have checked its replacement.

For WebDAV, use a server that supports HTTPS GET, streamed PUT and HEAD. Folder browsing uses a depth-one PROPFIND request. Cove checks WebDAV response statuses and duplicate backup names before listing snapshots, reviewing storage or syncing. If the provider reports a partial listing, check folder access and server limits, then try again. If listing is unavailable, enter the exact snapshot name. Android folder providers need persistent access, stable file names and directory listings. Full ZIP and incremental backups run in one direction. For exchanging new media between devices, use Sync.

### Daily backups

Choose the backup mode, destination and encryption settings. **Enable daily checks** saves the schedule, including credentials protected by Android Keystore. Use **Replace schedule with these settings** after changing the options. Daily jobs run while charging on an unmetered network, subject to Android scheduling. Full backups run on catalog or included app data changes. Incremental checks can also replace missing or truncated objects when the local source still matches. **Daily integrity check** in Library is a separate option.

To opt into automatic recovery, enable **Repair from the last snapshot** before saving an incremental schedule. Cove checks the local library first, then attempts recovery using the last successful snapshot for that destination. It never replaces changed originals. You can turn off automatic backups at any time.

## Review snapshot verification results

Choose **Settings → Backup and restore → Incremental**, select a snapshot and tap **Verify snapshot**. Cove reads the media ZIPs, so verification of a remote folder can use significant data. The report opens automatically when it finds issues. After a successful check, tap **View verification report** to see the results.

<img src="screenshots/snapshot-audit.png" width="34%" alt="Snapshot verification report showing missing and failed backup files">

- **Verified** means the media matched its original SHA-256 and size. When a checksum for the whole ZIP is available, Cove checks it too.
- **Missing ZIP** means the provider could not find that object. **Couldn’t open ZIP** means Cove could not establish a readable connection to it. Check folder access and availability.
- **Verification failed** means a ZIP opened but could not be read and verified completely. Retry with a reliable connection before concluding a file is damaged.
- **Skipped after connection failure** means a network failure prevented the remaining checks. Reconnect and run verification again.

The summary counts unique ZIPs. The list includes every file that depends on each ZIP. Search by file name, media ZIP or the beginning of a recorded SHA-256. Turn off **Needs attention** to show successful checks too. If the index itself cannot be read, check the passphrase and folder. Cove cannot produce a reliable file list without opening the index.

**Export CSV** saves the complete report, including rows hidden by a filter. The file contains snapshot and media ZIP names, expected byte counts, original SHA-256 values, results and the UTC completion time. Keep it private. Verification leaves the backup and library unchanged.

## Review backup check history

Go to **Backup and restore → Check history** for the latest 30 backup checks on this device, newest first. The history covers **Verify snapshot**, full ZIP verification and scheduled media batches. It does not include library checks, restores or automatic checks while writing a new backup.

- **Verified** means this check completed successfully. A scheduled check only covers one batch. Verify the snapshot manually to check all its media at once.
- **Needs attention** means one or more media ZIPs did not pass the snapshot check. Verify the snapshot again to see a file-by-file report.
- **Stopped** or **Couldn’t finish** means the check did not complete. Check access and try again. **No completion recorded** may mean a check is running, Android interrupted the app or Cove could not save the result.

Cove records the start time, type, outcome and counts. The list omits file names, checksums, locations, URLs and credentials. It cannot identify a particular backup or guarantee that files stayed intact after the check. **Clear check history** removes the summaries. Daily checks, backup data and library files stay in place.

<img src="screenshots/backup-check-history.png" width="34%" alt="Recent snapshot, scheduled media and full ZIP checks">

## Rebuild a damaged backup from local files

1. Open **Settings → Backup and restore → Incremental**, choose a trusted backup folder and enter the original passphrase if needed. Select a snapshot and tap **Verify snapshot**.
2. Check which files have a **Missing ZIP** or **Verification failed** result. If any ZIPs were skipped or could not be opened, restore access and repeat verification first. Check that your original files are in the library. Use **Library → Verify all** to update their status.
3. Choose **Rebuild backup** in the report. Review the transfer warning carefully. Cove will read the snapshot again and upload verified local copies to this folder. Cloud storage can use significant data. Allow temporary space for the largest replacement.
4. After the operation, use **Verify snapshot** on the newly selected snapshot. Its name is different. The original index, older ZIPs, local files and settings stay in place.

Cove compares the local bytes against the recorded SHA-256 and size before uploading. Multiple entries that share content can use the same replacement. A rebuilt index keeps the original file details, passphrase protection and any encrypted app data. Rebuilding an older or partial snapshot leaves the current full-library schedule pointing to its own recovery point.

If verification, a source read or a transfer fails, wait for storage access to return, locate missing originals and try again. Some newly uploaded ZIPs may remain in the backup folder after an interruption. Keep them until you know which snapshots depend on them.

## Verify backup media on a schedule

1. Choose **Settings → Backup and restore → Incremental** and configure the folder or WebDAV directory, credentials and archive passphrase.
2. Turn on **Verify backup media daily**. Select **Enable daily checks**, or replace your existing schedule. Check the other options before you confirm. Schedules created in earlier versions keep their original behavior until you replace them.
3. Check the daily backup result on the Backups screen. A scheduled run reads up to 16 unique media ZIPs in the current full-library snapshot, aiming for 256 MiB. A larger ZIP can run by itself and exceed that allowance. An automatic check requires charging and an unmetered connection. A manual retry can use your current connection.
4. When a read succeeds, Cove saves its place and moves to the next media ZIP. An interruption leaves the first unfinished file for a later run. At the end of the list the next run starts from the beginning. New snapshots can change the list and its order. The reported position describes the current snapshot.

<img src="screenshots/daily-verification.png" width="34%" alt="Daily backup result after checking two media ZIPs on Android 10">

The check uses the same verification as **Verify snapshot**. It validates the original media checksum and, where recorded, the entire ZIP checksum. A failure stops the batch. Restore access or inspect the affected backup, then use **Retry daily backup**. Turn on **Failure alerts** for a notification. To check every file in one pass, choose **Verify snapshot** manually.

Opening a backup for verification leaves the stored data unchanged. **Repair from the last snapshot** is a separate option for damaged local files.

## Compare a snapshot with your library

Use **Settings → Backup and restore → Incremental** to choose a folder or WebDAV directory. Enter the archive passphrase if needed, select a snapshot with **Browse snapshots**, then tap **Compare with library**. The report covers the entire library, even if you opened Backups from a selection.

<img src="screenshots/snapshot-coverage.png" width="34%" alt="Snapshot coverage report showing a new file and a repair candidate">

Cove reads the snapshot index and checks the storage listing twice. It compares each entry’s recorded SHA-256 and byte length with the snapshot and checks the listed size of the corresponding media ZIP. Renaming a file or changing its tags does not break a match. Two library entries can share one backup file.

Search by file, creator, tag or status. Turn on **Needs attention** to hide ordinary matches.

| Status | What to do |
| --- | --- |
| Match listed | The backup ZIP is listed at the expected size. Verify the snapshot before relying on it. |
| Repair candidate | The local copy was last marked changed or missing and the recorded original has a match. Use **Repair from snapshot** to recover a verified copy. |
| Check access | Restore the provider grant or choose a separate copy to restore. |
| No match | Try a different snapshot or back up this file. |
| No checksum | Run **Verify all** in Library. |
| Backup file missing or Backup size changed | Check access, try another backup or create a new set. |
| Size unknown | The provider listed the file without its length. Use **Verify snapshot** to check the bytes. |

The report also counts unique file contents recorded only in the snapshot. Use **Choose files to restore** to find older copies. Comparison leaves your files and settings unchanged. It does not read media or detect same-size corruption. Run **Library → Verify all** to refresh local health and **Verify snapshot** to check backup contents.

### Scheduled recovery points

Backups opens the most recently saved snapshot. On Cove 2.8 and later a snapshot of a selection leaves the previous full-library snapshot in place for daily backups and repairs. The first scheduled incremental check after upgrading writes a full index even when the library looks unchanged. Keep the previous snapshots until you verify the new one. Existing media can be reused when its recorded identity and size match.

## Review storage

### Local duplicates

Run **Verify all** in Library, then open **Library health**. If multiple entries match, select the duplicate estimate or **Review shared file references**. Cove groups unflagged entries by recorded SHA-256 and size, largest estimated additional copies first.

**Separate locations only** hides groups where all entries point to the same storage URI. Tap a group to search the library for that checksum. Search can also find flagged entries with that original checksum. Two distinct Android URIs can refer to the same physical file, so actual disk use can differ. Removing a library entry does not free space occupied by its media.

### Backup folders and WebDAV

<img src="screenshots/backup-storage.png" alt="Sample backup storage report with a missing ZIP and a ZIP with no visible reference" width="34%">

1. In **Settings → Backup and restore**, choose **Incremental** or **Sync**. Select the dedicated Android folder or enter the HTTPS WebDAV directory. Enter the passphrase if the records are encrypted. All snapshot and sync records in the directory must be readable using the same settings.
2. Choose **Review backup storage**. Cove reads every visible snapshot and sync index, including older snapshots outside the recent list. It compares references to the directory listing and checks again for changes before returning the report. It reads no media ZIP payloads and makes no changes.
3. Review the counts, then use a filter to inspect each type of finding. A reference is one entry in a snapshot or sync record. Several references can point to one ZIP. The total counts listed media ZIPs once each, excludes indexes and full backups, and omits sizes the provider could not report.

| Finding | What to do |
| --- | --- |
| Missing media ZIP | Check that the folder is available and the listing is complete. Verify the affected snapshots and keep another known-good backup. |
| Unexpected ZIP size | The provider reports a different size than the record. Verify the snapshot before relying on it. |
| No visible reference | Keep the ZIP. A transfer could still be in progress or a reference could be hidden or renamed. |
| Separate copy in use | Two ZIPs describe the same original contents. Each has a reference, so keep both. |

The review stops if an index is unreadable, the folder listing changes during review or records disagree about the same object. The review supports up to 5,000 indexes and 100,000 referenced media ZIPs. A WebDAV server must support directory listings with PROPFIND. The review cannot confirm file contents or see records the provider hides. Use **Verify snapshot** for a full content check.

## Check scheduled jobs

**Settings → Backup and restore** shows the last successful check and latest result for each enabled backup or sync schedule. A successful check can mean there was nothing new to send. Periodically verify a backup or test restoring a sample to make sure the copy is still usable.

Enable **Failure alerts** to receive one notification per problem until the next success. Android must allow notifications. The alert omits paths, file names, server addresses and error details. Open it to see which task failed. You can leave the alert off and review the same status inside Cove.

After correcting the problem, tap **Retry daily backup** or **Retry daily sync** and confirm. A retry uses the saved schedule and current network, including mobile data. It can perform configured repairs or exchange new files. Editing the fields on screen only takes effect after you save a replacement schedule.

## Two-way media sync

Use **Settings → Backup and restore → Sync** to exchange new files between Android devices. Keep a separate backup for recovery. Sync collects files from every device that shares the folder.

1. Choose a dedicated folder through Android’s picker or enter an HTTPS WebDAV directory. It must be accessible from both devices. A shared provider must support folder listings, reads and writes, including PROPFIND for WebDAV.
2. Create a unique passphrase with at least 12 characters. Enter it twice and store it separately. Use the same passphrase on every device. Only share the folder and passphrase with devices you trust.
3. Tap **Review changes**. Cove verifies your local files and reads the encrypted lists in the shared folder. Review the counts, byte totals and sample names for **Send** and **Receive**. Your first sync can send your whole verified library.
4. Tap **Sync now**. New media and its initial metadata are encrypted with AES-256 ZIP protection. Incoming files are checked and saved in **Downloads/Cove/Restored**. Local originals stay in place. Set up the next device with the same folder and passphrase, then sync again on the first device to receive its additions.
5. For background transfers, select **Set up daily sync** and review the changes before enabling it. This authorizes future additions in both directions while charging on an unmetered network. Android Keystore protects the saved settings. Daily sync and daily backup have separate schedules.

<img src="screenshots/sync-review.png" alt="Reviewing two outgoing files and their total size before syncing on Android" width="32%">

**What stays local.** Two files with the same name and different contents both survive. Identical bytes are matched by SHA-256, so additional names for the same content do not create extra copies. Subsequent edits to tags and favourites stay on the device. Sync excludes engine settings, subscriptions, download history and credentials. Media metadata can still reveal private details.

**Removing an item can bring it back on the next sync.** Cove keeps the shared copy and never propagates deletions. Turn off daily sync before removing files you want to keep off your phone. A missing or changed entry with a known checksum stays flagged for repair. Use **Repair from snapshot** if you have a matching backup.

Each transfer adds new `cove-media-*.zip` files and publishes a `cove-sync-*.zip` list after checking the uploads. Keep the folder intact. Devices writing at the same time can create redundant uploads, which later scans match by content. If a folder changes during review, review again. A wrong passphrase or damaged list stops the operation. To change the passphrase, start in a new folder. Sync supports up to 50,000 unique files per folder and reads every sync list on each scan.

## Using other tools

| Tool | How it fits into the workflow |
| --- | --- |
| Media3 and Coil | Built-in playback, image previews and animated GIFs. Codec support varies by device. |
| NewPipe | Share a plain media link to Cove using Android’s share menu. Cove resolves the link through its own engines. |
| rclone, Syncthing and NAS software | Choose a local folder synchronized by another tool, a compatible Android document provider or an HTTPS WebDAV directory. |
| ArchiveBox and SingleFile | Link local HTML or MHTML files from other tools. Cove captures its own static pages with Android WebView. |
| ExifTool and MediaInfo | Use these externally for deeper inspection. Cove reads selected fields through AndroidX ExifInterface and Android’s media APIs. |
