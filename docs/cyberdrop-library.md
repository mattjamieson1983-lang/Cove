# Cyberdrop-DL library

Cove can browse and import media already saved by Cyberdrop-DL. Run Cyberdrop-DL independently and point the Cove library provider at its completed download folders. The provider reads files from the folders you select. Cyberdrop-DL continues to manage its own downloads, authentication, settings, and history. [Cyberdrop-DL](https://github.com/Cyberdrop-DL/cyberdrop-dl)

## Host a library

Run [`tools/cyberdrop-library.py`](../tools/cyberdrop-library.py) with Python 3.10 or later on a POSIX host such as Linux or macOS. The provider uses the Python standard library. Choose a dedicated folder of completed files for each collection.

Set `COVE_MEDIA_TOKEN` in the provider’s environment to a randomly generated token. The token must contain 32–256 letters, digits, dots, underscores, tildes, or hyphens. `openssl rand -hex 32` generates one. Keep it in your password manager or service secret configuration and use it when connecting Cove.

Start the provider on localhost and publish it through your trusted HTTPS reverse proxy. The proxy should forward requests and their `Authorization` header to `http://127.0.0.1:8765` without changing the request path.

```sh
python3 tools/cyberdrop-library.py \
  --collection photos=/srv/cyberdrop/completed/photos \
  --collection clips=/srv/cyberdrop/completed/clips
```

For a direct HTTPS connection, supply a PEM certificate chain and key for the hostname your phone will use. The provider requires both files when binding outside localhost.

```sh
python3 tools/cyberdrop-library.py \
  --bind 0.0.0.0 --port 8765 \
  --certfile /path/to/cert-chain.pem --keyfile /path/to/private-key.pem \
  --collection photos=/srv/cyberdrop/completed/photos
```

Cove verifies the HTTPS certificate and uses the token only with the configured origin. The token grants read access to every configured collection. To rotate it, restart the provider with the new token and update Cove’s settings.

## Browse and import in Cove

1. Open **Settings → Download engines → Cyberdrop-DL library**. Enter the **Provider address**, such as `https://library.example.com` or `https://library.example.com:8765`, and the **Access token**.
2. Choose **Browse Cyberdrop-DL library** from the home screen and select a collection. You can also select **Cyberdrop-DL** in **Download options** and paste a collection URL such as `https://library.example.com/v1/collections/photos`.
3. Open **Preview** to pick files, or download the whole collection. The preview shows up to 100 files. Whole-collection downloads can page through up to 10,000 files, subject to Cove’s **Maximum files** option and available storage. Cove supports media filters, selected folders, skipping already saved files, cancelling, and retrying queued imports.

The provider exposes images, video, audio, and CBZ files from up to 100 configured collections. It skips hidden files and symbolic links. It checks that the file revision still matches before serving it. Cove discards an incomplete transfer and skips already saved files when you retry with **Skip already downloaded** enabled.

## Read-only API

Requests use `Authorization: Bearer <token>`. A collection ID uses letters, digits, underscores, or hyphens. The provider returns discovery, paginated metadata, and media bytes on these routes.

| Request | Response |
| --- | --- |
| `GET /v1/collections` | An object with `collections`, a list containing `id` and `title`. |
| `GET /v1/collections/ID` | An object with `title`, `files`, and `next`. Each file includes `id`, `name`, `size`, and `revision`. |
| `GET /v1/collections/ID/files/FILE_ID` | The file bytes. Supply the quoted revision in `If-Match`. A current response includes the same revision as its `ETag` and the file size as `Content-Length`. |

For collection metadata, use `cursor` (empty on the first request), `limit` (1–100), and `media` (`ALL`, `IMAGES`, or `VIDEOS`). Use the returned `next` cursor for the next page, or stop when it is null.
