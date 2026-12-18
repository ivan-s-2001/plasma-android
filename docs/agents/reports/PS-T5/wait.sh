#!/usr/bin/env bash
# usage: wait.sh <tv> <timeout-s> substring... ; prints the last state
S=$(dirname "$(readlink -f "$0")"); n=$1; end=$(( $(date +%s) + $2 )); shift 2; t0=$(date +%s)
while :; do
  r=$(timeout 40 $S/tv.sh $n state); ok=1
  for x in "$@"; do [[ $r == *"$x"* ]] || ok=0; done
  (( ok )) && { echo "MATCH after $(( $(date +%s)-t0 ))s"; break; }
  (( $(date +%s) >= end )) && { echo "TIMEOUT"; break; }
  /usr/bin/sleep 2
done
echo "$r"
