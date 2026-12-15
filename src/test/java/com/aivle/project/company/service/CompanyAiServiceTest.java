package com.aivle.project.finance.internal.company.service;

import com.aivle.project.aiintegration.api.AiAnalysisResponse;
import com.aivle.project.finance.internal.company.entity.CompaniesEntity;
import com.aivle.project.finance.internal.company.repository.CompaniesRepository;
import com.aivle.project.finance.internal.metric.repository.MetricsRepository;
import com.aivle.project.finance.internal.quarter.entity.QuartersEntity;
import com.aivle.project.finance.internal.quarter.repository.QuartersRepository;
import com.aivle.project.finance.internal.report.entity.CompanyReportVersionsEntity;
import com.aivle.project.finance.internal.report.entity.CompanyReportsEntity;
import com.aivle.project.finance.internal.report.repository.CompanyReportMetricValuesRepository;
import com.aivle.project.finance.internal.report.repository.CompanyReportVersionsRepository;
import com.aivle.project.finance.internal.report.repository.CompanyReportsRepository;
import com.aivle.project.finance.internal.report.service.CompanyReportVersionIssueService;
import com.aivle.project.storage.api.FileMetadata;
import com.aivle.project.storage.api.FileMetadataSnapshot;
import com.aivle.project.storage.api.FileUsageType;
import com.aivle.project.storage.api.StoredFile;
import com.aivle.project.storage.internal.file.entity.FilesEntity;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class CompanyAiServiceTest {

    @Mock
    private org.springframework.transaction.support.TransactionOperations transactions;

    @InjectMocks
    private CompanyAiService companyAiService;

    @Mock
    private com.aivle.project.aiintegration.api.AiGateway aiServerClient;

    @Mock
    private com.aivle.project.storage.api.FileCatalog filesRepository;

    @Mock
    private CompaniesRepository companiesRepository;

    @Mock
    private QuartersRepository quartersRepository;

    @Mock
    private CompanyReportsRepository companyReportsRepository;

    @Mock
    private CompanyReportVersionsRepository companyReportVersionsRepository;

    @Mock
    private MetricsRepository metricsRepository;

    @Mock
    private CompanyReportMetricValuesRepository companyReportMetricValuesRepository;

    @Mock
    private AiReportRequestStatusService aiReportRequestStatusService;

    @Mock
    private CompanyReportVersionIssueService companyReportVersionIssueService;

    @Mock
    private CompanyAiReportStoreService companyAiReportStoreService;

    @Mock
    private StringRedisTemplate redisTemplate;

    @Test
    @DisplayName("AI 예측 분석 결과를 조회하고 저장한다 (Cache Miss)")
    void getCompanyAnalysis_Success() {
        // given
        Long companyId = 1L;
        String companyCode = "005930";
        AiAnalysisResponse response = new AiAnalysisResponse(
            companyCode,
            "삼성전자",
            "20253",
            Map.of("ROA", 5.5)
        );

        CompaniesEntity company = CompaniesEntity.create("00000001", "삼성전자", null, companyCode, LocalDate.now());
        QuartersEntity targetQuarter = QuartersEntity.create(2025, 4, 20254, LocalDate.now(), LocalDate.now());

        given(companiesRepository.findById(companyId)).willReturn(Optional.of(company));
        given(companyReportMetricValuesRepository.findMaxActualQuarterKeyByCompanyId(companyId)).willReturn(Optional.of(20253));
        given(companyReportMetricValuesRepository.findLatestMetricsByCompanyIdAndQuarterKeyAndType(
            eq(companyId), eq(20254), eq(com.aivle.project.finance.api.MetricValueType.PREDICTED)))
            .willReturn(Collections.emptyList());

        given(aiServerClient.getPrediction(companyCode)).willReturn(response);

        // when
        AiAnalysisResponse result = companyAiService.getCompanyAnalysis(companyId, null, null);

        // then
        assertThat(result).isEqualTo(response);
        verify(aiServerClient).getPrediction(companyCode);
        verify(transactions).executeWithoutResult(any());
    }

    @Test
    @DisplayName("DB에 이미 예측치가 있으면 AI 서버를 호출하지 않고 DB 값을 반환한다 (Cache Hit)")
    void getCompanyAnalysis_CacheHit() {
        // given
        Long companyId = 1L;
        String companyCode = "005930";
        CompaniesEntity company = CompaniesEntity.create("00000001", "삼성전자", null, companyCode, LocalDate.now());

        // Mock DB projection
        com.aivle.project.finance.api.ReportPredictMetricRowProjection mockProj = org.mockito.Mockito.mock(com.aivle.project.finance.api.ReportPredictMetricRowProjection.class);
        given(mockProj.getMetricCode()).willReturn("ROA");
        given(mockProj.getMetricValue()).willReturn(java.math.BigDecimal.valueOf(5.5));

        given(companiesRepository.findById(companyId)).willReturn(Optional.of(company));
        given(companyReportMetricValuesRepository.findMaxActualQuarterKeyByCompanyId(companyId)).willReturn(Optional.of(20253));
        given(companyReportMetricValuesRepository.findLatestMetricsByCompanyIdAndQuarterKeyAndType(
            eq(companyId), eq(20254), eq(com.aivle.project.finance.api.MetricValueType.PREDICTED)))
            .willReturn(List.of(mockProj));

        // when
        AiAnalysisResponse result = companyAiService.getCompanyAnalysis(companyId, null, null);

        // then
        assertThat(result.predictions()).containsEntry("ROA", 5.5);
        assertThat(result.basePeriod()).isEqualTo("20253");
        verify(aiServerClient, org.mockito.Mockito.never()).getPrediction(any());
    }

    @Test
    @DisplayName("연도와 분기가 제공되지 않으면 현재 날짜 기준 분기를 조회/생성하여 연결한다")
    void generateAndSaveReport_WithAutomaticQuarter() {
        // given
        Long companyId = 1L;
        String companyCode = "005930";
        LocalDate today = LocalDate.now();
        int expectedYear = today.getYear();
        int expectedQuarter = (today.getMonthValue() - 1) / 3 + 1;

        byte[] pdfContent = "dummy-pdf".getBytes();
        StoredFile storedFile = new StoredFile(
            "http://localhost/files/report.pdf",
            "report_005930.pdf",
            100L,
            "application/pdf",
            "reports/report_005930.pdf"
        );
        FilesEntity savedEntity = FilesEntity.create(
            FileUsageType.REPORT_PDF,
            storedFile.storageUrl(),
            storedFile.storageKey(),
            storedFile.originalFilename(),
            storedFile.fileSize(),
            storedFile.contentType()
        );

        CompaniesEntity company = CompaniesEntity.create("00000001", "삼성전자", null, companyCode, LocalDate.now());
        // 처음에는 분기가 없다고 가정
        given(aiServerClient.getAnalysisReportPdf(companyCode)).willReturn(pdfContent);
        given(companiesRepository.findById(companyId)).willReturn(Optional.of(company));
        given(companyAiReportStoreService.storeAndLinkReport(eq(companyId), eq(expectedYear), eq(expectedQuarter), eq(pdfContent)))
            .willReturn(savedEntity);

        // when
        var result = companyAiService.generateAndSaveReport(companyId, null, null);

        // then
        assertThat(result).isNotNull();
        verify(companyAiReportStoreService).storeAndLinkReport(eq(companyId), eq(expectedYear), eq(expectedQuarter), eq(pdfContent));
    }

    @Test
    @DisplayName("AI 리포트를 생성하고 저장한다 (연도/분기 미포함 -> 현재 분기 자동 연결)")
    void generateAndSaveReport_Success() {
        // given
        Long companyId = 1L;
        String companyCode = "005930";
        byte[] pdfContent = "dummy-pdf".getBytes();
        StoredFile storedFile = new StoredFile(
            "http://localhost/files/report.pdf",
            "report_005930.pdf",
            100L,
            "application/pdf",
            "reports/report_005930.pdf"
        );
        FilesEntity savedEntity = FilesEntity.create(
            FileUsageType.REPORT_PDF,
            storedFile.storageUrl(),
            storedFile.storageKey(),
            storedFile.originalFilename(),
            storedFile.fileSize(),
            storedFile.contentType()
        );

        CompaniesEntity company = CompaniesEntity.create("00000001", "삼성전자", null, companyCode, LocalDate.now());
        QuartersEntity quarterEntity = QuartersEntity.create(2026, 1, 20261, LocalDate.now(), LocalDate.now());

        given(aiServerClient.getAnalysisReportPdf(companyCode)).willReturn(pdfContent);
        given(companiesRepository.findById(companyId)).willReturn(Optional.of(company));
        given(companyAiReportStoreService.storeAndLinkReport(eq(companyId), any(Integer.class), any(Integer.class), eq(pdfContent)))
            .willReturn(savedEntity);

        // when
        var result = companyAiService.generateAndSaveReport(companyId, null, null);

        // then
        assertThat(result).isNotNull();
        assertThat(result.getStorageUrl()).isEqualTo(storedFile.storageUrl());

        verify(aiServerClient).getAnalysisReportPdf(companyCode);
        verify(companyAiReportStoreService).storeAndLinkReport(eq(companyId), any(Integer.class), any(Integer.class), eq(pdfContent));
    }

    @Test
    @DisplayName("연도와 분기가 제공되면 AI 리포트를 생성하고 보고서 버전으로 연결한다")
    void generateAndSaveReport_WithVersionLink() {
        // given
        Long companyId = 1L;
        String companyCode = "005930";
        Integer year = 2026;
        Integer quarter = 1;

        byte[] pdfContent = "dummy-pdf".getBytes();
        StoredFile storedFile = new StoredFile(
            "http://localhost/files/report.pdf",
            "report_005930.pdf",
            100L,
            "application/pdf",
            "reports/report_005930.pdf"
        );
        FilesEntity savedEntity = FilesEntity.create(
            FileUsageType.REPORT_PDF,
            storedFile.storageUrl(),
            storedFile.storageKey(),
            storedFile.originalFilename(),
            storedFile.fileSize(),
            storedFile.contentType()
        );

        CompaniesEntity company = CompaniesEntity.create("00000001", "삼성전자", null, companyCode, LocalDate.now());
        QuartersEntity quarterEntity = QuartersEntity.create(year, quarter, 20261, LocalDate.now(), LocalDate.now());
        CompanyReportsEntity report = CompanyReportsEntity.create(company, quarterEntity, null);

        given(aiServerClient.getAnalysisReportPdf(companyCode)).willReturn(pdfContent);
        given(companiesRepository.findById(companyId)).willReturn(Optional.of(company));
        given(companyAiReportStoreService.storeAndLinkReport(companyId, year, quarter, pdfContent)).willReturn(savedEntity);

        // when
        var result = companyAiService.generateAndSaveReport(companyId, year, quarter);

        // then
        assertThat(result).isNotNull();
        verify(companyAiReportStoreService).storeAndLinkReport(companyId, year, quarter, pdfContent);
    }

    @Test
    @DisplayName("최신 버전에 PDF가 없어도 PDF가 있는 최신 버전을 조회한다")
    void getReportFileById_ReturnsLatestVersionWithPdf() {
        // given
        Long companyId = 1L;
        Integer year = 2026;
        Integer quarter = 1;

        CompaniesEntity company = CompaniesEntity.create("00000001", "삼성전자", null, "005930", LocalDate.now());
        ReflectionTestUtils.setField(company, "id", companyId);
        var pdf = reportFile(FileUsageType.REPORT_PDF, false);
        given(companiesRepository.findById(companyId)).willReturn(Optional.of(company));
        given(companyReportVersionsRepository.findLatestPdfFileIdsByCompanyIdAndYearAndQuarter(
            companyId, (short) 2026, (byte) 1, PageRequest.of(0, 1)))
            .willReturn(List.of(55L));
        given(filesRepository.findById(55L)).willReturn(Optional.of(pdf));

        // when
        var result = companyAiService.getReportFileById(companyId, year, quarter);

        // then
        assertThat(result).isEqualTo(pdf);
        org.mockito.Mockito.verifyNoInteractions(quartersRepository, companyReportsRepository);
    }

    private FileMetadata reportFile(FileUsageType usage, boolean deleted) {
        return new FileMetadataSnapshot(55L, usage, "url", "key",
            "report.pdf", 100L, "application/pdf", null, deleted);
    }

    @ParameterizedTest
    @CsvSource({"REPORT_PDF,true","CUSTOM_REPORT_PDF,false","POST_ATTACHMENT,false"})
    void inaccessibleFileIsNotACompanyReport(FileUsageType usage, boolean deleted) {
        // given
        var company = CompaniesEntity.create("00000001", "테스트", null, "005930", LocalDate.now());
        ReflectionTestUtils.setField(company, "id", 1L);
        given(companiesRepository.findById(1L)).willReturn(Optional.of(company));
        given(companyReportVersionsRepository.findLatestPdfFileIdsByCompanyIdAndYearAndQuarter(
            eq(1L), eq((short) 2026), eq((byte) 1), any())).willReturn(List.of(55L));
        given(filesRepository.findById(55L)).willReturn(Optional.of(reportFile(usage, deleted)));

        // when & then
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> companyAiService.getReportFileById(1L, 2026, 1))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("비동기 리포트 요청 시 기존 PDF가 있으면 PROCESSING 없이 바로 COMPLETED 처리한다")
    void generateReportAsync_WhenReportExists_CompletesImmediately() {
        // given
        String requestId = "req-1";
        Long companyId = 1L;
        Integer year = 2026;
        Integer quarter = 1;

        CompaniesEntity company = CompaniesEntity.create("00000001", "삼성전자", null, "005930", LocalDate.now());
        ReflectionTestUtils.setField(company, "id", companyId);
        given(companiesRepository.findById(companyId)).willReturn(Optional.of(company));
        given(companyReportVersionsRepository.findLatestPdfFileIdsByCompanyIdAndYearAndQuarter(
            eq(companyId),
            eq((short) 2026),
            eq((byte) 1),
            any(org.springframework.data.domain.Pageable.class)
        )).willReturn(List.of(55L));

        given(filesRepository.findById(55L)).willReturn(Optional.of(reportFile(FileUsageType.REPORT_PDF, false)));

        org.springframework.data.redis.core.ValueOperations<String, String> values = org.mockito.Mockito.mock();
        given(redisTemplate.opsForValue()).willReturn(values);
        given(values.setIfAbsent(eq("lock:ai-report:1:2026:1"), any(String.class), any(java.time.Duration.class))).willReturn(true);

        // when
        companyAiService.generateReportAsync(requestId, companyId, year, quarter);

        // then
        verify(aiReportRequestStatusService, org.mockito.Mockito.never()).updateProcessing(requestId);
        verify(aiReportRequestStatusService).updateCompleted(
            requestId,
            "55",
            "/api/companies/1/ai-reports/requests/req-1/file"
        );
        verify(aiServerClient, org.mockito.Mockito.never()).getAnalysisReportPdf(any());
    }

    @Test
    @DisplayName("리포트 버전 발급은 공통 서비스에 위임한다")
    void generateAndSaveReport_WithReportId_DelegatesVersionIssuance() {
        // given
        Long companyId = 1L;
        String companyCode = "005930";
        Integer year = 2026;
        Integer quarter = 1;

        byte[] pdfContent = "dummy-pdf".getBytes();
        StoredFile storedFile = new StoredFile(
            "http://localhost/files/report.pdf",
            "report_005930.pdf",
            100L,
            "application/pdf",
            "reports/report_005930.pdf"
        );
        FilesEntity savedEntity = FilesEntity.create(
            FileUsageType.REPORT_PDF,
            storedFile.storageUrl(),
            storedFile.storageKey(),
            storedFile.originalFilename(),
            storedFile.fileSize(),
            storedFile.contentType()
        );

        CompaniesEntity company = CompaniesEntity.create("00000001", "삼성전자", null, companyCode, LocalDate.now());
        QuartersEntity quarterEntity = QuartersEntity.create(year, quarter, 20261, LocalDate.now(), LocalDate.now());
        CompanyReportsEntity report = CompanyReportsEntity.create(company, quarterEntity, null);
        ReflectionTestUtils.setField(report, "id", 10L);
        CompanyReportVersionsEntity existingVersion = CompanyReportVersionsEntity.create(report, 1, java.time.LocalDateTime.now(), true, null);

        given(aiServerClient.getAnalysisReportPdf(companyCode)).willReturn(pdfContent);
        given(companiesRepository.findById(companyId)).willReturn(Optional.of(company));
        given(companyAiReportStoreService.storeAndLinkReport(companyId, year, quarter, pdfContent)).willReturn(savedEntity);

        // when
        var result = companyAiService.generateAndSaveReport(companyId, year, quarter);

        // then
        assertThat(result).isNotNull();
        verify(companyAiReportStoreService).storeAndLinkReport(companyId, year, quarter, pdfContent);
    }

    @ParameterizedTest
    @CsvSource({"2026,257","2026,-255","67562,1","2026,0","2026,5"})
    void invalidPeriodNeverReachesRepository(int year, int quarter) {
        // given
        Long company = 1L;

        // when & then
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> companyAiService.getReportFileById(company, year, quarter))
            .isInstanceOf(IllegalArgumentException.class);
        org.mockito.Mockito.verifyNoInteractions(companiesRepository, quartersRepository);
    }

    @Tag("realinfra")
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void releaseOnlyOwnLeaseAfterAiFailure(boolean successor) {
        // given — 격리된 포트폴리오 Redis에서 후속 작업의 재획득을 재현한다.
        var factory = new LettuceConnectionFactory("127.0.0.1", 16379);
        factory.afterPropertiesSet();
        var redis = new StringRedisTemplate(factory);
        long id = java.util.concurrent.ThreadLocalRandom.current().nextLong(1_000_000_000L, Long.MAX_VALUE);
        String key = "lock:ai-report:" + id + ":2026:1";
        try {
            ReflectionTestUtils.setField(companyAiService, "redisTemplate", redis);
            var company = CompaniesEntity.create("00000001", "테스트", null, "005930", LocalDate.now());
            given(companiesRepository.findById(id)).willReturn(Optional.of(company));
            given(aiReportRequestStatusService.updateProcessing("test")).willReturn(true);
            given(aiServerClient.getAnalysisReportPdf("005930")).willAnswer(call -> {
                assertThat(redis.hasKey(key)).isTrue();
                if (successor) redis.opsForValue().set(key, "successor", java.time.Duration.ofMinutes(1));
                throw new IllegalStateException("test failure");
            });

            // when
            companyAiService.processReportGeneration("test", id, 2026, 1);

            // then
            verify(aiReportRequestStatusService).updateFailed("test", "보고서 생성에 실패했습니다.");
            assertThat(redis.opsForValue().get(key)).isEqualTo(successor ? "successor" : null);
        } finally {
            redis.delete(key);
            factory.destroy();
        }
    }

    @Test
    @Tag("realinfra")
    void lateFailureCannotOverwriteCompletedReport() {
        // given
        var factory = new LettuceConnectionFactory("127.0.0.1", 16379);
        factory.afterPropertiesSet();
        var redis = new StringRedisTemplate(factory);
        String id = UUID.randomUUID().toString();
        try {
            var service = new AiReportRequestStatusService(redis,
                new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules());
            service.createPending(id, "1", 2026, 1);
            service.failIfPending(id);
            assertThat(service.getStatus(id).orElseThrow().status()).isEqualTo("FAILED");
            redis.delete("ai:report:request:" + id);
            service.createPending(id, "1", 2026, 1);
            service.updateProcessing(id);
            service.failIfPending(id);
            service.createPending(id, "1", 2026, 1);
            assertThat(service.getStatus(id).orElseThrow().status()).isEqualTo("PROCESSING");
            service.updateFailed(id, "earlier failure");
            service.updateProcessing(id);
            assertThat(service.getStatus(id).orElseThrow().status()).isEqualTo("FAILED");
            service.updateCompleted(id, "55", "/report.pdf");

            // when
            service.updateFailed(id, "late failure");

            // then
            var status = service.getStatus(id).orElseThrow();
            assertThat(status.status()).isEqualTo("COMPLETED");
            assertThat(status.fileId()).isEqualTo("55");
        } finally {
            redis.delete("ai:report:request:" + id);
            factory.destroy();
        }
    }
}
