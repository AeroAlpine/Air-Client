"""
Steering style from the player's course runs (Interaction Logger "steering" rows, /kurs).

    python tools/sim/analyze_steering.py [interactions folder]

Prints the numbers the bot's steering uses: turn speed, how far the view leads the walking
direction, pitch, view jitter on straights, keys (strafing, sprint, sneak), jump timing.
"""
import glob
import json
import math
import os
import statistics as st
import sys

DIR = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.expanduser("~"), "curseforge", "minecraft",
                                                          "Instances", "test", "logs", "interactions")


def wrap(a):
    return (a + 180) % 360 - 180


def pct(xs, ps=(10, 50, 90, 99)):
    if not xs:
        return {}
    s = sorted(xs)
    return {p: round(s[min(len(s) - 1, int(len(s) * p / 100))], 2) for p in ps}


rows_by_speed = {}
for fn in sorted(glob.glob(os.path.join(DIR, "*kurs_v*.json"))):
    if "abgebrochen" in fn:
        continue
    d = json.load(open(fn, encoding="utf-8"))
    if "steering" not in d:
        continue
    speed = int(fn.rsplit("_", 1)[1].split(".")[0])
    rows_by_speed.setdefault(speed, []).append(d["steering"])

for speed, runs in sorted(rows_by_speed.items()):
    yaw_rate, yaw_rate_turning, pitch_flat, jitter, lead_ticks, look_err = [], [], [], [], [], []
    ground_speed, keys_w, keys_strafe, keys_s, keys_sprint, keys_sneak, n_ground = [], 0, 0, 0, 0, 0, 0
    jump_speed, turn_peaks = [], []
    for rows in runs:
        n = len(rows)
        heading = []
        for r in rows:
            vx, vz = r[4], r[6]
            heading.append(math.degrees(math.atan2(-vx, vz)) if math.hypot(vx, vz) > 0.08 else None)
        for i in range(1, n):
            a, b = rows[i - 1], rows[i]
            dy = abs(wrap(b[7] - a[7]))
            yaw_rate.append(dy)
            hs = math.hypot(b[4], b[6])
            if b[9] and hs > 0.05:
                n_ground += 1
                ground_speed.append(hs)
                k = int(b[10])
                keys_w += 1 if k & 1 else 0
                keys_strafe += 1 if k & 12 else 0
                keys_s += 1 if k & 2 else 0
                keys_sprint += 1 if k & 128 else 0
                keys_sneak += 1 if k & 64 else 0
                if abs(b[2] - a[2]) < 0.01:
                    pitch_flat.append(b[8])
            if heading[i] is not None:
                look_err.append(abs(wrap(b[7] - heading[i])))
            # jump: leaving the ground with the jump key
            if a[9] and not b[9] and int(b[10]) & 16:
                jump_speed.append(hs)
        # turns: windows where the view turns > 30 deg within 20 ticks: peak rate
        i = 0
        while i < n - 20:
            tot = abs(wrap(rows[i + 20][7] - rows[i][7]))
            if tot > 30:
                rates = [abs(wrap(rows[j + 1][7] - rows[j][7])) for j in range(i, i + 20)]
                turn_peaks.append((round(tot), round(max(rates), 1), sum(1 for r in rates if r > 2)))
                yaw_rate_turning.extend(rates)
                i += 20
            else:
                i += 1
        # jitter on straights: heading steady (< 3 deg change over 10 ticks) -> view noise
        for i in range(10, n - 10):
            h0, h1 = heading[i - 10], heading[i + 10]
            if h0 is None or h1 is None or abs(wrap(h1 - h0)) > 3:
                continue
            seg = [rows[j][7] for j in range(i - 5, i + 6)]
            m = st.mean(seg)
            jitter.append(st.pstdev([wrap(s - m) for s in seg]))
        # lead: how many ticks the view yaw runs ahead of the walking heading (cross-correlation)
        best, best_lag = None, 0
        for lag in range(0, 16):
            errs = [abs(wrap(rows[i][7] - heading[i + lag])) for i in range(0, n - lag)
                    if heading[i + lag] is not None]
            if len(errs) < 50:
                continue
            e = st.mean(errs)
            if best is None or e < best:
                best, best_lag = e, lag
        lead_ticks.append(best_lag)
    print(f"=== speed {speed}%  runs {len(runs)}")
    print("ground speed b/t", pct(ground_speed))
    print("yaw change per tick (all)", pct(yaw_rate))
    print("yaw change per tick (in turns)", pct(yaw_rate_turning))
    print("turn peaks (total deg, peak deg/tick, ticks>2deg) sample", turn_peaks[:12])
    print("view vs walking heading |err| deg", pct(look_err))
    print("view leads heading by ticks per run", lead_ticks, "-> mean", round(st.mean(lead_ticks), 1))
    print("pitch on flat ground", pct(pitch_flat), "mean", round(st.mean(pitch_flat), 1) if pitch_flat else None)
    print("view jitter on straights (std deg)", pct(jitter))
    if n_ground:
        print("keys on ground: W %.0f%% strafe %.0f%% S %.0f%% sprinting %.0f%% sneak %.0f%%" % (
            100 * keys_w / n_ground, 100 * keys_strafe / n_ground, 100 * keys_s / n_ground,
            100 * keys_sprint / n_ground, 100 * keys_sneak / n_ground))
    print("speed at jump take-off", pct(jump_speed), "jumps", len(jump_speed))
