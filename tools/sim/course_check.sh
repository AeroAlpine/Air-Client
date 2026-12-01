#!/bin/bash
# usage: tools/sim/course_check.sh <runs> <seed> [genes json]
# Big courses (level 13): per variant how many runs reached the finish, how many of them without a
# fall, and whether the goal holds: every run finishes, at most one with exactly one fall per 5.
cd "$(dirname "$0")/../.."
./gradlew.bat :baritone:jar -q >/dev/null 2>&1 || echo "baritone jar build FAILED"
G=${3:-}
if [ -n "$G" ]; then out=$(python.exe -I -u tools/sim/evolve.py check --instances 3 --levels 13:$1 --seed $2 --genes "$G" 2>&1); else out=$(python.exe -I -u tools/sim/evolve.py check --instances 3 --levels 13:$1 --seed $2 2>&1); fi
echo "$out" | grep "level 13" | python.exe -I -c "
import sys,re,collections
n=collections.Counter(); fin=collections.Counter(); clean=collections.Counter(); why=collections.Counter(); t=[]
for line in sys.stdin:
    m=re.search(r'seed (\d+): (\w+)\s+([\d.]+)s\s+(.*)',line)
    if not m: continue
    v=1+int(m.group(1))%5; n[v]+=1
    if m.group(2)=='ARRIVED':
        fin[v]+=1; t.append(float(m.group(3)))
        if 'falls=0' in m.group(4) or 'falls' not in m.group(4): clean[v]+=1
    else: why[m.group(4)[:30]]+=1
ok=all(fin[v]==n[v] and n[v]-clean[v]<=max(1,n[v]//5) for v in n)
print(' '.join(f'v{v}: {fin[v]}/{n[v]} finished, {clean[v]} clean' for v in sorted(n)))
print('total finished', sum(fin.values()),'/',sum(n.values()),'| clean', sum(clean.values()),'| avg time', round(sum(t)/len(t),1) if t else '-', '| GOAL', 'MET' if ok else 'not met', '|', why.most_common(4))
"
