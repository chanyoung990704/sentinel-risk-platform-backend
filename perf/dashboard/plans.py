"""전용 MySQL 실험 컨테이너에서 체류 기간 SQL만 재현한다."""
import csv
import re
import statistics
import subprocess
from pathlib import Path

OUT = Path(__file__).parent / 'results'
OUT.mkdir(exist_ok=True)
def query(sql):
    return subprocess.check_output([
        'docker', 'exec', '-i', 'sentinel-dash-lab', 'sh', '-c',
        'MYSQL_PWD="$(cat /run/secrets/mysql-app)" mysql -u sentinel_local -D dashboard_lab -NBr'
    ], input=sql+';\n', text=True).strip()

assert query('select database()') == 'dashboard_lab'
assert query('select count(*) from lab_dwell') == '160000'
assert query("select distinct is_visible from information_schema.statistics where table_schema=database() and index_name='lab_cover'") == "NO"
with (OUT/'explain.csv').open('w') as f, (OUT/'plans.txt').open('w') as plans:
    writer = csv.writer(f,lineterminator='\n')
    writer.writerow(['companies','variant','rows','median_ms',*[f'run{i}_ms' for i in range(1,8)]])
    for n in (5,20,100,500):
        ids = ','.join(map(str,range(1,n+1)))
        base = f"""SELECT m.company_id,q.quarter_key,m.risk_level
FROM company_key_metrics m JOIN quarters q ON q.id=m.quarter_id
WHERE m.company_id IN ({ids}) AND q.quarter_key<=20253
AND m.risk_level IS NOT NULL AND m.deleted_at IS NULL"""
        filtered = base + " AND (m.risk_level<>'SAFE' OR q.quarter_key=20252)"
        summary = f"""SELECT quarter_key,AVG(NULLIF(streak,0)) FROM lab_dwell
WHERE company_id IN ({ids}) AND quarter_key IN (20253,20252) GROUP BY quarter_key"""
        for name,sql in [('ORIGINAL',base),('FILTER',filtered),('COVER',filtered),('SUMMARY',summary)]:
            mode = 'on' if name=='COVER' else 'off'
            stmt="SET SESSION optimizer_switch='use_invisible_indexes="+mode+"';\n"
            result=query(stmt+('EXPLAIN ANALYZE '+sql+';\n')*8)
            roots=re.findall(r'^-> .*?actual time=[\d.]+\.\.([\d.]+) rows=(\d+) loops=1',result,re.M)
            assert len(roots)==8, result[:600]
            times=[float(x[0]) for x in roots[1:]]
            writer.writerow([n,name,roots[-1][1],statistics.median(times),*times])
            print(n,name,roots[-1][1],statistics.median(times))
            print(f'\n## {n} / {name}\n{stmt}EXPLAIN ANALYZE {sql};\n'+result,file=plans)
