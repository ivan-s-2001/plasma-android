#!/usr/bin/env bash
# Revoke -> restart on one TV against a running plasma-sync (PlasmaSyncE2EProbe).
# usage: PW_FILE=<password file> [SERIAL=emulator-5626] [PORT=18081] revoke-restart.sh [all|revoke|<probe command> [args]]
# Needs the debug and androidTest APKs installed. The host is the second device of the server.
set -euo pipefail
SERIAL=${SERIAL:-emulator-5626}; PORT=${PORT:-18081}; P=app.plasmatv.tv.debug; TV=e2e-tv
: "${PW_FILE:?}"
SEQ=${PW_FILE%/*}/seq
a() { adb -s "$SERIAL" "$@"; }

start() { # a new application process
  echo 0 > "$SEQ"
  a shell am force-stop $P; a shell run-as $P rm -rf files/e2e
  nohup adb -s "$SERIAL" shell am instrument -w -e password "$(cat "$PW_FILE")" \
    $P.test/app.plasmatv.tv.ui.sync.PlasmaSyncE2EProbe > "${PW_FILE%/*}/instr.log" 2>&1 &
  for _ in {1..150}; do /usr/bin/sleep 0.3; a shell run-as $P ls files/e2e/ready >/dev/null 2>&1 && break; done
  /usr/bin/sleep 3
  echo "[$(date +%T)] app restarted"
}
cmd() {
  local n r=""; n=$(( $(cat "$SEQ") + 1 )); echo $n > "$SEQ"
  (IFS=$'\t'; printf '%s\n' "$*") | a shell "run-as $P sh -c 'cat > files/e2e/c.tmp && mv files/e2e/c.tmp files/e2e/$n.cmd'"
  for _ in {1..500}; do r=$(a shell run-as $P cat files/e2e/$n.out 2>/dev/null) && [[ -n $r ]] && break; /usr/bin/sleep 0.2; done
  echo "$r" | tr -d '\r'
}
expect() { # substring... of the state, polled for 30 s
  local r ok
  for _ in {1..15}; do
    r=$(cmd state); ok=1
    for x in "$@"; do [[ $r == *"$x"* ]] || ok=0; done
    (( ok )) && { echo "[$(date +%T)] OK: $*"; return; }
    /usr/bin/sleep 2
  done
  echo "FAIL: expected $*"; echo "$r"; exit 1
}
revoke() { # the host signs in as another device and revokes the TV
  PW_FILE=$PW_FILE python3 -I - "http://127.0.0.1:$PORT/v1" $TV <<'PY'
import json, os, sys, time, urllib.error, urllib.request
base, name = sys.argv[1:]
def call(path, method="GET", body=None, token=None):
    headers = {"Content-Type": "application/json"}
    if token: headers["Authorization"] = "Bearer " + token
    data = None if body is None else json.dumps(body).encode()
    for _ in range(5):
        try:
            with urllib.request.urlopen(urllib.request.Request(base + path, data, headers, method=method), timeout=10) as r:
                text = r.read()
                return json.loads(text) if text else None
        except urllib.error.HTTPError as e:
            if e.code != 429: raise
            time.sleep(int(e.headers.get("Retry-After", "5")) + 1)
    sys.exit("rate limited")
token = call("/login", "POST", {"password": open(os.environ["PW_FILE"]).read().strip(), "deviceName": "host"})["token"]
ids = [d["id"] for d in call("/devices", token=token) if d["name"] == name and not d.get("revokedAt")]
for i in ids: call("/devices/" + i, "DELETE", token=token)
print("revoked", len(ids))
PY
}
login() { # the server limits sign-ins: wait and repeat
  local r
  for _ in {1..8}; do
    r=$(cmd login http://10.0.2.2:$PORT/ $TV); [[ $r == *QUOTA* ]] || break
    /usr/bin/sleep 15
  done
  echo "$r"
}

case ${1:-all} in
  start) start ;;
  revoke) revoke ;;
  all)
    start; cmd setup; login
    expect auth=AUTHORIZED enabled=true
    revoke; expect auth=REAUTH_REQUIRED
    start; expect auth=REAUTH_REQUIRED enabled=false
    start; expect auth=REAUTH_REQUIRED
    login; expect auth=AUTHORIZED enabled=true
    start; expect auth=AUTHORIZED enabled=true
    revoke; expect auth=REAUTH_REQUIRED
    start; expect auth=REAUTH_REQUIRED
    cmd signout; expect auth=DISCONNECTED
    start; expect auth=DISCONNECTED enabled=false
    echo "SCENARIO PASSED" ;;
  login) login ;;
  *) cmd "$@" ;;
esac
