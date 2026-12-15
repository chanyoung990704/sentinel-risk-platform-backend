package com.aivle.project.app.internal.company.controller;
import com.aivle.project.finance.api.YearQuarter;
import com.aivle.project.foundation.api.dto.ApiResponse;
import com.aivle.project.aiintegration.api.AiAnalysisResponse;
import com.aivle.project.finance.api.AiReportFileResponse;
import com.aivle.project.finance.api.AiReportRequestResponse;
import com.aivle.project.finance.api.AiReportStatusResponse;
import com.aivle.project.finance.api.GeneralReportRequests;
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
    private final GeneralReportRequests requests;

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
    @Operation(summary = "AI 리포트 생성 요청", description = "AI 리포트 생성을 비동기로 요청합니다. 같은 기업과 분기의 진행 중인 일반 보고서는 requestId를 공유합니다. 신규 작업을 접수할 수 없으면 503을 반환합니다.", security = @SecurityRequirement(name = "bearerAuth"))
    public ResponseEntity<ApiResponse<AiReportRequestResponse>> requestAiReport(
        @Parameter(description = "기업 ID", example = "1")
        @PathVariable("companyId") Long companyId,
        @Parameter(description = "연도", example = "2026")
        @RequestParam(value = "year", required = false) Integer year,
        @Parameter(description = "분기", example = "1")
        @RequestParam(value = "quarter", required = false) Integer quarter
    ) {
        YearQuarter.validateOptional(year, quarter);
        String requestId;
        try {
            requestId = requests.submit(companyId, year, quarter);
        } catch (org.springframework.core.task.TaskRejectedException | org.springframework.dao.DataAccessException busy) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .header(HttpHeaders.RETRY_AFTER, "30")
                    .body(ApiResponse.fail(com.aivle.project.foundation.api.error.ErrorResponse.of(
                        "REPORT_BUSY", "보고서 생성 중입니다. 잠시 후 다시 요청해 주세요.",
                        "/api/companies/" + companyId + "/ai-reports/requests")));
        }
        return ResponseEntity.accepted().body(ApiResponse.ok(new AiReportRequestResponse(requestId)));
    }

    @GetMapping({"/{companyId}/ai-reports/requests/{requestId}", "/{companyId}/ai-report/status/{requestId}"})
    @Operation(summary = "AI 리포트 생성 상태 조회", description = "기업과 작업 ID로 생성 상태를 조회합니다. 작업이 만료되거나 기업이 다르면 404를 반환합니다.", security = @SecurityRequirement(name = "bearerAuth"))
    public ResponseEntity<ApiResponse<AiReportStatusResponse>> getReportStatus(
        @Parameter(description = "기업 ID", example = "1")
        @PathVariable("companyId") Long companyId,
        @Parameter(description = "요청 ID", example = "550e8400-e29b-41d4-a716-446655440000")
        @PathVariable("requestId") String requestId
    ) {
        return requests.status(companyId, requestId)
            .map(status -> ResponseEntity.ok(ApiResponse.ok(status)))
            .orElse(ResponseEntity.notFound().build());
    }

    @PostMapping({"/{companyId}/ai-reports", "/{companyId}/ai-report"})
    @Operation(summary = "기업 AI 리포트 PDF 생성/저장 (동기)", description = "AI 서버에서 PDF를 받아 파일 스토리지와 DB에 저장합니다. 연도와 분기를 입력하면 해당 보고서 버전으로 등록됩니다. 같은 작업이 진행 중이면 409를 반환합니다.", security = @SecurityRequirement(name = "bearerAuth"))
    public ResponseEntity<ApiResponse<AiReportFileResponse>> generateCompanyAiReport(
        @Parameter(description = "기업 ID", example = "1")
        @PathVariable("companyId") Long companyId,
        @Parameter(description = "연도", example = "2026")
        @RequestParam(value = "year", required = false) Integer year,
        @Parameter(description = "분기", example = "1")
        @RequestParam(value = "quarter", required = false) Integer quarter
    ) {
        YearQuarter.validateOptional(year, quarter);
        return requests.generateNow(companyId, year, quarter)
            .map(file -> ResponseEntity.ok(ApiResponse.ok(AiReportFileResponse.from(file))))
            .orElse(ResponseEntity.status(HttpStatus.CONFLICT).build());
    }

    @GetMapping("/{companyId}/ai-reports/requests/{requestId}/file")
    @Operation(summary = "작업별 일반 AI 보고서 다운로드", description = "완료된 작업에 연결된 PDF를 반환합니다. 해당 기업의 결과가 없으면 404를 반환합니다.", security = @SecurityRequirement(name = "bearerAuth"))
    public ResponseEntity<?> downloadResult(@PathVariable Long companyId, @PathVariable String requestId) {
        var file = requests.result(companyId, requestId);
        if (file.isEmpty()) return ResponseEntity.notFound().build();
        return serveFile(file.get());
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
