package com.aivle.project.aiintegration.internal.company.client;

import com.aivle.project.aiintegration.api.AiGateway;
import com.aivle.project.aiintegration.api.ExternalAiUnavailableException;
import com.aivle.project.support.PortfolioIntegrationSupport;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.*;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;

@Tag("realinfra")
@ActiveProfiles({"local","demo"})
@SpringBootTest(properties={"custom-report.worker.enabled=false","ai.server.read.retry-delay-ms=5",
    "logging.level.com.aivle.project.aiintegration=OFF"})
class AiResilienceIntegrationTest {
    static final MockWebServer server = new MockWebServer();
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PortfolioIntegrationSupport.runtimeProperties(registry);
        registry.add("ai.server.url", () -> server.url("/").toString());
    }
    @Autowired AiGateway gateway;
    @Autowired CircuitBreakerRegistry circuits;
    @Autowired BulkheadRegistry limits;
    CircuitBreaker breaker;

    @BeforeEach void reset() {
        breaker = circuits.circuitBreaker("aiRead");
        breaker.reset();
    }
    @AfterAll static void stop() throws Exception { server.shutdown(); }

    AtomicInteger respond(int... codes) {
        var count = new AtomicInteger();
        server.setDispatcher(new Dispatcher() {
            public MockResponse dispatch(RecordedRequest request) {
                int code = codes[count.getAndIncrement()%codes.length];
                return new MockResponse().setResponseCode(code).setHeader("Content-Type","application/json")
                    .setBody("{\"company_code\":\"ABC\"}");
            }
        });
        return count;
    }

    @Test void transientFailuresRecover() {
        // given
        var hits = respond(503,502,200);
        // when
        for(int i=0;i<100;i++) assertThat(gateway.getPrediction("ABC").companyCode()).isEqualTo("ABC");
        // then
        assertThat(hits.get()).isEqualTo(300);
        assertThat(breaker.getMetrics().getNumberOfFailedCalls()).isZero();
    }

    @Test void sustainedFailureAndRecovery() throws Exception {
        // given
        var hits = respond(503);
        breaker.transitionToDisabledState();
        // when
        for(int i=0;i<100;i++) assertThatThrownBy(()->gateway.getPrediction("ABC"))
            .isInstanceOf(ExternalAiUnavailableException.class);
        assertThat(hits.getAndSet(0)).isEqualTo(300);
        breaker.reset();
        for(int i=0;i<100;i++) assertThatThrownBy(()->gateway.getPrediction("ABC"))
            .isInstanceOfAny(ExternalAiUnavailableException.class, CallNotPermittedException.class);
        // then
        assertThat(hits.get()).isEqualTo(30);
        assertThat(breaker.getMetrics().getNumberOfNotPermittedCalls()).isEqualTo(90);
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
        respond(200);
        Thread.sleep(20100);
        for(int i=0;i<5;i++) {
            gateway.getPrediction("ABC");
            assertThat(breaker.getState()).isEqualTo(i<4 ? CircuitBreaker.State.HALF_OPEN : CircuitBreaker.State.CLOSED);
        }
    }

    @Test void clientErrorsAndPdfDoNotRetry() {
        // given
        var hits = respond(400,401,403,404,429);
        // when
        for(int i=0;i<10;i++) assertThatThrownBy(()->gateway.getPrediction("ABC"))
            .isInstanceOf(ExternalAiUnavailableException.class);
        // then
        assertThat(hits.get()).isEqualTo(10);
        assertThat(breaker.getMetrics().getNumberOfBufferedCalls()).isZero();
        var pdf = respond(503);
        assertThatThrownBy(()->gateway.getAnalysisReportPdf("ABC")).isInstanceOf(RuntimeException.class);
        assertThat(pdf.get()).isOne();
    }

    @Test void isolateSlowReads() throws Exception {
        // given
        var entered = new CountDownLatch(5);
        var release = new CountDownLatch(1);
        server.setDispatcher(new Dispatcher() {
            public MockResponse dispatch(RecordedRequest request) throws InterruptedException {
                if(request.getPath().endsWith("/report"))
                    return new MockResponse().setHeader("Content-Type","application/pdf").setBody("pdf");
                entered.countDown();
                release.await(2,TimeUnit.SECONDS);
                return new MockResponse().setHeader("Content-Type","application/json").setBody("{}");
            }
        });
        // when
        try(var pool = Executors.newFixedThreadPool(5)) {
            for(int i=0;i<5;i++) pool.submit(()->gateway.getPrediction("ABC"));
            try {
                assertThat(entered.await(2,TimeUnit.SECONDS)).isTrue();
                // then
                assertThatThrownBy(()->gateway.getPrediction("ABC")).isInstanceOf(BulkheadFullException.class);
                assertThat(gateway.getAnalysisReportPdf("ABC")).hasSize(3);
            } finally { release.countDown(); }
        }
        assertThat(limits.bulkhead("aiRead").getMetrics().getAvailableConcurrentCalls()).isEqualTo(5);
        assertThat(breaker.getMetrics().getNumberOfFailedCalls()).isZero();
    }

    @Test void readBudgetIncludesBackoff() {
        // given
        server.setDispatcher(new Dispatcher() {
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setHeadersDelay(10,TimeUnit.SECONDS).setBody("{}");
            }
        });
        // when
        long start = System.nanoTime();
        assertThatThrownBy(()->gateway.getPrediction("ABC")).isInstanceOf(ExternalAiUnavailableException.class);
        // then
        assertThat((System.nanoTime()-start)/1000000).isBetween(4800L,6000L);
        assertThat(breaker.getMetrics().getNumberOfFailedCalls()).isOne();
    }
}
