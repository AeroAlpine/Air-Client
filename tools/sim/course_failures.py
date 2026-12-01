"""Why big-course runs (level 13) failed: the task, the last moves and the fall, per run.

    python tools/sim/course_failures.py <checkpoints.json> [minutes back]
"""
import collections
import glob
import json
import os
import sys
import time

cps = json.load(open(sys.argv[1]))
back = float(sys.argv[2]) if len(sys.argv) > 2 else 15
root = os.path.join(os.path.dirname(__file__), "..", "..", "run-sim")
files = [f for f in glob.glob(root + "/inst-*/astar-tests/auto-bot-*-13-*.jsonl")
         if os.path.getmtime(f) > time.time() - back * 60]
tasks = collections.Counter()
moves = collections.Counter()
for f in sorted(files, key=os.path.getmtime):
    L = [json.loads(l) for l in open(f, encoding="utf-8")]
    h, rows = L[0], L[1:]
    if not rows or rows[-1].get("result") == "ARRIVED":
        continue
    v = str(h["variant"])
    ox, oy, oz = 5000 + 600 * int(v), 150, 1000
    best = 0
    for r in rows:
        for i, c in enumerate(cps[v]):
            if i > best and abs(r["x"] - ox - c[0] - 0.5) < 2 and abs(r["z"] - oz - c[2] - 0.5) < 2 \
                    and abs(r["y"] - oy - c[1]) < 2.5:
                best = i
    task = cps[v][best][3]
    tasks[task] += 1
    fall = next((i for i, r in enumerate(rows) if r["y"] < oy + min(c[1] for c in cps[v]) - 3), len(rows) - 1)
    seq = []
    for r in rows[max(0, fall - 60):fall + 1]:
        m = r.get("move", "")
        if m and (not seq or seq[-1] != m):
            seq.append(m)
    last = rows[max(0, fall - 1)]
    kind = seq[-1].split(" ")[0] if seq else "?"
    moves[kind] += 1
    print(f"v{v} cp{best} {task:10s} {rows[-1]['status'][:28]:28s} last moves: {' | '.join(seq[-4:])}")
print("tasks:", tasks.most_common())
print("last move kinds:", moves.most_common())
