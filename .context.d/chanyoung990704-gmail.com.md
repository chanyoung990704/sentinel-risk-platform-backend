# Per-User Session Log

## 1. Owner (소유자)
- id: chanyoung990704-gmail.com
- source: git config user.email
- email: chanyoung990704@gmail.com

## 2. Recent Notes (최근 메모)

- 2026-12-14 저트래픽 데모. local,demo 일반 PDF는 전용 @Async(2개·대기 0), 맞춤은 MySQL 요청·작업 직접 커밋. 80초 지연 MockMvc 접수 13.792ms·AI 도착 25.413ms·완료 80053.543ms. 맞춤 10회 동일 키→파일 1개, 접수 JVM 종료 후 별도 작업자 완료. Kafka 연결 불가 상태 apiReady/workerReady UP. Java 선택 65개 통과, 신뢰성 Python 58개·Chromium 14개 통과. docs/adr/0005-demo-reports.md 참조. 기존 CDC 실험 유지, 배포·원격 AI·전체 검증 미실행.

- 2026-12-14 | 작업: 포트폴리오 정밀 검토 및 필수 개선 | 결과: 일반 보고서 잠금과 상태 전이, 발행 실패 처리, 분기 입력·파일 조회, 인사이트 부분 장애, 브라우저 추적을 보강했다. 최종 Java 선택 범위 504개 통과·11개 비활성, Python 114개·Chromium 13개 통과. docs/engineering-review.md에 근거와 한계를 기록했다.

## 3. History (이전 기록)
