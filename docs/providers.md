# Providers

The app uses only publicly documented endpoints.
**No behaviour on this page has been tested against a live service.** Tests use local fixtures written from the documents.

## AllDebrid (source)

Documentation: <https://docs.alldebrid.com/>

Authentication: `Authorization: Bearer`.

| Use | Request |
| --- | --- |
| Saved links | `GET /v4/user/links` |
| Ready magnets | `POST /v4.1/magnet/status` with `status=ready` |
| Magnet files | `POST /v4/magnet/files` with `id[]` |
| Download link | `POST /v4/link/unlock` with `link` |
| Delayed link | `POST /v4/link/delayed` with `id`, at most every 5 seconds and 60 times |

Download links are accepted only over HTTPS on `debrid.it`, `alldeb.ovh` or their subdomains.

## TorBox (source)

Documentation: <https://github.com/TorBox-App/torbox-sdk-dotnet>

Authentication: `Authorization: Bearer`.

| Use | Request |
| --- | --- |
| Library | `GET /v1/api/{torrents,webdl,usenet}/mylist`, first 1000 items |
| Download link | `GET /v1/api/torrents/requestdl` (and the `webdl` and `usenet` forms) with `redirect=false` |

The download link request puts the API token in the query string, as documented.
Files marked as infected cannot be selected.

## 1fichier (destination)

Documentation: <https://1fichier.com/api.html>

Authentication: `Authorization: Bearer`. HTTP/1.1 only.

| Use | Request |
| --- | --- |
| Upload server | `GET /v1/upload/get_upload_server.cgi` |
| Upload | `POST https://<server>/upload.cgi?id=<id>`, multipart field `file[]`, exact `Content-Length` |
| Receipt | `GET https://<server>/end.pl?xid=<id>` with header `JSON: 1` |

Documented limits that the app relies on: 300 GB per file, and upload status deleted after 2 hours.

A receipt counts only when it lists exactly one file, the size matches, and the link is HTTPS on `1fichier.com`.
In file names, the app replaces slashes, control characters and quotes with `_` and limits the name to 200 bytes.

## Unverified

| Topic | What we assume | If it is wrong |
| --- | --- | --- |
| Download hosts (AllDebrid) | Links use `debrid.it` or `alldeb.ovh`. | AllDebrid downloads are rejected. |
| Download hosts (TorBox) | The documented contract names no host, so any public HTTPS host is accepted. | A link on `http`, a private address, a port other than 443 or a redirect to another host is rejected. |
| `http` example link | The AllDebrid example shows `http`. The app rejects `http` and does not upgrade it. | AllDebrid downloads are rejected. |
| `get_upload_server` method | `GET` is accepted, not only `POST`. | Uploads cannot start. |
| Truncated upload | 1fichier discards an upload whose body ends before `Content-Length`. | A partial file could stay in the account. |
| `end.pl` timing and storage | The receipt is available right after the upload, and the file is stored once received. | A stored file could show as uncertain. |
| Link lifetime | A signed link stays valid for the whole transfer. | Long transfers fail. |
| Range requests | Not used. Every attempt starts at byte 0. | No effect today. |
| Header case | Header names are case-insensitive, including `JSON: 1`. | The receipt is not returned as JSON. |
