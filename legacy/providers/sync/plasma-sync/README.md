# Plasma Sync TV provider

API v1 transport for `core/sync`; Android discovery, Keystore storage and the non-UI
controller live in `app-tv`. Registration is unconditional in R1; no build property is required.
No settings screens are supplied by this module.

`PlasmaSyncProvider.check(address)` validates discovery/protocol; `login` exchanges
the password for a device grant without persisting the password. A `429` during login is
returned immediately as `PlasmaSyncRateLimitFailure` with the parsed `Retry-After` in seconds.
`destination(serverId)`
is registered under type/route `plasma-sync`, with the stable server ID as destination ID.
Use `PlasmaSyncController.connect/confirm` for core-owned dataset enrollment and
`restore` on process start. `pause/signOut` retain local data. Device listing and
revocation belong to the provider. Revoked grants are cleared from Keystore storage
and publish `REAUTH_REQUIRED`; the runtime pauses with `AUTHORIZATION`.

The UI stores the sanitized server address as SHARED `sync.plasma.url`. When a server is
selected from discovery, `SettingsRepository.setPlasmaSyncServer` also stores its display
name as SHARED `sync.plasma.name`, bound to that address. Passwords and device grants
stay out of shared settings. The grant file and cursor metadata are DEVICE.
`PlasmaSyncDiscovery.discover()` searches `_plasma-sync._tcp`; discovery grants no access.
The existing `SyncScheduler` owns exactly one change watcher per connected route, alongside
its exchange worker, and cancels it on pause, detach or runtime shutdown. No foreground
service is added. Errors propagate as `SyncFailure`; cancellation cancels network I/O.
Regular runtime polling remains the correctness fallback.

The phone settings schema exposes SHARED `sync.plasma.url` and DEVICE write-only
`sync.plasma.password`. `secret.set` consumes the password once for login; neither
SettingsRepository nor the phone retains it after the attempt. `secretStatus.set` stays false.
`sync.plasma.token` is a private registry entry whose storage belongs exclusively to the
Keystore-backed provider vault. Password/token keys are absent from SharedSchema.
The connected TV uses its DEVICE address and grant bound to `serverId`. A SHARED address
edit only changes the hint for first-time sign-in.
If both datasets contain user data, login returns `CONFIRMATION_REQUIRED` and leaves the
route detached; the core's explicit dataset choice must be resolved before exchange.

Android integration probe, after building the Go binary and both debug APKs.
Команды Gradle запускать из `legacy/`.

```sh
./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:assembleDebugAndroidTest
python tools/check-plasma-sync.py --binary /tmp/pst2-server --serial emulator-5612 --port 18081
```

The probe starts/stops its own server with an ephemeral password/database. It checks
NsdManager discovery of that port (uses the discovered address when available, otherwise
10.0.2.2), login through the phone backend, Keystore ciphertext/restore, secret redaction
and grant preservation on a shared address edit. The caller owns emulator lifetime.

HTTP permits only loopback, RFC1918, link-local, IPv6 ULA and `100.64.0.0/10`
(Tailscale/CGNAT) addresses. IP literals
are checked and canonicalized before the call. All DNS results are checked on resolution
for a connection. Public addresses over HTTP fail with `SyncError.HTTPS_REQUIRED`. Redirects and inherited
HTTP interceptors are disabled. Server identity mismatches require fresh sign-in. The server
and reverse proxy must support HTTP/1.1 keep-alive or HTTP/2 in R1.
Local events and queued delivery remain available offline. Cursor persistence occurs
after receipt of a complete page, and restarting without a cursor safely replays events.
Commit descriptors are canonical `{"staging":…, "blocks":N}` JSON; ACK follows a
successful durable server response. Protocol errors follow design §3.3.

Run JVM tests (Команды Gradle запускать из `legacy/`):

```sh
./gradlew :providers:sync:plasma-sync:test
```

The real-server test is opt-in; without the variable it is explicitly skipped:

```sh
cd ../plasma-sync
/tmp/plasma-toolchain/go/bin/go build -o /tmp/ps-t1-server ./cmd/plasma-sync
cd ~/orca/workspaces/plasma-tv/w12-pst1
PLASMA_SYNC_TEST_BINARY=/tmp/ps-t1-server ./gradlew test :app-tv:assembleDebug :app-tv:lintDebug
```

The test starts its own binary on loopback with an isolated temporary database, a random
password, and mDNS disabled, then terminates that process in `finally`. No upstream code
is copied into this module. Tested server commit is recorded in the PS-T1 check report.
