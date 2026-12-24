#!/usr/bin/env python3
"""Synthetic-fixture HTTP server for playback robustness checks (test host only).

Range requests, a bandwidth limit and a switch that simulates a network/TorrServer outage:
  GET /__break?on=1   -> every media request fails (connections reset, then 503)
  GET /__break?on=0   -> normal service
  GET /__fail-range?once=1 -> the next nonzero Range open returns 503
  GET /FILE?buffering=stall -> send headers and hold the first body byte for a cancellation probe
  GET /FILE?buffering=check -> consume the signal that the stalled request started
  GET /__rate?kbps=N  -> new bandwidth limit in KiB/s (0 = unlimited)
Serves only files from the given directory. Never point it at user data.
"""
import argparse, os, re, threading, time
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
from urllib.parse import urlparse, parse_qs

state = {"broken": False, "kbps": 0, "fail_range": False}
buffering_requested = threading.Event()
lock = threading.Lock()

class Handler(BaseHTTPRequestHandler):
    def log_message(self, *a): pass

    def do_GET(self):
        url = urlparse(self.path)
        q = parse_qs(url.query)
        if q.get("buffering") == ["check"]:
            started = buffering_requested.is_set()
            buffering_requested.clear()
            return self.reply(200, b"true" if started else b"false")
        if q.get("buffering") == ["stall"]:
            self.send_response(200)
            self.send_header("Content-Length", "1000000")
            self.end_headers()
            buffering_requested.set()
            return threading.Event().wait(25)
        if url.path == "/__break":
            with lock: state["broken"] = q.get("on", ["1"])[0] == "1"
            return self.reply(200, b"ok")
        if url.path == "/__fail-range":
            with lock: state["fail_range"] = q.get("once", ["1"])[0] == "1"
            return self.reply(200, b"ok")
        if url.path == "/__rate":
            with lock: state["kbps"] = int(q.get("kbps", ["0"])[0])
            return self.reply(200, b"ok")
        if state["broken"]:
            return self.reply(503, b"down")
        name = os.path.basename(url.path)
        path = os.path.join(ROOT, name)
        if not name or not os.path.isfile(path):
            return self.reply(404, b"missing")
        size = os.path.getsize(path)
        start, end = 0, size - 1
        m = re.match(r"bytes=(\d*)-(\d*)", self.headers.get("Range", ""))
        if m and (m.group(1) or m.group(2)):
            start = int(m.group(1)) if m.group(1) else size - int(m.group(2))
            end = int(m.group(2)) if m.group(1) and m.group(2) else size - 1
            if start > 0:
                with lock:
                    fail_open = state["fail_range"]
                    state["fail_range"] = False
                if fail_open:
                    print(f"returning 503 for test Range start {start}", flush=True)
                    return self.reply(503, b"range temporarily unavailable")
            self.send_response(206)
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        else:
            self.send_response(200)
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(end - start + 1))
        self.end_headers()
        with open(path, "rb") as f:
            f.seek(start)
            left = end - start + 1
            while left > 0:
                if state["broken"]:
                    return  # drop the connection mid-body
                chunk = f.read(min(64 * 1024, left))
                if not chunk: return
                try: self.wfile.write(chunk)
                except (BrokenPipeError, ConnectionResetError): return
                left -= len(chunk)
                kbps = state["kbps"]
                if kbps: time.sleep(len(chunk) / (kbps * 1024))

    def reply(self, code, body):
        self.send_response(code)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("directory"); p.add_argument("--port", type=int, default=8001); p.add_argument("--bind", default="0.0.0.0")
    a = p.parse_args()
    ROOT = os.path.abspath(a.directory)
    ThreadingHTTPServer((a.bind, a.port), Handler).serve_forever()
