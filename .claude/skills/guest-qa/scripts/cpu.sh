#!/bin/bash
# cpu.sh NAME_OR_PID [SECONDS]  - average CPU of one process, in percent of one core.
# /proc/stat is faked and static in the guest, so top and friends read 0%; per-process
# counters in /proc/PID/stat are real.
p=$1; s=${2:-5}
case "$p" in *[!0-9]*) p=$(pgrep -x "$1" | head -1);; esac
[ -r "/proc/$p/stat" ] || { echo "no such process: $1" >&2; exit 1; }
hz=$(getconf CLK_TCK)
a=$(awk '{print $14+$15}' /proc/$p/stat); sleep "$s"; b=$(awk '{print $14+$15}' /proc/$p/stat)
echo "$(cat /proc/$p/comm) pid $p: $(( (b - a) * 100 / hz / s ))%"
