# Search fixtures

`jacred/` — real responses of the public JacRed instance `jac-red.ru` (version `3.19.0-oss`,
captured 2026-11-16), reduced to a few items. Field shapes, titles, sizes, seeders, `info` and
`ffprobe` are kept verbatim. Anonymized: every info-hash is replaced by a synthetic SHA-1, magnet
trackers by `tracker.example.invalid`, tracker page links by `https://tracker.example.invalid/details/N`.
The magnets therefore do not resolve to real torrents. Regenerate with a sanitizer that does the same.

- `v2-movie.json` — `api/v2.0/indexers/all/results?Query=Interstellar`
- `v2-series.json` — same endpoint with `title`, `title_original`, `year`, `is_serial=2` for a series
- `v2-empty.json` — answer for a query with no matches (HTTP 200)
- `conf.json` — `api/v1.0/conf` (`apikey` there is a flag name, not a key)

`jackett/v2-synthetic.json` — **synthetic**, written from the Jackett `ReleaseInfo` JSON schema
without access to a live Jackett server. Contains only placeholder hosts and `FIXTURE_API_KEY`.
Replace with a captured, anonymized response once a Jackett endpoint is available.
