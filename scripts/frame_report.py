#!/usr/bin/env python3
"""Advisory Android framestats report; emulator timing varies with host load."""
import csv
import json
import math
import sys
from pathlib import Path


def parse_frames(text):
    """Read all window profile sections, not cumulative summary counters."""
    durations = []
    header = None
    in_profile = False
    seen = set()
    for line in text.splitlines():
        line = line.strip()
        if line == "---PROFILEDATA---":
            in_profile = not in_profile
            header = None
            continue
        if not in_profile or not line:
            continue
        row = next(csv.reader([line]))
        if row[0] == "Flags":
            header = {key: i for i, key in enumerate(row)}
            continue
        if not header or not {"Flags", "IntendedVsync", "FrameCompleted"} <= header.keys():
            continue
        try:
            flags = int(row[header["Flags"]])
            start = int(row[header["IntendedVsync"]])
            end = int(row[header["FrameCompleted"]])
        except (IndexError, ValueError):
            continue
        if flags != 0 or start <= 0 or end <= start or end >= 2**63 - 1:
            continue
        key = (start, end)
        if key in seen:
            continue
        seen.add(key)
        durations.append((end - start) / 1_000_000)
    return durations


def summarize(frames):
    frames = sorted(frames)
    if not frames:
        return {"status": "no_valid_frames", "sample_frames": 0}
    def percentile(p):
        return round(frames[max(0, math.ceil(len(frames) * p) - 1)], 2)
    return {
        "status": "ok",
        "sample_frames": len(frames),
        "p50_ms": percentile(.50),
        "p95_ms": percentile(.95),
        "p99_ms": percentile(.99),
        "worst_ms": round(frames[-1], 2),
        "over_60hz_percent": round(100 * sum(x > 1000 / 60 for x in frames) / len(frames), 2),
        "over_120hz_percent": round(100 * sum(x > 1000 / 120 for x in frames) / len(frames), 2),
        "note": "Advisory minified-release emulator navigation sample; not a controlled physical-device benchmark."
    }


def self_test():
    sample = """---PROFILEDATA---
Flags,IntendedVsync,FrameCompleted,
0,100000000,108000000,
0,120000000,140000000,
1,140000000,180000000,
0,180000000,9223372036854775807,
0,210000000,200000000,
---PROFILEDATA---
---PROFILEDATA---
Flags,IntendedVsync,FrameCompleted,
0,100000000,108000000,
0,300000000,340000000,
bad,300000000,340000000,
---PROFILEDATA---"""
    assert parse_frames(sample) == [8, 20, 40]
    report = summarize(parse_frames(sample))
    assert report["sample_frames"] == 3
    assert report["p50_ms"] == 20
    assert report["p95_ms"] == 40
    assert report["over_60hz_percent"] == 66.67
    assert report["over_120hz_percent"] == 66.67
    assert summarize([])["status"] == "no_valid_frames"
    print("Frame report self-test passed")


if __name__ == "__main__":
    if sys.argv[1:] == ["--self-test"]:
        self_test()
    else:
        print(json.dumps(summarize(parse_frames(Path(sys.argv[1]).read_text())), indent=2))
