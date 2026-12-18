#!/usr/bin/env python3
"""Проверка личных данных в отслеживаемом дереве.

Шаблоны лежат вне git (по умолчанию `local/privacy-patterns.txt`): по одному
регулярному выражению на строку, регистр не важен, `#` — комментарий.
Вывод содержит только `путь:строка: pattern #N` — номер шаблона, не совпавший
текст. Exit 1 при находках, иначе `privacy: 0 hits` и exit 0.
"""

import argparse
import re
import subprocess
import sys
from pathlib import Path


def load_patterns(path: Path) -> list[re.Pattern]:
    patterns = []
    for line in path.read_text(encoding="utf-8").splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            continue
        patterns.append(re.compile(stripped, re.IGNORECASE))
    return patterns


def is_binary(data: bytes) -> bool:
    if b"\x00" in data:
        return True
    try:
        data.decode("utf-8")
    except UnicodeDecodeError:
        return True
    return False


def tracked_files(repo_root: Path) -> list[str]:
    result = subprocess.run(
        ["git", "ls-files"],
        cwd=repo_root,
        capture_output=True,
        text=True,
        check=True,
    )
    return result.stdout.splitlines()


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--patterns",
        default="local/privacy-patterns.txt",
        help="путь к файлу шаблонов (вне git)",
    )
    args = parser.parse_args()

    patterns_path = Path(args.patterns)
    if not patterns_path.is_file():
        print("privacy: no local patterns, skipped")
        return 0

    patterns = load_patterns(patterns_path)
    if not patterns:
        print("privacy: no local patterns, skipped")
        return 0

    repo_root = Path(
        subprocess.run(
            ["git", "rev-parse", "--show-toplevel"],
            capture_output=True,
            text=True,
            check=True,
        ).stdout.strip()
    )

    hits = 0
    for rel in tracked_files(repo_root):
        path = repo_root / rel
        try:
            data = path.read_bytes()
        except OSError:
            continue
        if is_binary(data):
            continue
        text = data.decode("utf-8", errors="replace")
        for n, regex in enumerate(patterns, start=1):
            for match in regex.finditer(text):
                line_no = text.count("\n", 0, match.start()) + 1
                print(f"{rel}:{line_no}: pattern #{n}")
                hits += 1

    if hits:
        return 1
    print("privacy: 0 hits")
    return 0


if __name__ == "__main__":
    sys.exit(main())