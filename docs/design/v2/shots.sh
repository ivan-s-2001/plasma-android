#!/bin/bash
# Снимки макетов: ./shots.sh <папка> [фильтр по id/устройству, например 'player/|/phone']
# Нужен node и Chromium: путь в CHROME, иначе ищется chromium или google-chrome.
set -euo pipefail
cd "$(dirname "$0")"
out=$(realpath -m "${1:?папка для снимков}"); filter=${2:-.}
chrome=${CHROME:-$(command -v chromium || command -v google-chrome || true)}
[ -x "$chrome" ] || { echo 'Нет Chromium: укажите путь в CHROME' >&2; exit 1; }
mkdir -p "$out"
list=$(node -e '
const c=require("vm").createContext({});
require("vm").runInContext(require("fs").readFileSync("screens.js","utf8")+";globalThis.X={SCREENS,DEVICES,srcOf}",c);
const {SCREENS,DEVICES,srcOf}=c.X;
for(const x of SCREENS.flatMap(g=>g[1]))for(const d in DEVICES){const s=srcOf(x,d);if(s)console.log([x[0]+"/"+d,s,DEVICES[d][1],DEVICES[d][2]].join("\t"))}')
while IFS=$'\t' read -r id src w h; do
  while [ "$(jobs -rp | wc -l)" -ge 4 ]; do wait -n; done
  "$chrome" --headless --no-sandbox --hide-scrollbars --allow-file-access-from-files --virtual-time-budget=3000 \
    --window-size="$w,$h" --screenshot="$out/${id/\//-}.png" "file://$PWD/$src" >/dev/null 2>&1 &
done < <(grep -E "$filter" <<<"$list")
wait
