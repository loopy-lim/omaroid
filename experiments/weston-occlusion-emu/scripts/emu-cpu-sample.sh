#!/data/data/com.termux/files/usr/bin/bash
# usage: tmp-cpu.sh <pid> <seconds> <label>
P=/data/data/com.termux/files/usr
PID=$1; DUR=$2; LABEL=$3
tick1=$(awk '{print $14+$15}' /proc/$PID/stat 2>/dev/null)
t1=$(date +%s.%N)
sleep "$DUR"
tick2=$(awk '{print $14+$15}' /proc/$PID/stat 2>/dev/null)
t2=$(date +%s.%N)
pidstat=$(awk '{print $3}' /proc/$PID/stat 2>/dev/null)
echo "$LABEL pid=$PID state=$pidstat ticks=($tick1 -> $tick2) cpu_pct=$(echo "scale=1; ($tick2 - $tick1) / ($t2 - $t1)" | $P/bin/bc -l 2>/dev/null || echo calc-na)"
