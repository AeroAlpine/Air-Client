"""
Recorded routes for the Commission Bot: the player's own runs from the Forge (Interaction Logger,
file names "weg_..."), replayed 1:1 - no path finding at all.

    python tools/mining/build_recorded_routes.py [interactions folder]

Writes src/client/resources/assets/coflmod/mining/recorded_routes.json:
    {"routes": [{"name", "key", "start", "end", "seconds",
                 "track": [[t, x, y, z, yaw, pitch, onGround, sprinting, sneaking], ...],
                 "clicks": [{"t", "pos", "yaw", "pitch", "sneak", "tp", "from", "land"}, ...]}]}

"track" is every recorded position (the bot walks from point to point with the recorded sprint /
sneak / jumps), "clicks" every AOTV right-click that teleported: where the player stood, where he
looked, when the server moved him ("tp", "from") and where he came out ("land").

Route keys (which commission uses a route) come from the file name; EXCLUDED routes are wrong.
"""
import json
import math
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DEFAULT_DIR = Path.home() / "curseforge/minecraft/Instances/test/logs/interactions"
OUT = ROOT / "src/client/resources/assets/coflmod/mining/recorded_routes.json"
FORGE = (0.5, 149.0, -68.5)
# the player said this one is wrong
EXCLUDED = {"weg_lava_springs_2"}
# the routes from the Forge (older recordings are tours with other starts)
SINCE = "2026-11-23"

# file name -> route key (what the Commission Bot asks for)
KEYS = [
    (r"lava_spring", "lava springs"),
    (r"cli[fv]+side", "cliffside veins"),
    (r"rem?parts?_quarry|rampart", "rampart's quarry"),
    (r"upper_mines", "upper mines"),
    (r"royal_mines", "royal mines"),
    (r"royal_pa?l?ace|royal_place|royal_palce", "mines"),   # spots for "Mithril/Titanium Miner" anywhere
    (r"dwarven_mines", "mines"),
    (r"goblin", "goblins"),
    (r"cl[ae]?[it]+[ae]?t?e?_walker|glacite|walker", "walkers"),
    (r"king", "king"),
]


def key_of(stem):
    s = stem.lower()
    for pattern, key in KEYS:
        if re.search(pattern, s):
            return key
    return None


def r1(v):
    return [round(v[0], 2), round(v[1], 2), round(v[2], 2)]


def build_route(path):
    d = json.loads(path.read_text(encoding="utf-8"))
    stem = re.sub(r"^\d{4}-\d\d-\d\d_\d\d-\d\d-\d\d_", "", path.stem)
    if stem.lower() in EXCLUDED:
        return None, f"excluded {stem}"
    key = key_of(stem)
    if key is None:
        return None, f"no key for {stem}"
    pts = d["path"]  # [t, x, y, z, yaw, pitch, onGround, sprinting, sneaking]
    events = d["events"]
    teleports = [e for e in events if e["type"] == "teleport"]
    uses = [e for e in events if e["type"] == "use_item"]
    if not teleports:
        return None, f"no teleports in {stem}"

    def near(t):
        return min(pts, key=lambda p: abs(p[0] - t))

    clicks = []
    used = set()
    for tp in teleports:
        t = tp["t"]
        use = max((u for u in uses if t - 0.45 <= u["t"] <= t and id(u) not in used),
                  key=lambda u: u["t"], default=None)
        if use is not None:
            used.add(id(use))
            c = {"t": use["t"], "pos": r1(use["pos"]), "yaw": round(use["yaw"], 1), "pitch": round(use["pitch"], 1)}
        else:
            # no click event (a tick off): look from where the server took him to the landing
            f, l = tp["from"], tp["pos"]
            dx, dy, dz = l[0] - f[0], l[1] - f[1], l[2] - f[2]
            c = {"t": round(t - 0.05, 2), "pos": r1(f),
                 "yaw": round(math.degrees(math.atan2(dz, dx)) - 90, 1),
                 "pitch": round(-math.degrees(math.atan2(dy, math.hypot(dx, dz))), 1)}
        c["sneak"] = int(near(c["t"])[8])
        c["tp"] = t
        c["from"] = r1(tp["from"])
        c["land"] = r1(tp["pos"])
        clicks.append(c)
    track = [[round(p[0], 2)] + r1(p[1:4]) + [round(p[4], 1), round(p[5], 1), int(p[6]), int(p[7]), int(p[8])]
             for p in pts]
    return {"name": stem, "key": key, "start": r1(pts[0][1:4]), "end": r1(pts[-1][1:4]),
            "seconds": d.get("durationSeconds"), "track": track, "clicks": clicks}, None


def main():
    folder = Path(sys.argv[1]) if len(sys.argv) > 1 else DEFAULT_DIR
    routes = []
    for f in sorted(folder.glob("*.json")):
        if not re.search(r"_weg_", f.name, re.I):
            continue
        if f.name < SINCE:
            continue  # the route set from the Forge was recorded from this day on
        route, why = build_route(f)
        if route is None:
            print("skip:", why)
            continue
        routes.append(route)
    # chains ("x_zu_y") start where another route ends: they are kept as their own routes, the
    # bot only uses them from their start
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps({"info": __doc__.strip().splitlines()[0], "routes": routes}, separators=(",", ":")),
                   encoding="utf-8")
    by = {}
    for r in routes:
        by.setdefault(r["key"], []).append(r["name"])
    for k, names in sorted(by.items()):
        print(f"{k:18s} {len(names)}: {', '.join(names)}")
    print(f"{len(routes)} routes -> {OUT}")


if __name__ == "__main__":
    main()
