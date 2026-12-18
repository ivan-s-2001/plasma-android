#!/usr/bin/env python3
"""Create a synthetic Matroska fixture whose Cues are routed through a second SeekHead."""

import argparse
from pathlib import Path
import subprocess
import tempfile


def vint(data, position, is_size):
    first = data[position]
    length = 9 - first.bit_length()
    if length > 8:
        raise ValueError("invalid EBML integer")
    value = int.from_bytes(data[position:position + length], "big")
    return (value ^ (1 << (7 * length)) if is_size else value), length


def elements(data):
    pos = 0
    while pos < len(data):
        tag, tag_length = vint(data, pos, False)
        size, size_length = vint(data, pos + tag_length, True)
        content = pos + tag_length + size_length
        if size > len(data) - content:
            raise ValueError("truncated EBML element")
        yield tag, pos, content, size, size_length
        pos = content + size


def uint(value, minimum=1):
    return value.to_bytes(max(minimum, (value.bit_length() + 7) // 8), "big")


def element(tag, data):
    size_length = next(number for number in range(1, 9) if len(data) < (1 << (number * 7)) - 1)
    return uint(tag) + uint((1 << (size_length * 7)) | len(data), size_length) + data


def chain(source):
    segment_id = 0x18538067
    seek_head_id = 0x114D9B74
    cues_id = 0x1C53BB6B
    seek_id = 0x53AB
    position_id = 0x53AC
    _, segment_start, segment_data, size, size_length = next(row for row in elements(source)
                                                             if row[0] == segment_id)
    segment = source[segment_data:segment_data + size]
    _, _, head, head_size, _ = next(row for row in elements(segment) if row[0] == seek_head_id)
    original_entry = None
    for tag, _, start, length, _ in elements(segment[head:head + head_size]):
        if tag != 0x4DBB:
            continue
        start += head
        children = list(elements(segment[start:start + length]))
        id_element = next(row for row in children if row[0] == seek_id)
        _, _, id_content, id_size, _ = id_element
        if int.from_bytes(segment[start + id_content:start + id_content + id_size], "big") != cues_id:
            continue
        _, _, position, position_size, _ = next(row for row in children if row[0] == position_id)
        replacement_size = size if size < (1 << (8 * position_size)) else None
        if replacement_size is None:
            raise ValueError("chained SeekHead offset must fit the original entry")
        original_entry = bytes(segment[start:start + length])
        updated = bytearray(segment)
        updated[start + id_content:start + id_content + id_size] = uint(seek_head_id, id_size)
        updated[start + position:start + position + position_size] = uint(replacement_size, position_size)
        break
    if original_entry is None:
        raise ValueError("missing original Cues entry")
    updated.extend(element(seek_head_id, element(0x4DBB, original_entry)))
    return (source[:segment_start] + uint(segment_id)
            + uint((1 << (7 * size_length)) | len(updated), size_length) + updated)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as directory:
        source = Path(directory) / "source.mkv"
        subprocess.run([
            "ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error",
            "-f", "lavfi", "-i", "testsrc2=size=640x360:rate=24",
            "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000",
            "-t", "18", "-c:v", "libx264", "-g", "48", "-preset", "ultrafast",
            "-c:a", "aac", "-write_crc32", "0", str(source),
        ], check=True)
        args.output.write_bytes(chain(source.read_bytes()))


if __name__ == "__main__":
    main()
