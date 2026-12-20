#!/usr/bin/env bash
set -euo pipefail

if (( $# < 5 )); then
    echo "Usage: bash $0 SERIAL FIXTURE_DIR OUTPUT_DIR PROFILE CACHE_MIB [TORRSERVER_URL]" >&2
    exit 2
fi
serial=$1 fixture=$2 output=$3 profile=$4 cache=$5 external=${6-}
seconds=${BENCH_SECONDS:-30}
if [[ ! "$profile" =~ ^(SOFT|BALANCED|FAST)$ || ! "$cache" =~ ^(128|256|512|1024)$ ||
      ( -z "$external" && "$cache" == 1024 ) ||
      ! "$seconds" =~ ^[1-9][0-9]*$ ||
      ( -n "$external" && ! "$external" =~ ^https?://[a-zA-Z0-9.:-]+/$ ) ]]; then
    echo "Invalid profile, cache, duration or dedicated TorrServer base URL" >&2
    exit 2
fi
device=(adb -s "$serial")
args=(-e profile "$profile" -e cacheMiB "$cache" -e seconds "$seconds")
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
    awk -v marker="$marker" 'seen; $0 == marker { seen=1 }' > "$output/samples.csv"
command_status=$status
if ! grep -q "bench=ok" "$output/instrumentation.txt"; then status=1; fi
printf "adb_exit=%d bench_exit=%d elapsed_ms=%d\n" "$command_status" "$status" "$(( ($(date +%s%N) - ${marker#bench-}) / 1000000 ))" >> "$output/instrumentation.txt"
cat "$output/instrumentation.txt"
exit "$status"
