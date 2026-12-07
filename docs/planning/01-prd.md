# 제품 요구사항 문서

이 문서는 신규 기획 인터뷰 결과가 아니라 기존 구현·TRD·검증 기록을 제품 요구사항 형식으로 정리한 것이다. 코드와 충돌하면 실제 동작과 결정 근거를 확인해 문서와 코드를 함께 갱신한다.

## 목표

여러 DBMS에 동일한 논리 워크로드를 동시에 발생시키고, 준비된 데이터와 측정 조건을 명확히 하여 TPS·레이턴시·오류·미스를 비교할 수 있게 한다. DBMS 고유 partition 유무가 아닌 독립 테이블과 고정 워커 할당을 공통 모델로 사용한다.

## 핵심 사용자와 사용 상황

- DBA·성능 엔지니어가 전용 테스트 사용자로 DB 기능, 확장성, commit·I/O 병목을 관측한다.
- 운영자는 동일한 테이블 수·행 수·워커 수·읽기/쓰기 비율로 반복 실행하고 결과를 CSV/JSON으로 보존한다.
- 개발자는 새 DB 어댑터를 추가하거나 DB별 JDBC dialect를 검증한다.

## 기능 요구사항

| ID | 요구사항 | 우선순위 | 상태 |
|---|---|---|---|
| FEAT-001 | 7개 DBMS에 JDBC 기반 동시 트랜잭션 부하를 제공한다. | Must | 구현 |
| FEAT-002 | `full`, `insert-only`, `select-only`, `update-only`, `delete-only`, `mixed`, `read-write`를 지원한다. | Must | 구현 |
| FEAT-003 | `--table-count`로 독립 테이블 수를 지정하고 각 워커를 한 테이블에 고정한다. 기본값 1은 기존 스키마 호환용이며 비교 프로파일은 테이블 수를 명시한다. | Must | 구현 |
| FEAT-004 | `--preload-rows`로 테이블마다 dense ID 1..N을 준비하고 `--prepare-only`로 준비만 수행한다. | Must | 구현 |
| FEAT-005 | `read-write`와 `--update-pct`로 고정 데이터셋 SELECT/UPDATE 비율을 제어하고 실제 대상이 없는 작업은 miss로 기록한다. | Must | 구현 |
| FEAT-006 | 전체·테이블별 트랜잭션, error, miss, warmup 이후 TPS와 P50/P95/P99를 콘솔·CSV·JSON으로 제공한다. | Must | 구현 |
| FEAT-007 | `--io-intensive`와 `--work-unit`으로 일반 테이블과 분리된 범위 SELECT/UPDATE 부하를 제공한다. | Must | 구현, Oracle·MySQL·SQL Server·Tibero 6/7 검증 완료, 일부 DB 검증 대기 |
| FEAT-008 | DB별 풀 정책과 외부·내장 JDBC 드라이버 규칙을 유지한다. MySQL 사용자 지정 풀과 SingleStore 32 상한을 구분한다. | Must | 구현 |
| FEAT-009 | 남은 DB의 실서버 기능·데이터 정합성·서버 지표를 검증한다. | Should | PostgreSQL·DB2·SingleStore 대기 |
| FEAT-010 | 다중 클라이언트 분산 실행과 Prometheus 지표를 확장한다. | Could | 장기 계획 |

## 수락 기준

- `cd java && ./build.sh`가 성공하고 최종 JAR의 `--help`, `--version`, `--print-ddl`이 동작한다.
- 요청한 테이블마다 독립 PK·보조 인덱스와 ID 생성 객체가 있고, Oracle·PostgreSQL·MySQL·Tibero의 명시적 hash partition이 없다.
- `thread-count < table-count`, 잘못된 work unit·UPDATE 비율, 필요한 데이터가 없는 실행은 부하 전에 명확히 실패한다.
- `read-write` 실행 전후 각 테이블의 `COUNT/MIN/MAX`가 유지되고 SELECT/UPDATE의 실제 행 수를 검증한다. error·miss·verification failure를 합산하지 않는다.
- `io-intensive`는 `io_test`만 사용하며 일반 `load_test` 객체와 500자 데이터 경로를 바꾸지 않는다. TPS는 work unit/sec로 표시한다.
- DB 캐시·내구성·OS direct-I/O를 자동 변경하지 않고, physical I/O 주장에는 DB·OS 측정 근거를 첨부한다.
- 부하는 전용 애플리케이션 계정으로 실행하고 관리자 계정은 승인된 관측·설정 작업에만 사용한다.
- 결과 JSON/CSV, 로그, 자격 증명과 빌드 산출물은 커밋하지 않는다.

## 비목표

- 테이블을 하나씩 순차 실행하거나 일정한 TPS를 인위적으로 보정하는 방식
- DBMS별 partition·cache 크기·redo/durability 설정의 자동 최적화
- constant arrival rate를 보장하는 open-loop scheduler
- SLOB 코드 이식 또는 외부 벤치마크와의 성능 동등성 주장
- 현재 CLI 범위를 넘는 웹 화면·디자인 시스템

## 성능 결과 해석

여러 테이블에 부하를 준다는 것은 테이블을 순차 실행하는 것이 아니라 모든 워커가 고정 테이블에 동시 접근하는 것이다. 후반 TPS 저하를 숨기지 않고 클라이언트 CPU/GC/풀, DB wait, logical/physical I/O, redo·checkpoint·vacuum, 저장소 지연을 함께 조사한다. 서버 전체 누적 지표는 테스트 세션만의 수치로 단정하지 않는다.

현재 측정값과 증거 로그 위치는 [workload-plan.md](workload-plan.md), 작업별 완료 여부는 [08-tasks.md](08-tasks.md), 장기 항목은 [task-history.md](task-history.md)에 기록한다.
