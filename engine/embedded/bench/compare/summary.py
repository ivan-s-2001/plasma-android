#!/usr/bin/env python3
"""Markdown tables from results.jsonl: p50 / p95 per variant and one raw row per run."""

import json
import math
import sys
from pathlib import Path

COLUMNS = [
    ("Метаданные, мс", lambda r: r["metadata_ms"]),
    ("Старт: байт, мс", lambda r: r["start"]["first_byte_ms"]),
    ("Старт: буфер, мс", lambda r: r["start"]["ready_ms"]),
    ("Стопы", lambda r: r["play"]["stalls"]),
    ("Стоп, мс", lambda r: r["play"]["stall_ms"]),
    ("HTTP, Мбит/с", lambda r: r["play"]["http_mbps"]),
    ("Вперёд: байт, мс", lambda r: r["seek_forward"]["first_byte_ms"]),
    ("Вперёд: буфер, мс", lambda r: r["seek_forward"]["ready_ms"]),
    ("Назад: байт, мс", lambda r: r["seek_back"]["first_byte_ms"]),
    ("Назад: буфер, мс", lambda r: r["seek_back"]["ready_ms"]),
    ("Дальний Range: байт, мс", lambda r: r["far_range"]["first_byte_ms"]),
    ("Смена файла: буфер, мс", lambda r: r["switch"]["ready_ms"]),
    ("Стопы после seek и смены", lambda r: sum(r[p]["stalls"] for p in ("seek_forward", "seek_back", "switch"))),
    ("Стоп после seek и смены, мс", lambda r: sum(r[p]["stall_ms"] for p in ("seek_forward", "seek_back", "switch"))),
    ("PSS пик, МиБ", lambda r: r["pss_peak_mib"]),
    ("CPU, с", lambda r: r["cpu_s"]),
    ("Запись, МиБ", lambda r: r["written_mib"]),
    ("Файлы, МиБ", lambda r: r["disk_used_mib"]),
    ("Закрытие, мс", lambda r: r["close"]["close_ms"]),
    ("От сидов / отдано", lambda r: round(r["seed_payload_mib"] / r["delivered_mib"], 2)),
]
# The raw rows keep what the conclusions stand on; everything else stays in results.jsonl.
RAW = ["Старт: буфер, мс", "Стопы", "Стоп, мс", "HTTP, Мбит/с", "Вперёд: буфер, мс", "Назад: буфер, мс",
       "Дальний Range: байт, мс", "Смена файла: буфер, мс", "Стоп после seek и смены, мс", "PSS пик, МиБ",
       "Запись, МиБ"]


def percentile(values, share):
    """Nearest rank: with five runs p95 is the worst one."""
    ordered = sorted(values)
    return ordered[max(0, math.ceil(share * len(ordered)) - 1)]


def number(value):
    return f"{value:g}".replace(".", ",")


def table(header, rows):
    print("| " + " | ".join(header) + " |")
    print("| --- |" + " ---: |" * (len(header) - 1))
    for row in rows:
        print("| " + " | ".join(row) + " |")
    print()


def main():
    records = [json.loads(line) for path in sys.argv[1:] for line in Path(path).read_text().splitlines()]
    quiet = [r for r in records if not r.get("loaded")]
    variants = list(dict.fromkeys(r["variant"] for r in quiet))
    runs = {v: [r for r in quiet if r["variant"] == v] for v in variants}
    table(["Метрика (p50 / p95)", *[f"{v} (n={len(runs[v])})" for v in variants]],
          [[name, *[f"{number(percentile(list(map(get, runs[v])), .5))} / "
                    f"{number(percentile(list(map(get, runs[v])), .95))}" for v in variants]]
           for name, get in COLUMNS])
    raw = [(name, get) for name, get in COLUMNS if name in RAW]
    table(["Прогон", "Загрузка", *[name for name, _ in raw]],
          [[r["run"].split("-", 1)[1] + (" (отброшен)" if r.get("loaded") else ""), number(r["busy_during"]),
            *[number(get(r)) for _, get in raw]] for r in records])
    print("corrupt_bytes:", sum(r["corrupt_bytes"] for r in records), "errors:", sum(r["errors"] for r in records))


if __name__ == "__main__":
    main()
