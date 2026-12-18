#!/usr/bin/env bash
# usage: tv.sh <1|2> start|stop|shot NAME|<cmd> [args...]
S=$(dirname "$(readlink -f "$0")")
n=$1; shift
d=emulator-5622; [[ $n == 2 ]] && d=emulator-5624
P=app.plasmatv.tv.debug
a() { adb -s $d "$@"; }
case $1 in
  start)
    echo 0 > $S/seq$n
    a shell am force-stop $P; a shell run-as $P rm -rf files/e2e
    pw=$(cat $S/pw)
    nohup adb -s $d shell am instrument -w -e password "$pw" $P.test/app.plasmatv.tv.ui.sync.PlasmaSyncE2EProbe > $S/instr$n.log 2>&1 &
    for i in {1..100}; do /usr/bin/sleep 0.3; a shell run-as $P ls files/e2e/ready >/dev/null 2>&1 && { /usr/bin/sleep 1; a shell run-as $P cat files/e2e/ready >/dev/null 2>&1 && break; }; done
    echo "TV$n probe started $(date +%T)";;
  stop) a shell am force-stop $P; echo "TV$n app force-stopped $(date +%T)";;
  shot) a exec-out screencap -p | magick - -resize 960x540 $S/$2.png; echo $S/$2.png;;
  *)
    seq=$(( $(cat $S/seq$n) + 1 )); echo $seq > $S/seq$n
    (IFS=$'\t'; printf '%s\n' "$*") | a shell "run-as $P sh -c 'cat > files/e2e/c.tmp && mv files/e2e/c.tmp files/e2e/$seq.cmd'"
    for i in {1..500}; do r=$(a shell run-as $P cat files/e2e/$seq.out 2>/dev/null) && [[ -n $r ]] && break; /usr/bin/sleep 0.2; done
    echo "[$(date +%T) TV$n] $*"; echo "$r" | tr -d '\r' | sed 's/^/    /';;
esac
