"""Gradle XML에서 합성 부하 시험의 시간만 추출한다. 로그나 토큰은 내보내지 않는다."""
import csv
import json
import math
import statistics
import xml.etree.ElementTree as ET
from pathlib import Path
import sys

out = Path(__file__).parent / 'results'
out.mkdir(exist_ok=True)
suite = ET.parse(sys.argv[1]).getroot()
assert all(suite.get(k)=='0' for k in ('errors','failures','skipped'))
lines = suite.findtext('system-out').splitlines()
build = float(next(x.split()[1] for x in lines if x.startswith('DASHBUILD ')))
misses = int(next(x.split()[1] for x in lines if x.startswith('DASHMISSES ')))
groups = {}
with (out/'samples.csv').open('w') as samples, (out/'rounds.csv').open('w') as rounds:
    a = csv.writer(samples,lineterminator='\n')
    b = csv.writer(rounds,lineterminator='\n')
    a.writerow(['round','variant','latency_us'])
    b.writerow(['round','variant','elapsed_us','requests','p50_ms','p95_ms','p99_ms','rps','cache_misses'])
    for line in lines:
        if not line.startswith('DASHTIMES '):
            continue
        _,r,name,duration,cold,raw = line.split(' ',5)
        if r=='0':
            continue
        times = sorted(json.loads(raw))
        a.writerows((r,name,value) for value in times)
        n = len(times)
        metrics = [times[math.ceil(n*q)-1]/1000 for q in (.50,.95,.99)] + [n*1e6/int(duration)]
        b.writerow([r,name,duration,n,*metrics,cold])
        groups.setdefault(name,[]).append([n,*metrics,int(cold)])
assert len(groups)==6 and all(len(rows)==6 for rows in groups.values())
with (out/'summary.csv').open('w') as summary:
    w = csv.writer(summary,lineterminator='\n')
    w.writerow(['variant','requests','p50_ms','p95_ms','p99_ms','rps','min_p95_ms','max_p95_ms','cache_misses'])
    for name in ['ORIGINAL','DTO','FILTER','COVER','SUMMARY','REDIS']:
        rows=groups[name]
        cols=list(zip(*rows))
        values=[name,sum(cols[0]),*[round(statistics.median(col),3) for col in cols[1:5]],
                min(cols[2]),max(cols[2]),sum(cols[5])]
        print(*values)
        w.writerow(values)
(out/'setup.txt').write_text(f'full_rebuild_ms={build}\ncache_misses_including_warmup={misses}\n')
