# TV run — 2026-12-19

Google TV, 4K HDR, Android 14, armeabi-v7a; local time [redacted]. Fixture: real TMDB artwork served over LAN; ten cold and ten warm launches per prototype. Plasma reference was not run after the foreground safety abort.

| Variant | Cold READY p50/p95 ms | Warm READY p50/p95 ms | TotalTime cold p50/p95 ms | PSS idle / scroll / player / cycle20 KiB | Scroll frames p50/p95 ms | Focus p50/p95 ms | Player frames p50/p95/p99 ms | APK bytes |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| compose | 1452/1526 | 1305/1375 | 528/568 | 86864/112841/186720/149508 | 33.3/33.4 | 126/226 | 10/23/69 | 4194109 |
| web | 2238/2859 | 1495/2105 | 837/1227 | 144961/344079/152159/181517 | 16.7/99.3 | 91/310 | 18/125/125 | 2418988 |
| flutter-skia | 1907/2182 | 1199/1244 | 610/757 | 147762/337690/274887/277216 | 33.3/66.6 | 87/142 | —/—/— | 32321914 |
| flutter-impeller | 1874/2078 | 1184/1541 | 712/936 | 138138/243919/291479/— | 33.3/50.0 | 108/391 | —/—/— | 32321910 |
| plasma | — | — | — | — | — | — | — | — |

## Budgets and per-process memory

PSS budget: idle delta ≤ 20 MiB; cold READY p95 delta ≤ 250 ms; focus p95 ≤ 100 ms; frame p95 ≤ 33.3 ms (including player). Missing data is not a pass. SurfaceFlinger reports presentation intervals, not actual frame durations; p99 and jank unavailable from the harness scroll summary. Player uses gfxinfo.

### compose

PSS KiB by process: {'afterReady': {'pid23884': 86864}, 'afterScroll': {'pid23884': 112841}, 'player': {'pid23884': 186720}, 'leak-cycle1': {'pid23884': 159072}, 'leak-cycle10': {'pid23884': 150048}, 'leak-cycle20': {'pid23884': 149508}}.
Unavailable / anomalies: {}.

### web

PSS KiB by process: {'afterReady': {'pid30600': 144961}, 'afterScroll': {'pid30600': 344079}, 'player': {'pid30600': 152159}, 'leak-cycle1': {'pid30600': 243173}, 'leak-cycle10': {'pid30600': 187358}, 'leak-cycle20': {'pid30600': 181517}}.
Idle PSS delta vs Compose: 56.7 MiB; cold READY p95 delta: 1333 ms.
Unavailable / anomalies: {}.

### flutter-skia

PSS KiB by process: {'afterReady': {'pid5044': 147762}, 'afterScroll': {'pid5044': 337690}, 'player': {'pid5044': 274887}, 'leak-cycle1': {'pid5044': 274501}, 'leak-cycle10': {'pid5044': 275570}, 'leak-cycle20': {'pid5044': 277216}}.
Idle PSS delta vs Compose: 59.5 MiB; cold READY p95 delta: 656 ms.
Unavailable / anomalies: {}.

### flutter-impeller

PSS KiB by process: {'afterReady': {'pid11996': 138138}, 'afterScroll': {'pid11996': 243919}, 'player': {'pid11996': 291479}, 'leak-cycle1': {'pid11996': 281038}, 'leak-cycle10': {'pid11996': 279613}}.
Idle PSS delta vs Compose: 50.1 MiB; cold READY p95 delta: 552 ms.
Unavailable / anomalies: {}.

## Method and limitations

Each key is guarded by a topResumedActivity check. This adds delay between key events; reported focus latency starts after the check. SurfaceFlinger latency is a rolling buffer, not a complete FrameTimeline analysis; perfetto traces are retained. WebView isolated renderer attribution may be incomplete. The screenshots show real posters. Data is not a hardware validation of HDR/DV/AFR or decoding (→ A02, not checked). No settings or Plasma data were cleared. Visual logo and focus-ring defects remain under the coordinator waiver in visual/REVIEW.md.

Builds: Compose Gradle assembleRelease exit 0, 1m09s; Web pnpm frozen install/build and Gradle assembleRelease exit 0, Gradle 57s; Flutter release skia and impeller exit 0, 72.8s and 28.0s. Harness unit tests: 15 passed, exit 0.

## Abort and shutdown — 2026-12-19

Impeller exited 2 during the leak scenario, after cycle 10: the check before Back could not establish the expected foreground, and adb reported the TV disconnected. The 20-cycle result is unavailable; the summary captured the data collected before the abort. Per the stop rule, no further scenario keys were sent, so the Plasma reference was not measured and Plasma was not left on its home screen.

Reconnected solely for cleanup, force-stopped all four prototypes, sent KEYCODE_SLEEP and observed Dozing during transition. A second power check showed `mWakefulness=Asleep` and `mWakefulnessChanging=false`; adb was disconnected and fixture serve.py stopped (exit 0). Privacy check and final commit follow this entry.

## Additional frame observations

SurfaceFlinger p99 is calculated from the recorded rolling buffer of presentation intervals, not rendering durations; long intervals can include idle time. Player jank is gfxinfo only; zero gfxinfo frames means no usable result.

| Variant | Scroll p99 ms | Player overlay SF p50/p95/p99 ms | Player gfxinfo jank / frames |
| --- | --- | --- | --- |
| compose | 34.7 | —/—/— | 32/177 |
| web | 449.0 | —/—/— | 2/15 |
| flutter-skia | 116.8 | 250.2/266.9/267.0 | 0/0 |
| flutter-impeller | 116.6 | 250.2/250.3/250.4 | 0/0 |

All three non-reference variants exceed both the idle PSS (+20 MiB) and cold READY p95 (+250 ms) budgets. All four measured focus p95 values exceed 100 ms. Scroll p95 exceeds 33.3 ms for all four; gfxinfo player p95 passes for Compose and fails for Web, while Flutter gfxinfo has no frames, so the player budget is unverified there.

## nsh — 2026-12-20

Same TV, fixture and harness (`measure.py`, 10 cold + 10 warm). Release APK armeabi-v7a, nsh v0.10.0 (SHA-256 `351b3d65…`). First attempt ran behind the screensaver and aborted (`2026-12-20-tv8-nsh-aborted`); the result below is the second run, 3 min 34 s, exit 0. System settings unchanged (diff of `settings list global/secure/system` before/after).

| Variant | Cold READY p50/p95 ms | Warm READY p50/p95 ms | TotalTime cold p50/p95 ms | PSS idle / scroll KiB | Scroll frames p50/p95 ms | Focus p50/p95 ms |
| --- | --- | --- | --- | --- | --- | --- |
| nsh | 1712/2012 | 1625/1748 | 328/431 | 123309/324927 | 16.7/100.1 | 315/365 |
| compose (2026-12-19) | 1452/1526 | 1305/1375 | 528/568 | 86864/112841 | 33.3/33.4 | 126/226 |

Not available: player (nsh `<Video>` READY never appeared) and the leak cycle (READY details not seen in cycle 1).
