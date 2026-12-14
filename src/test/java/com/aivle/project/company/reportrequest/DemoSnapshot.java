package com.aivle.project.company.reportrequest;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** 비어 있는 전용 시험 DB에서만 사용하는 합성 재무 한 셀. */
final class DemoSnapshot {
    private final String snapshot = UUID.randomUUID().toString();
    private Long company, quarter, report, version;

    void prepare(JdbcTemplate db, TransactionTemplate tx) {
        tx.executeWithoutResult(status -> {
            String active = db.queryForObject("SELECT snapshot_id FROM active_data_snapshots WHERE family='FINANCIAL' FOR UPDATE", String.class);
            if (active != null) return;
            for (String table : java.util.List.of("companies", "quarters", "data_snapshots"))
                if (db.queryForObject("SELECT COUNT(*) FROM " + table, Long.class) != 0)
                    throw new IllegalStateException("빈 시험 DB 또는 활성 재무 데이터가 필요합니다.");
            db.update("INSERT INTO companies(corp_code,corp_name,stock_code) VALUES('99999999','모의 기업','999999')");
            company = last(db);
            db.update("INSERT INTO quarters(year,quarter,quarter_key,start_date,end_date) VALUES(2025,1,20251,'2025-01-01','2025-03-31')");
            quarter = last(db);
            db.update("""
                INSERT INTO data_snapshots(id,fingerprint,source_fingerprint,canonical_checksum,metadata_checksum,
                    policy_version,base_quarter_key,chunk_size,expected_cells,total_chunks,committed_cells,committed_chunks,
                    state,manifest_json,companies_json,industries_json)
                VALUES(?,SHA2(?,256),SHA2(?,256),SHA2(?,256),SHA2(?,256),'demo-test',20251,1,1,1,1,1,'VERIFIED','{}','[]','[]')
                """, snapshot,snapshot,snapshot,snapshot,snapshot);
            db.update("INSERT INTO company_reports(company_id,quarter_id) VALUES(?,?)",company,quarter);
            report = last(db);
            db.update("INSERT INTO company_report_versions(company_report_id,version_no,generated_at,data_snapshot_id) VALUES(?,1,NOW(),?)",report,snapshot);
            version = last(db);
            db.update("INSERT INTO snapshot_report_versions(snapshot_id,company_id,quarter_id,report_version_id) VALUES(?,?,?,?)",snapshot,company,quarter,version);
            db.update("INSERT INTO company_report_metric_values(report_version_id,metric_id,quarter_id,metric_value) SELECT ?,MIN(id),?,1 FROM metrics",version,quarter);
            db.update("UPDATE active_data_snapshots SET snapshot_id=? WHERE family='FINANCIAL'",snapshot);
        });
    }

    private Long last(JdbcTemplate db) { return db.queryForObject("SELECT LAST_INSERT_ID()", Long.class); }

    void clean(JdbcTemplate db, TransactionTemplate tx) {
        if (version == null) return;
        tx.executeWithoutResult(status -> {
            if (db.update("UPDATE active_data_snapshots SET snapshot_id=NULL WHERE snapshot_id=?",snapshot) != 1) return;
            db.update("DELETE FROM company_report_metric_values WHERE report_version_id=?",version);
            db.update("DELETE FROM snapshot_report_versions WHERE snapshot_id=?",snapshot);
            db.update("DELETE FROM company_report_versions WHERE id=? AND data_snapshot_id=?",version,snapshot);
            db.update("DELETE FROM company_reports WHERE id=?",report);
            db.update("DELETE FROM data_snapshots WHERE id=?",snapshot);
            db.update("DELETE FROM quarters WHERE id=?",quarter);
            db.update("DELETE FROM companies WHERE id=?",company);
        });
    }
}
