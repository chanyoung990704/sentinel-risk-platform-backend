# 기업 AI 장애 격리와 대시보드 처리량

## 동작과 대안

- DB에 해당 분기 예측치가 있으면 기존 결과를 우선한다. 값이 없고 AI가 실패하면 HTTP 503을 반환한다. 다른 분기 수치로 대체하면 재무 시점이 달라지는 문제가 있어 과거 값을 사용하지 않았다.
- 기존 aiServer는 뉴스 호출도 공유한다. 기존 최대 시도 1회와 WebClient 예외 목록은 기업 조회에서 래핑한 예외를 제대로 반영하지 못할 수 있다. 기업 조회 4종은 aiRead로 분리했다. CircuitBreaker와 5슬롯 세마포어 안에서 Reactor의 비동기 지연을 사용한다. 스프링 MVC 요청 스레드는 block() 동안 대기한다. 재시도마다 슬롯을 새로 얻지 않는다.
- 502·503·504, 연결 실패 및 일부 소켓 오류, 시간 초과만 재시도한다. 최초 포함 최대 3회, 기본 300ms × 3, jitter 0.25에 최소 대기 하한이 적용된다. 개별 시도는 연결 시간을 포함해 2초, 대기까지 총 5초다. 429와 다른 4xx는 재시도 및 회로 통계에서 제외한다. 공유 커넥터의 연결 제한은 기존 5초를 유지하고 조회에 더 짧은 상위 제한을 둔다. 네트워크 계층의 암묵적 재전송도 비활성화했다.
- 최근 20개 중 최소 10개를 관측하고 실패율 50% 또는 3초 초과 비율 60%에서 회로를 연다. 20초 뒤 첫 요청부터 5건을 시험한다. PDF 생성은 외부에서 이미 실행됐을 가능성이 있어 자동 재시도를 금지하고 별도 회로와 2슬롯을 쓴다. 이 값은 데모 자원 보호 정책이다.
- 기업 분석 조회에서 AI 응답과 재시도를 기다리는 동안 DB 트랜잭션을 열지 않는다. 응답 후 예측 결과 저장에만 트랜잭션을 적용한다. 저장 실패 시 부분 변경을 롤백하고 외부에서 이미 받은 분석 결과를 반환한다.
- Access Token 블랙리스트와 Refresh Token 본문에 남은 유효기간, 전체 로그아웃에 액세스 토큰 수명, 로그인 실패 횟수와 잠금에 설정 기간, 맞춤 보고서 상태 캐시에 최대 2초가 이미 적용됐다. 이메일 인증은 DB에서 처리한다.
- sessions:{userId} 집합에 SADD와 PEXPIRE를 Lua로 묶었다. 이전 잔여 시간과 새 토큰 잔여 시간 중 긴 값을 보존한다. 영구 집합은 다음 등록 때 최소 현재 설정의 한 유효기간을 부여한다. 과거 키를 일괄 삭제하지 않는다. 계속 사용하는 집합의 만료된 개별 멤버는 별도로 만료되지 않는다. 토큰 본문과 집합은 별도 명령이다.
- 일반 보고서의 소유권·진행 상태 120초를 유지하고 완료 상태와 기업 범위는 1시간, 실패는 10분으로 조정했다. 브라우저의 150초 확인 기간을 넘기며 기존 24시간보다 짧다. 이미 저장된 PDF와 버전은 그대로 유지한다.

## 재현 방법

저장소 루트에서 [기존 대시보드 실험](../dashboard/README.md)의 로컬 시험 전용 설정, Redis, MySQL, dashboard_lab 컨테이너와 JAVA_TOOL_OPTIONS를 준비한다. 토큰은 k6 프로세스 환경에만 전달한다. k6 v2.4.0, JDK 21, Gradle, Python 3 및 redis 패키지가 필요하다. 실험끼리 자원을 경쟁하지 않도록 순차 실행한다.

```bash
./gradlew --max-workers=2 fastTest --tests '*RefreshTokenServiceTest' --tests '*AccessTokenBlacklistServiceTest' --tests '*AiServerClientTest' realInfraTest --tests '*AiResilienceIntegrationTest' --tests '*CompanyAiServiceTest' --tests '*DemoReportIntegrationTest'
REPORT_CAPACITY=true ./gradlew --max-workers=2 realInfraTest --tests '*ReportBurstIntegrationTest.distinctReports'
DASH_BENCH=true CAPACITY_STEPS='ORIGINAL/5/10,ORIGINAL/10/15,ORIGINAL/15/15,FILTER/10/10,FILTER/20/15,FILTER/25/15,FILTER/30/15,FILTER/35/15' ./gradlew --max-workers=2 realInfraTest --tests '*DashboardBenchTest'
```

CAPACITY_STEPS는 방식/목표RPS/초를 쉼표로 연결한다. 매 실행마다 build/capacity 안의 steps.csv, metrics.csv를 새로 쓴다. 기존 모드 ORIGINAL은 과거 JPQL 프로젝션을 재구성하고 FILTER는 실제 DTO·필터를 사용한다. MIXED는 FILTER에 2초 시점 AI 10건을 동시에 추가한다. JWT 사용자 10명을 순환하며 각 100기업을 조회한다. 단계 전 전체 응답을 검증하고 부하 중에는 HTTP 200과 최신 실적 분기를 검사한다. k6의 http_req_duration 단위는 ms다. failed는 검증 실패이며 dropped는 요청을 시작하지 못한 횟수다. 구간 말에 완료된 요청을 포함해 건수를 집계하므로 건수/시간은 완료 처리량과 차이가 있다. 64 VU를 소진한 구간은 최대 처리량 추정에서 제외한다.

### Redis 전용 시험

16380 포트가 비어 있는지 확인한다. 별도의 빈 Redis 7.0.15로만 실행한다. 인증용 인스턴스와 격리한다.

```bash
docker run --rm -d --name sentinel-ttl-lab -p 127.0.0.1:16380:6379 redis:7.0.15 redis-server --save '' --appendonly no
python perf/resilience/ttl.py
docker stop sentinel-ttl-lab
```

64자 값 1개씩, 1천 건 단위 파이프라인, TTL 10초로 시간을 단축했다. 12초 뒤 SCAN으로 남은 키를 확인한 뒤 INFO MEMORY를 수집한다. RSS와 used_memory는 Redis 프로세스 전체 값이다. 키 만료 후 할당자가 페이지를 보유할 수 있다.

### 관측

성능 시험 중 아래 두 프로세스를 별도 터미널에서 실행한다. 운영 Actuator 공개 없이 전용 시험 JVM의 Micrometer HikariCP 게이지와 MXBean CPU·힙 표본을 1초마다 읽는다. 첫 CPU 표본은 이전 단계 또는 시작 시간을 포함할 수 있다. 테스트가 멈춘 뒤 3초가 지나면 exporter가 오래된 값을 노출하지 않는다.

```bash
python perf/resilience/exporter.py
prometheus --config.file=perf/resilience/prometheus.yml --web.listen-address=127.0.0.1:19193 --storage.tsdb.path=/tmp/metricsdb
```

Grafana에서 UID sentinel인 Prometheus 데이터 소스를 http://127.0.0.1:19193 에 연결하고 grafana.json을 가져온다. Grafana 11.6.0과 Prometheus 2.42.0에서 확인했다. 원자료인 CSV로도 분석할 수 있다.

## 측정 자료

- [단기 탐색](steps.csv)과 [초당 표본](metrics.csv)은 k6와 내부 게이지로 측정했다. 이 구간은 Prometheus 연결 전이다. 15초간 ORIGINAL 15 RPS에서 225건 중 58건이 검증에 실패했다. 10개 연결을 모두 쓴 상태에서 대기가 42건까지 쌓였다. FILTER 25 RPS는 검증 실패가 없어도 p95 1,627ms로 지연 기준을 초과했다.
- [추가 탐색](before/steps.csv)은 FILTER/5/12,FILTER/10/15,MIXED/10/15,ORIGINAL/8/30,FILTER/18/30,ORIGINAL/10/30,FILTER/20/30,FILTER/22/30 순서다. 22 RPS 30초 661건은 p95 508ms로 통과했다. 이는 25 RPS가 정확한 한계라는 뜻은 아니다.
- [범위 변경 전](before/metrics.csv)에는 기업 분석 메서드 전체에 트랜잭션을 적용했다. 회로와 동시성 제한은 이미 적용된 상태다. [변경 후](after/steps.csv)는 FILTER/5/12 이후 FILTER/10/15,MIXED/10/15 세 쌍을 측정했다. MIXED 3~7초 Hikari 사용 연결의 평균은 변경 전 5표본 6.40개, [변경 후](after/metrics.csv) 15표본 0.73개였다. 대시보드의 p95는 변경 전 658ms, 변경 후 243·215·184ms였다. 혼합 구간 대시보드 151건과 453건은 각각 모두 통과했다. [AI 호출 결과](after/mixed.txt)는 매회 503 응답 10건이다. 외부 호출 수는 재시도를 포함하며 동시성 수와 다르다.
- MockWebServer로 503을 연속 반환했다. 같은 코드에서 회로를 비활성화한 대조군과 활성화한 시험군을 비교한다. 지수 백오프의 최초 대기는 반복 시험에서 5ms로 단축했다. 고정 응답 조건으로 재시도와 차단 횟수를 검증한 것이며 운영 서버의 성공률이 아니다. [Spring 통합 시험](../../src/test/java/com/aivle/project/company/client/AiResilienceIntegrationTest.java)
- 2 vCPU와 8 GiB는 실험 머신 전체의 cgroup 한도다. JVM은 C1, 테스트 최대 힙 512 MiB, MySQL 1 GiB 컨테이너 버퍼 풀 256 MiB, HikariCP 최대 10개다. 표본 CPU는 테스트 JVM 사용률이며 머신 전체나 MySQL의 사용률과 구분한다. 모의 테스트의 처리량으로 실제 AI 서버 용량을 추정하지 않는다.

### 지속 부하

[요청 결과](sustained/steps.csv) · [1초 간격 JVM / HikariCP](sustained/metrics.csv)

```bash
DASH_BENCH=true CAPACITY_STEPS='FILTER/1/30,FILTER/5/120,ORIGINAL/5/300,FILTER/15/300,FILTER/15/300,ORIGINAL/5/300,ORIGINAL/5/300,FILTER/15/300,FILTER/11/1800' ./gradlew --max-workers=2 realInfraTest --tests '*DashboardBenchTest'
```

측정 중 토큰 갱신 부하를 제외하기 위해 실험 프로필에서만 액세스 토큰 만료를 2시간으로 연장했다. 30초 정상 동작 확인과 120초 예열 후, 단기 통과 구간에 여유를 둔 5 RPS와 15 RPS를 5분씩 3회 실행했다. 순서는 원본·개선·개선·원본·원본·개선이다. 마지막은 개선 15 RPS의 약 73%인 11 RPS로 30분 유지했다. 판정 기준은 p95 ≤ 1초, p99 ≤ 2초, 실패율 < 1%, 미발행 0건으로 설정했다.

| 방식 | 검증 요청 | p95 범위 | p99 최댓값 | JVM CPU 평균 | Hikari 대기 최댓값 |
|---|---:|---:|---:|---:|---:|
| 원본 5 RPS | 4,503 | 312~414ms | 660ms | 28.0% | 0 |
| 개선 15 RPS | 13,502 | 269~294ms | 546ms | 28.8% | 2 |
| 개선 11 RPS | 19,801 | 206ms | 310ms | 21.8% | 1 |

각 구간에서 실패 및 미발행 0건. 서로 다른 부하에서 확인한 안정 구간이며 최대 처리량 향상 배수를 계산하지 않는다. 30분 구간 표본 1,795개에서 사용 중인 연결 최대 7개, 힙 최대 271 MiB였다. 1초 표본 사이의 순간 피크나 장기 메모리 누수 여부까지 보증하지 않는다.

### 보고서 동시 저장

16개 분기 요청을 한꺼번에 제출했다. 최초 시험에서는 2개를 수락한 단계에서 MySQL이 한 트랜잭션을 롤백했다. [InnoDB 기록](deadlock.txt)에 uk_report_version 인덱스 끝의 supremum 잠금과 서로의 insert intention 대기가 남았다. 기본 REPEATABLE READ에서 각 보고서의 첫 버전을 잠금 조회할 때 두 트랜잭션이 같은 빈 구간을 잠글 수 있다.

PDF 생성 전체를 재시도하면 AI 연산과 파일 저장이 중복될 수 있다. 버전 잠금을 제거하면 동시 발급 순서를 다시 검토해야 한다. PDF 저장 경로의 트랜잭션만 READ COMMITTED로 좁혀 조회 시 갭 잠금 범위를 줄였다. 부모 보고서 행 잠금과 버전 유일 제약은 유지했다. 중복 키나 외래 키 제약 등에서 발생하는 모든 데드락을 예방하지는 않는다.

[수정 후 결과](reports.csv) · [시험 코드](../../src/test/java/com/aivle/project/company/reportrequest/ReportBurstIntegrationTest.java)

실행기와 보고서 세마포어 한도를 함께 1·2·4·8·16개로 바꿨다. 단계당 서로 다른 16개 분기를 요청했을 때 수락 31건 모두 완료, 초과 49건은 503을 반환했다. 같은 부모 행에 최초 버전을 발행한 후 4개 동시 저장으로 1~5 버전이 생성됨도 확인했다. 모의 지연 3초, 로컬 파일, 단계별 1회다. cpu_ms는 테스트 프로세스 CPU 시간, heap_mib는 접수 직후 표본이다. 실제 AI 처리량을 추정할 수 없어 데모 한도는 2건을 유지한다.
