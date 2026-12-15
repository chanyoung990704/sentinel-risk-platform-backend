-- 전용 빈 dashboard_lab 에서만 실행. 2016Q1 ~ 2025Q4, 마지막 분기는 예측.
INSERT INTO quarters(id,year,quarter,quarter_key,start_date,end_date)
WITH RECURSIVE seq(n) AS (SELECT 0 UNION ALL SELECT n+1 FROM seq WHERE n<39)
SELECT n+1,2016+n DIV 4,1+n%4,(2016+n DIV 4)*10+1+n%4,
DATE_ADD('2016-01-01',INTERVAL n QUARTER),
DATE_SUB(DATE_ADD('2016-04-01',INTERVAL n QUARTER),INTERVAL 1 DAY) FROM seq;
INSERT INTO companies(id,corp_code,corp_name,stock_code)
WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<100),
ids AS (SELECT (a.n-1)*40+b.id id FROM seq a CROSS JOIN quarters b)
SELECT id,LPAD(id,8,'0'),CONCAT('Lab ',id),LPAD(id,6,'0') FROM ids;
INSERT INTO users(id,uuid,name,email,password)
SELECT id,UUID_TO_BIN(UUID()),'Lab',CONCAT('lab',id,'@example.invalid'),UUID() FROM companies WHERE id<=10;
INSERT INTO company_watchlists(user_id,company_id)
SELECT u.id,c.id FROM users u JOIN companies c ON c.id BETWEEN (u.id-1)*100+1 AND u.id*100;
INSERT INTO company_reports(company_id,quarter_id) SELECT id,39 FROM companies;
INSERT INTO company_report_versions(company_report_id,version_no,generated_at) SELECT id,1,NOW() FROM company_reports;
INSERT INTO company_report_metric_values(report_version_id,metric_id,quarter_id,metric_value)
SELECT id,(SELECT MIN(id) FROM metrics),39,10 FROM company_report_versions;
INSERT INTO company_key_metrics(company_id,quarter_id,risk_level,internal_health_score)
SELECT c.id,q.id,CASE WHEN s<65 THEN 'SAFE' WHEN s<85 THEN 'WARN' ELSE 'RISK' END,100-s
FROM (SELECT id AS cid,quarters_id,MOD(CRC32(CONCAT(id,'-',quarters_id)),100) s
      FROM companies CROSS JOIN (SELECT id AS quarters_id FROM quarters) periods) t
JOIN companies c ON c.id=t.cid JOIN quarters q ON q.id=t.quarters_id;
CREATE INDEX lab_cover ON company_key_metrics(company_id,deleted_at,quarter_id,risk_level) INVISIBLE;
CREATE TABLE lab_dwell(company_id BIGINT NOT NULL,quarter_key INT NOT NULL,streak INT NOT NULL,PRIMARY KEY(company_id,quarter_key));
ANALYZE TABLE company_key_metrics;
