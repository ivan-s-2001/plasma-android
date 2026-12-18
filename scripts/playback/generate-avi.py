#!/usr/bin/env python3
"""Generate a short XviD/MP3 AVI with MP3 frames split across RIFF chunks."""

import argparse
from pathlib import Path
import struct
import subprocess
import tempfile

RATE_NUMERATOR = 24000
RATE_DENOMINATOR = 1001
AUDIO_BYTES_PER_SECOND = (24000, 6000)


def chunks(data):
    position = 0
    while position + 8 <= len(data):
        tag, size = struct.unpack_from("<4sI", data, position)
        end = position + 8 + size
        if end > len(data):
            raise ValueError("truncated RIFF chunk")
        yield tag, data[position + 8:end]
        position = end + (size & 1)


def chunk(tag, body):
    return struct.pack("<4sI", tag, len(body)) + body + b"\0" * (len(body) & 1)


def repartition(source):
    # FFmpeg produces one MP3 frame per chunk. Rebuild the CBR streams as fixed-time groups
    # instead, as in older AVI muxers. This intentionally splits MPEG audio frames.
    riff = dict(chunks(source))[b"RIFF"]
    body = list(chunks(riff[4:]))
    movie = next(data[4:] for tag, data in body if tag == b"LIST" and data.startswith(b"movi"))
    source_index = next(data for tag, data in body if tag == b"idx1")
    video_flags = [flags for tag, flags, _, _ in struct.iter_unpack("<4sIII", source_index)
                   if tag in (b"00dc", b"00db")]
    video = []
    audio = [bytearray(), bytearray()]
    for tag, data in chunks(movie):
        if tag in (b"00dc", b"00db"):
            video.append((tag, data))
        elif tag in (b"01wb", b"02wb"):
            audio[int(tag[1:2]) - 1].extend(data)

    output = bytearray(b"movi")
    index = bytearray()

    def append(tag, data, keyframe):
        index.extend(struct.pack("<4sIII", tag, 0x10 if keyframe else 0, len(output), len(data)))
        output.extend(chunk(tag, data))

    # Lead-in audio buffers of 500 ms, followed by one audio chunk per video frame.
    written = [0, 0]
    for frame, (tag, data) in enumerate(video):
        for track, byte_rate in enumerate(AUDIO_BYTES_PER_SECOND):
            target = byte_rate // 2 + (frame + 1) * byte_rate * RATE_DENOMINATOR // RATE_NUMERATOR
            target = min(len(audio[track]), target)
            if target > written[track]:
                append(f"0{track + 1}wb".encode(), audio[track][written[track]:target], True)
                written[track] = target
        append(tag, data, bool(video_flags[frame] & 0x10))
    if any(written[track] != len(stream) for track, stream in enumerate(audio)):
        raise ValueError("audio payload was not fully emitted")

    headers = b"".join(
        chunk(tag, data)
        for tag, data in body
        if tag != b"idx1" and not (tag == b"LIST" and data.startswith(b"movi"))
    )
    return chunk(b"RIFF", b"AVI " + headers + chunk(b"LIST", output) + chunk(b"idx1", index))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as directory:
        source = Path(directory) / "source.avi"
        subprocess.run([
            "ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error",
            "-f", "lavfi", "-i", "testsrc2=size=640x480:rate=24000/1001",
            "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000",
            "-f", "lavfi", "-i", "sine=frequency=660:sample_rate=22050",
            "-t", "26", "-map", "0:v", "-map", "1:a", "-map", "2:a",
            "-c:v", "libxvid", "-vtag", "XVID", "-gmc", "1", "-flags", "+qpel",
            "-q:v", "5", "-bf", "0", "-g", "72",
            "-c:a", "libmp3lame", "-ac:a:0", "2", "-b:a:0", "192k",
            "-ac:a:1", "1", "-b:a:1", "48k", str(source),
        ], check=True)
        args.output.write_bytes(repartition(source.read_bytes()))


if __name__ == "__main__":
    main()
