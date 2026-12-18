#!/usr/bin/env python3
"""Check local Markdown link destinations (anchors are intentionally ignored)."""
import os
from pathlib import Path
import re
import sys
from urllib.parse import unquote

ROOT = Path(__file__).resolve().parents[2]
EXCLUDED = {"node_modules", "build", ".git", ".gradle"}
AUDIT = ROOT / "docs/agents/audit.md"
LINK = re.compile(r"\]\(([^)\n]*)\)")


def markdown_files(paths):
    found = set()
    for path in paths:
        path = path.resolve()
        if path.is_dir():
            for directory, dirs, files in os.walk(path):
                dirs[:] = sorted(d for d in dirs if d not in EXCLUDED)
                for name in files:
                    if name.endswith(".md"):
                        found.add(Path(directory) / name)
        else:
            found.add(path)
    return sorted(p for p in found if p != AUDIT and not EXCLUDED.intersection(p.parts))


def links(path):
    fenced = False
    for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        if line.lstrip().startswith("```"):
            fenced = not fenced
            continue
        if not fenced:
            # Preserve offsets while hiding inline examples from link matching.
            visible = re.sub(r"`[^`]*`", lambda m: " " * len(m.group()), line)
            for match in LINK.finditer(visible):
                yield number, match


def local_path(target):
    if target.startswith(("http://", "https://", "mailto:", "#")):
        return None
    return unquote(re.split(r"[#?]", target, maxsplit=1)[0])


def main():
    broken = False
    for path in markdown_files([Path(p) for p in sys.argv[1:]] or [ROOT]):
        for number, match in links(path):
            target = match.group(1)
            destination = local_path(target)
            if destination is not None and not (path.parent / destination).exists():
                label = path.relative_to(ROOT) if path.is_relative_to(ROOT) else path
                print(f"{label}:{number}: {target}")
                broken = True
    return int(broken)


if __name__ == "__main__":
    sys.exit(main())
