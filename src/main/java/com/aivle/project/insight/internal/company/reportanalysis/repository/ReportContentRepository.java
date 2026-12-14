package com.aivle.project.insight.internal.company.reportanalysis.repository;

import com.aivle.project.insight.internal.company.reportanalysis.entity.ReportContentEntity;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ReportContentRepository extends JpaRepository<ReportContentEntity, Long> {

	List<ReportContentEntity> findByReportAnalysisIdOrderByPublishedAtDesc(Long reportAnalysisId);

	Page<ReportContentEntity> findByReportAnalysisIdOrderByPublishedAtDesc(Long reportAnalysisId, Pageable pageable);

	boolean existsByReportAnalysisId(Long reportAnalysisId);

	@org.springframework.data.jpa.repository.EntityGraph(attributePaths = "reportAnalysis")
	java.util.Optional<ReportContentEntity> findTopByReportAnalysisCompanyIdOrderByPublishedAtDesc(Long companyId);
}
