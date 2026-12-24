#!/usr/bin/env python3
"""Измерительный стенд прототипов UI-рантаймов (CONTRACT §5).

Только стандартная библиотека Python 3; adb — через subprocess.
Пример запуска:

    python3 measure/measure.py --serial emulator-5554 \
        --package app.plasmatv.proto.web \
        --activity app.plasmatv.proto.web/.MainActivity \
        --base-url http://10.0.2.2:8765/ \
        --runs 2 --warm-runs 1 --out results/2026-12-18-tv34-web-smoke

Холодные прогоны (pm clear перед каждым запуском) и тёплые (кеш сохранён)
помечаются метками cold-N / warm-N (CONTRACT §2). baseUrl передаётся
приложению через `am start --es baseUrl`.

Методика таймингов — measure/README.md (раздел «Методика»).
"""

import argparse
import json
import os
import re
import subprocess
import sys
import time
from datetime import datetime, timezone

KEY_DPAD_UP = 19
KEY_DPAD_DOWN = 20
KEY_DPAD_LEFT = 21
KEY_DPAD_RIGHT = 22
KEY_ENTER = 66  # KEYCODE_ENTER; 23 — это KEYCODE_DPAD_CENTER (проверено на tv34)
KEY_BACK = 4

SCROLL_KEYS = [("RIGHT", KEY_DPAD_RIGHT, 39), ("DOWN", KEY_DPAD_DOWN, 7),
               ("RIGHT", KEY_DPAD_RIGHT, 20), ("LEFT", KEY_DPAD_LEFT, 20),
               ("UP", KEY_DPAD_UP, 7)]
KEY_INTERVAL_MS = 120
PLAYER_OVERLAY_INTERVAL_S = 2
PLAYER_OVERLAY_DURATION_S = 30
LEAK_CYCLES = 20
LEAK_PLAYER_SECONDS = 5


class Adb:
    """Обёртка adb: все вызовы через subprocess, без системных настроек."""

    def __init__(self, serial: str):
        self.serial = serial
        self.base = ["adb", "-s", serial]

    def shell(self, command: str, timeout: int = 60) -> str:
        result = subprocess.run(self.base + ["shell", command],
                                capture_output=True, text=True, timeout=timeout)
        return result.stdout

    def shell_ok(self, command: str, timeout: int = 60) -> bool:
        result = subprocess.run(self.base + ["shell", command],
                                capture_output=True, text=True, timeout=timeout)
        return result.returncode == 0

    def pull(self, remote: str, local: str) -> bool:
        result = subprocess.run(self.base + ["pull", remote, local],
                                capture_output=True, text=True, timeout=300)
        return result.returncode == 0

    def push(self, local: str, remote: str) -> bool:
        result = subprocess.run(self.base + ["push", local, remote],
                                capture_output=True, text=True, timeout=120)
        return result.returncode == 0

    def device_epoch_ms(self) -> int:
        out = self.shell("date +%s%3N").strip()
        return int(out)

    def logcat_dump(self, tag_filter: str = "UIPROTO:I") -> str:
        return self.shell(f"logcat -d -v epoch -s {tag_filter}", timeout=60)


# ---------- Разборы (функции покрыты тестами measure/test_parse.py) ----------

def parse_am_start_w(text: str) -> int | None:
    """TotalTime из вывода `am start -W` (мс)."""
    m = re.search(r"TotalTime:\s*(\d+)", text)
    return int(m.group(1)) if m else None


def parse_meminfo_pss(text: str) -> int | None:
    """PSS (Kb) из `dumpsys meminfo <pid>`: строка TOTAL, первая колонка — Pss Total."""
    for line in text.splitlines():
        stripped = line.strip()
        if stripped.startswith("TOTAL"):
            nums = re.findall(r"\d+", stripped)
            if nums:
                return int(nums[0])
    return None


def parse_app_pids(ps_output: str, package: str, uid: str | None = None) -> list[int]:
    """PID всех процессов приложения: по имени в `ps -A` (`<package>` и
    `<package>:sandboxed_process*`) либо по UID приложения (CONTRACT §5.3)."""
    pids: list[int] = []
    for line in ps_output.splitlines():
        parts = line.split()
        if len(parts) < 2:
            continue
        try:
            pid = int(parts[1])
        except ValueError:
            continue
        name = parts[-1]
        if package in name:
            pids.append(pid)
            continue
        if uid is not None:
            # UID-колонка в `ps -A` (только если USER не переименован в u0_aNNN).
            for part in parts:
                if part == uid:
                    pids.append(pid)
                    break
    return pids


def parse_package_uid(package_info: str) -> str | None:
    m = re.search(r"userId=(\d+)", package_info)
    return m.group(1) if m else None


def parse_logcat_markers(text: str) -> list[dict]:
    """Маркеры UIPROTO из `logcat -d -v epoch`: {epochMs, marker, itemId?}."""
    markers: list[dict] = []
    patterns = [
        (re.compile(r"READY home"), None),
        (re.compile(r"FOCUS (\S+)"), 1),
        (re.compile(r"READY details (\S+)"), 1),
        (re.compile(r"READY player"), None),
        (re.compile(r"BACK home (\S+)"), 1),
        (re.compile(r"KEY_(\S+)"), 1),
    ]
    for line in text.splitlines():
        m = re.search(r"(\d+\.\d+)", line)
        if not m:
            continue
        epoch_ms = int(float(m.group(1)) * 1000)
        for pattern, group in patterns:
            match = pattern.search(line)
            if match:
                entry = {"epochMs": epoch_ms, "marker": match.group(0)}
                if group is not None:
                    entry["itemId"] = match.group(group)
                markers.append(entry)
                break
    return markers


def parse_framestats(text: str) -> dict:
    """Статистика кадров из `dumpsys gfxinfo <pkg> framestats`.

    На Android 14 (tv34) команда выдаёт сводку по окну: Total frames rendered,
    Janky frames, перцентили длительности кадра (50/90/95/99). Это и есть
    данные FrameTimeline (тот же источник, что и в трейсе perfetto);
    пер-кадровая таблица есть не на всех версиях — парсер сводки универсален.
    Строки «…th gpu percentile» не сопоставляются (между числом и 'th' есть слово).
    """
    def first(pattern: str) -> int | None:
        m = re.search(pattern, text)
        return int(m.group(1)) if m else None

    frames = first(r"Total frames rendered:\s*(\d+)")
    jank = first(r"Janky frames:\s*(\d+)")

    def pct(n: int) -> int | None:
        # При frames == 0 gfxinfo выдаёт заглушку 4950 мс — не сообщаем её как число.
        if not frames:
            return None
        m = re.search(rf"\b{n}th percentile:\s*(\d+)ms", text)
        return int(m.group(1)) if m else None

    return {"frames": frames, "jank": jank,
            "p50Ms": pct(50), "p95Ms": pct(95), "p99Ms": pct(99)}


def parse_surface_layers(text: str, package: str) -> list[str]:
    """Имена слоёв из `dumpsys SurfaceFlinger --list`, содержащие имя пакета
    (окно приложения). CONTRACT §5.5: пустой FrameTimeline — дефект, слои
    перечисляются, чтобы найти окно приложения для --latency."""
    layers = []
    for line in text.splitlines():
        name = line.strip()
        # Android 36 wraps the actual --latency argument in layer metadata.
        state = re.match(r"RequestedLayerState\{(.+?#\d+)(?= |\})", name)
        if state:
            name = state.group(1)
        if package in name:
            layers.append(name)
    return layers


def parse_sf_latency(text: str) -> dict:
    """Кадровая статистика из `dumpsys SurfaceFlinger --latency <layer>`.

    Строки формата «desired actual frame» (наноактивности); actual != 0 —
    кадр реально отрисован. Интервалы между соседними actual — пейсинг кадров.
    Возвращает число кадров и перцентили интервалов в мс; при <2 кадрах
    перцентили — None (числа не выдумываем).
    """
    stamps: list[int] = []
    for line in text.splitlines():
        parts = line.split()
        if len(parts) < 2:
            continue
        try:
            desired = int(parts[0])
            actual = int(parts[1])
        except ValueError:
            continue
        if desired > 0 and actual > 0:
            stamps.append(actual)
    if len(stamps) < 2:
        return {"frames": len(stamps), "p50Ms": None, "p95Ms": None}

    intervals = sorted((stamps[i + 1] - stamps[i]) / 1e6 for i in range(len(stamps) - 1))

    def pct(p: float) -> float:
        idx = min(len(intervals) - 1, max(0, int(round(p / 100 * len(intervals))) - 1))
        return round(intervals[idx], 1)

    return {"frames": len(stamps), "p50Ms": pct(50), "p95Ms": pct(95)}


# ---------- Сценарии ----------

class Harness:
    def __init__(self, adb: Adb, package: str, activity: str, out_dir: str, base_url: str):
        self.adb = adb
        self.package = package
        self.activity = activity
        self.out_dir = out_dir
        self.base_url = base_url
        self.summary: dict = {"package": package, "serial": adb.serial,
                              "activity": activity, "baseUrl": base_url,
                              "startedAt": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
                              "notAvailable": {}}
        self.host_epoch_ms = 0
        # Оценка смещения часов хоста и устройства (CONTRACT §5.5): один замер
        # `date +%s%3N` сразу после чтения хост-времени; погрешность = RTT adb.
        try:
            host_t = int(time.time() * 1000)
            dev_t = adb.device_epoch_ms()
            self.summary["clockOffsetMs"] = dev_t - host_t
        except (subprocess.TimeoutExpired, ValueError):
            self.summary["clockOffsetMs"] = None

    def save(self):
        os.makedirs(self.out_dir, exist_ok=True)
        with open(os.path.join(self.out_dir, "summary.json"), "w", encoding="utf-8") as f:
            json.dump(self.summary, f, ensure_ascii=False, indent=1)
        rows = []
        def walk(prefix, obj):
            if isinstance(obj, dict):
                for k, v in obj.items():
                    walk(f"{prefix}.{k}" if prefix else k, v)
            elif isinstance(obj, list):
                for i, v in enumerate(obj):
                    walk(f"{prefix}[{i}]", v)
            else:
                rows.append((prefix, obj))
        walk("", self.summary)
        with open(os.path.join(self.out_dir, "summary.md"), "w", encoding="utf-8") as f:
            f.write("| Показатель | Значение |\n| --- | --- |\n")
            for key, value in rows:
                f.write(f"| {key} | {value} |\n")

    def foreground_ok(self) -> bool:
        """CONTRACT §5.1: ожидаемое приложение в переднем плане; иначе — прерывание."""
        out = self.adb.shell("dumpsys activity activities")
        return re.search(r"topResumedActivity[^\n]*\s" + re.escape(self.package) + r"/", out) is not None

    def require_foreground(self, stage: str):
        if not self.foreground_ok():
            self.summary["precondition"] = f"ABORTED: {stage}: приложение {self.package} не в переднем плане"
            self.save()
            raise SystemExit(2)

    def start_run(self, label: str, clear_cache: bool) -> dict:
        """Один запуск приложения (CONTRACT §2/§5.2): baseUrl из экстры,
        при clear_cache — `pm clear` перед запуском (холодный кеш WebView)."""
        if clear_cache:
            self.adb.shell(f"pm clear {self.package}", timeout=60)
            time.sleep(1)
        self.adb.shell(f"am force-stop {self.package}")
        time.sleep(2)
        self.adb.shell("logcat -c")
        launch_ref = self.adb.device_epoch_ms()
        start_out = self.adb.shell(
            f"am start -W --es baseUrl {self.base_url} {self.activity}", timeout=120)
        total_time = parse_am_start_w(start_out)
        with open(os.path.join(self.out_dir, f"am-start-{label}.txt"), "w", encoding="utf-8") as f:
            f.write(start_out)
        ready_ms = None
        deadline = time.time() + 30
        while time.time() < deadline:
            dump = self.adb.logcat_dump()
            markers = parse_logcat_markers(dump)
            for m in markers:
                if m["marker"] == "READY home":
                    ready_ms = m["epochMs"] - launch_ref
                    break
            if ready_ms is not None:
                break
            time.sleep(0.5)
        with open(os.path.join(self.out_dir, f"logcat-{label}.txt"), "w", encoding="utf-8") as f:
            f.write(self.adb.logcat_dump())
        return {"label": label, "clearCache": clear_cache,
                "totalTimeMs": total_time, "readyMs": ready_ms,
                "launchRefEpochMs": launch_ref}

    def app_processes(self) -> list[int]:
        pkg_info = self.adb.shell(f"dumpsys package {self.package}")
        uid = parse_package_uid(pkg_info)
        ps = self.adb.shell("ps -A")
        return parse_app_pids(ps, self.package, uid)

    def measure_memory(self, label: str) -> dict:
        pids = self.app_processes()
        processes: dict[str, int] = {}
        total = 0
        for pid in pids:
            dump = self.adb.shell(f"dumpsys meminfo {pid}")
            pss = parse_meminfo_pss(dump)
            name = f"pid{pid}"
            processes[name] = pss if pss is not None else -1
            if pss is not None:
                total += pss
            with open(os.path.join(self.out_dir, f"meminfo-{label}-{pid}.txt"), "w", encoding="utf-8") as f:
                f.write(dump)
        result = {"totalPssKb": total if total else None, "processes": processes, "pids": pids}
        self.summary.setdefault("memory", {})[label] = result
        return result

    def screenshot(self, label: str):
        self.require_foreground(f"screenshot {label}")
        with open(os.path.join(self.out_dir, f"{label}.png"), "wb") as f:
            subprocess.run(["adb", "-s", self.adb.serial, "exec-out", "screencap", "-p"], stdout=f, check=True)

    def send_key(self, name: str, keycode: int):
        """Клавиша + маркер KEY в одном shell-вызове: оба таймстемпа на часе устройства.
        HOST-таймстемп фиксируется до инъекции (CONTRACT §5.5, методика в README)."""
        self.require_foreground(f"key {name}")
        self.host_epoch_ms = int(time.time() * 1000)
        self.adb.shell(f"log -p i -t UIPROTO KEY_{name}; input keyevent {keycode}", timeout=30)

    def scroll_scenario(self):
        self.require_foreground("скролл-сценарий")
        self.adb.shell(f"dumpsys gfxinfo {self.package} reset")
        # Perfetto с FrameTimeline на весь сценарий (CONTRACT §5.5);
        # 60 с — с запасом: ~93 клавиш по 120 мс + накладные расходы adb.
        self.start_perfetto("scroll", duration_ms=60000)
        for name, keycode, count in SCROLL_KEYS:
            for _ in range(count):
                self.send_key(name, keycode)
                time.sleep(KEY_INTERVAL_MS / 1000)
        self.finish_perfetto("scroll")
        self.summary.setdefault("scroll", {})["frames"] = self.frames_from_surfaceflinger("scroll")

    def frames_from_surfaceflinger(self, label: str) -> dict:
        """Кадры скролла: перечисление слоёв → --latency по окну приложения.

        CONTRACT §5.5: пустой FrameTimeline — дефект, не результат. Порядок:
        1) `dumpsys SurfaceFlinger --list` — слои, содержащие имя пакета;
        2) для каждого слоя `dumpsys SurfaceFlinger --latency <layer>` —
           реальные кадры и пейсинг; источник сообщается в summary;
        3) если кадров нет ни в одном слое — явная отметка «эмулятор не выдаёт
           кадры» (код-путь сохраняется для ТВ).
        """
        list_out = self.adb.shell("dumpsys SurfaceFlinger --list", timeout=60)
        with open(os.path.join(self.out_dir, f"surfaceflinger-layers-{label}.txt"), "w", encoding="utf-8") as f:
            f.write(list_out)
        layers = parse_surface_layers(list_out, self.package)
        result: dict = {"layers": layers, "source": None, "latency": None}
        for idx, layer in enumerate(layers):
            lat_out = self.adb.shell(f"dumpsys SurfaceFlinger --latency '{layer}'", timeout=60)
            stats = parse_sf_latency(lat_out)
            with open(os.path.join(self.out_dir, f"surfaceflinger-latency-{label}-{idx}.txt"), "w", encoding="utf-8") as f:
                f.write(lat_out)
            source = f"surfaceflinger-latency:{layer}"
            is_flutter_buffer = "SurfaceView[" in layer and "(BLAST)" in layer and ".proto.flutter." in self.package
            if stats["frames"] > 0 and (result["source"] is None or is_flutter_buffer):
                result["source"] = source
                result["latency"] = stats
        if result["source"] is None:
            result["source"] = "none"
            self.summary["notAvailable"][f"frames_{label}"] = (
                "эмулятор не выдаёт кадров (нет слоёв приложения с кадрами; "
                "проверено SurfaceFlinger --list/--latency и трейс perfetto)")
        return result

    def focus_latency(self) -> dict:
        """Key → FOCUS: оба таймстемпа с часов устройства (методика в README)."""
        dump = self.adb.logcat_dump()
        markers = parse_logcat_markers(dump)
        keys = [m for m in markers if m["marker"].startswith("KEY_")]
        focuses = [m for m in markers if m["marker"].startswith("FOCUS ")]
        latencies: list[int] = []
        pairs = 0
        for focus in focuses:
            preceding = [k for k in keys if k["epochMs"] <= focus["epochMs"]]
            if not preceding:
                continue
            last_key = max(preceding, key=lambda k: k["epochMs"])
            latencies.append(focus["epochMs"] - last_key["epochMs"])
            pairs += 1
        with open(os.path.join(self.out_dir, "logcat-scroll.txt"), "w", encoding="utf-8") as f:
            f.write(dump)
        if not latencies:
            return {"pairs": 0, "p50Ms": None, "p95Ms": None}

        def pct(p: float) -> float:
            ordered = sorted(latencies)
            idx = min(len(ordered) - 1, max(0, int(round(p / 100 * len(ordered))) - 1))
            return ordered[idx]

        return {"pairs": pairs, "p50Ms": pct(50), "p95Ms": pct(95)}

    def frames_from_gfxinfo(self, label: str) -> dict:
        dump = self.adb.shell(f"dumpsys gfxinfo {self.package} framestats", timeout=120)
        stats = parse_framestats(dump)
        with open(os.path.join(self.out_dir, f"gfxinfo-{label}.txt"), "w", encoding="utf-8") as f:
            f.write(dump)
        return stats

    def start_perfetto(self, label: str, duration_ms: int):
        """Фоновый захват FrameTimeline (CONTRACT §5.5).

        На tv34 perfetto отклоняет чтение файла-конфига из /data/local/tmp
        (SELinux, errno 13), поэтому конфиг подаётся через stdin (`-c - --txt`);
        вывод — в /data/misc/perfetto-traces/. Длительность подставляется в шаблон
        measure/frametimeline.pbtx.
        """
        template = os.path.join(os.path.dirname(os.path.abspath(__file__)), "frametimeline.pbtx")
        with open(template, encoding="utf-8") as f:
            config = re.sub(r"duration_ms:\s*\d+", f"duration_ms: {duration_ms}", f.read())
        remote = f"/data/misc/perfetto-traces/ui-proto-{label}.pbtx"
        self._perfetto_remote = remote
        self.adb.shell(f"rm -f {remote}", timeout=15)
        self._perfetto_proc = subprocess.Popen(
            self.adb.base + ["shell", f"perfetto -c - --txt --out {remote}"],
            stdin=subprocess.PIPE,
            text=True,
        )
        assert self._perfetto_proc.stdin is not None
        self._perfetto_proc.stdin.write(config)
        self._perfetto_proc.stdin.close()

    def finish_perfetto(self, label: str):
        """Ждём завершения захвата и забираем трейс; при неудаче — отметка в notAvailable."""
        remote = getattr(self, "_perfetto_remote", None)
        if remote is None:
            return
        proc = getattr(self, "_perfetto_proc", None)
        if proc is not None:
            try:
                proc.wait(timeout=120)
            except subprocess.TimeoutExpired:
                proc.kill()
        local = os.path.join(self.out_dir, f"perfetto-{label}.pbtx")
        if self.adb.pull(remote, local):
            size = os.path.getsize(local)
            entry = {"file": local, "sizeBytes": size}
            # CONTRACT §5.5: трейс только с метаданными (<2 КБ) — пустой
            # FrameTimeline, дефект эмулятора, а не результат измерения.
            if size < 2048:
                entry["empty"] = True
                self.summary["notAvailable"][f"perfetto_{label}"] = (
                    f"трейс пуст ({size} байт, только метаданные) — дефект эмулятора")
            self.summary.setdefault("perfetto", {})[label] = entry
        else:
            self.summary["notAvailable"][f"perfetto_{label}"] = "не удалось забрать трейс"

    def wait_marker(self, marker: str, timeout_s: float = 30) -> int | None:
        deadline = time.time() + timeout_s
        while time.time() < deadline:
            dump = self.adb.logcat_dump()
            for m in parse_logcat_markers(dump):
                if m["marker"].startswith(marker):
                    return m["epochMs"]
            time.sleep(0.4)
        return None

    def player_phase(self):
        self.require_foreground("фаза плеера")
        t0 = self.adb.device_epoch_ms()
        self.send_key("ENTER", KEY_ENTER)
        ready_details = self.wait_marker("READY details")
        if ready_details is None:
            self.summary["notAvailable"]["player"] = "READY details не появился"
            return
        self.screenshot("details")
        self.send_key("ENTER", KEY_ENTER)
        ready_player = self.wait_marker("READY player")
        self.summary["player"] = {
            "readyDetailsMs": (ready_details - t0) if ready_details else None,
            "readyPlayerMs": (ready_player - t0) if ready_player else None,
        }
        if ready_player is None:
            self.summary["notAvailable"]["player"] = "READY player не появился"
            return
        self.screenshot("player")
        self.adb.shell(f"dumpsys gfxinfo {self.package} reset")
        # Perfetto идёт параллельно с циклом оверлея (CONTRACT §5.6).
        self.start_perfetto("player", duration_ms=45000)
        # Оверлей показывается каждые 2 с в течение 30 с (любая клавиша показывает оверлей).
        overlay_keys = 0
        deadline = time.time() + PLAYER_OVERLAY_DURATION_S
        while time.time() < deadline:
            time.sleep(PLAYER_OVERLAY_INTERVAL_S)
            self.send_key("UP", KEY_DPAD_UP)
            overlay_keys += 1
        scroll_source = self.summary["scroll"]["frames"]["source"]
        if ".proto.flutter." in self.package and "SurfaceView[" in scroll_source:
            # Keep the Flutter overlay's buffer layer selected during scrolling.
            # The second SurfaceView shown during playback belongs to Media3.
            layer = scroll_source.split(":", 1)[1]
            output = self.adb.shell(f"dumpsys SurfaceFlinger --latency '{layer}'")
            with open(os.path.join(self.out_dir, "surfaceflinger-latency-player.txt"), "w", encoding="utf-8") as f:
                f.write(output)
            self.summary["player"]["overlayFrames"] = {
                "source": scroll_source,
                "latency": parse_sf_latency(output),
            }
        self.finish_perfetto("player")
        self.summary["player"]["overlayKeys"] = overlay_keys
        self.summary["player"]["frames"] = self.frames_from_gfxinfo("player")
        self.summary["player"]["memory"] = self.measure_memory("player")
        self.send_key("BACK", KEY_BACK)
        time.sleep(2)
        self.send_key("BACK", KEY_BACK)

    def leak_check(self):
        self.require_foreground("проверка утечек")
        pss_points = {}
        for cycle in range(1, LEAK_CYCLES + 1):
            self.require_foreground(f"цикл {cycle}")
            # Буфер маркеров очищается на каждом цикле: wait_marker не должен
            # находить устаревшие READY от предыдущих циклов или фазы плеера.
            self.adb.shell("logcat -c", timeout=15)
            self.send_key("ENTER", KEY_ENTER)
            if self.wait_marker("READY details", timeout_s=15) is None:
                self.summary["notAvailable"]["leak"] = f"READY details не появился в цикле {cycle}"
                break
            self.send_key("ENTER", KEY_ENTER)
            if self.wait_marker("READY player", timeout_s=15) is None:
                self.summary["notAvailable"]["leak"] = f"READY player не появился в цикле {cycle}"
                break
            time.sleep(LEAK_PLAYER_SECONDS)
            self.send_key("BACK", KEY_BACK)
            time.sleep(1.5)
            self.send_key("BACK", KEY_BACK)
            time.sleep(1.5)
            if cycle in (1, 10, LEAK_CYCLES):
                mem = self.measure_memory(f"leak-cycle{cycle}")
                pss_points[f"cycle{cycle}"] = mem["totalPssKb"]
        self.summary["leak"] = pss_points

    def run(self, cold_runs: int, warm_runs: int):
        os.makedirs(self.out_dir, exist_ok=True)
        # CONTRACT §5.1: проверка переднего плана — перед каждой серией клавиш
        # (холодный старт клавишами не пользуется); см. require_foreground в сценариях.
        self.summary["precondition"] = "проверяется перед каждой серией клавиш"
        # CONTRACT §2: холодный кеш (pm clear перед каждым запуском) и тёплый
        # (кеш WebView сохраняется между запусками); прогоны помечены метками.
        self.summary["coldStart"] = [self.start_run(f"cold-{i + 1}", clear_cache=True)
                                     for i in range(cold_runs)]
        self.summary["warmStart"] = [self.start_run(f"warm-{i + 1}", clear_cache=False)
                                     for i in range(warm_runs)]
        time.sleep(5)  # CONTRACT §5.3: после READY — 5 с, затем meminfo.
        self.measure_memory("afterReady")
        self.screenshot("home")
        self.scroll_scenario()
        # focus_latency() не затирает кадры скролла (источник кадров записан
        # в scroll_scenario через setdefault).
        self.summary["scroll"].update(self.focus_latency())
        self.summary["scroll"]["keys"] = sum(count for _, _, count in SCROLL_KEYS)
        self.measure_memory("afterScroll")
        self.player_phase()
        self.leak_check()
        self.save()
        print(f"Итог: {self.out_dir}/summary.json")


def main() -> int:
    parser = argparse.ArgumentParser(description="Измерительный стенд прототипов UI (CONTRACT §5)")
    parser.add_argument("--serial", required=True, help="adb-серийный номер (ip:port или emulator-XXXX)")
    parser.add_argument("--package", required=True, help="пакет приложения")
    parser.add_argument("--activity", required=True, help="компонент запуска, pkg/.Activity")
    parser.add_argument("--base-url", default="http://10.0.2.2:8765/",
                        help="baseUrl фикстуры (CONTRACT §2); передаётся через am start --es baseUrl")
    parser.add_argument("--runs", type=int, default=1, help="число прогонов холодного старта (pm clear)")
    parser.add_argument("--warm-runs", type=int, default=1, help="число прогонов тёплого старта (кеш сохранён)")
    parser.add_argument("--out", required=True, help="каталог результатов")
    args = parser.parse_args()

    harness = Harness(Adb(args.serial), args.package, args.activity, args.out, args.base_url)
    harness.run(args.runs, args.warm_runs)
    return 0


if __name__ == "__main__":
    sys.exit(main())
