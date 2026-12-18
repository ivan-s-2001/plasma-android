# Protocol v1 golden fixtures

All credentials are fixture-only: `<test-secret>` and PIN `0000` are synthetic markers,
never usable credentials. UUIDs, source IDs, playback session IDs and titles are synthetic.
JSON is UTF-8; requests and responses are paired by command type in `commands/`.
Additional playback action requests share the `playback.command.response.json` result DTO.
Command/event fixtures do not define transport lifetime or feature policy.

`pair/` defines JSON bodies for the non-command `POST /api/pair`: one six-digit
code or the token from `#pair=`, HTTP 200 with a JSON object and Set-Cookie;
errors have `id: null` (429 RATE_LIMITED, invalid/expired credential: 401 UNAUTHORIZED).
The code `123456` and angle-bracket token/CSRF values are inert schema examples,
not credentials of any server. Runtime transport tests substitute fresh credentials.
Cookie headers are checked by transport tests: HttpOnly, SameSite=Strict, Path=/,
Max-Age=2592000 (30 days, renewed on use). Pairing requires no CSRF; the client reads
X-CSRF-Token from GET /api/state after cookie creation. The response body currently
also includes csrfToken for compatibility; clients do not depend on it.

`errors/` covers every error code, `events/` every event type, `operations/` every
operation state, and `snapshots/` idle, series playback and no selected profile.
`errors/no-id.*.json` are failures with `id: null` (unparsed envelope, non-command
requests). `events/session.revoked.json` is a per-client control message without
`epoch`/`sequence`. Large revisions/sequences exceed Int32 to catch accidental narrowing.

`./gradlew :remote:server:test` verifies JSON tree round trips with the explicit
Kotlin registry, registry coverage, every DTO field appearing at least once, unknown
fields/types, strict JSON types, malformed requests and secret redaction. TypeScript parity checks belong to A54; the wire types live in
`remote-web/src/protocol/v1.ts`. Transport and backend must enforce business validation,
confirmation, revision/session checks, deduplication and safe projections (including
removing credentials from addresses, text and settings maps).
