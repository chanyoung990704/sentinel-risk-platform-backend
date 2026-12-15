# SENTINEL 실험 이력과 실행 참고 자료

[현재 구현 및 주요 결과](../README.MD)로 돌아가기

각 수치는 해당 실험 시점의 코드와 환경을 기준으로 합니다. 과거 로컬 원자료의 일부는 저장소에 포함하지 않았습니다. 최근 대시보드와 장애 대응 실험의 CSV는 [perf](../perf)에 있습니다.

## 2026년 12월 신뢰성 개선

일반 기업 보고서의 잠금 해제와 Kafka 전송 실패 처리, 기간 입력과 PDF 선택을 보강했습니다. 인사이트 강제 갱신 시험에서 뉴스만 실패하면 보고서를 반환하고, 두 소스가 모두 실패해 조회할 자료가 없으면 503을 반환합니다. 두 시나리오에서 모의 수집 호출은 7회에서 4회로 줄었습니다.

[문제 재현, 설계 대안, 검증 결과와 남은 위험](engineering-review.md)에서 일반 보고서와 맞춤 보고서의 보장 범위를 비교할 수 있습니다. 기존 웹 인증 회귀 4건을 다시 활성화했고 중단된 경로의 성공 시험 10건 및 원격 AI 시험 1건은 비활성 상태입니다.

## 2026년 11월 구현·검증 기록

2026.11 로컬 보강에서는 데이터 적재·맞춤 보고서의 장애 복구에 이어 **Spring Modulith 11개 모듈 분리와 전후 비교**를 마쳤습니다. 현재는 단일 Spring Boot 애플리케이션·단일 MySQL을 유지하며, 독립 서비스로 추출하기 전에 코드와 데이터 접근 경계를 검증하는 단계입니다.

| 항목 | 11월 검증 결과 |
| --- | --- |
| 모듈 경계 | 11개 모듈의 독립 기동과 구조·공개 계약 검사 **16개 통과**, 59개 테이블 소유권 검사 |
| Java 회귀 | 고유 657개 중 **642개 통과·기존 15개 비활성**. 최초 전체 실행과 실패 1개 수정 후 재시험을 연결한 집계 |
| 도구·화면 | Python **114개**, 브라우저 **13개** 통과와 프런트·백엔드 빌드 확인. 브라우저는 UI 계약 12개＋실제 로그인→모의 PDF 흐름 1개 |
| 조회 비교 | 본 측정 **57,742건**, HTTP 오류·업무 응답 불일치 **0건**. 반복 편차가 커 시간 개선 판정은 유보 |
| 보고서 비교 | 정상 실행 본 측정 **2,520건**＋적체 가드 실행 **590건** 모두 완료. 가드 실행은 정규 처리량 비교에서 제외 |

Java 결과는 한 번의 전체 통과를 의미하지 않으며, 기존 15개 비활성 시험 때문에 strict gate는 `INCOMPLETE`입니다. 외부 AI 실제 연결 시험 1개와 기존 웹 회귀 14개가 비활성 상태입니다. 실제 화면 시험은 모의 AI를 사용하므로 원격 AI의 가용성·분석 품질을 보장하지 않습니다.

경계와 추출 제약은 [모듈·테이블 소유권](architecture/module-ownership.md)과 [Modulith 설계 결정](adr/0004-modulith-boundaries.md), 검증 코드는 [모듈 구조 시험](../src/test/java/com/aivle/project/architecture/ApplicationModulesTest.java)과 [실제 SQL 소유권 시험](../src/test/java/com/aivle/project/architecture/ModuleSqlOwnershipIntegrationTest.java)에서 확인할 수 있습니다.

## 과거 측정 결과

| 문제 | 판단과 구현 | 확인한 결과 |
| --- | --- | --- |
| 적재 중단·재시도로 값이 누락되거나 미검증 데이터가 조회될 가능성 | snapshot/run/chunk 원장, 검증 후 활성 전환, 독립 CSV/OOXML·Decimal 대조 | **149,976개 위치**의 누락·추가·값 차이·중복 **0**, 실제 60,000개 적재 후 종료·재개 검증 |
| 요청 저장과 메시지 발행 사이 장애, 재전달·늦은 worker 완료 | 요청·Outbox 원자 저장 → CDC → Inbox/job commit 후 ACK → lease·재시도·결과 확정 | 적용 **15개 장애 조건×3회**, CDC 중단·broker 중단·응답 유실의 정상 복구 **900건 완료** |
| 재시작 후 대기 작업과 완료 PDF를 함께 복구해야 함 | DB·파일 정지 checkpoint를 별도 DB/broker에 복원하고 Outbox 재전달·Inbox 중복 방어 | 복원 **3회·303건 완료**, 기존 완료 PDF 크기·SHA 보존 및 신규 다운로드 확인 |
| 기업 개요에서 최신 보고서 버전을 고르는 조회 비용(M02 당시) | MAX 하위 조회를 NOT EXISTS로 변경하고 동일 응답·데이터로 전후 비교 | 동시 10명에서 P95 중앙값 **200.836→144.805ms(-27.90%)**, TPS **79.793→104.490(+30.95%)** |
| 상태 조회에 Redis를 추가해도 소유권 확인 SQL이 남음(M04 당시) | off/on/on/off 비교로 지연·변동·SQL·정합성을 함께 평가 | P95 중앙값 약 **3.73ms** 차이, SQL/조회 **1→1.0975**와 운영 비용을 고려해 **기본 cache-off** 유지 |
| 도메인 경계를 넘는 Entity/Repository·직접 SQL과 건별 서비스 호출 | 11개 닫힌 Modulith 모듈·DTO·읽기 스냅샷·SQL 소유권·배치 API | 구조/독립 기동 **16개 통과**, 20기업 finance 호출 **41→1회**, finance 배치 내부 SQL은 1/20기업 모두 **2회** |

위 결과는 WSL2 Ubuntu의 실제 MySQL·Redis·Kafka·Debezium과 모의 AI 서버에서 확인했습니다. 파일→DB 정합성, 장애 복구, 조회 성능은 각각 다른 조건의 실험입니다.

### 측정 조건과 결과의 범위

데이터 대조는 2,083기업·18지표·4분기의 149,976개 위치를 대상으로 했으며, NULL 8,656개와 0값 1,383개를 구분했습니다. 이는 원본 파일을 DB로 옮긴 값의 정합성 검증입니다. 전체 공시 사실이나 AI 분석 품질은 별도 검증 대상입니다.

| 실험 | 조건 | 해석 범위 |
| --- | --- | --- |
| 정지 복원 | 20사용자·대표 1기업/분기·고정 입력·worker 4개·cap 100, 매회 기존 대상 100건＋복원 후 신규 1건 | 총 303건. 온라인 백업·RPO0·다중 broker HA는 미검증 |
| 장애 복구 | CDC 중단·broker 중단·응답 유실 각각 100건×3회, 나머지는 결정적 경계 대상 사용 | 정상 복구 900건과 영구 오류의 예상 FAILED를 분리. 응답 유실은 매회 외부 101회·시도 101회·최종 결과 100개 |
| MySQL 조회 | 실제 재무 데이터, warm 30초/main 120초, 동시 10명·전후 각 3회 중앙값 비교 | 당시 M02 원시 CSV를 재계산한 값. 현재 코드의 새 성능 측정이나 인덱스 단독 효과로 확대하지 않음 |
| Redis 상태 캐시 | 20사용자·완료 100요청·동시 10명, warm 30초/main 120초, off/on/on/off 3회 | 각 모드 6회. P95 중앙값 36.122→32.393ms지만 반복 범위 중첩·인접 6쌍 중 3쌍 악화, 통계적 유의성 미검증 |

실행과 복원 경계는 [로컬 운영 절차](runbooks/portfolio-local.md), 설계 선택은 [Kafka 선택 근거](adr/0002-kafka-selection.md)와 [Redis 적용 범위](adr/0003-redis-scope.md)에 정리했습니다. 외부 AI 서버·메일·OAuth·외부 데이터 공급자의 실제 서비스 연결은 이 로컬 시험으로 보장하지 않습니다.

M07 당시 보강 후 최종 회귀는 Java607개·Python104개 통과, 실행 실패0개입니다. Java의 기존 비활성15개는 별도로 남아 있어 strict gate는 `INCOMPLETE`입니다. 위 장애3반복은 당시 기동 도구의 원자료이며, 이후 준비 파일 원자 공개와 복원 도구의 안전 검사를 보강한 당시 보강 코드의 전체 회귀는 별도 실행으로 기록했습니다.

첫 장애 반복은 기존 91개 성공과 ACK 관측 시험의 별도 재실행 1개를 연결한 근거입니다. 최초 관측 실패 1회도 보존하며, 한 번에 전체 통과한 실행으로 표현하지 않습니다. CDC를 선택했으므로 polling 발행 경계는 N/A입니다. 고정 조건과 실제 시험은 [장애 조건](../perf/fixtures/fault-matrix.json), [복구 통합 시험](../src/test/java/com/aivle/project/reliability/ReportDeliveryRecoveryTest.java), [적재 중단·재개 시험](../src/test/java/com/aivle/project/dataimport/ImportResumeIntegrationTest.java)에서 확인할 수 있습니다.

초기 팀 기록의 대시보드 P95 약 500→50ms와 AI 생성 약 80초는 위의 로컬 실험과 구분합니다. 당시 원시 측정 자료·EXPLAIN을 보존하지 않아 재검증한 수치로 사용하지 않습니다. 80초 작업의 개선은 생성 시간 단축보다 요청 스레드 점유를 분리한 결과입니다.

### 과거 워치리스트 집계 설계

대시보드 요청마다 전체 기업의 지표 평균과 위험도를 다시 계산하지 않고, 배치 단계에서 결과를 별도 테이블에 저장한 뒤 조회 API는 저장된 결과를 읽도록 변경했습니다.

- `metric_averages`: 분기·지표별 평균과 기업 수를 사전 집계
- `risk_score_summaries`: 기업·분기·보고서 버전별 위험 점수와 등급을 저장
- `(company_id, quarter_id)`: 워치리스트 대시보드의 필수 조회 조건에 맞춘 인덱스
- QueryDSL Projection: 엔티티 그래프 전체가 아니라 응답에 필요한 필드만 조회

당시 팀 기록은 대시보드 API P95 약500ms→50ms입니다. 원시 측정 자료를 보존하지 않아 현재 재검증한 수치로 인용하지 않으며, 인덱스 단독 효과로도 표현하지 않습니다. 원시 CSV가 남은 후속 로컬 비교는 위 M02 결과를 사용합니다.

구현 근거: [RiskScoreBatchService](../src/main/java/com/aivle/project/finance/internal/risk/service/RiskScoreBatchService.java), [MetricAverageBatchService](../src/main/java/com/aivle/project/finance/internal/metricaverage/service/MetricAverageBatchService.java), [CompanyWatchlistRepositoryImpl](../src/main/java/com/aivle/project/watchlist/internal/repository/CompanyWatchlistRepositoryImpl.java), [V9 risk summary](../src/main/resources/db/migration/V9__create_risk_score_summaries.sql), [V19 performance indexes](../src/main/resources/db/migration/V19__add_performance_indexes.sql)

## 도메인 경계와 추후 서비스 분리

단일 Spring Boot 애플리케이션을 Spring Modulith **11개 모듈**로 구분했습니다. 계정/인증, 원천 재무·적재, 맞춤 보고서, AI 전송, 조회 조립의 책임을 나누고 공개 API와 DTO·읽기 스냅샷로 연결합니다. 다른 모듈의 Entity/Repository와 내부 타입 참조는 구조 시험으로 차단합니다.

모듈별 `STANDALONE` 기동, 공개 계약 검사, SQL 소유권 검사와 대표 MySQL 제한 계정 시험을 함께 둡니다. 관심기업 기본정보는 기업별 finance 호출을 배치 API로 바꾸고, 1개/20개 기업의 SQL 수와 기존 단일 조회의 JSON 동등성을 확인합니다. 관리 재개·격리 재전달 CLI도 전체 웹 앱과 별도로 실행해 연결을 검증합니다.

현재는 동일 JVM·동일 DB입니다. 요청/슬롯/Outbox 및 파일 메타/완료의 로컬 트랜잭션과 모듈 간 FK 16개를 유지합니다. 독립 DB/서버 추출 전에는 source 보존, 계정 상태 전파, 파일 확정/보상과 키 배포 정책을 별도로 검증해야 합니다. [모듈·테이블 소유권](architecture/module-ownership.md), [선택과 추출 제약](adr/0004-modulith-boundaries.md)에 정리했습니다.

### 모듈 전환의 비용과 전후 비교

관심기업 20개의 기본정보 조립에서 finance 호출은 41회에서 배치 API 1회로 줄었습니다. finance 배치 내부 SQL은 1개·20개 기업 모두 2회이며, 관심기업 관계·인증을 포함한 전체 HTTP 요청의 SQL 수와는 구분합니다. 반면 상태 조회 HTTP의 기본 SQL은 계정 확인을 분리하면서 1회에서 2회로 늘었습니다. 현재는 기본 2회·캐시 적중 2회·미적중 4회이므로 경계 분리가 모든 조회 비용을 줄였다고 해석하지 않습니다.

전후 비교는 WSL2 Ubuntu 단일 PC, 실제 재무 149,976행, JVM heap 512MiB·DB pool 10, 준비 30초·본 측정 120초 조건입니다. 조회는 동시 10명, 보고서는 20사용자·worker 4개·모의 AI 200ms·cache-off로 측정했습니다. A 다음 B를 실행하고 보고서 이력을 보존했으므로 실행 순서·이력 증가·PC 부하의 영향이 남습니다.

| 대상 | 변경 전 → 변경 후 | 판정 |
| --- | --- | --- |
| 조회: 전후 각 3회 | P95 중앙값 209.249→151.430ms, SQL/요청 11→11 | 반복 범위가 크므로 시간 개선 성과로 사용하지 않음 |
| 보고서 1건/초: 전후 각 3회 | 클라이언트 완료 P95 중앙값 2,267.709→2,274.020ms | 이 조건에서 사전 12% 악화 경보 없음. 최대 처리량·통계적 동등성의 근거는 아님 |
| 보고서 5건/초 | 변경 전 3회, 변경 후 첫 실행에서 미완료 관측 200건 가드 작동 | 후속 2회 미실행, 변경 후 정규 TPS는 N/A |

총 16회 중 보고서 정상 실행 9회와 가드 실행 1회의 본 측정 3,110건은 모두 완료됐고, 누락·중복 job/artifact와 외부 추가 호출은 없었습니다. 가드 실행은 접수를 중단하고 남은 요청을 모두 처리한 결과이며 정상 완주와 구분합니다. 위 M02·M04의 수치는 각각 당시 코드의 별도 실험으로, 이번 결과와 합치지 않습니다.

### 남은 검증 범위

- 모의 AI가 지원하지 않는 기존 뉴스·공시 분석 경로에서는 외부 호출 실패 뒤 `/api/companies/{id}/insights`의 500 응답을 관찰했습니다. 맞춤 보고서 흐름의 통과를 모든 화면 API의 정상 동작으로 확대하지 않으며, 12월에는 해당 트랜잭션 경계를 수정하고 H2와 모의 게이트웨이로 검증했습니다. 원격 AI와의 전체 연동은 아직 확인하지 않았습니다.
- 모듈 간 FK 16개와 로컬 트랜잭션이 남아 있습니다. 별도 DB 계정 시험은 경계 검사 근거이며, 운영 애플리케이션의 물리적 DB 권한 격리나 실제 MSA 배포를 의미하지 않습니다.
- 실제 원격 AI·S3·메일/OAuth 제공자, 다중 브로커 HA와 운영 트래픽 확장성은 이번 로컬 검증에 포함하지 않았습니다.

## 실행과 검증

### 사전 준비

- Java 21
- WSL2 Ubuntu와 Docker Engine — 로컬 검증 기준 환경
- `.env.example`을 복사한 `.env`
- `secrets/jwt/private.pem`, `secrets/jwt/public.pem` RSA 키 쌍
- `.env`의 `APP_TOKEN_HASH_PEPPER_B64`와 필요한 외부 연동 값

민감 정보와 키 파일은 저장소에 커밋하지 않습니다.

### 테스트

애플리케이션·Gradle·Docker 기반 검증은 Ubuntu 안에서 실행했습니다. 전용 서비스·비밀 파일·격리 namespace 준비는 [로컬 실행 환경](runtime/local-environment.md), 정지·복원·장애 시험은 [운영 절차](runbooks/portfolio-local.md)를 따릅니다. 원본과 시험 환경은 고정 포트를 공유하므로 순차 운영합니다.

```bash
env -u SPRING_DATASOURCE_URL -u SPRING_DATASOURCE_USERNAME -u SPRING_DATASOURCE_PASSWORD -u SPRING_DATASOURCE_DRIVER_CLASS_NAME -u SPRING_PROFILES_ACTIVE bash ./gradlew fastTest --no-daemon
```

실제 인프라·CDC·복구 시험은 위 운영 절차의 격리 환경과 전용 도구로 실행합니다. 빠른 회귀 시험은 앱용 DB 환경 변수가 H2 테스트 설정을 덮지 않도록 분리합니다.

### 기존 애플리케이션 Compose 실행

```bash
cp .env.example .env
mkdir -p secrets/jwt logs upload/files

bash ./gradlew bootJar
docker build -t sentinel-backend:local .

export APP_IMAGE=sentinel-backend:local
export ENV_FILE=.env
export LOCAL_ENV_FILE=.env
docker compose -f docker-compose.app.yml -f docker-compose.local.yml up -d
```

`.env`와 JWT 키를 준비한 뒤 실행해야 합니다.

- Health: `http://localhost:8080/actuator/health`
- Swagger UI: `http://localhost:8080/swagger-ui.html`

종료:

```bash
docker compose -f docker-compose.app.yml -f docker-compose.local.yml down
```

## 문서와 재현 경로

| 주제 | 문서·코드 |
| --- | --- |
| Virtual Thread 전후 부하 측정 절차 | [Phase 1 JMeter benchmark](perf-phase1-virtual-thread-benchmark.md) |
| OpenDART 기업 코드 동기화 | [DART corp sync](dart-corp-sync.md) |
| 기업 검색 API | [Company search](company-search.md) |
| 보고서 지표 적재·조회 | [Metric import](report-metric-import.md), [Metric query](report-metric-query.md) |
| ERD와 마이그레이션 | [ERD](../ERD.md), [`db/migration`](../src/main/resources/db/migration) |
| CI/CD | [buildspec.yml](../buildspec.yml), [appspec.yml](../appspec.yml), [`scripts`](../scripts) |
| 모듈 경계·검증 | [소유권](architecture/module-ownership.md), [ADR](adr/0004-modulith-boundaries.md), [구조 시험](../src/test/java/com/aivle/project/architecture/ApplicationModulesTest.java) |

## 저장소 구조

```text
src/main/java/com/aivle/project
├── identity/         # 계정·권한·JWT·refresh
├── finance/          # 원천 재무·적재·snapshot·기업·지표
├── reporting/        # 맞춤 보고서·Outbox/Inbox·job·확정·복구
├── aiintegration/    # AI HTTP 전송·오류 분류
├── watchlist/        # 관심기업 관계
├── insight/          # 사업보고서 해석·분석 조립
├── news/             # 뉴스·평판
├── community/        # 게시물·댓글·첨부 권한
├── storage/          # 파일 메타·로컬/S3 저장
├── app/              # HTTP/보안 정책·이벤트·화면 조립
└── foundation/       # 순수 공통 타입·오류·해시

src/main/resources/db/migration/  # MySQL Flyway
src/test/                         # 단위·통합 테스트
perf/                             # JMeter와 런타임 지표 수집
scripts/                          # CodeDeploy 훅과 헬스체크
```
