#!/usr/bin/env bash
# Synthetic video bars + tone only. Requires ffmpeg with libx264/libx265 and dca encoder.
set -euo pipefail
fixture_dir="${1:?Usage: generate-fixtures.sh OUTPUT_DIRECTORY}"
mkdir -p "$fixture_dir"
ffmpeg -hide_banner -loglevel error -f lavfi -i testsrc2=size=640x360:rate=24 \
  -f lavfi -i sine=frequency=440:sample_rate=48000 -t 40 -c:v libx264 \
  -preset ultrafast -pix_fmt yuv420p -c:a aac -ac 2 -y "$fixture_dir/h264-aac.mkv"
for codec in ac3 eac3 dca aac; do
  ffmpeg -hide_banner -loglevel error -i "$fixture_dir/h264-aac.mkv" -c:v copy \
    -c:a "$codec" -strict -2 -ac 6 -y "$fixture_dir/h264-${codec}6.mkv"
done
for depth in yuv420p yuv420p10le; do
  ffmpeg -hide_banner -loglevel error -i "$fixture_dir/h264-aac.mkv" -c:v libx265 \
    -preset ultrafast -x265-params pools=2:log-level=error -pix_fmt "$depth" \
    -c:a copy -y "$fixture_dir/hevc-${depth}-aac.mkv"
done
# 3 minutes: long enough for resume (positions under 30 s are not resumed).
ffmpeg -hide_banner -loglevel error -f lavfi -i testsrc2=size=640x360:rate=24 \
  -f lavfi -i sine=frequency=440:sample_rate=48000 -t 180 -c:v libx264 -preset ultrafast -g 48 \
  -pix_fmt yuv420p -c:a aac -y "$fixture_dir/h264-360-3min.mkv"
# Tracks: audio ru "Дубляж" AC-3 + en "Original" AAC (default flag), embedded SRT ru/en,
# external SRT in Windows-1251. One cue every 2 s for 3 minutes.
python3 -I - "$fixture_dir" <<'PY'
import sys
d = sys.argv[1]
def srt(text):
    f = lambda t: "00:%02d:%02d,%03d" % (int(t) // 60, int(t) % 60, int(round((t - int(t)) * 1000)))
    return "\n".join(f"{i+1}\n{f(i*2)} --> {f(i*2+1.8)}\n{text} {i+1}\n" for i in range(90))
open(f"{d}/emb-ru.srt", "w", encoding="utf-8").write(srt("Russian embedded"))
open(f"{d}/emb-en.srt", "w", encoding="utf-8").write(srt("English embedded"))
open(f"{d}/ext-ru-cp1251.srt", "wb").write(srt("Привет из внешних субтитров").encode("cp1251"))
PY
ffmpeg -hide_banner -loglevel error -f lavfi -i testsrc2=size=640x360:rate=24 \
  -f lavfi -i sine=frequency=440:sample_rate=48000 -f lavfi -i sine=frequency=660:sample_rate=48000 \
  -i "$fixture_dir/emb-ru.srt" -i "$fixture_dir/emb-en.srt" -t 180 \
  -map 0:v -map 1:a -map 2:a -map 3 -map 4 -c:v libx264 -preset ultrafast -g 48 -pix_fmt yuv420p \
  -c:a:0 ac3 -c:a:1 aac -c:s srt \
  -metadata:s:a:0 language=rus -metadata:s:a:0 title=Дубляж -metadata:s:a:1 language=eng -metadata:s:a:1 title=Original \
  -metadata:s:s:0 language=rus -metadata:s:s:0 title=Полные -metadata:s:s:1 language=eng -metadata:s:s:1 title=Full \
  -disposition:a:0 0 -disposition:a:1 default -disposition:s:0 0 -disposition:s:1 0 \
  -y "$fixture_dir/multitrack.mkv"
for file in "$fixture_dir"/*.mkv; do
  ffprobe -v error -show_streams -of json "$file" > "$file.formats.json"
done
