package com.aivle.project.insight.internal.company.insight.controller;

import com.aivle.project.aiintegration.api.ExternalAiUnavailableException;
import com.aivle.project.aiintegration.api.NewsGateway;
import com.aivle.project.aiintegration.api.NewsItemResponse;
import com.aivle.project.aiintegration.api.ReportApiResponse;
import com.aivle.project.common.config.TestSecurityConfig;
import com.aivle.project.finance.internal.company.entity.CompaniesEntity;
import com.aivle.project.finance.internal.company.repository.CompaniesRepository;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestSecurityConfig.class)
class InsightRecoveryTest {
    @Autowired MockMvc mvc;
    @Autowired CompaniesRepository companies;
    @MockitoBean NewsGateway gateway;

    // 외부 통신만 대체한다. 시험 자체에 트랜잭션을 걸면 서비스 커밋 실패를 놓친다.
    private ResultActions refresh(String code) throws Exception {
        var company = companies.saveAndFlush(CompaniesEntity.create("77" + code, "인사이트", null, code, LocalDate.now()));
        return mvc.perform(get("/api/companies/{id}/insights", company.getId()).param("refresh", "true")
            .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_USER"))));
    }

    @Test
    void noSourceAvailable() throws Exception {
        // given
        var unavailable = new ExternalAiUnavailableException("test", "TIMEOUT", null);
        when(gateway.fetchNews("985401", "인사이트")).thenThrow(unavailable);
        when(gateway.fetchReport("985401")).thenThrow(unavailable);

        // when & then
        refresh("985401").andExpect(status().isServiceUnavailable());
        verify(gateway).fetchNews("985401", "인사이트");
        verify(gateway).fetchReport("985401");
    }

    @Test
    void reportSurvivesNewsFailure() throws Exception {
        // given
        when(gateway.fetchNews("985402", "인사이트"))
            .thenThrow(new ExternalAiUnavailableException("test", "TIMEOUT", null));
        String date = "2026-01-05T00:00:00Z";
        var item = new NewsItemResponse("보존된 보고서", "요약", 1.0, date, "https://example.org", "NEU");
        when(gateway.fetchReport("985402")).thenReturn(new ReportApiResponse("인사이트", 1, List.of(item), 1.0, date));

        // when & then
        refresh("985402").andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].title").value("보존된 보고서"));
        verify(gateway).fetchNews("985402", "인사이트");
        verify(gateway).fetchReport("985402");
    }
}
