"""Aggregate results.jsonl into the three-way table (medians and min–max spread per build)."""
import json, statistics, sys
from collections import defaultdict
runs = defaultdict(list)
for l in open(sys.argv[1]):
    r = json.loads(l)
    if r["frames"]: runs[r["label"]].append(r)
keys = [("frames", "rendered"), ("missed", "missed"), ("p95_frame_ms", "p95 frame ms"),
        ("median_render_ms", "render proxy ms"), ("median_ui_ms", "UI+sched ms"),
        ("slow_ui", "slow UI"), ("slow_draw", "slow draw")]
print("| Build | n | " + " | ".join(k[1] + " (median, min–max)" for k in keys) + " |")
print("|---|---|" + "---|" * len(keys))
for label in sorted(runs):
    rs = runs[label]
    cells = []
    for k, _ in keys:
        v = [r[k] for r in rs if r[k] is not None]
        cells.append(f"{statistics.median(v):.2f} ({min(v):.2f}–{max(v):.2f})" if v else "–")
    print(f"| {label} | {len(rs)} | " + " | ".join(cells) + " |")
