package com.aivle.project.app.internal.dashboard.service;

import com.aivle.project.app.api.KpiCardDto;
import com.aivle.project.finance.api.*;
import com.aivle.project.finance.internal.company.keymetric.entity.CompanyKeyMetricEntity;
import com.aivle.project.identity.internal.auth.token.JwtTokenService;
import com.aivle.project.identity.internal.user.security.CustomUserDetails;
import com.aivle.project.support.PortfolioIntegrationSupport;
import com.aivle.project.watchlist.api.WatchlistMemberships;
import com.fasterxml.jackson.databind.*;
import jakarta.persistence.EntityManager;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.LongAdder;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.data.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** 전용 실험 DB만 사용한다. 실제 컨트롤러의 체류 기간 계산만 교체한다. */
@Tag("realinfra")
@ActiveProfiles({"local","demo"})
@EnabledIfEnvironmentVariable(named="DASH_BENCH", matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT, properties={
    "custom-report.worker.enabled=false","server.port=0","logging.level.root=WARN",
    "logging.level.org.hibernate.SQL=WARN","logging.level.com.aivle.project=WARN"})
class DashboardBenchTest {
    @Autowired javax.sql.DataSource runtimeDataSource;
    static final okhttp3.mockwebserver.MockWebServer upstream = new okhttp3.mockwebserver.MockWebServer();

    @org.junit.jupiter.api.AfterAll static void shutdown() throws Exception {
        if (System.getenv("CAPACITY_STEPS") != null) upstream.shutdown();
    }

    @DynamicPropertySource
    static void isolated(DynamicPropertyRegistry r) {
        PortfolioIntegrationSupport.runtimeProperties(r);
        if (System.getenv("CAPACITY_STEPS") != null) {
            r.add("ai.server.url", () -> upstream.url("/").toString());
            r.add("jwt.access-token.expiration", () -> 7200);
        }
        r.add("spring.datasource.url", () -> "jdbc:mysql://127.0.0.1:13307/dashboard_lab?serverTimezone=UTC&useSSL=false&allowPublicKeyRetrieval=true");
    }

    interface Row {
        Long getCompanyId();
        Integer getQuarterKey();
        CompanyKeyMetricRiskLevel getRiskLevel();
    }

    @NoRepositoryBean
    interface Original extends Repository<CompanyKeyMetricEntity,Long> {
        String FROM = """
             from CompanyKeyMetricEntity ckm join ckm.quarter q
             where ckm.company.id in :ids and q.quarterKey <= :latest
             and ckm.riskLevel is not null and ckm.deletedAt is null
            """;
        @Query("select ckm.company.id as companyId,q.quarterKey as quarterKey,ckm.riskLevel as riskLevel " + FROM)
        List<Row> original(@Param("ids") List<Long> ids,@Param("latest") int latest);
        @Query("select new com.aivle.project.finance.api.RiskHistoryValue(ckm.company.id,q.quarterKey,ckm.riskLevel) " + FROM)
        List<RiskHistoryValue> dto(@Param("ids") List<Long> ids,@Param("latest") int latest);
    }

    enum Mode { ORIGINAL, DTO, FILTER, COVER, SUMMARY, REDIS }
    static class Trial {
        volatile Mode mode = Mode.ORIGINAL;
        final String prefix = "dash:lab:" + UUID.randomUUID() + ":";
        final LongAdder misses = new LongAdder();
    }

    @TestConfiguration
    static class Config {
        @Bean Trial trial() { return new Trial(); }

        @Bean @Primary DashboardSummaryService comparison(WatchlistMemberships watches, FinancialReferenceQueries refs,
                DashboardFinancialQueries finance, EntityManager em, JdbcTemplate db, StringRedisTemplate redis,
                Trial trial, ObjectMapper json) {
            var old = new JpaRepositoryFactory(em).getRepository(Original.class);
            return new DashboardSummaryService(watches,refs,finance) {
                @Override KpiCardDto buildRiskDwellTimeKpi(List<Long> ids, int latest) {
                    return switch (trial.mode) {
                        case ORIGINAL -> dwellFromHistory(old.original(ids,latest).stream()
                            .map(r -> new RiskHistoryValue(r.getCompanyId(), r.getQuarterKey(), r.getRiskLevel())).toList(),latest);
                        case DTO -> dwellFromHistory(old.dto(ids,latest),latest);
                        case FILTER, COVER -> super.buildRiskDwellTimeKpi(ids,latest);
                        case SUMMARY -> summary(ids,latest);
                        case REDIS -> cached(ids,latest);
                    };
                }

                private KpiCardDto summary(List<Long> ids, int latest) {
                    int previous = QuarterCalculator.offset(QuarterCalculator.parseQuarterKey(latest),-1).toQuarterKey();
                    var averages = new HashMap<Integer,Double>();
                    var params = new ArrayList<Object>(ids);
                    params.add(latest);
                    params.add(previous);
                    db.query(summarySql(ids.size()),rs -> {
                        var value = rs.getBigDecimal(2);
                        averages.put(rs.getInt(1),value == null ? 0.0 :
                            value.setScale(1,java.math.RoundingMode.HALF_UP).doubleValue());
                    },params.toArray());
                    return dwellCard(averages.getOrDefault(latest,0.0),averages.get(previous));
                }

                // 고정 데이터에서 체류 KPI만 캐싱한다. 운영 무효화 정책은 적용하지 않는다.
                private KpiCardDto cached(List<Long> ids,int latest) {
                    String key = trial.prefix + latest + ":" + ids;
                    String value = redis.opsForValue().get(key);
                    try {
                        if (value != null) return json.readValue(value,KpiCardDto.class);
                        trial.misses.increment();
                        var result = super.buildRiskDwellTimeKpi(ids,latest);
                        redis.opsForValue().set(key,json.writeValueAsString(result),Duration.ofMinutes(10));
                        return result;
                    } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
                        throw new IllegalStateException(ex);
                    }
                }
            };
        }
    }

    static String summarySql(int n) {
        return "SELECT quarter_key,AVG(NULLIF(streak,0)) FROM lab_dwell WHERE company_id IN (" +
            String.join(",",Collections.nCopies(n,"?")) + ") AND quarter_key IN (?,?) GROUP BY quarter_key";
    }

    @Autowired Trial trial;
    @Autowired io.micrometer.core.instrument.MeterRegistry metrics;

    List<CompletableFuture<HttpResponse<Void>>> slowPredictions() {
        var pending = new ArrayList<CompletableFuture<HttpResponse<Void>>>();
        for (var request : requests) {
            var ai = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+
                "/api/companies/1/analysis?year=2026&quarter=1"))
                .header("Authorization", request.headers().firstValue("Authorization").orElseThrow())
                .timeout(Duration.ofSeconds(12)).build();
            pending.add(client.sendAsync(ai,HttpResponse.BodyHandlers.discarding()));
        }
        return pending;
    }

    void capacity(String steps) throws Exception {
        upstream.setDispatcher(new okhttp3.mockwebserver.Dispatcher() {
            public okhttp3.mockwebserver.MockResponse dispatch(okhttp3.mockwebserver.RecordedRequest request) {
                return new okhttp3.mockwebserver.MockResponse().setHeadersDelay(10,TimeUnit.SECONDS).setBody("{}");
            }
        });
        var dir = java.nio.file.Path.of("build/capacity");
        java.nio.file.Files.createDirectories(dir);
        var os = (com.sun.management.OperatingSystemMXBean)java.lang.management.ManagementFactory.getOperatingSystemMXBean();
        try (var results = new java.io.PrintWriter(dir.resolve("steps.csv").toFile());
             var samples = new java.io.PrintWriter(dir.resolve("metrics.csv").toFile())) {
            results.println("mode,rate,seconds,requests,failed,dropped,median,p95,p99");
            samples.println("mode,rate,second,jvmCpuPercent,active,pending,heapMiB");
            for (String step : steps.split(",")) {
                String[] args = step.split("/");
                boolean mixed = args[0].equals("MIXED");
                trial.mode = mixed ? Mode.FILTER : Mode.valueOf(args[0]);
                for(int i=0;i<10;i++) assertThat(call(i)).isEqualTo(expected.get(i));
                var builder = new ProcessBuilder("k6","run","--quiet","--no-usage-report","perf/resilience/load.js");
                var env = builder.environment();
                env.clear();
                env.put("LAB_PORT",String.valueOf(port));
                env.put("AUTH_LIST", mapper.writeValueAsString(requests.stream()
                    .map(r->r.headers().firstValue("Authorization").orElseThrow()).toList()));
                env.put("MODE",args[0]);
                env.put("RATE",args[1]);
                env.put("SECONDS_PER_STEP",args[2]);
                var child = builder.redirectError(ProcessBuilder.Redirect.INHERIT).start();
                try {
                    int tick=0;
                    int before = upstream.getRequestCount();
                    var predictions = new ArrayList<CompletableFuture<HttpResponse<Void>>>();
                    while(!child.waitFor(1,java.util.concurrent.TimeUnit.SECONDS)) {
                        samples.printf(Locale.ROOT,"%s,%s,%d,%.2f,%.0f,%.0f,%d%n",args[0],args[1],++tick,
                            os.getProcessCpuLoad()*100,metrics.get("hikaricp.connections.active").gauge().value(),
                            metrics.get("hikaricp.connections.pending").gauge().value(),
                            (Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory())/1048576);
                        samples.flush();
                        if (mixed && tick==2) predictions.addAll(slowPredictions());
                    }
                    assertThat(child.exitValue()).isZero();
                    if (mixed) {
                        var statuses = predictions.stream().map(f->f.join().statusCode()).toList();
                        System.out.printf("MIXED codes=%s external=%d%n",statuses,upstream.getRequestCount()-before);
                        assertThat(statuses).hasSize(10).containsOnly(503);
                        assertThat(upstream.getRequestCount()-before).isPositive();
                    }
                    results.print(new String(child.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                    results.flush();
                } finally {
                    child.destroyForcibly();
                }
            }
        }
    }

    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper mapper;
    @Autowired JwtTokenService tokens;
    @LocalServerPort int port;
    final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    final List<HttpRequest> requests = new ArrayList<>();
    final List<JsonNode> expected = new ArrayList<>();

    JsonNode call(int user) throws Exception {
        var response = client.send(requests.get(user),HttpResponse.BodyHandlers.ofByteArray());
        assertThat(response.statusCode()).isEqualTo(200);
        var result = mapper.readTree(response.body()).path("data");
        assertThat(result.path("latestActualQuarter").asText()).isEqualTo("2025Q3");
        return result;
    }

    void fixture() throws Exception {
        assertThat(db.queryForObject("SELECT DATABASE()",String.class)).isEqualTo("dashboard_lab");
        if (db.queryForObject("SELECT COUNT(*) FROM companies",Integer.class) == 0)
            new ResourceDatabasePopulator(new ClassPathResource("dashboard/fixture.sql")).execute(runtimeDataSource);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM company_key_metrics",Integer.class)).isEqualTo(160000);
        db.execute("ALTER TABLE company_key_metrics ALTER INDEX lab_cover INVISIBLE");
        db.update("DELETE FROM lab_dwell");
        long start = System.nanoTime();
        new ResourceDatabasePopulator(new ClassPathResource("dashboard/aggregate.sql")).execute(runtimeDataSource);
        System.out.println("DASHBUILD " + (System.nanoTime()-start)/1e6);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM lab_dwell",Integer.class)).isEqualTo(160000);
        for(long id=1;id<=10;id++) {
            var u = mock(CustomUserDetails.class);
            when(u.getId()).thenReturn(id);
            when(u.getUuid()).thenReturn(UUID.fromString(db.queryForObject("SELECT BIN_TO_UUID(uuid) FROM users WHERE id=?",String.class,id)));
            when(u.getUsername()).thenReturn("lab"+id+"@example.invalid");
            doReturn(List.of(new SimpleGrantedAuthority("ROLE_USER"))).when(u).getAuthorities();
            requests.add(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/dashboard/summary"))
                .timeout(Duration.ofSeconds(20)).header("Authorization","Bearer "+tokens.createAccessToken(u,"lab")).build());
            expected.add(call((int)id-1));
        }
    }

    void run(int round, Mode mode, int seconds) throws Exception {
        trial.mode = mode;
        boolean cover = mode == Mode.COVER;
        if (cover) db.execute("ALTER TABLE company_key_metrics ALTER INDEX lab_cover VISIBLE");
        try (var pool=Executors.newFixedThreadPool(10)) {
            for(int i=0;i<10;i++) assertThat(call(i)).isEqualTo(expected.get(i));
            long misses = trial.misses.sum();
            var barrier = new CyclicBarrier(11);
            var futures = new ArrayList<Future<List<Long>>>();
            for(int i=0;i<10;i++) {
                int user=i;
                futures.add(pool.submit(() -> {
                    List<Long> samples = new ArrayList<>();
                    barrier.await();
                    long until = System.nanoTime()+seconds*1000000000L;
                    do {
                        long start=System.nanoTime();
                        var data=call(user);
                        samples.add((System.nanoTime()-start)/1000);
                        assertThat(data).isEqualTo(expected.get(user));
                    } while (System.nanoTime()<until);
                    return samples;
                }));
            }
            long start=System.nanoTime();
            barrier.await();
            List<Long> samples = new ArrayList<>();
            for(var future:futures) samples.addAll(future.get());
            System.out.println("DASHTIMES "+round+" "+mode+" "+(System.nanoTime()-start)/1000+" "+
                (trial.misses.sum()-misses)+" "+samples);
        } finally {
            if (cover) db.execute("ALTER TABLE company_key_metrics ALTER INDEX lab_cover INVISIBLE");
        }
    }

    @Test void compare() throws Exception {
        // given
        fixture();
        if (System.getenv("CAPACITY_STEPS") != null) { capacity(System.getenv("CAPACITY_STEPS")); return; }
        // when & then: 같은 사용자별 전체 응답을 검사하며 각 방식의 순서를 순환한다.
        int seconds=Integer.parseInt(System.getenv().getOrDefault("DASH_SECONDS","0"));
        var order=new ArrayList<>(List.of(Mode.values()));
        for(int round=0;round<=(seconds==0?0:6);round++) {
            for(var mode:order) run(round,mode,round==0?0:seconds);
            Collections.rotate(order,1);
        }
        System.out.println("DASHMISSES "+trial.misses.sum());
    }
}
