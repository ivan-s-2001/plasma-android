#!/usr/bin/env bash
set -euo pipefail

# The engine has no profile choice since the owner decision 2026-12-20: it always runs Balanced.
if (( $# < 4 )); then
    echo "Usage: bash $0 SERIAL FIXTURE_DIR OUTPUT_DIR CACHE_MIB [TORRSERVER_URL]" >&2
    exit 2
fi
serial=$1 fixture=$2 output=$3 cache=$4 external=${5-}
seconds=${BENCH_SECONDS:-30}
seek_ms=${BENCH_SEEK_MS:-}
if [[ ! "$cache" =~ ^(128|256|512|1024)$ ||
      ( -z "$external" && "$cache" == 1024 ) ||
      ! "$seconds" =~ ^[1-9][0-9]*$ ||
      ( -n "$seek_ms" && ! "$seek_ms" =~ ^[1-9][0-9]*$ ) ||
      ( -n "$external" && ! "$external" =~ ^https?://[a-zA-Z0-9.:-]+/$ ) ]]; then
    echo "Invalid cache, duration, seek position or dedicated TorrServer base URL" >&2
    exit 2
fi
device=(adb -s "$serial")
args=(-e cacheMiB "$cache" -e seconds "$seconds")
if [[ -n "$seek_ms" ]]; then
    args+=(-e seekMs "$seek_ms")
fi
metainfo=device.torrent
if [[ -n "$external" ]]; then
    args+=(-e torrServer "$external")
    metainfo=host.torrent
fi
mkdir -p "$output"
"${device[@]}" push "$fixture/$metainfo" /data/local/tmp/buffering.torrent
marker="bench-$(date +%s%N)"
"${device[@]}" shell log -t TorrentBufferBench "$marker"
status=0
"${device[@]}" shell am instrument -w "${args[@]}" \
    app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.TorrentBufferingProbe \
    > "$output/instrumentation.txt" 2>&1 || status=$?
"${device[@]}" logcat -d -v raw -s TorrentBufferBench:I PlasmaEngine:I | \
    awk -v marker="$marker" '
      $0 == marker { seen=1; next }
      seen && (/^[0-9]+,/ || /^(sample_ms,|request_start,|range,|seek,|start_ms=|stall_ms=|open_ms=|play_epoch_ms=|pss_kib=|switch_ms=|session_closed=|engine_version=|create .*profile=)/)
    ' > "$output/samples.csv"
command_status=$status
if ! grep -q "bench=ok" "$output/instrumentation.txt"; then status=1; fi
printf "adb_exit=%d bench_exit=%d elapsed_ms=%d\n" "$command_status" "$status" "$(( ($(date +%s%N) - ${marker#bench-}) / 1000000 ))" >> "$output/instrumentation.txt"
cat "$output/instrumentation.txt"
exit "$status"
