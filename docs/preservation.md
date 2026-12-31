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
- To check an archive on Linux, open its folder and run `sha256sum -c SHA256SUMS`. Cove’s library checks the cataloged media. Keep the entire archive folder if you want the original sidecar files as well. Library backups export their own metadata and manifests.

**File name template** and **Subfolder template** accept `{name}`, `{creator}`, `{title}`, `{site}`, `{date}` and `{id}`. For example, use `{creator}/{date}` for the folders and `{title} - {id}` for the file name. Cove retains the extension. The date and ID belong to the transfer. Folder templates support up to four levels. With a link on Home, enable **Use only for** to remember options for that host.

**Skip already downloaded** uses the source item and destination to avoid another download. Changing the template or enabling Archive mode starts a separate record of saved items. **Reuse identical files** checks the bytes of an existing copy in the same storage location before sharing its file reference. Reuse is off for recordings and Archive mode. Removing a shared file outside Cove affects every reference to it.

## Check and organize

Open **Library** to search by words in a name, title, creator, host, date, collection, tags or checksum. Tap an item to play or view supported media, inspect details, mark a favorite or edit tags. Long-press to select several items. **Similar** compares small image fingerprints when available. Similarity can produce false matches and never deletes anything.

- **Verify all** reads files again and compares their sizes and SHA-256 values. A changed file keeps its original baseline. An unavailable file may need a storage grant or a connected provider. A checksum records byte changes. It cannot establish that a source was authentic.
- **Download again** on an eligible damaged item requests another copy using the saved source. This can fetch a collection or a newer version. Old links can expire. To recover exact bytes, restore a verified backup. Live events cannot be recreated from a URL.
- **Storage and checks** shows usage by type, available space and a library size limit in MB. The limit applies to download estimates for cataloged media. Temporary files, metadata and backups need additional space. Android can display storage alerts if notifications are allowed.
- Clearing download history removes associated partial files. **Remove** in Library forgets the selected entries and excludes them from future backups. Neither action deletes finished originals.

Use **Library → +** to link files through Android’s document picker. Linked files stay where they are, and Cove needs continued read access. You can also enter an HTTPS address to save a static MHTML snapshot through Android WebView. JavaScript, local files and content access are disabled. Dynamic pages, sign-in flows and embedded media may be incomplete.

## Follow a source

Choose **Sources → Add source** and paste a gallery, playlist, RSS/Atom feed or stream URL. Pick a one-time delay or repeat interval. You can require charging, an unmetered network or an overnight start between midnight and 6 am local time.

- Disable **Save new items** to monitor only. When saving is on, the first check includes existing items. Gallery and playlist comparisons use preview keys and titles for up to 100 listed items. Saving uses the download engine and its duplicate tracking.
- Feed checks accept up to 200 entries from an HTTPS feed up to 2 MB. The feed host is allowed by default. Add trusted enclosure hosts explicitly. Use the final feed URL because the feed reader rejects redirects.
- A missing item may simply have moved outside the preview window. Cove keeps local copies. Comparisons detect listing changes and may miss remote edits that leave the listing unchanged.
- Automatic retries use increasing delays. Set them to **Off** in Sources to disable them. Android controls when background jobs run and can interrupt them. For time-sensitive captures, start a manual recording.

## Record and recover

Choose **Streamlink → Record live stream** in Download options. Set the total duration, a part length, both or neither. A blank duration leaves the recording running until the stream ends or you finish it manually. Use **Finish and save** in the queue or notification.

When splitting is enabled, Cove copies compatible streams into MPEG-TS parts. Video cuts follow keyframes, so part lengths can vary. Reconnects can create separate files and gaps. Cove attempts up to three reconnects for an interrupted live source. If a codec cannot be split, try recording without a part length.

After an interruption, use **Retry** before clearing history. Cove checks for a local capture first and attempts to save complete media packets. Recovery depends on the bytes already written. Discarding the unfinished part leaves earlier completed parts intact.

## Back up and restore

1. Select items in Library and tap the backup icon, or use **Settings → Backup and restore** for the full library.
2. Choose an Android folder or an existing HTTPS WebDAV directory. WebDAV uses a new file name, a streamed PUT and a GET for verification. Use the final directory URL and an app password. Redirects are disabled. Allow for the extra read traffic.
3. Enter a unique passphrase of at least 12 characters twice for AES-256 ZIP encryption. Store it separately. Without a passphrase the archive is readable by anyone with access. Encryption leaves entry counts, sizes and extensions visible.
4. For an encrypted full backup, **Include app data** adds appearance, download defaults, retry and library limits, saved links, history and subscriptions. This can include full URLs with private parameters. Provider credentials, folder grants, site rules, partial files and installed engine updates are excluded.
5. Tap **Create backup** and keep the screen open through verification. Cove checks source bytes and reads the saved ZIP back. Keep the previous known-good backup if verification fails.
6. To restore a trusted Cove ZIP, provide its passphrase if needed, then choose the file or enter its WebDAV file name. Cove verifies the manifests and adds copies in **Downloads/Cove/Restored**. Restoring can duplicate existing files. Imported subscriptions start paused. Review settings and grant access to folders again.

Cove uses a [BagIt 1.0](https://www.rfc-editor.org/rfc/rfc8493) layout with SHA-256 payload and tag manifests. The ZIP includes numbered media files in `data/media/` and matching JSON in `data/metadata/`. The reader expects Cove’s layout. A backup is limited to 50,000 entries and 16 MiB of combined item metadata. Split very large collections into smaller selections.

**Enable daily checks** schedules full snapshots when the catalog or included app data changes. **Daily integrity check** is a separate option in Library. Both run while charging on an unmetered network, subject to Android scheduling. Cove stores scheduled backup settings and passwords with Android Keystore protection. Previous snapshots remain in place. Check available storage and remove obsolete backups yourself after verifying a replacement.

## Using other tools

| Tool | How it fits into the workflow |
| --- | --- |
| Media3 and Coil | Built-in playback, image previews and animated GIFs. Codec support varies by device. |
| NewPipe | Share a plain media link to Cove using Android’s share menu. Cove resolves the link through its own engines. |
| Cyberdrop-DL | Import completed collections from a [separate HTTPS provider](cyberdrop-library.md). |
| rclone, Syncthing and NAS software | Choose a local folder synchronized by another tool, a compatible Android document provider or an HTTPS WebDAV directory. |
| ArchiveBox and SingleFile | Link local HTML or MHTML files from other tools. Cove captures its own static pages with Android WebView. |
| ExifTool and MediaInfo | Use these externally for deeper inspection. Cove reads selected fields through AndroidX ExifInterface and Android’s media APIs. |
