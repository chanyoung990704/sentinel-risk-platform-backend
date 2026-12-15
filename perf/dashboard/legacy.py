"""V9와 V19의 좌측 접두사 중복 검증. 현재 API 실험과 별개인 단순 조회다."""
import re
import statistics
import subprocess
from pathlib import Path

ids = ','.join(map(str, range(1,101)))
sql = """
CREATE TEMPORARY TABLE lab_risk LIKE risk_score_summaries;
INSERT INTO lab_risk(company_id,quarter_id,report_version_id,risk_score,risk_level)
SELECT m.company_id,m.quarter_id,2*m.id+v.n,m.internal_health_score,
  CASE m.risk_level WHEN 'WARN' THEN 'CAUTION' WHEN 'RISK' THEN 'DANGER' ELSE 'SAFE' END
FROM company_key_metrics m CROSS JOIN (SELECT 0 n UNION ALL SELECT 1 n) v;
"""
for choice in ('IGNORE INDEX(idx_rss_lookup)','', 'FORCE INDEX(idx_rss_lookup)'):
    select = f"""EXPLAIN ANALYZE SELECT company_id,quarter_id,risk_score,risk_level
FROM lab_risk {choice} WHERE company_id IN ({ids}) AND quarter_id=39;\n"""
    sql += select*8
result = subprocess.check_output(['docker','exec','-i','sentinel-dash-lab','sh','-c',
    'MYSQL_PWD="$(cat /run/secrets/mysql-app)" mysql -u sentinel_local -D dashboard_lab -NBr'],
    input=sql,text=True)
rows = re.findall(r'^-> .*?actual time=[\d.]+\.\.([\d.]+) rows=(\d+) loops=1',result,re.M)
assert len(rows)==24 and all(n=='200' for _,n in rows)
for i,label in enumerate(['ignore','default','force']):
    print(label,statistics.median(float(t) for t,n in rows[i*8+1:i*8+8]))
(Path(__file__).parent/'results/legacy.txt').write_text(sql+'\n'+result)
