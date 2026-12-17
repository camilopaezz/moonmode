"""Parse one `dumpsys gfxinfo <pkg> framestats` dump into per-capture metrics (JSON line)."""
import json, re, statistics, sys

text = open(sys.argv[1]).read()
label = sys.argv[2]
def summary(name):
    m = re.search(rf"{re.escape(name)}: (\d+)", text)
    return int(m.group(1)) if m else None
rows, header = [], None
block = text.split("---PROFILEDATA---")
if len(block) >= 2:
    lines = [l for l in block[1].strip().splitlines() if l.strip()]
    header = [h.strip() for h in lines[0].rstrip(",").split(",")]
    for l in lines[1:]:
        vals = l.rstrip(",").split(",")
        if len(vals) < len(header): continue
        r = dict(zip(header, (int(v) for v in vals)))
        if r["Flags"] == 0: rows.append(r)
ms = lambda ns: ns / 1e6
def p(vals, q):
    vals = sorted(vals)
    return vals[min(len(vals) - 1, int(round(q * (len(vals) - 1))))] if vals else None
frame = [ms(r["FrameCompleted"] - r["IntendedVsync"]) for r in rows]
render = [ms(r["FrameCompleted"] - r["IssueDrawCommandsStart"]) for r in rows]
ui = [ms(r["SyncQueued"] - r["IntendedVsync"]) for r in rows]
missed = sum(1 for r in rows if "FrameDeadline" in r and r["FrameCompleted"] > r["FrameDeadline"])
print(json.dumps({
    "label": label, "frames": len(rows), "missed": missed,
    "p95_frame_ms": p(frame, .95),
    "median_render_ms": statistics.median(render) if render else None,
    "median_ui_ms": statistics.median(ui) if ui else None,
    "slow_ui": summary("Number Slow UI thread"),
    "slow_draw": summary("Number Slow issue draw commands"),
    "janky": summary("Janky frames"),
}))
