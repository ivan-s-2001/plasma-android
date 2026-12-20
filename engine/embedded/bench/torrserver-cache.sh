#!/usr/bin/env bash
set -euo pipefail

# Use a dedicated local TorrServer instance. This replaces its BitTorrent settings.
port=${1:?local TorrServer port required}
cache=${2:?cache size in MiB required}
tracker_list=${3:-http://127.0.0.1:5690/trackers.txt}
settings="http://127.0.0.1:$port/settings"
post=(curl --fail --silent --show-error -H 'Content-Type: application/json')

"${post[@]}" -d '{"action":"get"}' "$settings" |
    jq --argjson bytes "$((cache * 1024 * 1024))" --arg tracker "$tracker_list" '
        {action:"set", sets:(. + {
            CacheSize:$bytes, UseDisk:false, DisableDHT:true, DisablePEX:true,
            DisableUTP:true, DisableUPNP:true, EnableLPD:false, EnableBonjour:false,
            RetrackersMode:0, DefaultTrackers:"", TrackersListURL:$tracker
        })}
    ' |
    "${post[@]}" -d @- "$settings"

"${post[@]}" -d '{"action":"get"}' "$settings" |
    jq -e --argjson bytes "$((cache * 1024 * 1024))" '
        select(.CacheSize == $bytes and .DisableDHT and .RetrackersMode == 0 and (.UseDisk | not)) |
        {CacheSize, PreloadCache, ReaderReadAHead, ConnectionsLimit, DownloadRateLimit, DisableDHT}
    '
