#!/usr/bin/env python3
"""Reject Cyrillic in app Kotlin literals, including raw strings and templates."""

import hashlib
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "legacy/app-tv/src/main"
CYRILLIC = re.compile(r"[\u0400-\u052f\u2de0-\u2dff\ua640-\ua69f]")
TOKEN = re.compile(r'//|/\*|"""|"|\x27|[{}]')
# Each entry pins the exact multiset of existing Cyrillic literals in a file.
# A changed or added literal invalidates the fingerprint, which keeps exceptions narrow.
ALLOWED = {
    # Persisted legacy profile name and intentional autonym/test parity table.
    "data/profile/ProfileStorage.kt": "93ee528f52ffc209a046f67117f8442f924b723974aa3363b92db16c7a835971",
    "ui/profile/ProfileScreen.kt": "6da140fdd4be01893bd14afe43ad5d1cc2a4eec98fc37e67e91e0c63fd703094",
    "ui/settings/SettingsScreen.kt": "901d8f55f901d372b2ae79cf0723b8afc7d345753d8e2b101139317a33ad162b",
    # Already bilingual protocol fields and exception copy.
    "data/SettingsRepository.kt": "7b095ad79fa75b62889b80dbeb77302f6122e35dd12e50b05cb58df09d598ba3",
    "remote/settings/RemoteSettingsHandler.kt": "0c6acf658ac07ebd715ec96311557762096c42acb2da5cc49c58f8b7f6ec4375",
    "ui/UserMessages.kt": "0af983890920fd541e85a0ddad7cf2fff6bcc145ffcb68811463021419aed6e1",
    # Russian fallback copy for callers without UI resources; production screens supply UiText.
    "playback/PlaybackFailure.kt": "4213b239b2093166f0076f8233ed54a6a3b5e0d30b41b3d2ae99a4b96309a345",
    "playback/PlayerPreparing.kt": "2f1d61036bb427918b5a46559ca282cad11e72a99be42780856c2cea8ae2a96f",
    "playback/TrackRules.kt": "ee24c2dab6f252cb0057641215c0e7a3bc9e21e027f04b20aa785b990f4c30e5",
    # Diagnostics, input parsing keys and internal row titles translated by HomeScreen.
    "playback/FrameRateOutput.kt": "21b5d7e366063de0877c2582c9a4ff05db09d42c7e5c66d010e58a09c6ccafba",
    "playback/IntroSkip.kt": "832760acc45ba9e481bc277390d673f065246c20a0c8230f7110a532402a8337",
    "ui/CatalogViewModels.kt": "f408291e60443771eec9258283c8100c552e9268921ad7fb4902ef2b9c95bb65",
    "ui/catalog/SearchViewModel.kt": "25050b88b1d2ce7790f48fd74c9195e8eb0e9a71babf99606ad386cffcb07f88",
    "ui/details/CrewRole.kt": "2dea6c2205e89acf229fccc383332e8f3b322dfd950816243bdc890533af24d5",
    "ui/files/EpisodeTags.kt": "c880d01187ca369c61b8916aae438a0a7908adf80718f1905d53caa2b069c3ca",
    "ui/files/ExternalSubtitles.kt": "e66905d371bf0bed37944e000343802f6956eac7dfda2ce1e9dc1bf0c17a8646",
    "ui/files/TorrentSelection.kt": "ab404a5e1079206fe23d2ba687bab252bd40853df1116aac387aed6732e821af",
    "ui/sources/ReleasePresentation.kt": "fdeb1c87aa01be8b7122682f07d834f300d8a0245d60647d9c3e2d2e665f0e1d",
}


def literals(source):
    def code(start, template=False):
        depth = 1
        while match := TOKEN.search(source, start):
            start = match.end()
            token = match[0]
            if token == "//":
                end = source.find("\n", start)
                start = len(source) if end == -1 else end + 1
            elif token == "/*":
                levels = 1
                for marker in re.finditer(r"/\*|\*/", source[start:]):
                    levels += 1 if marker[0] == "/*" else -1
                    if levels == 0:
                        start += marker.end()
                        break
                else:
                    return len(source)
            elif token in ('"', '"""', "'"):
                start = yield from quoted(match.start(), start, token)
            elif template:
                depth += 1 if token == "{" else -1
                if depth == 0:
                    return start
        return len(source)

    def quoted(first, start, delimiter):
        pieces = []
        cursor = start
        while cursor < len(source):
            if source.startswith(delimiter, cursor):
                yield first, "".join(pieces)
                return cursor + len(delimiter)
            if delimiter != '"""' and source[cursor] == "\\":
                escaped = re.match(r"\\u([0-9a-fA-F]{4})", source[cursor:])
                if escaped:
                    pieces.append(chr(int(escaped[1], 16)))
                    cursor += len(escaped[0])
                    continue
                pieces.append(source[cursor:cursor + 2])
                cursor += 2
                continue
            if delimiter != "'" and source.startswith("${", cursor):
                cursor = yield from code(cursor + 2, template=True)
                pieces.append("${…}")
            else:
                pieces.append(source[cursor])
                cursor += 1
        return cursor

    yield from code(0)


def main():
    failures = 0
    for path in sorted(SOURCE.rglob("*.kt")):
        key = path.relative_to(SOURCE).as_posix().removeprefix("kotlin/app/plasmatv/tv/")
        source = path.read_text(encoding="utf-8")
        matches = [(offset, value) for offset, value in literals(source) if CYRILLIC.search(value)]
        if not matches:
            continue
        fingerprint = hashlib.sha256("\0".join(sorted(value for _, value in matches)).encode()).hexdigest()
        if fingerprint == ALLOWED.get(key):
            continue
        for offset, literal in matches:
            failures += 1
            line = source.count("\n", 0, offset) + 1
            print(f"{path.relative_to(ROOT)}:{line}: {literal!r}")
    return int(failures > 0)


if __name__ == "__main__":
    raise SystemExit(main())
