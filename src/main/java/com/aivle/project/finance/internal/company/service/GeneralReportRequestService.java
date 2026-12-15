package com.aivle.project.finance.internal.company.service;

import com.aivle.project.aiintegration.api.AiJobs;
import com.aivle.project.finance.api.*;
import com.aivle.project.storage.api.FileMetadata;
import java.time.LocalDate;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Service
@Slf4j
@RequiredArgsConstructor
public class GeneralReportRequestService implements GeneralReportRequests {
    private final LegacyFinancialAi reports;
    private final AiReportRequestStatusService statuses;
    private final AiJobs jobs;

    @Override
    public String submit(Long companyId, Integer year, Integer quarter) {
        YearQuarter period = reports.resolveReportPeriod(companyId, year, quarter);
        var claim = statuses.claim(companyId, period);
        String id = claim.id();
        if (!claim.owner()) return id;

        try {
            // 최초 요청만 DB를 조회한다. 저장된 결과는 실행기가 포화돼도 제공한다.
            var existing = reports.latestReportPdf(companyId, period.year(), period.quarter());
            if (existing.isPresent()) {
                statuses.updateCompleted(id, existing.get().getId().toString(), downloadUrl(companyId, id));
                return id;
            }
            var dispatched = jobs.dispatchReport(id, companyId, period.year(), period.quarter());
            if (dispatched.isEmpty()) {
                reports.generateReportAsync(id, companyId, period.year(), period.quarter());
            } else {
                // 발행을 시도한 뒤에는 ACK 유실 가능성이 있어 별도 로컬 작업을 시작하지 않는다.
                dispatched.get().exceptionallyAsync(error -> {
                    statuses.failIfPending(id);
                    return null;
                }).exceptionally(error -> {
                    log.error("보고서 발행 실패 상태 기록 불가 requestId={}", id, error);
                    return null;
                });
            }
        } catch (RuntimeException error) {
            statuses.failIfPending(id);
            throw error;
        }
        statuses.submitted(claim);
        return id;
    }

    @Override
    public Optional<FileMetadata> generateNow(Long companyId, Integer year, Integer quarter) {
        YearQuarter.validateOptional(year, quarter);
        // 기존 동기 API의 현재 분기 기본값과 명시적 재발급 계약을 유지한다.
        var now = LocalDate.now();
        var period = new YearQuarter(year == null ? now.getYear() : year,
            quarter == null ? (now.getMonthValue() - 1) / 3 + 1 : quarter);
        var claim = statuses.claim(companyId, period);
        if (!claim.owner()) return Optional.empty();
        try {
            if (!statuses.updateProcessing(claim.id())) return Optional.empty();
            var file = reports.generateAndSaveReport(companyId, period.year(), period.quarter());
            statuses.updateCompleted(claim.id(), file.getId().toString(), downloadUrl(companyId, claim.id()));
            return Optional.of(file);
        } catch (RuntimeException error) {
            statuses.updateFailed(claim.id(), "보고서 생성에 실패했습니다.");
            throw error;
        }
    }

    static String downloadUrl(Long companyId, String id) {
        return "/api/companies/" + companyId + "/ai-reports/requests/" + id + "/file";
    }

    @Override
    public Optional<AiReportStatusResponse> status(Long companyId, String id) {
        return statuses.forCompany(companyId, id);
    }

    @Override
    public Optional<FileMetadata> result(Long companyId, String id) {
        return status(companyId, id).filter(s -> "COMPLETED".equals(s.status()))
            .map(AiReportStatusResponse::fileId)
            .flatMap(file -> reports.reportResult(companyId, Long.valueOf(file)));
    }
}
