package com.aivle.project.company.reportrequest;

import com.aivle.project.aiintegration.internal.config.AiWebClientConfig;
import com.aivle.project.finance.internal.company.service.CompanyAiReportStoreService;
import com.aivle.project.finance.internal.company.service.AiReportRequestStatusService;
import com.aivle.project.reporting.api.CustomReportCommand;
import com.aivle.project.reporting.internal.company.reportjob.repository.ReportJobRepository;
import com.aivle.project.storage.api.FileMetadata;
import com.aivle.project.support.ReportFlowIntegrationSupport;
import java.util.*;
import java.util.concurrent.*;
import okhttp3.mockwebserver.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.reactive.function.client.WebClient;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@org.springframework.test.annotation.DirtiesContext
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Tag("realinfra")
@ActiveProfiles({"local", "demo"})
@AutoConfigureMockMvc
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DemoReportIntegrationTest extends ReportFlowIntegrationSupport {
    final DemoSnapshot fixture = new DemoSnapshot();
    @Autowired org.springframework.transaction.support.TransactionTemplate tx;
    @BeforeAll void prepare() { fixture.prepare(jdbc, tx); }
    @AfterAll void clean() { fixture.clean(jdbc, tx); }
    @Autowired MockMvc mvc;
    @Autowired AiReportRequestStatusService statuses;
    @Autowired org.springframework.context.ApplicationContext context;
    @MockitoBean CompanyAiReportStoreService store;
    @MockitoSpyBean ReportJobRepository jobs;
    @MockitoSpyBean com.aivle.project.reporting.internal.company.reportjob.service.ReportClock dbClock;
    @TestBean(name = "aiWebClient", methodName = "slowClient", enforceOverride = true) WebClient aiWebClient;
    static final MockWebServer server = new MockWebServer();
    static final BlockingQueue<Long> arrivals = new LinkedBlockingQueue<>();
    static volatile long delay;

    static WebClient slowClient() throws Exception {
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                arrivals.add(System.nanoTime());
                return new MockResponse().setHeader("Content-Type", "application/pdf")
                    .setHeadersDelay(delay, TimeUnit.MILLISECONDS).setBody("%PDF-test");
            }
        });
        server.start();
        return new AiWebClientConfig().aiWebClient(server.url("/").toString(), 5000, 70000, 100, 2000);
    }

    @AfterAll static void closeServer() throws Exception { server.shutdown(); }

    @Test void directJobSurvivesWithoutConsumer() throws Exception {
        // given
        assertThat(context.containsBean("aiJobKafkaConsumer")).isFalse();
        assertThat(context.containsBean("customReportKafkaConsumer")).isFalse();
        var key = "demo-" + UUID.randomUUID();
        var input = new CustomReportCommand(null, "현금흐름을 검토해 주세요");
        // when
        var id = requests.accept(users.getFirst(), company, key, input).requestId();
        for (int i = 0; i < 9; i++)
            assertThat(requests.accept(users.getFirst(), company, key, input).requestId()).isEqualTo(id);
        // then
        for (int i = 0; i < 300 && rows("report_artifacts", "request_id", id) == 0; i++) Thread.sleep(100);
        assertThat(rows("report_jobs", "request_id", id)).isOne();
        assertThat(rows("report_artifacts", "request_id", id)).isOne();
        assertThat(rows("outbox_events", "aggregateid", id)).isZero();
        System.out.println("DEMO job_ms=" + jdbc.queryForObject(
            "SELECT TIMESTAMPDIFF(MICROSECOND,r.created_at,a.started_at)/1000 FROM report_requests r JOIN report_jobs j ON j.request_id=r.id JOIN report_attempts a ON a.job_id=j.id WHERE r.id=?",
            Double.class, id.toString()));
    }

    private int rows(String table, String column, UUID id) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + column + "=?", Integer.class, id.toString());
    }

    @Test void committedJobOutlivesSubmittingJvm() throws Exception {
        // given
        String key = "halt-" + UUID.randomUUID();
        var child = new ProcessBuilder(System.getProperty("java.home") + "/bin/java", "-Xmx192m",
            "-cp", System.getProperty("sentinel.test.classpath"),
            "com.aivle.project.reliability.ReportAcceptanceCrashProcess", "direct",
            users.getFirst().toString(), Long.toString(company), key);
        child.environment().put("PORTFOLIO_SECRET_DIR", context.getEnvironment().getRequiredProperty("PORTFOLIO_SECRET_DIR"));
        // when
        var process = child.redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
            assertThat(process.exitValue()).isEqualTo(94);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
        // then
        var id = UUID.fromString(jdbc.queryForObject("SELECT id FROM report_requests WHERE user_id=?", String.class, users.getFirst()));
        for (int i = 0; i < 300 && rows("report_artifacts", "request_id", id) == 0; i++) Thread.sleep(100);
        assertThat(rows("report_artifacts", "request_id", id)).isOne();
        assertThat(rows("outbox_events", "aggregateid", id)).isZero();
        assertThat(requests.accept(users.getFirst(), company, key,
            new CustomReportCommand(null, "commit 경계 시험")).requestId()).isEqualTo(id);
    }

    @Test void idleScanBudget() throws Exception {
        // given
        clearInvocations(dbClock, jobs);
        // when
        Thread.sleep(10000);
        // then
        long scans = calls(jobs, "ready"), expired = calls(jobs, "expired"), clocks = calls(dbClock, "now");
        System.out.printf("DEMO idle10s ready=%d expired=%d clock=%d%n", scans, expired, clocks);
        assertThat(scans).isBetween(1L, 6L);
        assertThat(expired).isBetween(1L, 6L);
    }

    private long calls(Object spy, String name) {
        return mockingDetails(spy).getInvocations().stream().filter(i -> i.getMethod().getName().equals(name)).count();
    }

    @Test void jobFailureRollsBackAcceptance() {
        // given
        doReturn(false).when(jobs).createIfAbsent(any());
        // when
        assertThatThrownBy(() -> requests.accept(users.getFirst(), company, "demo-" + UUID.randomUUID(),
            new CustomReportCommand(null, "실패 시험"))).isInstanceOf(IllegalStateException.class);
        // then
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM report_requests WHERE user_id=?", Integer.class, users.getFirst())).isZero();
    }

    private String submit(int year, int expected) throws Exception {
        var response = mvc.perform(post("/api/companies/" + company + "/ai-reports/requests")
            .param("year", String.valueOf(year)).param("quarter", "1")
            .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_USER"))))
            .andExpect(status().is(expected)).andReturn().getResponse();
        return mapper.readTree(response.getContentAsByteArray()).at("/data/requestId").asText();
    }

    private void waitFor(String id, String state) throws Exception {
        for (int i = 0; i < 2200; i++) {
            String current = statuses.getStatus(id).orElseThrow().status();
            if (state.equals(current)) return;
            assertThat(current).isIn("PENDING", "PROCESSING");
            Thread.sleep(50);
        }
        fail("상태 대기 시간 초과");
    }

    @Test void measureAsync() throws Exception {
        // given
        var file = mock(FileMetadata.class);
        when(file.getId()).thenReturn(55L);
        when(store.storeAndLinkReport(anyLong(), anyInt(), anyInt(), any())).thenReturn(file);
        assertThat(context.getBean("aiWebClient")).isSameAs(aiWebClient);
        delay = 50;
        // when
        for (int i = -3; i < 30; i++) {
            long start = System.nanoTime();
            String id = submit(2100 + i, 202);
            long accepted = System.nanoTime();
            Long arrived = arrivals.poll(5, TimeUnit.SECONDS);
            assertThat(arrived).isNotNull();
            waitFor(id, "COMPLETED");
            if (i >= 0) System.out.printf(Locale.ROOT, "DEMO sample %.3f %.3f %.3f%n",
                (accepted-start)/1e6, (arrived-start)/1e6, (System.nanoTime()-start)/1e6);
        }
        // then
        delay = "true".equals(System.getenv("REPORT_SLOW_PROBE")) ? 80000 : 1500;
        long start = System.nanoTime();
        String first = submit(2200, 202);
        long accepted = System.nanoTime();
        long arrived = arrivals.poll(5, TimeUnit.SECONDS);
        assertThat(submit(2200, 202)).isEqualTo(first);
        String second = submit(2201, 202);
        assertThat(arrivals.poll(5, TimeUnit.SECONDS)).isNotNull();
        assertThat(submit(2200, 202)).isEqualTo(first);
        mvc.perform(post("/api/companies/" + company + "/ai-reports")
            .param("year", "2200").param("quarter", "1")
            .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_USER"))))
            .andExpect(status().isConflict());
        assertThat(statuses.forCompany(company + 1, first)).isEmpty();
        submit(2202, 503);
        waitFor(first, "COMPLETED");
        assertThat(redis.getExpire("ai:report:request:" + first)).isBetween(3580L, 3600L);
        assertThat(redis.getExpire("ai:report:scope:" + first)).isBetween(3580L, 3600L);
        System.out.printf(Locale.ROOT, "DEMO slow %d %.3f %.3f %.3f%n", delay,
            (accepted-start)/1e6, (arrived-start)/1e6, (System.nanoTime()-start)/1e6);
        waitFor(second, "COMPLETED");
        verify(store, times(1)).storeAndLinkReport(eq(company), eq(2200), eq(1), any());
        assertThat(arrivals).isEmpty();
        delay = 50;
        waitFor(submit(2202, 202), "COMPLETED");
        assertThat(arrivals.poll()).isNotNull();
    }

    @Autowired org.springframework.data.redis.core.StringRedisTemplate redis;

    @Test void expiredOwnerCannotRemoveItsSuccessor() {
        // given
        var period = new com.aivle.project.finance.api.YearQuarter(2210, 1);
        var old = statuses.claim(company, period);
        statuses.submitted(old);
        redis.expire(old.activeKey(), java.time.Duration.ZERO);
        // when
        var next = statuses.claim(company, period);
        statuses.submitted(next);
        statuses.updateFailed(old.id(), "expired");
        assertThat(redis.getExpire("ai:report:request:" + old.id())).isBetween(580L, 600L);
        assertThat(redis.getExpire("ai:report:scope:" + old.id())).isBetween(580L, 600L);
        // then
        assertThat(next.owner()).isTrue();
        assertThat(statuses.claim(company, period).id()).isEqualTo(next.id());
        statuses.failIfPending(next.id());
        var retry = statuses.claim(company, period);
        assertThat(retry.owner()).isTrue();
        statuses.failIfPending(retry.id());
    }
}
