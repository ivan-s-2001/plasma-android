# TorrServer fixtures

Captured from TorrServer `TorrServer` on 2026-11-16 using only freely licensed test torrents:

- `get-multi-file.json` — Sintel (Blender Foundation, CC-BY 3.0), WebTorrent test torrent
  `08ada5a7a6183aae1e09d831df6748d566095a10`: 10 subtitle files, `Sintel.mp4` (id 6), poster.
- `get-single-file.json` — Elephants Dream (Blender Foundation, CC-BY 2.5), found via jac-red.ru.
- `get-no-video.json` — Big Buck Bunny (CC-BY 3.0) as a single `.iso`: no playable file.
- `get-getting-info.json` — Caminandes magnet that got no metadata within 60 s.
- `add.json` — response to `add`.

`torrs_hash` and the opaque `data` field are removed; `title` is set to `plasma-tv probe`.
`list.json` is assembled from the same probe torrents in the observed `list` shape (no user library data).

- `settings-get.json` — assembled from the TorrServer `MatriX.152` sources
  (`server/settings/btsets.go`, field names are Go field names), not captured from a live server.
  The 11 typed values deliberately differ from the model defaults (review PILOT-Q1): a parse test
  then proves values come from the response, not from defaults. Field names unchanged.
- `settings-def.json` — a second, smaller `get` response with different values, used to prove
  `resetToDefaults` returns the server state after `def` (the second `get`), not a cached model.
