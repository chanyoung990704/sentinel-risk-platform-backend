# 대시보드 리스크 체류 기간 실험

[최종 비교](results/summary.csv) · [회차별 결과](results/rounds.csv) · [요청별 µs](results/samples.csv) · [SQL 결과](results/explain.csv) · [실행 계획](results/plans.txt) · [집계 생성 시간](results/setup.txt)

## 비교 기준

현재 브라우저가 호출하는 `GET /api/dashboard/summary`를 기준으로 한다. 과거 대시보드 500→50ms 기록과 기업 개요 M02 실험은 이 수치와 무관하다. 예전 워치리스트의 risk_score_summaries 인덱스도 현재 API에서 쓰이지 않는다. 현재 기업·분기별 건강도와 위험 등급은 이미 company_key_metrics에 들어 있다. 이 실험에서 미리 계산하는 값은 추가적인 연속 체류 분기 수다.

- ORIGINAL은 d117e37의 전체 등급 이력 조회와 인터페이스 프로젝션을 시험에 재구성한다. 운영 서비스의 체류 기간 계산 로직은 공유한다.
- DTO는 동일한 전체 행을 JPQL 생성자 프로젝션으로 바로 매핑한다.
- FILTER는 DTO에 SQL 필터를 추가한 앱 구현이다. 연속 구간을 거슬러 갈 때 SAFE와 누락 분기는 모두 종료를 뜻한다. 직전 분기에 SAFE만 있었을 때는 비교 기준이 0이므로 해당 분기는 모든 등급을 보존한다. 직전 데이터가 없을 때는 비교값이 없다.
- COVER는 FILTER와 같은 코드를 실행하되 실험 DB의 (company_id,deleted_at,quarter_id,risk_level) 인덱스를 보이게 한다. 다른 경로도 해당 인덱스를 선택할 수 있다. 다른 비교에서는 invisible 상태다. 인덱스 유지 비용은 모든 HTTP 실험에 공통이고 쓰기 성능을 비교하지 않았다.
- SUMMARY는 [윈도 함수](../../src/test/resources/dashboard/aggregate.sql)로 기업별 연속 위험 기간을 미리 저장한다. 위험 분기의 분기 일련번호에서 행 번호를 뺀 값으로 연속 구간을 식별한다. 현재·직전 분기만 조회하고 0을 평균에서 제외한다. 전원 SAFE면 0을 반환한다. 실험 데이터 재구성 시간은 기존 행 삭제 이후 INSERT 시점부터 측정했다. 운영 시에는 원본 수정에 따른 후속 분기 재계산 및 원자적 버전 전환이 필요하다.
- REDIS는 FILTER가 계산한 체류 KPI 카드 하나만 10분간 저장한다. 실험별 UUID, 분기, 순서가 고정된 관심 기업 ID 목록을 키로 사용한다. 사용자마다 다른 목록으로 예열한 후 측정한다. 운영 적용 시 데이터 버전, 접근 범위, 관심 목록 변경, 장애 시 대체 경로를 설계해야 한다.

## 재현 방법

[로컬 시험 환경](../../docs/adr/0005-demo-reports.md#재현)의 Redis와 로컬 전용 설정 파일을 사용한다. 다른 작업자가 없는 상태로 진행한다. 아래 명령은 기존 MySQL 컨테이너와 같은 이미지를 쓰는 일회용 실험 DB를 만든다. PORTFOLIO_SECRET_DIR은 로컬 시험용 mysql-app 파일이 있는 절대 경로다. 13307 포트와 dashboard_lab은 이 실험 전용이다. 운영 데이터와 혼용하지 않는다.

```bash
export PORTFOLIO_DATA_DIR="${PORTFOLIO_DATA_DIR:-$HOME/.local/share/sentinel/portfolio}"
export PORTFOLIO_SECRET_DIR="${PORTFOLIO_SECRET_DIR:-$PORTFOLIO_DATA_DIR/secrets}"
export JAVA_TOOL_OPTIONS='-XX:TieredStopAtLevel=1 -XX:ActiveProcessorCount=2'
docker run --rm -d --name sentinel-dash-lab -p 127.0.0.1:13307:3306 --memory 1g \
  -v "$PORTFOLIO_SECRET_DIR/mysql-app:/run/secrets/mysql-app:ro" \
  -e MYSQL_DATABASE=dashboard_lab -e MYSQL_USER=sentinel_local \
  -e MYSQL_PASSWORD_FILE=/run/secrets/mysql-app -e MYSQL_RANDOM_ROOT_PASSWORD=yes \
  "$(docker inspect sentinel-portfolio-mysql-1 --format '{{.Config.Image}}')" \
  --innodb-buffer-pool-size=256M
# MySQL이 연결을 수락할 때까지 기다린다.
until docker exec sentinel-dash-lab mysqladmin -h127.0.0.1 ping --silent; do sleep 2; done
DASH_BENCH=true DASH_SECONDS=0 ./gradlew --max-workers=2 realInfraTest --tests '*DashboardBenchTest'
python3 perf/dashboard/plans.py
DASH_BENCH=true DASH_SECONDS=4 ./gradlew --max-workers=2 realInfraTest --tests '*DashboardBenchTest'
python3 perf/dashboard/summarize.py build/test-results/realInfraTest/*DashboardBenchTest.xml
docker stop sentinel-dash-lab
```

## 측정 방법과 한계

[시험 코드](../../src/test/java/com/aivle/project/dashboard/service/DashboardBenchTest.java) · [합성 데이터](../../src/test/resources/dashboard/fixture.sql)

- 4,000개 기업 × 40개 분기 중 39개 실적과 1개 예측. 기업별 최신 실적 식별용 재무 지표 1개씩. 고정된 CRC32 규칙으로 위험 등급 생성. 운영 데이터 분포나 실제 사용자 수를 추정하지 않는다.
- SQL은 첫 사용자와 같은 기업 1~100을 포함해 5·20·100·500개 기업을 대상으로 측정한다. 바인딩을 상수로 바꾼 동등 SQL에 MySQL EXPLAIN ANALYZE를 1회 예열 후 7회 실행한다. 최상위 노드의 마지막 행까지 걸린 시간 중앙값이며 계측 오버헤드가 포함된다. rows는 반환 행 수다. 인덱스 스캔 행과 구별한다. COVER일 때만 해당 세션에 invisible 인덱스를 허용한다. 인덱스 가시성을 변경하는 HTTP 시험과 동시에 실행하지 않는다.
- 실제 Spring Boot 포트에 JDK HttpClient로 서로 다른 서명 JWT 사용자 10명이 각자 관심 기업 100개를 조회한다. 응답이 끝나면 다음 요청을 보내는 폐쇄형 부하다. 조회 조건별 10개 응답을 기준값으로 보관하고 매 요청 200 상태 및 JSON data 전체가 같은지 검증한다. 타임스탬프 등 공통 응답 외피는 제외한다.
- 예열 회차를 제외하고 매 조건 시작 전 10회 확인, 4초 동안 반복하고 진행 중인 요청까지 완료한다. 여섯 방식의 시작 순서를 매회 한 칸씩 회전한다. 각 회차 응답 지연은 HTTP 전송 직전부터 본문 수신·JSON 해석·기준 분기 확인까지다. 정렬 후 ceil(p×N)번째 값으로 계산하고 여섯 회차별 백분위수의 중앙값을 사용한다. 처리량은 완료 요청 수를 마지막 요청 완료까지 실제 경과 시간으로 나눈 값이다.
- 부하 생성기와 앱이 같은 JVM을 쓴다. 데모에서의 상대 비교를 위한 짧은 반복 시험으로, 지속 부하의 최대 처리량이나 외부 네트워크가 포함된 운영 응답 시간을 의미하지 않는다.
## 실험 결과와 결정

| 방식 | HTTP p95 (ms) | 초당 요청 | 체류 SQL 중앙값 (ms) | SQL 반환 행 |
| --- | ---: | ---: | ---: | ---: |
| 기존 인터페이스 프로젝션 | 1100.622 | 10.987 | 7.19 | 3900 |
| 전체 이력 DTO | 585.140 | 23.663 | 동일 SQL | 3900 |
| DTO + 등급 필터 (채택) | 541.857 | 26.153 | 7.06 | 1400 |
| 필터 + 커버링 인덱스 | 575.105 | 25.537 | 5.63 | 1400 |
| 연속 기간 사전 집계 | 411.929 | 34.512 | 0.156 | 2 |
| Redis 적중 | 386.916 | 37.190 | 해당 SQL 생략 | 해당 없음 |

HTTP 본 측정 4,043건에서 data 불일치와 오류 모두 0건. SQL 수치는 첫 사용자 기업 100개 기준이다. 기존과 필터 모두 실제 인덱스 스캔은 4,000행이다. SQL이 반환하는 행이 64.1% 줄었지만 실행 계획 최상위 시간은 비슷했다. API 지연의 가장 큰 차이는 중간 인터페이스 프로젝션을 없앤 비교에서 관찰됐다. CPU 프로파일링으로 원인을 특정한 결과는 아니다.

기존 대비 선택한 구현의 p95는 50.8% 감소하고 처리량은 138.0% 증가했다. 커버링 인덱스의 SQL 시간은 필터 대비 20.3% 낮았으나 HTTP 지표의 일관된 우위는 확인하지 못했다. 각 방식의 회차별 범위는 일부 겹친다. 미세한 순위 차이의 통계적 유의성은 검증하지 않았다.

사전 집계 재구성은 2.729초(1회), InnoDB가 보고한 lab_dwell의 DATA_LENGTH는 7,356,416바이트였다. Redis는 예열 중 10회 미스, 본 측정에서는 100% 적중했다. 저트래픽에서 갱신 이후 재사용률은 미확인이고 과거 등급 변경 시 두 방식 모두 별도 정합성 관리가 필요하다. 이 때문에 운영 코드에는 SQL과 DTO 변경만 적용했다.

환경은 Debian 13, AMD EPYC 9V74, cgroup 2코어·8GiB, Java 21.0.9, 테스트 최대 힙 512MiB, Spring Boot 3.5.9, MySQL 8.0.46(컨테이너 1GiB, 버퍼 풀 256MiB), Redis 7.0.15였다.

## 과거 V19 인덱스 별도 점검

전용 컨테이너를 종료하기 전에 `python3 perf/dashboard/legacy.py`를 실행한다. [실행 계획](results/legacy.txt)은 기존 risk_score_summaries와 같은 인덱스를 가진 임시 테이블(기업 4,000 × 분기 40 × 버전 2)에서 기업 100개·분기 1개, 200행을 반환하는 단순 조회다. 1회 예열 후 7회 중앙값은 idx_rss_lookup 제외 시 0.675ms, 기본 0.422ms, 강제 사용 0.622ms였다. 기본과 제외 모두 기존 uk_company_quarter_version을 사용했다. 같은 계획도 편차가 있어 시간 차이로 인과 관계를 추정하지 않는다. 최신 버전 서브쿼리와 정렬을 포함한 당시 전체 API를 재현한 결과는 아니므로 기존 인덱스는 삭제하지 않았다.
