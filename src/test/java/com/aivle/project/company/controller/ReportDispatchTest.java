package com.aivle.project.app.internal.company.controller;

import com.aivle.project.aiintegration.internal.job.AiJobDispatchService;
import com.aivle.project.finance.api.LegacyFinancialAi;
import com.aivle.project.finance.api.YearQuarter;
import com.aivle.project.finance.internal.company.service.AiReportRequestStatusService;
import com.aivle.project.finance.internal.company.service.GeneralReportRequestService;
import com.aivle.project.storage.api.FileStreamService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.test.util.ReflectionTestUtils;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReportDispatchTest {
    @Mock ObjectProvider<KafkaTemplate<String, String>> provider;
    @Mock KafkaTemplate<String, String> kafka;
    @Mock LegacyFinancialAi reports;
    @Mock AiReportRequestStatusService statuses;

    private CompanyAiController controller(boolean enabled) {
        var dispatch = new AiJobDispatchService(new ObjectMapper().findAndRegisterModules(), provider);
        ReflectionTestUtils.setField(dispatch, "kafkaEnabled", enabled);
        ReflectionTestUtils.setField(dispatch, "requestTopic", "test");
        var period = new YearQuarter(2026, 1);
        when(reports.resolveReportPeriod(1L, 2026, 1)).thenReturn(period);
        when(statuses.claim(1L, period)).thenReturn(new AiReportRequestStatusService.Claim("id", true, "key"));
        return new CompanyAiController(reports, mock(FileStreamService.class),
            new GeneralReportRequestService(reports, statuses, dispatch));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void dispatchFailureOnlyMarksPendingAndDoesNotRunAgain(boolean immediate) {
        // given
        when(provider.getIfAvailable()).thenReturn(kafka);
        var send = new CompletableFuture<SendResult<String, String>>();
        var stub = when(kafka.send(anyString(), anyString(), anyString()));
        if (immediate) stub.thenThrow(new IllegalStateException("send"));
        else stub.thenReturn(send);

        // when
        var id = controller(true).requestAiReport(1L, 2026, 1).getBody().data().requestId();
        if (!immediate) {
            verify(statuses, never()).failIfPending(id);
            send.completeExceptionally(new IllegalStateException("ack"));
        }

        // then
        verify(statuses).submitted(any());
        verify(statuses, timeout(3000)).failIfPending(id);
        verify(reports, never()).generateReportAsync(any(), any(), any(), any());
    }

    @Test
    void disabledKafkaUsesLocalWorker() {
        // given
        var controller = controller(false);

        // when
        var id = controller.requestAiReport(1L, 2026, 1).getBody().data().requestId();

        // then
        verify(reports).generateReportAsync(id, 1L, 2026, 1);
        verifyNoInteractions(provider);
    }
}
