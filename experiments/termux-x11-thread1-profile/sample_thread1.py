#!/usr/bin/env python3
"""Sample one process's per-thread CPU/wchan into JSONL. Observation only.

Companion to the Termux:X11 Thread-1 decomposition experiment (README.md).
It records what /proc reports; it does not measure latency or judge performance.
"""
import argparse
import json
import os
import signal
import sys
import time

FIELDS = ("utime", "stime", "cutime", "cstime")  # clock ticks, fields 14-17


def read_stat(tid_dir):
    try:
        with open(tid_dir + "/stat", "rb") as handle:
            raw = handle.read().decode("ascii", "replace")
    except (FileNotFoundError, ProcessLookupError):
        return None
    # comm may contain spaces/parens; the pid prefix is digits only.
    start, close = raw.find("("), raw.rfind(")")
    if start < 0 or close <= start:
        return None
    parts = raw[close + 2:].split()
    state = parts[0]
    values = {"state": state, "comm": raw[start + 1:close]}
    # parts index 0 == state == field 3; utime is field 14 -> parts[11]
    for offset, name in enumerate(FIELDS):
        index = 11 + offset
        if index < len(parts):
            values[name] = int(parts[index])
    return values


def read_wchan(tid_dir):
    try:
        with open(tid_dir + "/wchan", "rb") as handle:
            return handle.read().decode("ascii", "replace").strip() or "?"
    except (FileNotFoundError, ProcessLookupError, OSError):
        return "?"


def sample(pid, threads):
    tasks = f"/proc/{pid}/task"
    try:
        tids = sorted(int(name) for name in os.listdir(tasks) if name.isdigit())
    except (FileNotFoundError, ProcessLookupError):
        return None
    result = {}
    for tid in tids:
        stat = read_stat(f"{tasks}/{tid}")
        if stat is None:
            continue
        entry = {"stat": stat}
        if threads or "Thread-1" in stat["comm"]:
            entry["wchan"] = read_wchan(f"{tasks}/{tid}")
        result[str(tid)] = entry
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pid", type=int, help="target process pid (termux-x11)")
    parser.add_argument("--interval", type=float, default=1.0, help="seconds between samples")
    parser.add_argument("--duration", type=float, default=10.0, help="total seconds")
    parser.add_argument("--threads", action="store_true", help="record wchan for every thread")
    parser.add_argument("--output", required=True, help="JSONL output path (refuses overwrite)")
    args = parser.parse_args()
    if args.interval <= 0 or args.duration <= 0:
        parser.error("interval and duration must be positive")
    if os.path.exists(args.output):
        parser.error("refuse to overwrite existing output")

    running = True

    def stop(_signum, _frame):
        nonlocal running
        running = False

    signal.signal(signal.SIGINT, stop)
    with open(args.output, "x", encoding="utf-8") as sink:
        deadline = time.monotonic() + args.duration
        while running and time.monotonic() < deadline:
            threads_snapshot = sample(args.pid, args.threads)
            if threads_snapshot is None:
                print("process gone", file=sys.stderr)
                return 1
            sink.write(json.dumps({"t": time.time(), "pid": args.pid, "tasks": threads_snapshot},
                                  ensure_ascii=False, sort_keys=True) + "\n")
            sink.flush()
            time.sleep(max(0.0, min(args.interval, deadline - time.monotonic())))
    return 0


if __name__ == "__main__":
    sys.exit(main())
