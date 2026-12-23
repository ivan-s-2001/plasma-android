# JacRed adapter test fixture

`jacred/v2-movie.json` is a byte-for-byte copy of the sanitized fixture in
[the Jackett protocol tests](../../../../../jackett/src/test/resources/fixtures/README.md).
Source file: `providers/torrent-search/jackett/src/test/resources/fixtures/jacred/v2-movie.json`.
Keep both copies identical when updating the recorded response; the JacRed adapter test
retains the original request and result-count assertions without a test dependency on Jackett internals.
