#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "$0")"
mkdir -p fonts
design=../../../ui/design/src/main/res
cp "$design"/font/inter_{regular,semibold,bold}.ttf fonts/
cp "$design/raw/license_inter.txt" fonts/LICENSE.txt
