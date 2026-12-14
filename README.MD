# SENTINEL

기업 재무·뉴스 데이터를 수집하고, 위험도와 AI 분석 결과를 조회 API로 제공하는 백엔드 플랫폼입니다.

기능 수보다 **데이터 수집 → 처리 → 저장 → 서빙 → 운영** 흐름에서 발생한 응답 지연, 장시간 외부 처리, 동시성, 정합성 문제를 해결하는 데 집중했습니다.

- 개발 기간: 2026.01 - 2026.03
- 로컬 복원·신뢰성·모듈 경계 보강: 2026.11
- 팀 구성: 6명(백엔드 2명)
- 백엔드: Java 21, Spring Boot 3.5, MySQL 8, Redis 7, Kafka, QueryDSL
- 기존 배포 구성: Docker, AWS ECR, CodeBuild, CodeDeploy, EC2

## 빠른 시작 · Kafka 없는 데모

Linux 또는 WSL Ubuntu에서 Java 21, Python 3, OpenSSL, Docker Compose v2가 필요합니다.

```bash
python3 scripts/reliability/local_runtime.py demo
curl -fsS http://127.0.0.1:18080/actuator/health/workerReady
# 종료할 때
python3 scripts/reliability/local_runtime.py stop-app
```

`demo`는 MySQL·Redis·모의 AI와 Spring 앱을 기동합니다. 기존 브로커는 건드리지 않습니다. 빈 DB에는 기업 데이터가 없습니다. 별도 데이터 없이 [일반·맞춤 보고서 시험](docs/adr/0005-demo-reports.md#재현)을 실행할 수 있습니다. `stop-app`은 앱만 종료합니다.

## 2026년 12월 신뢰성 개선

일반 기업 보고서의 잠금 해제와 Kafka 전송 실패 처리, 기간 입력과 PDF 선택을 보강했습니다. 인사이트 강제 갱신 시험에서 뉴스만 실패하면 보고서를 반환하고, 두 소스가 모두 실패해 조회할 자료가 없으면 503을 반환합니다. 두 시나리오에서 모의 수집 호출은 7회에서 4회로 줄었습니다.

[문제 재현, 설계 대안, 검증 결과와 남은 위험](docs/engineering-review.md)에서 일반 보고서와 맞춤 보고서의 보장 범위를 비교할 수 있습니다. 기존 웹 인증 회귀 4건을 다시 활성화했고 중단된 경로의 성공 시험 10건 및 원격 AI 시험 1건은 비활성 상태입니다.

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

경계와 추출 제약은 [모듈·테이블 소유권](docs/architecture/module-ownership.md)과 [Modulith 설계 결정](docs/adr/0004-modulith-boundaries.md), 검증 코드는 [모듈 구조 시험](src/test/java/com/aivle/project/architecture/ApplicationModulesTest.java)과 [실제 SQL 소유권 시험](src/test/java/com/aivle/project/architecture/ModuleSqlOwnershipIntegrationTest.java)에서 확인할 수 있습니다.

## 핵심 엔지니어링 결과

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

실행과 복원 경계는 [로컬 운영 절차](docs/runbooks/portfolio-local.md), 설계 선택은 [Kafka 선택 근거](docs/adr/0002-kafka-selection.md)와 [Redis 적용 범위](docs/adr/0003-redis-scope.md)에 정리했습니다. 수치 원자료·상세 결과·포트폴리오 참고 문서는 로컬에 보존하고 Git에서 제외합니다. 외부 AI 서버·메일·OAuth·외부 데이터 공급자의 실제 서비스 연결은 이 로컬 시험으로 보장하지 않습니다.

M07 당시 보강 후 최종 회귀는 Java607개·Python104개 통과, 실행 실패0개입니다. Java의 기존 비활성15개는 별도로 남아 있어 strict gate는 `INCOMPLETE`입니다. 위 장애3반복은 당시 기동 도구의 원자료이며, 이후 준비 파일 원자 공개와 복원 도구의 안전 검사를 보강한 현재 코드의 전체 회귀는 별도 실행으로 기록했습니다.

첫 장애 반복은 기존 91개 성공과 ACK 관측 시험의 별도 재실행 1개를 연결한 근거입니다. 최초 관측 실패 1회도 보존하며, 한 번에 전체 통과한 실행으로 표현하지 않습니다. CDC를 선택했으므로 polling 발행 경계는 N/A입니다. 고정 조건과 실제 시험은 [장애 조건](perf/fixtures/fault-matrix.json), [복구 통합 시험](src/test/java/com/aivle/project/reliability/ReportDeliveryRecoveryTest.java), [적재 중단·재개 시험](src/test/java/com/aivle/project/dataimport/ImportResumeIntegrationTest.java)에서 확인할 수 있습니다.

초기 팀 기록의 대시보드 P95 약 500→50ms와 AI 생성 약 80초는 위의 로컬 실험과 구분합니다. 당시 원시 측정 자료·EXPLAIN을 보존하지 않아 재검증한 수치로 사용하지 않습니다. 80초 작업의 개선은 생성 시간 단축보다 요청 스레드 점유를 분리한 결과입니다.

## 아키텍처

```mermaid
flowchart LR
    subgraph Ingestion[수집]
        DART[OpenDART]
        NEWS[News]
        SCHEDULER[Scheduler]
        BATCH[Spring Batch]
        DART --> SCHEDULER --> BATCH
        NEWS --> CLIENTS[External Client]
    end

    subgraph Storage[저장]
        MYSQL[(MySQL)]
        S3[(S3 / File Storage)]
        REDIS[(Redis)]
    end

    subgraph Async[맞춤 보고서 · CDC 실험 경로]
        API[REST API]
        KAFKA[Kafka]
        OUTBOX[MySQL 요청·Outbox]
        CDC[Debezium CDC]
        INBOX[Inbox·DB job commit 후 ACK]
        WORKER[DB scan·lease worker]
        AI[AI 포트 / 로컬 모의 서버]
        RESULT[현재 lease만 결과 확정]
        API --> OUTBOX --> CDC --> KAFKA --> INBOX --> WORKER --> AI --> RESULT
    end

    subgraph Serving[서빙]
        CLIENT[Client]
        QUERY[QueryDSL API]
        CLIENT --> QUERY
    end

    BATCH --> MYSQL
    CLIENTS --> MYSQL
    OUTBOX -.-> MYSQL
    INBOX -.-> MYSQL
    RESULT --> MYSQL
    RESULT --> S3
    API --> REDIS
    QUERY --> MYSQL
    QUERY --> REDIS
```

맞춤 보고서의 로컬 검증은 로컬 파일 저장소를 사용했습니다. 기존 Redis 기반 보고서 상태 경로와 새 MySQL 기반 맞춤 요청 경로는 아래에서 구분합니다.

| 단계 | 구현 | 역할 |
| --- | --- | --- |
| 수집 | Scheduler, Spring Batch, External Client | OpenDART 기업 데이터는 청크 처리하고 뉴스는 외부 연동 서비스로 수집 |
| 저장 | MySQL, S3/File Storage | 정형 데이터, 보고서 버전, PDF의 책임 분리 |
| 처리 | Kafka, Consumer, Spring Event | 데모는 전용 @Async와 DB 작업자, CDC 실험은 Kafka 사용 |
| 분석 | 위험도·지표 평균 사전 집계 | 조회 시 반복 계산하지 않도록 읽기 모델 생성 |
| 서빙 | REST, QueryDSL, Redis | 필요한 컬럼만 조회하고 요청 상태·토큰·제한 상태 관리 |
| 운영 | Docker, CI/CD, Actuator | 빌드·배포·애플리케이션 상태 확인 자동화 |

## 1. 약 80초 외부 작업을 요청 생명주기에서 분리

**80초 지연을 재현한 MockMvc 단건 시험에서 13.8ms에 접수를 반환하고 80.05초에 완료를 확인했습니다.**

일반 PDF를 동기로 요청했을 때 생성까지 약 80초가 걸렸습니다. 처음에는 Kafka로 요청을 분리했습니다. 이후 트래픽이 적고 독립 소비자와 이벤트 재생 요구가 없는 데모에서 운영할 서비스를 줄였습니다. [네 가지 대안과 측정 근거](docs/adr/0005-demo-reports.md)를 정리했습니다.

```text
일반   API → Redis 상태 기록 → 전용 @Async 제출 → 202 + requestId
                               └→ 모의 AI → 저장 → Redis 완료
맞춤   API → MySQL 요청·작업 동시 커밋 → 202 + requestId
                   └→ DB 작업자 → 모의 AI → PDF·DB 확정
```

- 일반 보고서는 동시 실행 2건, 대기 0건입니다. 가득 차면 503을 반환합니다. JVM 종료 시 자동 복구되지 않아 화면에서 재요청할 수 있도록 했습니다.
- 기업·분기별 잠금을 얻은 뒤 기존 PDF를 확인합니다. Redis 상태는 24시간 유지하며 Lua로 완료 상태의 역행을 막습니다.
- 맞춤 보고서는 멱등키, 작업 임대와 재시도, 소유자 확인을 유지합니다. 데모에서 Outbox와 Kafka 전달을 생략합니다.
- 기존 `start-app`과 CDC 장애 실험 절차는 유지합니다. 아래 11월 Kafka 실험 결과는 데모 실측과 별개입니다.

구현 근거: [CompanyAiController](src/main/java/com/aivle/project/app/internal/company/controller/CompanyAiController.java), [AiJobDispatchService](src/main/java/com/aivle/project/aiintegration/internal/job/AiJobDispatchService.java), [AiJobKafkaConsumer](src/main/java/com/aivle/project/app/internal/messaging/AiJobKafkaConsumer.java), [AiReportRequestStatusService](src/main/java/com/aivle/project/finance/internal/company/service/AiReportRequestStatusService.java)

기존 CDC 실험의 맞춤 보고서 경로는 추가 지시문·재무 snapshot을 요청 시 고정하고, 접수와 생성의 중단·재개를 분리합니다.

```text
API → MySQL 요청·Outbox commit → Debezium CDC → Kafka 요청 topic
    → Inbox·job commit → ACK → lease worker → 모의 AI → PDF·DB 확정
```

요청·슬롯·Outbox, 수신·job·상태, 결과·슬롯 반환의 각 원자성 경계를 분리했습니다. 재전달은 Inbox로 중복 등록을 막고, 잘못된 메시지는 격리 원문·DLT Outbox에 함께 기록합니다. 최종 실패의 관리 재개는 별도 generation과 감사 명령을 사용합니다. Kafka는 개별 보고서의 접수·실행 분리와 재전달, 상태 이벤트의 후속 소비 확장에 사용하며 단일 브로커의 중단·재개를 검증하는 범위입니다. 실행 절차와 한계는 [CDC 전달·복구](docs/runtime/messaging-recovery.md)에 정리했습니다.

## 2. 계산을 읽기 경로 밖으로 이동

대시보드 요청마다 전체 기업의 지표 평균과 위험도를 다시 계산하지 않고, 배치 단계에서 결과를 별도 테이블에 저장한 뒤 조회 API는 저장된 결과를 읽도록 변경했습니다.

- `metric_averages`: 분기·지표별 평균과 기업 수를 사전 집계
- `risk_score_summaries`: 기업·분기·보고서 버전별 위험 점수와 등급을 저장
- `(company_id, quarter_id)`: 워치리스트 대시보드의 필수 조회 조건에 맞춘 인덱스
- QueryDSL Projection: 엔티티 그래프 전체가 아니라 응답에 필요한 필드만 조회

당시 팀 기록은 대시보드 API P95 약500ms→50ms입니다. 원시 측정 자료를 보존하지 않아 현재 재검증한 수치로 인용하지 않으며, 인덱스 단독 효과로도 표현하지 않습니다. 원시 CSV가 남은 후속 로컬 비교는 위 M02 결과를 사용합니다.

구현 근거: [RiskScoreBatchService](src/main/java/com/aivle/project/finance/internal/risk/service/RiskScoreBatchService.java), [MetricAverageBatchService](src/main/java/com/aivle/project/finance/internal/metricaverage/service/MetricAverageBatchService.java), [CompanyWatchlistRepositoryImpl](src/main/java/com/aivle/project/watchlist/internal/repository/CompanyWatchlistRepositoryImpl.java), [V9 risk summary](src/main/resources/db/migration/V9__create_risk_score_summaries.sql), [V19 performance indexes](src/main/resources/db/migration/V19__add_performance_indexes.sql)

## 3. 동시성 문제에 하나의 Lock을 적용하지 않음

| 경쟁 구간 | 적용 수단 | 선택 이유 |
| --- | --- | --- |
| 존재하지 않는 워치리스트 행의 동시 INSERT | `UNIQUE(user_id, company_id)` | 존재하지 않는 행은 JPA 비관적 락의 대상이 될 수 없어 최종 정합성을 DB에 위임 |
| `max(versionNo) + 1` 보고서 버전 발급 | `PESSIMISTIC_WRITE` | 값을 읽는 시점부터 다음 버전 저장까지 부모 보고서 행 보호 |
| 로그인 실패 횟수 증가와 TTL 설정 | Redis Lua | `INCR`와 최초 `PEXPIRE` 사이의 실패 구간 제거 |

Redis Distributed Lock을 모든 문제에 일괄 적용하지 않고, 각 저장소가 제공하는 가장 작은 원자성 단위를 사용했습니다.

구현 근거: [V11 watchlist constraint](src/main/resources/db/migration/V11__create_company_watchlists.sql), [CompanyReportVersionIssueService](src/main/java/com/aivle/project/finance/internal/report/service/CompanyReportVersionIssueService.java), [LoginAttemptService](src/main/java/com/aivle/project/identity/internal/auth/service/LoginAttemptService.java)

## 4. 운영과 보안의 실패 경계

- 외부 AI 호출 7개 지점에 Retry·Circuit Breaker·Bulkhead를 적용하고 실패 원인을 `AI_TIMEOUT`, `AI_CIRCUIT_OPEN`, `AI_UNAVAILABLE`로 구분합니다.
- CodeBuild가 테스트와 이미지를 생성하고 ECR에 푸시하면, CodeDeploy가 EC2의 애플리케이션·Redis·Kafka 구성을 갱신합니다.
- 프로세스 실행 여부가 아니라 `/actuator/health` 응답 성공을 배포 완료 조건으로 사용합니다.
- Refresh Token과 이메일 인증 토큰은 평문 저장에서 HMAC-SHA256 + pepper 방식으로 전환했습니다.
- 쿠키 기반 refresh/logout 계열 API에는 double-submit CSRF 검증을 적용했습니다.

관련 문서: [토큰·CSRF 보안 강화](docs/security-hardening-issue-107.md), [HMAC pepper 전환](docs/security-hardening-issue-109.md), [배포 헬스체크](scripts/health-check.sh)

## 구현 상태와 다음 단계

README에서 구현한 내용과 확장 설계를 섞지 않습니다.

| 현재 구현 | 다음 단계 |
| --- | --- |
| 데모의 전용 실행기·DB 직접 등록, 기존 실험의 CDC·DB commit 뒤 ACK·격리/DLT | 다중 브로커 가용성, CDC 실패의 자동 감시·재개 |
| 맞춤 요청 Outbox/Inbox·멱등 job·lease/재시도·본인 PDF·관리 재개·DB/파일 대조·실제 로그인/화면 연결 | 원격 AI 연동·품질·중복 과금 방지 검증 |
| 운영 runbook·정지 checkpoint/별도 환경 복원·적용 15개 장애 조건 3회·원본 보존 감사 | 온라인 백업·다른 호스트 복원·운영 감시 체계 |
| 새 맞춤 요청의 DB 기준 상태 캐시·버전 Lua·별도 소비 그룹/Redis 장애 복구 및 전후12회 비교 | 기본 cache-off 유지: 작은 지연 이득 대비 반복 편차·추가 SQL·운영 비용 확인 |
| 기존 보고서 경로의 Redis 요청 상태·Lua 전이 | 기존 경로의 장시간 `PROCESSING` 고착 복구 배치 |
| Docker Compose 기반 애플리케이션·Redis·Kafka 구성 | Kafka 다중 브로커, Redis Replica/Sentinel |
| 11개 모듈·공개 API/ID 참조·독립 기동·SQL 소유권 검증 | 모듈 간 FK 16개와 로컬 트랜잭션을 고려한 서비스·DB 추출 |
| 모듈 전환 후 조회·보고서 전후 16회 비교와 적체 가드 | 고부하의 worker·DB·상태 조회 비용을 분리한 추가 측정 |
| CodeBuild → ECR → CodeDeploy → EC2, Health Gate | 부하·Scale-out 측정, Multi-AZ, Auto Scaling |

맞춤 보고서 보강은 WSL2 Ubuntu의 전용 MySQL·Kafka/Connect와 모의 AI HTTP 서버에서 검증합니다. 관리 앱 launcher가 CDC 수신과 worker를 켜면 HTTP 접수부터 본인 PDF 조회까지 연결됩니다. DB 장애 뒤 CDC task가 FAILED로 남는 경우에는 위치·이력을 유지하는 명시 복구 명령을 사용합니다. 실제 모델 품질이나 운영 배포 성과를 의미하지 않습니다. [맞춤 보고서 실행 문서](docs/runtime/custom-reports.md)와 [CDC 전달·복구](docs/runtime/messaging-recovery.md)를 참고하세요.

`frontend/`의 기업 상세 화면에서 추가 내용 입력·응답 유실 후 같은 키 재전송·새로고침 후 추적·본인 PDF 다운로드를 연결했습니다. 새 상태 캐시는 MySQL 소유권/현재 버전을 확인하며 실패 시 DB로 조회합니다. 기존 Redis 기반 보고서 상태 경로와 구분하며, 성능 이득을 전제로 하지 않습니다. [화면·캐시 실행과 측정 조건](docs/runtime/browser-and-measurement.md)을 참고하세요.

## 도메인 경계와 추후 서비스 분리

단일 Spring Boot 애플리케이션을 Spring Modulith **11개 모듈**로 구분했습니다. 계정/인증, 원천 재무·적재, 맞춤 보고서, AI 전송, 조회 조립의 책임을 나누고 공개 API와 DTO·읽기 스냅샷로 연결합니다. 다른 모듈의 Entity/Repository와 내부 타입 참조는 구조 시험으로 차단합니다.

모듈별 `STANDALONE` 기동, 공개 계약 검사, SQL 소유권 검사와 대표 MySQL 제한 계정 시험을 함께 둡니다. 관심기업 기본정보는 기업별 finance 호출을 배치 API로 바꾸고, 1개/20개 기업의 SQL 수와 기존 단일 조회의 JSON 동등성을 확인합니다. 관리 재개·격리 재전달 CLI도 전체 웹 앱과 별도로 실행해 연결을 검증합니다.

현재는 동일 JVM·동일 DB입니다. 요청/슬롯/Outbox 및 파일 메타/완료의 로컬 트랜잭션과 모듈 간 FK 16개를 유지합니다. 독립 DB/서버 추출 전에는 source 보존, 계정 상태 전파, 파일 확정/보상과 키 배포 정책을 별도로 검증해야 합니다. [모듈·테이블 소유권](docs/architecture/module-ownership.md), [선택과 추출 제약](docs/adr/0004-modulith-boundaries.md)에 정리했습니다.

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

## 기술 선택

| 영역 | 기술 | 사용 목적 |
| --- | --- | --- |
| Backend | Java 21, Spring Boot 3.5, Spring Security | API, 인증·인가, 트랜잭션 경계 |
| Architecture | Spring Modulith 1.4 | 모듈 의존성·공개 계약·독립 기동 검증. 영속 이벤트 전달은 기존 CDC 유지 |
| Data | MySQL 8, JPA, QueryDSL, Flyway | 정합성, 동적 조회, 스키마 버전 관리 |
| Batch | Spring Batch, Scheduler | 기업 데이터 수집과 사전 집계 |
| Messaging | Kafka, Debezium CDC, Outbox/Inbox, Spring Event | 커밋된 요청의 전달·중복 수신 방어·실행 원장 분리 |
| Cache/State | Redis 7, Lua | 요청 상태, 인증 토큰, 횟수 제한의 원자적 갱신 |
| Resilience | Resilience4j | Retry, Circuit Breaker, Bulkhead |
| Infra | Docker, AWS ECR, CodeBuild, CodeDeploy, EC2 | 이미지 기반 빌드·배포와 헬스 검증 |
| Test/Measure | JUnit 5, Mockito, MockWebServer, Playwright, Docker Compose, Python, p6spy | 단위·실제 인프라 회귀, HTTP·SQL·부하 계측. JMeter JMX는 미실행 템플릿 |

## 실행과 검증

### 사전 준비

- Java 21
- WSL2 Ubuntu와 Docker Engine — 로컬 검증 기준 환경
- `.env.example`을 복사한 `.env`
- `secrets/jwt/private.pem`, `secrets/jwt/public.pem` RSA 키 쌍
- `.env`의 `APP_TOKEN_HASH_PEPPER_B64`와 필요한 외부 연동 값

민감 정보와 키 파일은 저장소에 커밋하지 않습니다.

### 테스트

애플리케이션·Gradle·Docker 기반 검증은 Ubuntu 안에서 실행했습니다. 전용 서비스·비밀 파일·격리 namespace 준비는 [로컬 실행 환경](docs/runtime/local-environment.md), 정지·복원·장애 시험은 [운영 절차](docs/runbooks/portfolio-local.md)를 따릅니다. 원본과 시험 환경은 고정 포트를 공유하므로 순차 운영합니다.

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
| Virtual Thread 전후 부하 측정 절차 | [Phase 1 JMeter benchmark](docs/perf-phase1-virtual-thread-benchmark.md) |
| OpenDART 기업 코드 동기화 | [DART corp sync](docs/dart-corp-sync.md) |
| 기업 검색 API | [Company search](docs/company-search.md) |
| 보고서 지표 적재·조회 | [Metric import](docs/report-metric-import.md), [Metric query](docs/report-metric-query.md) |
| ERD와 마이그레이션 | [ERD](ERD.md), [`db/migration`](src/main/resources/db/migration) |
| CI/CD | [buildspec.yml](buildspec.yml), [appspec.yml](appspec.yml), [`scripts`](scripts) |
| 모듈 경계·검증 | [소유권](docs/architecture/module-ownership.md), [ADR](docs/adr/0004-modulith-boundaries.md), [구조 시험](src/test/java/com/aivle/project/architecture/ApplicationModulesTest.java) |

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
