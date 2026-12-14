# SENTINEL 백엔드 검토와 개선 기록

2026-12-14 · 검토 기준 `f69307a` · Java 21 / Spring Boot 3.5.9

이 기록과 결과 파일은 데모 전환 전 검토 시점의 근거다. 이후 [데모 보고서 설계와 측정](adr/0005-demo-reports.md)에서 일반·맞춤 경로를 단순화했다.

**대표 사례로는 맞춤 보고서의 장애 복구를 추천한다.** 접수에 성공한 작업을 잃지 않는 조건과 중복 실행을 막을 수 있는 범위를 각각 설명할 수 있다. 두 번째 사례로는 실제 Redis에서 재현한 일반 보고서의 잠금 경합을 추천한다. 구현이 짧고 수정 전후를 직접 보여주기 쉽다.

## 검토 범위와 판단

기준 커밋의 운영 Java 576개, 테스트 Java 197개, 프런트엔드 TS·TSX 82개, MySQL 마이그레이션 33개를 목록화했다. 파일 수는 검토 대상 규모다. 모듈 간 의존성은 자동 검사하고, 데이터 유실·잘못된 결과·무한 대기·외부 장애가 사용자에게 드러나는 경로를 우선 추적했다. 모든 파일을 한 줄씩 감사한 범위는 아니다.

| 영역 | 확인한 동작 | 판단 |
|---|---|---|
| app · aiintegration | 기업 보고서 요청, Kafka 발행, 비활성 시 로컬 실행 | 비동기 전송 결과 관찰과 실패 상태 기록을 추가했다. |
| finance · storage | 두 PDF 조회 방식, 파일 용도, 분기 변환, Redis 상태 | 파일 선택 규칙을 통일했다. 일반 보고서의 2분 잠금은 긴 작업의 중복 저장까지 차단하지 못한다. |
| reporting | 요청 원장, Outbox, Inbox, 작업 할당과 완료, 파일 보존 | 맞춤 보고서의 MySQL 원장과 파일 저장 시점이 다르다. DB 롤백 뒤 남은 파일은 별도 정리가 필요하다. |
| insight · news | 외부 뉴스·공시 장애 시 성공한 자료를 조회하는 과정 | 실제 트랜잭션 경계를 통과하는 회귀 시험을 추가했다. |
| identity · foundation | 갱신 토큰 교체, 공통 오류 응답, HTTP 상태 매핑 | DB 갱신 행 수로 토큰 재사용을 판별한다. Redis와 DB의 부분 장애는 별도 검증 대상이다. |
| community · watchlist | 게시글과 조회 수 저장, 관심기업 배치 조립과 기간 조회 | 분기 범위와 단일 분기 입력의 변환 규칙을 맞췄다. 게시글 처리에는 변경을 가하지 않았다. |
| 프런트엔드 · 배포 | 일반·맞춤 보고서 추적, 저장 실패 복구, 배포 런타임 선택 | 일반 보고서 실패 처리를 수정했다. 배포 도우미 시험만으로 EC2 배포 성공을 판정할 수 없다. |

## 이번에 수정한 문제

### 1. 오래 걸린 일반 보고서가 다음 작업의 잠금을 지웠다

**재현** — A가 `SET NX`로 기업·연도·분기 키를 120초간 선점한다. A의 외부 호출 중 TTL이 지나면 B가 같은 키를 얻을 수 있다. 기존 코드는 A의 `finally`에서 무조건 `DEL`을 호출해 B의 잠금도 없앴다. C가 들어오면 B와 동시에 실행될 수 있다.

**선택** — TTL 연장은 같은 문제가 발생할 시점을 늦춘다. 클라이언트에서 GET으로 소유자를 확인한 뒤 DEL을 보내면 그 사이에 소유자가 바뀔 수 있다. 시도마다 UUID를 부여하고 Redis Lua에서 비교와 삭제를 한 번에 실행했다. 획득 성공이 명확할 때만 진행하며 해제 중 데이터 접근 오류가 나면 TTL로 회수한다. 비동기 로컬 실행의 바깥 트랜잭션도 제거해 AI 응답 대기까지 DB 트랜잭션이 이어지지 않게 했다. 파일 저장과 DB 연결은 별도 서비스가 담당한다.

**결과** — 실제 로컬 Redis에 후속 소유자 값을 기록해 만료 후 재획득 상태를 결정적으로 만들었다. 자기 잠금 해제와 후속 잠금 보존 중 **1/2 → 2/2 통과**. 전에는 후속 값이 사라졌고 수정 후에는 유지됐다. 실제 120초 대기나 다중 서버 부하 실험은 수행하지 않았다.

**면접 후속 질문** — “그럼 PDF도 무조건 한 번만 저장되나요?” A가 만료 후 저장을 계속할 여지는 남는다. 이 경우에는 저장 시점에도 작업 세대나 토큰을 확인해야 한다. 맞춤 보고서의 `ReportCompletionService`가 이 비교를 수행한다.

[일반 보고서 구현](../src/main/java/com/aivle/project/finance/internal/company/service/CompanyAiService.java) · [Redis 재현 시험](../src/test/java/com/aivle/project/company/service/CompanyAiServiceTest.java)

### 2. 보고서가 대기 상태에 남거나 완료 후 실패로 바뀌었다

**원인** — `KafkaTemplate.send`는 전송 결과를 나중에 제공한다. 호출 직후 성공으로 취급하면 이후 실패를 놓친다. 기존 Redis 스크립트는 완료 후 대기 상태로 돌아가는 경우만 차단했고 늦은 실패가 완료 파일 정보를 지울 수 있었다. 프런트는 메시지에 ‘완료’가 들어가면 성공으로 간주해 ‘완료되지 않았습니다’도 다운로드 조건에 맞았다.

**대안과 결정** — 전송 결과를 요청 스레드에서 기다리면 브로커 지연이 접수 시간에 더해진다. 실패 때마다 로컬 실행을 시작하면 ACK 유실 시 중복 생성할 수 있다. 대신 전송을 시도한 뒤에는 비동기 결과를 관찰하고 Redis에서 아직 PENDING인 요청만 실패로 바꾼다. 전송 전 Kafka가 비활성인 경우는 기존 로컬 경로를 사용한다.

| 상황 | 처리 |
|---|---|
| 전송 실패 통보 시 이미 PROCESSING | 상태 유지 |
| 늦은 PENDING이 PROCESSING 뒤에 도착 | 무시 |
| FAILED 뒤에 유효한 완료 파일이 도착 | COMPLETED 허용 |
| COMPLETED 뒤에 실패 또는 다른 완료가 도착 | 기존 결과 유지 |
| 화면이 FAILED 수신 | 추적 중단, 재시도 버튼 활성화 |

**검증** — Redis에서 완료 후 실패를 기록하자 수정 전에는 FAILED가 반환됐다. 수정 후 COMPLETED와 파일 ID 55가 유지됐다. Chromium에서 기존 PDF 확인 1회, 상태 조회 1회 이후 가상 시계를 30초 더 진행해 추가 조회와 다운로드가 각각 0회임을 확인했다. 전송 실패는 모의 Kafka 생산자로 검사한다. 프로세스 종료나 Redis 장애까지 견디는 접수 보장은 맞춤 보고서 경로에서만 다룬다.

[전송](../src/main/java/com/aivle/project/aiintegration/internal/job/AiJobDispatchService.java) · [상태 전이](../src/main/java/com/aivle/project/finance/internal/company/service/AiReportRequestStatusService.java) · [전송 시험](../src/test/java/com/aivle/project/company/controller/ReportDispatchTest.java) · [화면 시험](../frontend/tests/custom-report.spec.ts)

### 3. 유효하지 않은 기간이 다른 보고서를 가리킬 수 있었다

Java에서 정수를 좁은 타입으로 바꾸면 상위 비트가 사라진다. 분기 257과 -255는 byte로 1이 되며 연도 67562는 short로 2026이 된다. 분기 키를 계산할 때도 2026년 11분기는 2027년 1분기와 같은 20271이다.

컨트롤러만 검사하면 메시지 소비와 직접 서비스 호출이 빠진다. DB 제약은 변환 이후 두 입력을 구별할 수 없다. 네 자리 연도와 1~4분기를 공통 규칙으로 정하고 HTTP 접수와 서비스 내부에서 형 변환 전에 확인한다. 선택 입력의 기존 기본값은 유지한다. 네 자리 연도는 기존 AI 기간 파싱 형식에 맞춘 설계 선택이다.

- MockMvc의 분석·동기 생성·비동기 요청·다운로드 4가지 잘못된 입력에서 HTTP 400을 반환한 비율은 **0/4 → 4/4**다. 수정 전 관찰값에는 모의 서비스의 빈 반환으로 인한 500이 포함됐다.
- 서비스에서 저장소 호출 전 차단한 사례는 **0/5 → 5/5**다. 운영 DB에서 잘못된 파일을 실제 반환한 횟수로 해석할 수 없다.
- 생성 전 파일 재사용과 다운로드가 같은 쿼리를 사용한다. 재무 스냅샷을 제외하고 PDF가 연결된 최신 버전을 찾은 다음 파일 삭제 여부와 용도를 확인한다. 삭제 파일·맞춤 보고서·게시글 첨부 3개를 거부한다. 최신 파일이 부적합하면 이전 버전으로 조용히 내려가지 않는다.

[기간 규칙](../src/main/java/com/aivle/project/finance/api/YearQuarter.java) · [조회 쿼리](../src/main/java/com/aivle/project/finance/internal/report/repository/CompanyReportVersionsRepository.java) · [HTTP 시험](../src/test/java/com/aivle/project/company/controller/CompanyAiControllerTest.java)

### 4. 뉴스 장애가 정상 보고서까지 롤백했다

**증상** — 기업 인사이트를 강제로 갱신할 때 뉴스 수집만 실패해도 HTTP 500이 반환됐다. 뉴스와 공시가 모두 실패해도 같은 500이었다. 기존 Mockito 단위 시험에서는 Spring 트랜잭션 프록시가 개입하지 않아 이 문제가 드러나지 않았다.

**원인** — 기본 전파 방식 REQUIRED에서는 두 수집 서비스가 바깥 트랜잭션에 참여한다. 내부 프록시가 외부 장애 예외를 받고 공유 트랜잭션을 rollback-only로 표시했다. 상위 서비스에서 예외를 잡아도 그 표시는 유지되므로 최종 커밋에서 `UnexpectedRollbackException`이 발생했다. 강제 갱신 직후 누락분 조회에서 같은 외부 요청을 한 번 더 보냈다.

**대안과 결정** — 예외를 롤백 대상에서 일괄 제외하면 불완전한 쓰기가 커밋될 수 있다. 각 수집을 REQUIRES_NEW로 바꾸면 호출자가 가진 DB 연결을 점유한 채 새 연결을 요구할 수 있다. 뉴스와 공시는 독립적으로 보여 줄 수 있으므로 조정 메서드에 NOT_SUPPORTED를 적용하고 각 수집 서비스가 자체 트랜잭션을 끝내게 했다. 강제 갱신한 소스는 같은 요청에서 다시 호출하지 않는다. HTTP 경로에서는 별도 읽기 전용 메서드로 저장된 자료를 조립한다.

| 강제 갱신 시나리오 | 수정 전 상태 / 게이트웨이 호출 | 수정 후 상태 / 게이트웨이 호출 |
|---|---|---|
| 뉴스 실패, 보고서 성공 | 500 / 3회 | 200 / 2회, 보고서 제목 확인 |
| 둘 다 실패, 기존 자료 없음 | 500 / 4회 | 503 / 2회 |
| 두 요청 합계 | 500 응답 2건, 호출 7회 | 500 응답 0건, 호출 4회 |

Spring Boot와 MockMvc, H2, 모의 NewsGateway로 검증했다. 테스트에 외부 트랜잭션을 걸지 않아 실제 서비스 커밋 경계를 통과한다. 7회에서 4회로 줄어든 수치는 위 두 입력에 한정한다. 부분 커밋을 허용하므로 서로 다른 시점의 자료가 한 화면에 표시될 수 있다. 개별 수집 서비스는 여전히 외부 응답 대기 동안 자체 트랜잭션을 유지할 수 있다.

[서비스](../src/main/java/com/aivle/project/insight/internal/company/insight/service/CompanyInsightService.java) · [재현 시험](../src/test/java/com/aivle/project/company/insight/controller/InsightRecoveryTest.java)

## 기존 설계에서 설명할 핵심 사례

아래 수치는 [기준 README](../README.MD)의 과거 실험 기록이다. 이 저장소에는 `perf/results/.gitkeep`만 있고 원시 CSV가 없다. 이번 검토에서 재측정한 값으로 인용할 수 없다. 아래 대안은 현재 코드와 ADR을 바탕으로 정리했으며 팀이 모두 구현해 비교했다는 뜻은 아니다.

### 왜 맞춤 보고서에서 Kafka와 DB 작업 원장을 함께 썼나?

동기 HTTP는 연결을 오래 점유하고, 메모리 큐는 프로세스 종료 시 대기 작업을 잃는다. 단일 소비자와 소량 요청이라면 DB 작업 테이블과 스케줄러가 더 단순하다. 독립 소비자에게 이벤트를 전달하고 재생할 필요가 있을 때는 Kafka의 보존 로그가 유용하다. 운영자는 Connect 상태, binlog 보존, offset과 스키마 이력을 관리해야 한다.

1. `ReportRequestService`는 사용자와 요청 키로 중복을 검사한다. 해시에는 지시문과 지정 분기가 포함되며 기업도 대조한다. 요청, 슬롯, Outbox를 한 트랜잭션으로 기록한다. DB와 Kafka 사이에 직접 이중 쓰기를 하지 않는다.
2. Debezium이 커밋된 변경을 전달한다. `ReportJobInbox`가 이벤트와 요청 내용을 확인하고 Inbox와 작업을 함께 커밋한다. 그 뒤 소비자가 ACK한다. 커밋 직후 프로세스가 죽으면 재전달되지만 이벤트 식별자와 요청당 고유 작업 제약이 중복을 차단한다.
3. 작업자는 `FOR UPDATE SKIP LOCKED`로 다른 작업자가 잠근 행을 건너뛴다. 시도별 파일을 먼저 기록하고 작업 ID, 세대, 토큰, 만료 시각을 확인해 유효한 시도만 결과를 확정한다. 선점용 DB 잠금을 외부 AI 호출 동안 유지할 필요가 없다.

**근거** — 당시 적용 가능한 장애 15종을 3회씩 시험했다. CDC 중단·브로커 중단·응답 유실은 각각 100건씩 세 번, 총 900건 복구했다. 응답 유실 시에는 100건당 외부 호출이 **101회**, 최종 결과는 **100개**였다. Kafka의 트랜잭션으로 외부 HTTP 제공자의 과금까지 한 번으로 제한할 수는 없다. 제공자가 지원하는 멱등 키나 결과 재조회가 추가로 필요하다.

[Kafka 선택 ADR](adr/0002-kafka-selection.md) · [소비자](../src/main/java/com/aivle/project/reporting/internal/messaging/consumer/CustomReportKafkaConsumer.java) · [결과 확정](../src/main/java/com/aivle/project/reporting/internal/company/reportjob/service/ReportCompletionService.java) · [DB 제약](../src/main/resources/db/migration/V33__create_report_jobs_and_artifacts.sql)

### 데이터가 절반만 들어갔을 때 사용자는 무엇을 보나?

한 트랜잭션으로 전체를 적재하면 중단 후 되돌릴 작업량이 커진다. 작은 단위로 커밋하면서 즉시 공개하면 미완성 데이터를 읽을 수 있다. 적재 진행 위치와 조회 가능 여부를 분리했다. 청크 단위로 진행 상태를 남기고, 검증된 스냅샷만 활성 포인터를 바꿔 노출한다. 검증 도중 실패하면 이전 포인터가 유지된다. 이전 버전 저장 공간과 조회 필터가 비용이다.

**근거** — 2,083개 기업 × 18개 지표 × 4개 분기 = 149,976개 위치. 60,000개 적재 후 프로세스를 종료하고 재개했다. 누락·추가·값 차이·중복은 각 0개였다. NULL 8,656개와 숫자 0인 1,383개를 분리했다. 파일에서 DB까지 값이 보존됐다는 증거이며 원천 공시의 회계적 정확성은 별도 문제다.

[활성화 구현](../src/main/java/com/aivle/project/finance/internal/dataimport/service/SnapshotActivationService.java) · [조회 범위](../src/main/java/com/aivle/project/finance/internal/dataimport/repository/SnapshotQueryScope.java)

### 조회를 빠르게 만들려면 왜 캐시부터 켜지 않았나?

- **기업 개요** — 최신 버전 선별에서 상관 MAX 대신 더 최신의 유효 버전이 없는 행을 고르는 NOT EXISTS를 사용했다. 더 최신 행 하나를 발견하면 후보를 제외할 수 있다. 실제 읽는 행 수는 인덱스, 실행 계획, 데이터 분포에 따라 달라진다. 최신 버전 포인터를 별도로 두면 읽기가 단순해지지만 모든 쓰기 경로에서 갱신 정합성을 책임져야 한다.
- **M02 실험** — 동시 10명, 준비 30초, 본 측정 120초, 전후 각 3회. P95 중앙값 200.836 → 144.805ms, TPS 79.793 → 104.490이었다. 이 조건에서 지연 27.90% 감소, 처리량 30.95% 증가다. 이후 모듈 분리 비교의 209.249 → 151.430ms는 편차가 커 개선 판정을 보류했다.
- **맞춤 요청 상태** — 캐시가 맞아도 사용자와 최신 버전은 DB에서 확인해야 한다. M04에서 off/on/on/off를 3회 반복했다. P95 중앙값은 36.122 → 32.393ms였지만 인접한 6쌍 중 3쌍은 악화됐고 SQL은 조회당 1 → 1.0975회였다. 무효화와 장애 대응 비용을 고려해 기본값을 꺼 두었다. 모듈 분리 후에는 계정 확인이 분리되어 기본 2회, 캐시 적중 2회, 미적중 4회로 조건이 달라졌다.

[기업 개요 쿼리](../src/main/java/com/aivle/project/finance/internal/report/repository/CompanyReportMetricValuesRepositoryImpl.java) · [Redis ADR](adr/0003-redis-scope.md)

### 왜 서비스를 11개로 배포하지 않았나?

현재는 단일 JVM과 MySQL의 로컬 트랜잭션을 활용한다. 16개 모듈 간 외래 키와 데이터 보존·권한 계약이 있어 즉시 분리하면 장애 복구와 일관성 비용이 늘어난다. 공개 API와 테이블 소유권부터 검증하고 호출이 잦은 경로를 배치로 바꿨다. 관심기업 20개에서 finance 호출은 **41 → 1회**로 줄었다. 배치 내부 SQL은 기업 1개와 20개에서 각각 2회였다. HTTP 요청 전체가 SQL 2회라는 뜻은 아니다.

**반대 근거도 남긴다.** 모듈 분리 후 초당 5개 보고서 실험은 미완료 관측 200건에서 추가 접수를 중단했다. 이미 접수된 590건을 모두 처리해도 지속적으로 초당 5개를 처리했다는 주장은 성립하지 않는다. 다음 실험에서는 접수부터 작업 선점, AI 대기, DB 확정까지 구간별 시간을 나누고 미완료 건수의 증가율을 함께 기록해야 한다.

[경계 선택 ADR](adr/0004-modulith-boundaries.md) · [소유권](architecture/module-ownership.md)

## 남은 위험과 우선순위

| 우선순위 | 근거와 영향 | 다음 검증 또는 결정 |
|---|---|---|
| 높음 | 일반 보고서의 Redis 상태 조회는 요청 ID만 사용한다. 생성 시 전달하는 기업 ID를 상태에 보존하지 않아 URL의 기업과 요청을 대조하지 않는다. | 기존 상태의 24시간 TTL과 호환성을 고려해 기업 연결 및 조회 정책을 확정하고 기업 불일치 시험을 추가한다. 맞춤 보고서의 사용자 소유권 검사와 구분한다. |
| 높음 | 일반 보고서의 잠금 만료 후 늦은 쓰기, 전송 직후 프로세스 종료, 상태 저장소 장애에 대한 내구성은 제한된다. | 일반 보고서에도 복구 보장이 필요하면 기존 맞춤 요청 원장으로 통합할지 결정한다. 외부 API가 받는 생성 인자는 종목 코드뿐이므로 요청 분기와 PDF 본문의 일치 여부도 별도 확인한다. |
| 중간 | 기존 웹 비활성 14건을 임시로 모두 실행했다. 인증 거절 4건은 통과해 활성화했고, 성공 기대 10건은 모두 404였다. | 파일 4건, 지표 4건, 관리자 업로드 1건, 구 기업 ID 경로 1건이다. 구 계약 재개 또는 폐기 결정을 보류했다. 비활성 이유를 기록하고 기존 성공 단언은 보존했다. 인증 401 통과가 해당 경로의 존재를 증명하지 않는다. |
| 중간 | 예측 저장의 예외 처리, 일반 보고서 파일 저장과 DB 커밋 사이의 장애는 부분 실패 가능성이 있다. | 트랜잭션 경계에서 실패를 주입하고 실제 저장된 행과 파일을 대조한다. 추가 결함으로 확정한 범위는 아니다. |
| 중간 | 외부 AI 실제 연결 시험 1건은 수동 실행 대상이다. | 원격 서비스 품질과 과금 중복 방지는 별도 검증한다. 전체 엄격 검증은 여전히 미완료다. |

## 12월 최종 검증 결과

| 검증 범위 | 통과 | 비활성 | 실패·오류 |
|---|---:|---:|---:|
| Java fastTest | 485 | 11 | 0 |
| Spring Modulith 구조·독립 기동 | 16 | 0 | 0 |
| 일반 보고서 실제 Redis 시험 | 3 | 0 | 0 |
| Python 성능 도구·신뢰성 도구·모의 AI | 114 | 0 | 0 |
| Chromium 화면 계약 | 13 | 0 | 0 |

백엔드 bootJar, 프런트엔드 빌드, 배포 런타임 도우미 시험도 통과했다. [집계와 수정 소스 SHA-256](engineering-review-results.json)은 최종 Gradle XML, Playwright 결과, Python 실행 기록과 인사이트 수정 전후 시험을 요약한다. 실제 Kafka 브로커 장애, MySQL 부하, 원격 AI 품질 및 전체 verifiedCheck는 이번 실행에 포함하지 않았다. 11월의 657건과는 시험 범위가 달라 총계를 직접 비교할 수 없다.

## 검증 재현

프로젝트 루트에서 JDK 21과 Gradle Wrapper를 사용한다. 외부 AI는 호출하지 않는다. Redis 시험은 전용 로컬 포트 16379가 준비된 환경에서만 실행한다. 임의의 테스트 키를 만들고 해당 키만 정리한다.

```bash
export SPRING_KAFKA_LISTENER_AUTO_STARTUP=false SPRING_KAFKA_ADMIN_AUTO_CREATE=false
./gradlew bootJar realInfraTest --tests '*CompanyAiServiceTest' modulithTest fastTest --max-workers=2 --continue
python3 -m unittest discover -s scripts/perf/tests
python3 -m unittest discover -s scripts/reliability/tests
python3 -m unittest discover -s infra/mock-ai/tests
bash scripts/tests/deploy-runtime-test.sh
cd frontend
npm run build
npm run test:e2e -- --grep-invert '실제 JWT'
```

최종 Java 실행은 로컬 Gradle 캐시와 JVM 옵션 `-XX:TieredStopAtLevel=1 -XX:ActiveProcessorCount=2`를 사용했다. 브라우저 시험은 환경에 설치된 Chromium을 사용했다. 실제 계정·CDC·모의 PDF 흐름은 별도 데이터 준비가 필요해 위 범위에서 제외했다. 모듈 시험은 Gradle 기본 `build/classes/java/test` 경로를 사용한다. 이번 작업 중 임시 출력 루트를 `/tmp/sentinel-review-build`로 바꿨을 때 테스트 패키지까지 모듈로 인식해 16건 중 11건이 실패했다. 임시 경로 결과는 모듈 경계 판정에 사용하지 않았다.
