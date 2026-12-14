package com.aivle.project.app.internal.company.controller;

import com.aivle.project.finance.api.YearQuarter;
import com.aivle.project.foundation.api.dto.ApiResponse;
import com.aivle.project.aiintegration.api.AiAnalysisResponse;
import com.aivle.project.finance.api.AiReportFileResponse;
import com.aivle.project.finance.api.AiReportRequestResponse;
import com.aivle.project.finance.api.AiReportStatusResponse;
import com.aivle.project.aiintegration.api.AiJobs;
import com.aivle.project.finance.api.LegacyReportStatuses;
import com.aivle.project.finance.api.LegacyFinancialAi;
import com.aivle.project.storage.api.FileMetadata;
import com.aivle.project.storage.api.FileStreamService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 기업 AI 분석 조회 API.
 */
@Tag(name = "기업", description = "기업 AI 분석")
@lombok.extern.slf4j.Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/companies")
public class CompanyAiController {

    private final LegacyFinancialAi companyAiService;
    private final FileStreamService fileStreamService;
    private final LegacyReportStatuses aiReportRequestStatusService;
    private final AiJobs aiJobDispatchService;

    @GetMapping({"/{companyId}/analysis", "/{companyId}/ai-analysis"})
    @Operation(summary = "기업 AI 분석 조회", description = "기업 ID로 AI 예측 분석 결과를 조회합니다. 연도와 분기를 입력하면 해당 시점의 예측치를 조회하며, 미입력 시 최신 실적 기준 다음 분기를 조회합니다.", security = @SecurityRequirement(name = "bearerAuth"))
    public ResponseEntity<ApiResponse<AiAnalysisResponse>> getCompanyAnalysis(
        @Parameter(description = "기업 ID", example = "1")
        @PathVariable("companyId") Long companyId,
        @Parameter(description = "연도", example = "2026")
        @RequestParam(value = "year", required = false) Integer year,
        @Parameter(description = "분기", example = "1")
        @RequestParam(value = "quarter", required = false) Integer quarter
    ) {
        YearQuarter.validateOptional(year, quarter);
        AiAnalysisResponse response = companyAiService.getCompanyAnalysis(companyId, year, quarter);
        return ResponseEntity.ok(ApiResponse.ok(response));
    }

    @PostMapping({"/{companyId}/ai-reports/requests", "/{companyId}/ai-report/request"})
    @Operation(summary = "AI 리포트 생성 요청", description = "AI 리포트 생성을 비동기로 요청합니다. 반환된 requestId로 상태를 확인할 수 있습니다.", security = @SecurityRequirement(name = "bearerAuth"))
    public ResponseEntity<ApiResponse<AiReportRequestResponse>> requestAiReport(
        @Parameter(description = "기업 ID", example = "1")
        @PathVariable("companyId") Long companyId,
        @Parameter(description = "연도", example = "2026")
        @RequestParam(value = "year", required = false) Integer year,
        @Parameter(description = "분기", example = "1")
        @RequestParam(value = "quarter", required = false) Integer quarter
    ) {
        YearQuarter.validateOptional(year, quarter);
        String requestId = UUID.randomUUID().toString();
        aiReportRequestStatusService.createPending(requestId, companyId.toString(), year, quarter);
        var dispatched = aiJobDispatchService.dispatchReport(requestId, companyId, year, quarter);
        if (dispatched.isEmpty()) {
            try {
                companyAiService.generateReportAsync(requestId, companyId, year, quarter);
            } catch (org.springframework.core.task.TaskRejectedException busy) {
                aiReportRequestStatusService.failIfPending(requestId);
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .header(HttpHeaders.RETRY_AFTER, "30")
                    .body(ApiResponse.fail(com.aivle.project.foundation.api.error.ErrorResponse.of(
                        "REPORT_BUSY", "보고서 생성 중입니다. 잠시 후 다시 요청해 주세요.",
                        "/api/companies/" + companyId + "/ai-reports/requests")));
            }
        } else {
            // ACK 유실과 미전송을 구별할 수 없으므로 로컬 중복 실행을 피한다.
            dispatched.get().exceptionallyAsync(error -> {
                aiReportRequestStatusService.failIfPending(requestId);
                return null;
            }).exceptionally(error -> {
                log.error("보고서 전송 실패 상태 기록 불가 requestId={}", requestId, error);
                return null;
            });
        }
        return ResponseEntity.accepted().body(ApiResponse.ok(new AiReportRequestResponse(requestId)));
    }

    @GetMapping({"/{companyId}/ai-reports/requests/{requestId}", "/{companyId}/ai-report/status/{requestId}"})
    @Operation(summary = "AI 리포트 생성 상태 조회", description = "요청 ID로 리포트 생성 상태를 확인합니다.", security = @SecurityRequirement(name = "bearerAuth"))
    public ResponseEntity<ApiResponse<AiReportStatusResponse>> getReportStatus(
        @Parameter(description = "기업 ID", example = "1")
        @PathVariable("companyId") Long companyId,
        @Parameter(description = "요청 ID", example = "550e8400-e29b-41d4-a716-446655440000")
        @PathVariable("requestId") String requestId
    ) {
        return aiReportRequestStatusService.getStatus(requestId)
            .map(status -> ResponseEntity.ok(ApiResponse.ok(status)))
            .orElse(ResponseEntity.notFound().build());
    }

    @PostMapping({"/{companyId}/ai-reports", "/{companyId}/ai-report"})
    @Operation(summary = "기업 AI 리포트 PDF 생성/저장 (동기)", description = "AI 서버에서 PDF를 받아 파일 스토리지와 DB에 저장합니다. 연도와 분기를 입력하면 해당 보고서 버전으로 등록됩니다. (1분 이상 소요)", security = @SecurityRequirement(name = "bearerAuth"))
    public ResponseEntity<ApiResponse<AiReportFileResponse>> generateCompanyAiReport(
        @Parameter(description = "기업 ID", example = "1")
        @PathVariable("companyId") Long companyId,
        @Parameter(description = "연도", example = "2026")
        @RequestParam(value = "year", required = false) Integer year,
        @Parameter(description = "분기", example = "1")
        @RequestParam(value = "quarter", required = false) Integer quarter
    ) {
        YearQuarter.validateOptional(year, quarter);
        FileMetadata file = companyAiService.generateAndSaveReport(companyId, year, quarter);
        return ResponseEntity.ok(ApiResponse.ok(AiReportFileResponse.from(file)));
    }

    @GetMapping({"/{companyId}/ai-reports/file", "/{companyId}/ai-report/download"})
    @Operation(summary = "기업 AI 리포트 PDF 다운로드", description = "특정 분기의 AI 리포트 PDF를 다운로드합니다.", security = @SecurityRequirement(name = "bearerAuth"))
    public ResponseEntity<?> downloadAiReport(
        @Parameter(description = "기업 ID", example = "1")
        @PathVariable("companyId") Long companyId,
        @Parameter(description = "연도", example = "2026")
        @RequestParam("year") Integer year,
        @Parameter(description = "분기", example = "1")
        @RequestParam("quarter") Integer quarter
    ) {
        YearQuarter.validateOptional(year, quarter);
        try {
            FileMetadata file = companyAiService.getReportFileById(companyId, year, quarter);
            return serveFile(file);
        } catch (IllegalArgumentException e) {
            // 다운로드 엔드포인트는 Accept: application/pdf 요청이 많아 JSON 예외 응답 시
            // content negotiation 충돌(HttpMediaTypeNotAcceptableException)이 발생할 수 있어 404로 직접 반환한다.
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
    }

//    @GetMapping("/id/{id}/ai-report/download")
//    @Operation(summary = "기업 AI 리포트 PDF 다운로드 (ID 기준)", description = "기업 ID와 특정 분기를 기준으로 AI 리포트 PDF를 다운로드합니다.", security = @SecurityRequirement(name = "bearerAuth"))
//    public ResponseEntity<?> downloadAiReportById(
//        @Parameter(description = "기업 ID", example = "1")
//        @PathVariable("id") Long id,
//        @Parameter(description = "연도", example = "2026")
//        @RequestParam("year") Integer year,
//        @Parameter(description = "분기", example = "1")
//        @RequestParam("quarter") Integer quarter
//    ) {
//        FileMetadata file = companyAiService.getReportFileById(id, year, quarter);
//        return serveFile(file);
//    }

    private ResponseEntity<?> serveFile(FileMetadata file) {
        InputStream stream = fileStreamService.openStream(file);
        String contentType = file.getContentType() != null ? file.getContentType() : MediaType.APPLICATION_PDF_VALUE;
        String encodedFilename = URLEncoder.encode(file.getOriginalFilename(), StandardCharsets.UTF_8)
            .replace("+", "%20");
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_TYPE, contentType)
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + encodedFilename + "\"")
            .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
            .contentLength(file.getFileSize())
            .body(new InputStreamResource(stream));
    }
}
