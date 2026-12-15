# Per-User Session Log

## 1. Owner (소유자)
- id: chanyoung990704-gmail.com
- source: git config user.email
- email: chanyoung990704@gmail.com

## 2. Recent Notes (최근 메모)

- README를 서비스 소개와 네 가지 검증 결과 중심으로 재구성. 중복 요청 처리 용어를 다듬고 설계 근거를 짧은 항목으로 요약. 이전 실험 조건과 Compose 실행법을 docs/benchmark-history.md로 분리.

- 2026-12-14 기업 AI 조회 장애 격리, 예측 저장 트랜잭션 분리, 세션 집합과 보고서 상태 TTL 조정. 모의 지속 장애 100건에서 외부 호출 300→30회(재시도 단독 대비). PDF 첫 버전 동시 저장 데드락 확인 후 저장 경로만 READ COMMITTED 적용, 수락 31건 완료. k6 개선 15 RPS 5분×3 13,502건 및 11 RPS 30분 19,801건 모두 검증 통과. bootJar 성공·선택 시험 69 통과·실제 AI 수동 시험 1 비활성. perf/resilience 참조.

- 2026-12-14 대시보드 체류 기간 조회 개선. 직전 분기 SAFE 보존 및 DTO 직접 생성. 별도 MySQL 합성 16만 행, 동시 10명·100기업의 HTTP 6개 방식 4,043건 일치. 재구성 기준 API p95 중앙값 1100.6→541.9ms. 추가 인덱스·사전 집계·Redis는 비교 전용. bootJar 및 선택 시험 14개 통과. perf/dashboard 참조.

- 2026-12-14 일반 보고서 Redis Lua 작업 공유 및 작업별 다운로드. 모의 AI 80초 동시 100건에서 동일 PDF 수신 1→100건, 503 96→0건, AI 1회 유지. 3초 5회는 5→500건. ADR 0006 및 CSV 참조. 선택 Java 67개 통과·2개 기존 비활성, Chromium 15개 통과, bootJar·프런트 빌드 성공. JVM 자동 복구·실제 AI·S3·다중 서버는 검증 범위 밖.

- 2026-12-14 저트래픽 데모. local,demo 일반 PDF는 전용 @Async(2개·대기 0), 맞춤은 MySQL 요청·작업 직접 커밋. 80초 지연 MockMvc 접수 13.792ms·AI 도착 25.413ms·완료 80053.543ms. 맞춤 10회 동일 키→파일 1개, 접수 JVM 종료 후 별도 작업자 완료. Kafka 연결 불가 상태 apiReady/workerReady UP. Java 선택 65개 통과, 신뢰성 Python 58개·Chromium 14개 통과. docs/adr/0005-demo-reports.md 참조. 기존 CDC 실험 유지, 배포·원격 AI·전체 검증 미실행.

- 2026-12-14 | 작업: 포트폴리오 정밀 검토 및 필수 개선 | 결과: 일반 보고서 잠금과 상태 전이, 발행 실패 처리, 분기 입력·파일 조회, 인사이트 부분 장애, 브라우저 추적을 보강했다. 최종 Java 선택 범위 504개 통과·11개 비활성, Python 114개·Chromium 13개 통과. docs/engineering-review.md에 근거와 한계를 기록했다.

## 3. History (이전 기록)
