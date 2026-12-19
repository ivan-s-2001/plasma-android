#!/usr/bin/env python3
"""HTTP-раздача фикстуры (CONTRACT §2): `fixture/out/` на порту 8765.

Только стандартная библиотека Python 3. Задержка на каждый запрос — заменитель CDN:
детерминированные 40–160 мс (seed 42); `--delay <мс>` задаёт фиксированную задержку,
`--delay 0` выключает её. Каждый ответ несёт `Cache-Control: max-age=3600`.
Каждый запрос логируется.

Запуск: `python3 fixture/serve.py [--delay 0] [--port 8765]`.
Эмулятор получает baseUrl `http://10.0.2.2:8765/`; ТВ — `http://<pc-lan-ip>:8765/`.
"""

import argparse
import functools
import os
import random
import time
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "out")
DEFAULT_PORT = 8765
DELAY_MIN_MS = 40
DELAY_MAX_MS = 160


class FixtureHandler(SimpleHTTPRequestHandler):
    """Раздача fixture/out + детерминированная задержка + Cache-Control + лог запросов."""

    rng = random.Random(42)
    fixed_delay_ms: float | None = None  # None → детерминированные 40–160 мс

    def _delay_ms(self) -> float:
        if self.fixed_delay_ms is not None:
            return self.fixed_delay_ms
        return self.rng.uniform(DELAY_MIN_MS, DELAY_MAX_MS)

    def send_head(self):
        delay = self._delay_ms()
        if delay > 0:
            time.sleep(delay / 1000.0)
        return super().send_head()

    def end_headers(self):
        self.send_header("Cache-Control", "max-age=3600")
        # CORS: страница бандла живёт на appassets.androidplatform.net, фикстура —
        # на 10.0.2.2:8765; без заголовка WebView блокирует ответ (TypeError:
        # Failed to fetch, проверено на tv34).
        self.send_header("Access-Control-Allow-Origin", "*")
        super().end_headers()

    def log_message(self, fmt, *args):
        delay = self._delay_ms()
        print("[serve] {} - {} (задержка {:.0f} мс)".format(
            self.address_string(), fmt % args, delay), flush=True)


def main() -> int:
    parser = argparse.ArgumentParser(description="HTTP-раздача фикстуры прототипов UI (CONTRACT §2)")
    parser.add_argument("--delay", type=int, default=None,
                        help="фиксированная задержка в мс; 0 — выключить; по умолчанию детерминированные 40–160 мс (seed 42)")
    parser.add_argument("--port", type=int, default=DEFAULT_PORT)
    args = parser.parse_args()

    if not os.path.isdir(OUT):
        print("serve.py: нет {} — сначала запустите fixture/gen.py".format(OUT), flush=True)
        return 1

    FixtureHandler.fixed_delay_ms = float(args.delay) if args.delay is not None else None
    handler = functools.partial(FixtureHandler, directory=OUT)
    server = ThreadingHTTPServer(("", args.port), handler)
    server.daemon_threads = True
    print("serve.py: раздача {} на порту {} (задержка: {})".format(
        OUT, args.port,
        "выключена" if args.delay == 0 else
        ("фиксированная {} мс".format(args.delay) if args.delay is not None else "детерминированные 40–160 мс")),
        flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())