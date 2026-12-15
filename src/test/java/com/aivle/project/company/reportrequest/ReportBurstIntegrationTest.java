package com.aivle.project.company.reportrequest;

import com.aivle.project.aiintegration.internal.config.AiWebClientConfig;
import com.aivle.project.identity.internal.auth.token.JwtTokenService;
import com.aivle.project.identity.internal.user.security.CustomUserDetails;
import com.aivle.project.support.PortfolioIntegrationSupport;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.lang.management.ManagementFactory;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import okhttp3.mockwebserver.*;
import org.apache.pdfbox.pdmodel.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.web.reactive.function.client.WebClient;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@org.springframework.test.annotation.DirtiesContext
@Tag("realinfra")
@ActiveProfiles({"local","demo"})
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"custom-report.worker.enabled=false","server.port=0"})
class ReportBurstIntegrationTest extends PortfolioIntegrationSupport {
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired JwtTokenService tokens;
    @TestBean(name="aiWebClient", methodName="client", enforceOverride=true) WebClient ai;
    static final MockWebServer server = new MockWebServer();
    static final byte[] pdf = pdf();
    static volatile int delay;
    static final Path root = temporary();
    final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    final List<String> users = new ArrayList<>();
    final Set<Long> existingQuarters = new HashSet<>();
    long company;
    String path;

    static Path temporary() {
        try { return Files.createTempDirectory("report-burst-"); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    @DynamicPropertySource static void storage(DynamicPropertyRegistry r) {
        r.add("app.file.upload.upload-dir", root::toString);
    }
    static byte[] pdf() {
        try (var doc = new PDDocument(); var out = new ByteArrayOutputStream()) {
            doc.addPage(new PDPage());
            doc.save(out);
            return out.toByteArray();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
    static WebClient client() throws Exception {
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setHeader("Content-Type","application/pdf")
                    .setHeadersDelay(delay, TimeUnit.MILLISECONDS).setBody(new okio.Buffer().write(pdf));
            }
        });
        server.start();
        return new AiWebClientConfig().aiWebClient(server.url("/").toString(),5000,70000,100,2000);
    }
    @AfterAll static void stop() throws Exception { server.shutdown(); }

    @BeforeEach void setup() {
        existingQuarters.addAll(db.queryForList("SELECT id FROM quarters WHERE year BETWEEN 2070 AND 2159 AND quarter=1", Long.class));
        String code = String.valueOf(ThreadLocalRandom.current().nextInt(90000000,99999999));
        db.update("INSERT INTO companies(corp_code,corp_name,stock_code) VALUES(?,'동시 요청 시험',?)",code,code.substring(2));
        company = db.queryForObject("SELECT id FROM companies WHERE corp_code=?",Long.class,code);
        path = "http://127.0.0.1:"+port+"/api/companies/"+company+"/ai-reports";
        for (long i=1; i<=100; i++) {
            var u = mock(CustomUserDetails.class);
            when(u.getId()).thenReturn(i);
            when(u.getUuid()).thenReturn(UUID.randomUUID());
            when(u.getUsername()).thenReturn("burst"+i+"@sentinel.invalid");
            doReturn(List.of(new SimpleGrantedAuthority("ROLE_USER"))).when(u).getAuthorities();
            users.add(tokens.createAccessToken(u,"burst"));
        }
    }

    @AfterEach void clean() throws Exception {
        if (company==0) return;
        var periods = db.queryForList("SELECT quarter_id FROM company_reports WHERE company_id=?", Long.class, company);
        var ids = db.queryForList("SELECT v.pdf_file_id FROM company_report_versions v JOIN company_reports r ON r.id=v.company_report_id WHERE r.company_id=?",Long.class,company);
        db.update("DELETE v FROM company_report_versions v JOIN company_reports r ON r.id=v.company_report_id WHERE r.company_id=?",company);
        db.update("DELETE FROM company_reports WHERE company_id=?",company);
        for (long id:ids) db.update("DELETE FROM files WHERE id=? AND usage_type='REPORT_PDF'",id);
        for (var id : periods) if (!existingQuarters.contains(id))
            db.update("DELETE FROM quarters WHERE id=? AND NOT EXISTS (SELECT 1 FROM company_reports WHERE quarter_id=?)", id, id);
        db.update("DELETE FROM companies WHERE id=?",company);
        try (var files=Files.walk(root)) {
            for (var p:files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }

    HttpResponse<byte[]> call(int i,String suffix,boolean post) throws Exception {
        var req=HttpRequest.newBuilder(URI.create(path+suffix)).timeout(Duration.ofSeconds(12))
            .header("Authorization","Bearer "+users.get(i));
        if (post) req.POST(HttpRequest.BodyPublishers.noBody());
        return http.send(req.build(),HttpResponse.BodyHandlers.ofByteArray());
    }
    record Reply(int user,String id,long micros) {}
    long gc() {return ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(b->b.getCollectionTime()).sum();}
    long heap() {return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed()/1048576;}
    @Autowired @org.springframework.beans.factory.annotation.Qualifier("reportExecutor")
    org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor executor;
    @Autowired io.github.resilience4j.bulkhead.BulkheadRegistry limits;

    @Autowired com.aivle.project.finance.internal.company.service.CompanyAiReportStoreService store;

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="REPORT_CAPACITY", matches="true")
    void distinctReports() throws Exception {
        // given: 외부 연산을 모사하지 않고 대기 중인 독립 작업 16건의 수락 경계를 확인한다.
        var gate = limits.bulkhead("aiReport");
        var initial = gate.getBulkheadConfig();
        var os = (com.sun.management.OperatingSystemMXBean)ManagementFactory.getOperatingSystemMXBean();
        delay = 3000;
        try {
            for (int size : List.of(1,2,4,8,16)) {
                executor.setCorePoolSize(0);
                executor.setMaxPoolSize(size);
                executor.setCorePoolSize(size);
                gate.changeConfig(io.github.resilience4j.bulkhead.BulkheadConfig.from(initial)
                    .maxConcurrentCalls(size).build());
                long start=System.nanoTime(), cpu=os.getProcessCpuTime();
                int before=server.getRequestCount();
                var ids = new ArrayList<String>();
                // when
                try (var pool=Executors.newVirtualThreadPerTaskExecutor()) {
                    var tasks = new ArrayList<Future<HttpResponse<byte[]>>>();
                    for(int i=0;i<16;i++) {
                        int user=i;
                        int year=2080+Integer.numberOfTrailingZeros(size)*16+i;
                        tasks.add(pool.submit(()->call(user,"/requests?year="+year+"&quarter=1",true)));
                    }
                    for(var task:tasks) {
                        var response=task.get();
                        assertThat(response.statusCode()).isIn(202,503);
                        if(response.statusCode()==202)
                            ids.add(json.readTree(response.body()).at("/data/requestId").asText());
                    }
                }
                long heapDuring=heap();
                // then
                for (String id:ids) {
                    while(true) {
                        String status=json.readTree(call(0,"/requests/"+id,false).body()).at("/data/status").asText();
                        if(status.equals("COMPLETED")) break;
                        assertThat(status).isIn("PENDING","PROCESSING");
                        assertThat(System.nanoTime()-start).isLessThan(15000000000L);
                        Thread.sleep(100);
                    }
                }
                System.out.printf("DISTINCT %d,%d,%d,%d,%d,%d%n",size,ids.size(),server.getRequestCount()-before,
                    (System.nanoTime()-start)/1000000,(os.getProcessCpuTime()-cpu)/1000000,heapDuring);
                assertThat(ids).hasSize(size);
                assertThat(server.getRequestCount()-before).isEqualTo(size);
            }
            // 기존 부모 행을 공유하는 동시 저장은 버전 번호가 겹치지 않아야 한다.
            store.storeAndLinkReport(company,2076,1,pdf);
            try (var writers=Executors.newFixedThreadPool(4)) {
                var tasks = new ArrayList<Future<?>>();
                for (int i=0;i<4;i++) tasks.add(writers.submit(()->store.storeAndLinkReport(company,2076,1,pdf)));
                for (var task:tasks) task.get(20,TimeUnit.SECONDS);
            }
            assertThat(db.queryForList("""
                SELECT v.version_no FROM company_report_versions v
                JOIN company_reports r ON r.id=v.company_report_id JOIN quarters q ON q.id=r.quarter_id
                WHERE r.company_id=? AND q.year=2076 AND q.quarter=1 ORDER BY v.version_no
                """, Integer.class,company)).containsExactly(1,2,3,4,5);
        } finally {
            executor.setCorePoolSize(2);
            executor.setMaxPoolSize(2);
            gate.changeConfig(initial);
        }
    }

    void burst(int year,int n,int ms,boolean verify) throws Exception {
        delay=ms;
        int before=server.getRequestCount();
        String query="?year="+year+"&quarter=1";
        var ready=new CountDownLatch(n);
        var go=new CountDownLatch(1);
        var futures=new ArrayList<Future<Reply>>();
        var os=(com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        try (var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            for(int i=0;i<n;i++) {
                int user=i;
                futures.add(pool.submit(()->{
                    ready.countDown();
                    go.await();
                    long start=System.nanoTime();
                    var response=call(user,"/requests"+query,true);
                    long micros=(System.nanoTime()-start)/1000;
                    assertThat(response.statusCode()).isIn(202,503);
                    String id=response.statusCode()==503 ? null : json.readTree(response.body()).at("/data/requestId").asText();
                    return new Reply(user,id,micros);
                }));
            }
            ready.await();
            long start=System.nanoTime(),cpu=os.getProcessCpuTime(),gcStart=gc();
            go.countDown();
            List<Reply> replies=new ArrayList<>();
            for(var task:futures) replies.add(task.get(20,TimeUnit.SECONDS));
            var ids=new HashSet<String>();
            for(var r:replies) if(r.id()!=null) ids.add(r.id());
            var urls=new HashMap<String,String>();
            for(var id:ids) {
                while(true) {
                    var res=call(0,"/requests/"+id,false);
                    assertThat(res.statusCode()).isEqualTo(200);
                    var data=json.readTree(res.body()).path("data");
                    if(data.path("status").asText().equals("COMPLETED")) {
                        urls.put(id,data.path("downloadUrl").asText());
                        break;
                    }
                    if(data.path("status").asText().equals("FAILED")) break;
                    assertThat(System.nanoTime()-start).isLessThan(110000000000L);
                    Thread.sleep(100);
                }
            }
            var downloads=new ArrayList<Future<Boolean>>();
            for(var r:replies) if(urls.containsKey(r.id())) downloads.add(pool.submit(()->{
                var status=call(r.user(),"/requests/"+r.id(),false);
                assertThat(json.readTree(status.body()).at("/data/status").asText()).isEqualTo("COMPLETED");
                String url=urls.get(r.id());
                String suffix=url.startsWith("/api/companies/"+company+"/ai-reports/requests/") ?
                    url.substring(url.indexOf("/requests/")) : "/file"+query;
                var file=call(r.user(),suffix,false);
                var md=MessageDigest.getInstance("SHA-256");
                return file.statusCode()==200 && Arrays.equals(md.digest(file.body()),md.digest(pdf));
            }));
            int good=0;
            for(var d:downloads) if(d.get()) good++;
            long elapsed=System.nanoTime()-start;
            long[] times=replies.stream().mapToLong(Reply::micros).sorted().toArray();
            int accepted=(int)replies.stream().filter(r->r.id()!=null).count();
            int calls=server.getRequestCount()-before;
            int stored=db.queryForObject("SELECT COUNT(*) FROM company_report_versions v JOIN company_reports r ON r.id=v.company_report_id JOIN quarters q ON q.id=r.quarter_id WHERE r.company_id=? AND q.year=? AND v.pdf_file_id IS NOT NULL",Integer.class,company,year);
            System.out.printf(Locale.ROOT,"BURST %d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%.2f,%d,%d,%d,%d%n",
                year,n,ms,accepted,ids.size(),accepted-good,n-accepted,good,calls,stored,
                (os.getProcessCpuTime()-cpu)*50.0/elapsed,heap(),gc()-gcStart,pdf.length,elapsed/1000000);
            System.out.println("LATENCY "+year+" "+Arrays.toString(times));
            assertThat(calls).isOne();
            assertThat(stored).isOne();
            assertThat(good).isPositive();
            if(verify) {
                assertThat(ids).hasSize(1);
                assertThat(good).isEqualTo(n);
            }
        }
    }
    @Test void sameReport() throws Exception {
        // given: 1회 예열 후 매번 PDF가 없는 연도로 변경한다.
        boolean full="true".equals(System.getenv("REPORT_BENCH"));
        boolean verify=!"baseline".equals(System.getenv("REPORT_VARIANT"));
        burst(2070,1,100,true);
        // when & then
        for(int i=0;i<(full?5:1);i++) burst(2071+i,100,3000,verify);
        if(full) burst(2076,100,80000,verify);
        if (verify) {
            int previous = server.getRequestCount();
            var cached = call(0, "/requests?year=2071&quarter=1", true);
            var id = json.readTree(cached.body()).at("/data/requestId").asText();
            var result = call(0, "/requests/" + id + "/file", false);
            assertThat(result.body()).isEqualTo(pdf);
            assertThat(server.getRequestCount()).isEqualTo(previous);
        }
    }
}
