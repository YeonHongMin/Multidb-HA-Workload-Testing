# 프로젝트 맥락

| 항목 | 내용 |
|---|---|
| 프로젝트 | Multi-Database HA Workload Testing |
| 형태 | Java 17 CLI 데이터베이스 부하 테스트 도구 |
| 현재 버전 | 0.2.9 (`java/pom.xml` 기준) |
| 단계 | 다중 테이블·I/O 프로파일 구현 완료, 나머지 DB 실서버 검증 |
| 문서 출처 | 기존 README·TRD·PLAN·TASK 문서를 구조화한 기록 |

## 배경과 문제

기존 도구는 하나의 `load_test` 테이블을 사용했고 일부 DBMS에서만 명시적 hash partition을 적용했다. 이 때문에 DBMS마다 부하 조건이 달라 공정한 비교가 어려웠다. 단일 테이블의 락·핫 블록·인덱스 경합과 측정 중 반복 `MAX(ID)` 조회도 결과를 왜곡할 수 있었다.

해결 방향은 특정 DB 기능을 추가하는 것이 아니라, 한 테스트 사용자 안에 독립 테이블 여러 개를 만들고 워커를 고정 배정하는 방식이다. 데이터 준비와 측정을 분리하고, 고정 데이터셋에서는 SELECT/UPDATE만 실행해 working set이 계속 커지거나 줄어들지 않게 한다.

## 제품 범위

- Oracle, PostgreSQL, MySQL, SQL Server, Tibero, IBM DB2, SingleStore의 JDBC 부하 실행
- HikariCP 풀, 명시적 트랜잭션, 실시간 TPS·P50/P95/P99와 CSV/JSON 결과
- 사용자 지정 테이블 수, 정확한 ID 사전 적재, `read-write` UPDATE 비율
- 일반 `load_test`와 분리된 `io_test` 범위 SELECT/UPDATE work unit
- 웹앱·화면·내장 테스트 프레임워크는 현재 범위가 아님

## 구현 및 검증 상태

- 독립 다중 테이블, 고정 워커 할당, 정확한 사전 적재, 테이블별 통계와 7개 mode를 구현했다.
- MySQL은 기본 풀 32/32를 유지하면서 사용자가 명시한 더 큰 풀을 허용한다. SingleStore의 32 상한은 유지한다.
- `--io-intensive`와 `--work-unit`은 일반 버퍼 경로와 COMMIT을 유지하며 DB 캐시·redo·내구성 설정을 자동 변경하지 않는다.
- Oracle·SQL Server·MySQL의 `io-intensive` 실서버 실행을 완료했다. Tibero의 일반 다중 테이블 검증은 완료했지만 `io-intensive`는 네트워크 복구가 필요하다.
- PostgreSQL·DB2·SingleStore는 실서버 검증이 남아 있다. DDL 검증만으로 실서버 기능이나 성능을 완료로 간주하지 않는다.

## 운영 제약

- 표준 빌드는 `cd java && ./build.sh`다. 로컬 JDBC 드라이버 설치 없이 `mvn package`만 실행하지 않는다.
- Hikari `autoCommit=false`와 워커의 명시적 commit/rollback을 유지한다.
- 부하 계정과 관측·관리 계정을 분리한다. 관리자 계정으로 부하를 발생시키지 않는다.
- DB 캐시와 내구성, OS direct-I/O 설정은 승인 없이 변경하지 않으며, 실험한 설정은 원복한다.
- 자격 증명과 결과 원시 파일은 Git에 남기지 않는다. 로컬 커밋만 수행하고 온라인 push는 사용자가 수행한다.

## 다음 단계

1. PostgreSQL 접속 정보를 받아 일반 다중 테이블 및 `io-intensive` 기능과 데이터 정합성을 검증한다.
2. Tibero VM·네트워크를 복구한 뒤 기존 Tibero 드라이버 제약을 유지하며 `io-intensive`를 검증한다.
3. DB2와 SingleStore 접속 정보를 받아 같은 준비·실행·최종 확인 절차를 적용한다.
4. 실제 physical I/O는 DB·OS 지표로 확인한다. TPS가 개별 행 기준인지 work unit 기준인지 구분하고 DB별 절대 성능 순위를 단정하지 않는다.

상세 요구는 [01-prd.md](01-prd.md), 기술 제약은 [02-trd.md](02-trd.md), 실행 작업은 [08-tasks.md](08-tasks.md)를 기준으로 한다.
