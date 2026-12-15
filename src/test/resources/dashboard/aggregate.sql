INSERT INTO lab_dwell(company_id,quarter_key,streak)
WITH risks AS (
  SELECT m.company_id,q.quarter_key,q.year*4+q.quarter -
    ROW_NUMBER() OVER (PARTITION BY m.company_id ORDER BY q.quarter_key) AS grp
  FROM company_key_metrics m JOIN quarters q ON q.id=m.quarter_id
  WHERE m.deleted_at IS NULL AND m.risk_level IN ('WARN','RISK')
), runs AS (
  SELECT company_id,quarter_key,
    ROW_NUMBER() OVER (PARTITION BY company_id,grp ORDER BY quarter_key) AS streak FROM risks
)
SELECT m.company_id,q.quarter_key,COALESCE(r.streak,0)
FROM company_key_metrics m JOIN quarters q ON q.id=m.quarter_id
LEFT JOIN runs r ON r.company_id=m.company_id AND r.quarter_key=q.quarter_key
WHERE m.deleted_at IS NULL;
