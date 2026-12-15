# SENTINEL | 기업 재무 위험 모니터링

관심 기업의 **위험 등급과 지속 기간**을 한눈에 확인합니다. 기업별 재무 지표·뉴스·AI 분석을 조회하고 분기별 PDF 보고서를 받을 수 있습니다.

**2026.01–03 · 팀 6명 중 백엔드 2명**　|　Java 21 · Spring Boot 3.5 · MySQL 8 · Redis 7

[데모 실행](#데모-실행) · [설계와 검증](#설계와-검증) · [코드 안내](#코드-안내)

## 주요 결과

| 테스트 조건 | 변경 사항 | 결과 |
| --- | --- | --- |
| [관심 기업 100개 조회](perf/dashboard/README.md) | SQL에서 등급 필터링 후 DTO로 바로 조회 | API p95 **1,101 → 542ms** |
| [100명이 같은 PDF 요청](docs/adr/0006-report-coalescing.md) | Redis로 같은 기업·분기의 PDF 요청을 한 작업으로 묶음 | 다운로드 성공 **1 → 100명** |
| [AI 서버가 계속 503 반환](perf/resilience/README.md) | 반복 실패 시 추가 호출 차단 | 외부 호출 **300 → 30회** |
| [재무 데이터 6만 개 적재 후 강제 종료](docs/engineering-review.md) | 미완료 청크부터 재개, 검증 후 공개 | 149,976개 대조 · **불일치 0건** |

각 테스트는 로컬에서 따로 진행했습니다. 대시보드는 합성 데이터 16만 행으로 기존 쿼리를 재현했고, AI는 모의 서버를 사용했습니다.

## 서비스 구조

```mermaid
flowchart TD
    A["OpenDART 기업 목록"] --> B["Spring Batch"]
    C["재무 파일"] --> D["스테이징 · 검증"]
    B --> E[("MySQL")]
    D -->|검증된 버전 공개| E
    E --> F["기업 상세 · 대시보드"]
    G["뉴스 · AI 분석"] --> F
    F -->|PDF 요청| H["보고서 API"]
    H -->|일반| I["Redis 작업 공유 + @Async"]
    H -->|맞춤| J["MySQL 작업 큐"]
    I --> K["AI 생성 · PDF 저장"]
    J --> K
```

## 설계와 검증

### 1. 대시보드 조회 최적화

- **조회 범위** · 과거 안전 등급은 SQL에서 제외합니다. ‘모두 안전’과 ‘데이터 없음’을 구분하려고 직전 분기는 모든 등급을 조회합니다.
- **선택 근거** · 사전 집계와 Redis 캐시가 더 빨랐지만, 데이터 변경 때마다 집계를 갱신하거나 캐시를 비워야 해 SQL 필터와 DTO를 택했습니다.
- **검증** · 10명이 각각 100개 기업을 조회한 결과, 6개 방식의 응답 4,043건이 모두 일치했습니다. p95 중앙값은 기존 대비 50.8% 줄었습니다.

[실행 계획](perf/dashboard/results/plans.txt) · [복합 인덱스 등 6개 방식 비교](perf/dashboard/results/summary.csv) · [k6 지속 부하 결과](perf/resilience/sustained/steps.csv)

### 2. AI 보고서 중복 요청 처리

저장된 PDF는 바로 제공합니다. 생성이 필요하면 `202 Accepted`와 요청 ID를 먼저 반환합니다.

| 보고서 | 처리 방식 | 서버 재시작 후 |
| --- | --- | --- |
| 일반 | Redis Lua로 같은 기업·분기의 요청 ID 공유 | 진행 키 만료(120초) 후 재요청 |
| 맞춤 | 요청과 작업을 MySQL에 함께 저장하고 본인만 다운로드 허용 | 대기 작업은 유지, 처리 중인 작업은 처리 권한 만료 후 재시도 |

- **동시 실행** · 전용 스레드 풀(`@Async`)에서 일반 PDF 2건을 생성 중이면 신규 작업만 503으로 거절합니다. 같은 PDF 요청은 기존 작업에 연결합니다.
- **80초 지연 테스트** · AI 호출은 전후 모두 1회였습니다. 개선 후 100건 모두 접수됐고 응답 p95는 311ms였습니다.

[비동기 처리 방식 비교](docs/adr/0005-demo-reports.md) · [요청 병합 설계](docs/adr/0006-report-coalescing.md) · [다운로드 검증](docs/adr/0006-report-burst.csv)

### 3. 외부 AI 장애 격리

- **기업 예측** · 동시 5건, 총 5초로 제한합니다. 일시 오류에만 지수 백오프와 지터를 적용해 최대 3회 시도합니다.
- **PDF 생성** · 중복 생성을 막기 위해 자동 재시도를 끕니다.
- **지속 장애** · 첫 10건이 모두 실패하자 Circuit Breaker가 이후 90건의 호출을 차단했습니다.
- **DB 연결** · 트랜잭션을 예측값 저장 구간으로 좁혔습니다. AI 지연 중 평균 사용 연결은 **6.40 → 0.73개**, 대시보드 p95는 **658 → 215ms**로 줄었습니다.

[혼합 부하 조건](perf/resilience/README.md) · 대시보드 10 RPS + AI 동시 10건 · p95 [변경 전 1회](perf/resilience/before/steps.csv) / [변경 후 3회 중앙값](perf/resilience/after/steps.csv)

### 4. 재무 데이터 적재와 장애 복구

1. **중복 방지** · 입력 파일과 처리 정책의 해시가 같으면 기존 스냅샷을 재사용합니다.
2. **재개** · 스테이징 데이터와 체크포인트를 함께 커밋합니다. 재시작하면 완료한 청크는 건너뜁니다.
3. **공개** · 원본과 DB 값을 대조한 뒤 조회 버전을 전환합니다. 검증에 실패하면 기존 버전을 유지합니다.

복구 후 누락·추가·값 차이·중복 **각 0건**. 결측값과 숫자 0도 구분해 대조했습니다.

[강제 종료 후 재개](src/test/java/com/aivle/project/dataimport/ImportResumeIntegrationTest.java) · [버전 전환 테스트](src/test/java/com/aivle/project/dataimport/SnapshotVisibilityIntegrationTest.java) · [OpenDART 기업 목록 동기화](docs/dart-corp-sync.md)

## 운영과 데이터 보호

| 항목 | 적용 방식 |
| --- | --- |
| 동시성 | [관심 기업 중복 등록](src/main/resources/db/migration/V11__create_company_watchlists.sql)은 DB 유일 제약으로 방지. [로그인 실패 횟수와 TTL](src/main/java/com/aivle/project/identity/internal/auth/service/LoginAttemptService.java)은 Redis Lua로 함께 갱신 |
| [PDF 저장 데드락](perf/resilience/deadlock.txt) | 저장 구간만 `READ COMMITTED`로 변경. 부모 행 잠금과 버전 유일 제약 유지. [접수 31건 모두 완료](perf/resilience/reports.csv) |
| 인증 | JWT · [Refresh Token 해시 저장](docs/security-hardening-issue-109.md) · [쿠키 요청 CSRF 검증](docs/security-hardening-issue-107.md) · [Redis 세션 만료](src/main/resources/redis/register-session.lua) |
| [Spring Modulith](docs/architecture/module-ownership.md) | 11개 모듈의 공개 API와 테이블 접근 검사. 관심 기업 20개를 한 번에 조회해 재무 모듈 호출 **41 → 1회** |
| AWS 배포 | [CodeBuild](buildspec.yml) → ECR → [CodeDeploy](appspec.yml) → EC2 → [헬스 체크](scripts/health-check.sh). 운영 PDF는 S3에 저장 |

<details>
<summary>맞춤 보고서 복구 실험 · Kafka와 Debezium</summary>

- 요청과 Outbox를 함께 저장하고 Debezium으로 Kafka에 전달합니다. 중복 메시지는 Inbox에서 걸러냅니다.
- CDC 중단·브로커 중단·응답 유실에서 **900건 복구**. 별도 백업 복원 테스트 3회에서 **303건 완료**.
- 응답이 유실되면 외부 AI가 다시 호출될 수 있습니다.

[복구 절차](docs/runtime/messaging-recovery.md) · [장애 조건](perf/fixtures/fault-matrix.json) · [실험별 한계](docs/benchmark-history.md)

</details>

## 데모 실행

Linux 또는 WSL Ubuntu · Java 21 · Python 3 · OpenSSL · Docker Compose v2

저장소 루트에서 Spring Boot 앱과 MySQL·Redis·모의 AI를 실행합니다. Kafka는 필요 없습니다.

```bash
python3 scripts/reliability/local_runtime.py demo
curl -fsS http://127.0.0.1:18080/actuator/health/workerReady
```

빈 DB에서도 [보고서 통합 테스트](docs/adr/0005-demo-reports.md#재현)를 실행할 수 있습니다.

```bash
# 앱만 종료
python3 scripts/reliability/local_runtime.py stop-app
```

[로컬 환경 설정](docs/runtime/local-environment.md) · [장애 시험과 복원](docs/runbooks/portfolio-local.md) · [테스트 및 기존 Compose 실행](docs/benchmark-history.md#실행과-검증)

## 코드 안내

- [백엔드 모듈](src/main/java/com/aivle/project) · [프런트엔드](frontend) · [ERD](ERD.md) · [Flyway 마이그레이션](src/main/resources/db/migration)
- [설계 결정 기록](docs/adr) · [기술 검토](docs/engineering-review.md) · [과거 비교 실험](docs/benchmark-history.md) · [테스트 코드](src/test) · [장애 대응 회귀 결과](perf/resilience/tests.csv)

실제 AI 품질·가용성, 다중 브로커 장애 조치, 운영 환경의 최대 처리량은 검증하지 않았습니다.
