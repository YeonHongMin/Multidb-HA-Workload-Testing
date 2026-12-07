# 다중 테이블 동시 워크로드 구현 작업

| 항목 | 내용 |
|---|---|
| 상태 | 0.2.9 Cross-DB 구현과 MySQL·Oracle·SQL Server·Tibero 6/7 검증 완료, PostgreSQL·DB2·SingleStore 접속 대기 |
| 대상 버전 | 0.2.9 |
| 상위 계획 | [workload-plan.md](workload-plan.md) |
| 완료된 선행 작업 | 로컬 커밋 `d5f45b3`, 버전 0.2.7 로컬 커밋 `a6b8a11` |

코드 구현 순서와 수락 방법을 정의한다. 테스트 프레임워크가 없는 프로젝트 규칙을 유지하고, 새 테스트 scaffold 대신 빌드·DDL 검증과 실제 Oracle 호출로 확인한다.

## 1. 확정한 구현 방식

- 테이블을 순차 순회하지 않고, 모든 워커가 고정 배정된 테이블에 동시 접근한다.
- 한 테스트 사용자 안의 독립 테이블을 사용하고 명시적 hash partition은 제거한다.
- 기본 `--table-count 1`은 기존 `load_test`를 유지하고, 다중 테이블 시험은 `--table-count 16`을 명시한다.
- 측정 전 정확한 데이터를 준비하고, 측정 중 `MAX(ID)`를 반복 조회하지 않는다.
- 고정 데이터 비교용 `read-write` 모드는 SELECT/UPDATE만 수행한다.
- Oracle 26ai 두 노드를 먼저 검증하고 다른 DBMS 서버 시험은 나중에 수행한다.
- 로컬 커밋만 하고 온라인 push는 하지 않는다.

## 2. CLI와 설정 작업

### MT-001 — 설정 필드 추가

대상: `java/src/main/java/com/loadtest/DatabaseConfig.java`

- [x] `tableCount` 추가: 기본값 `1`, 허용 범위 `1..1024`.
- [x] `preloadRows` 추가: 기본값 `0`, `0`이면 자동 적재하지 않음.
- [x] `updatePct` 추가: 기본값 `20`, 허용 범위 `0..100`.
- [x] `tablespace` 추가: Oracle 전용, 기본값 `IOPS_DATA`. 다른 tablespace가 필요한 기존 환경에서는 `--tablespace USERS`처럼 명시적으로 지정한다.
- [x] builder 메서드와 getter/setter를 기존 naming 방식으로 추가한다.
- [x] `SingleStoreAdapter.createConnectionPool()`의 adjusted config 복사에 새 필드를 반영한다. 풀 최대 32 제한은 유지한다.

### MT-002 — CLI 옵션과 mode 추가

대상: `MultiDBLoadTester.java`, `WorkMode.java`

- [x] `--table-count <N>` 추가.
- [x] `--preload-rows <N>` 추가.
- [x] `--prepare-only` 추가.
- [x] `--update-pct <N>` 추가.
- [x] `--tablespace <NAME>` 추가: Oracle이 아니면 명확한 오류를 출력한다.
- [x] `WorkMode.READ_WRITE("read-write")`를 추가하고 `fromString()`이 처리하게 한다.
- [x] `FULL`의 설명을 실제 INSERT→SELECT→UPDATE→DELETE 동작에 맞게 고친다.
- [x] `threadCount < tableCount`, `rampUpSeconds > warmupSeconds`, 음수 행 수, 잘못된 update 비율을 DB 접속 전에 거부한다.
- [x] `read-write` 외 mode에서 `update-pct`를 명시하면 경고하고 적용하지 않는다.
- [x] help, 최종 설정, JSON/CSV configuration에 새 값을 출력한다. 비밀번호는 출력하지 않는다.

### MT-003 — 식별자 검증과 테이블 registry

새 파일:

- `java/src/main/java/com/loadtest/WorkloadTable.java`
- `java/src/main/java/com/loadtest/TableRegistry.java`
- `java/src/main/java/com/loadtest/TableStats.java`

결정:

- [x] `TableRegistry.create(tableCount)`가 불변 테이블 목록을 만든다.
- [x] count 1은 `load_test`, count 2 이상은 `load_test_%04d` 이름을 사용한다.
- [x] 시퀀스/제약/인덱스 이름 생성 규칙을 한 곳에 둔다. Oracle 30바이트를 넘지 않는 짧은 이름을 유지한다.
- [x] 사용자가 테이블 이름을 임의로 넣는 옵션은 만들지 않는다.
- [x] tablespace는 허용 문자와 길이를 검증한 후 DDL에 사용한다. bind parameter로 식별자를 처리하려 하지 않는다.
- [x] `WorkloadTable`은 이름, 테이블 번호, 초기 `minId/maxId/rowCount`를 담는다.
- [x] `TableStats`는 `COUNT/MIN/MAX` 조회 결과를 담고 `isEmpty()`, `isDenseFromOne()`을 제공한다.

## 3. Adapter 계약 변경

### MT-010 — `DatabaseAdapter`에 테이블 컨텍스트 전달

대상: `DatabaseAdapter.java`

아래 형태로 바꿔 공유 adapter에 현재 테이블을 저장하거나 `ThreadLocal`을 쓰지 않게 한다.

```java
long executeInsert(Connection conn, String tableName, String threadId, String randomData)
int executeBatchInsert(Connection conn, String tableName, String threadId, int batchSize)
void executePreloadBatch(Connection conn, String tableName, long firstId, int batchSize, String threadId)
void setNextId(Connection conn, String tableName, long nextId)
Object[] executeSelect(Connection conn, String tableName, long recordId)
Object[] executeRandomSelect(Connection conn, String tableName, long minId, long maxId)
boolean executeUpdate(Connection conn, String tableName, long recordId)
boolean executeDelete(Connection conn, String tableName, long recordId)
TableStats getTableStats(Connection conn, String tableName)
long getRandomId(long minId, long maxId)
String getDDL(String tableName, DatabaseConfig config)
void setupSchema(Connection conn, String tableName, DatabaseConfig config)
void truncateTable(Connection conn, String tableName)
```

- [x] 기존 단일 `getMaxId()`와 `getRandomId(maxId)` 호출을 제거한다.
- [x] `executePreloadBatch()`는 Java가 넘긴 연속 ID를 명시적으로 INSERT하고, `setNextId()`는 runtime ID 생성기의 다음 값을 설정한다.
- [x] Javadoc을 다중 테이블 계약에 맞게 고친다.
- [x] pool, 외부 driver loading, child-first 규칙, commit/rollback 계약은 바꾸지 않는다.

### MT-011 — 공통 SQL과 ID 생성

대상: `AbstractDatabaseAdapter.java`

- [x] `getTableStats()`를 공통 `COUNT(*)`, `COALESCE(MIN(ID),0)`, `COALESCE(MAX(ID),0)` 조회로 구현한다.
- [x] 통계 조회는 테이블당 준비 단계 한 번만 실행한다.
- [x] `getRandomId(minId,maxId)`가 두 경계를 포함하고 빈 범위에서 0을 반환하게 한다.
- [x] 공통 truncate도 테이블 인자를 사용하게 한다.
- [x] adapter 공유 `Random` 대신 워커/호출 로컬 난수를 사용해 경합을 피한다.
- [x] 외부 드라이버와 HikariCP 설정 코드는 변경하지 않는다.

### MT-012 — 모든 DB 어댑터의 SQL 테이블 인자화

대상: `OracleAdapter`, `PostgreSQLAdapter`, `MySQLAdapter`, `SQLServerAdapter`, `TiberoAdapter`, `DB2Adapter`, `SingleStoreAdapter`

- [x] 모든 CRUD SQL의 고정 `LOAD_TEST`/`load_test`를 검증된 `tableName`으로 바꾼다.
- [x] 모든 `setupSchema`, `truncateTable`, `getDDL`을 테이블별로 동작하게 한다.
- [x] 존재 여부만 보고 테이블/시퀀스를 임의로 DROP하던 setup 로직을 제거한다. 기존 객체 구조가 맞지 않으면 실패시키고, 누락된 객체는 생성한다. ID 재설정은 truncate와 `setNextId()` 경로로만 제한한다.
- [x] PK/보조 인덱스/sequence/identity가 테이블마다 독립적인지 확인한다.
- [x] `print-ddl`과 실제 setup이 같은 DDL 생성 경로를 사용하게 해 두 구현의 drift를 없앤다.

인터페이스가 바뀌므로 모든 어댑터를 같은 단계에서 컴파일 가능하게 유지한다. 그렇다고 Oracle 이외 실서버 검증을 앞당기지는 않는다.

### MT-013 — Oracle, PostgreSQL, MySQL, Tibero DDL 결정

대상: `OracleAdapter.java`, `PostgreSQLAdapter.java`, `MySQLAdapter.java`, `TiberoAdapter.java`

Oracle:

- [x] `PARTITION BY HASH`, 파티션 전용 `LOCAL` 인덱스, 불필요한 `ENABLE ROW MOVEMENT`를 제거한다.
- [x] `TABLESPACE`를 config 값으로 사용하고 Oracle 시험에서는 `IOPS_DATA`를 전달한다.
- [x] 테이블 1개는 기존 `LOAD_TEST_SEQ`, 다중 테이블은 `LOAD_TEST_NNNN_SEQ`를 사용한다.
- [x] 공유 `ORDER` 시퀀스를 테이블별 `CACHE 1000 NOORDER NOCYCLE` 시퀀스로 바꾼다.
- [x] INSERT와 `CURRVAL`이 같은 테이블의 시퀀스를 사용하게 한다.
- [x] `--truncate` 후 해당 테이블의 sequence만 `START WITH 1`로 재설정하고, 명시적 ID preload 후에는 `setNextId()`가 `N+1`로 다시 설정하게 한다.
- [x] PK/인덱스 이름을 테이블 번호와 연결한다.

PostgreSQL:

- [x] partitioned parent와 `load_test_p00..p15` 생성을 제거한다.
- [x] 테이블별 일반 PK와 보조 인덱스를 만든다.
- [x] `TRUNCATE ... RESTART IDENTITY`가 대상 테이블만 처리하게 한다.

MySQL:

- [x] InnoDB는 유지하되 `PARTITION BY HASH`와 `PARTITIONS 16`을 제거한다.
- [x] 테이블별 auto-increment와 인덱스를 사용하고, 명시적 ID preload 후 다음 auto-increment를 `N+1`로 설정한다.

Tibero:

- [x] `PARTITION BY HASH`, `LOCAL` 인덱스, `ENABLE ROW MOVEMENT`를 제거한다.
- [x] 공유 sequence를 테이블별 sequence로 분리하고 지원되는 sequence 옵션을 사용한다.
- [x] Oracle과 같은 방식으로 명시적 ID preload와 다음 sequence 값 설정을 지원한다.

나머지 DBMS는 기존 dialect를 유지하되 DB2도 테이블별 sequence를 사용하고, identity/auto-increment reset이 필요하면 기존 방식으로 구현한다.

## 4. 준비 단계 구현

### MT-020 — 테이블 setup/truncate 반복

대상: `MultiDBLoadTester.java`

- [x] registry의 모든 테이블에 대해 setup을 수행한다.
- [x] `--truncate`는 registry의 테스트 테이블만 대상으로 한다.
- [x] 한 테이블 실패 시 어느 테이블에서 실패했는지 로그에 남기고 부하를 시작하지 않는다.
- [x] `printDDL()`도 registry를 사용한다.
- [x] `PerformanceCounter` 생성은 setup/preload 이후로 옮겨 준비 시간이 측정 시간에 섞이지 않게 한다.

### MT-021 — 정확한 사전 적재

새 파일: `java/src/main/java/com/loadtest/WorkloadPreloader.java`

- [x] `--preload-rows N>0`이고 테이블이 비어 있으면 `executePreloadBatch()`로 명시적 ID 1..N을 batch INSERT한다. sequence/identity가 만드는 값을 dense ID로 간주하지 않는다.
- [x] batch마다 명시적으로 commit하고 적재 진행 로그를 테이블별로 출력한다.
- [x] 이미 `minId=1`, `maxId=N`, `rowCount=N`이면 적재를 걸러뛰고 재사용한다.
- [x] 비어 있지도 요청한 dense 상태도 아니면 DROP/DELETE 없이 실패시킨다.
- [x] 테이블 단위의 제한된 병렬 적재를 사용하되, 측정 executor와 분리하고 종료 후 반드시 pool을 반납한다.
- [x] 병렬도는 table count, max pool, client processor를 넘지 않게 제한한다.
- [x] 적재 후 각 테이블의 `TableStats`를 다시 읽어 정확성을 확인한다.
- [x] 신규 적재와 dense 데이터 재사용 후 모두 `setNextId(tableName, N+1)`로 runtime ID 생성기를 맞춘다.
- [x] Oracle/Tibero/DB2는 sequence 재설정, PostgreSQL은 `setval`, SQL Server는 `IDENTITY_INSERT`와 reseed, MySQL/SingleStore는 auto-increment 재설정을 dialect에 맞게 구현한다. SQL Server의 `IDENTITY_INSERT`는 `finally`에서 해제한다.
- [x] 적재 처리량은 `PerformanceCounter`에 기록하지 않는다.
- [x] `--prepare-only`는 setup/선택적 truncate/preload/검증 후 워커와 monitor 없이 종료한다.

## 5. 워커와 steady-state 구현

### MT-030 — 워커 고정 테이블 배정

대상: `MultiDBLoadTester.java`, `LoadTestWorker.java`

- [x] `tableIndex = (workerId - 1) % tableCount`로 `WorkloadTable`을 한 개 전달한다.
- [x] 워커 생성 시 테이블별 워커 수를 계산해 로그와 결과에 남긴다.
- [x] 모든 DB 작업에 워커의 tableName을 전달한다.
- [x] `maxIdCache` 하나를 모든 워커가 공유하는 구조를 제거하고 워커의 초기 `TableStats`를 사용한다.
- [x] `select-only`, `update-only`, `delete-only`, `mixed`는 모든 테이블의 `rowCount>0`을 시작 조건으로 검증한다. 비연속 ID는 miss로 기록하고, `read-write`의 dense 검증은 MT-031에서 추가한다.
- [x] 데이터 필요 mode의 100 트랜잭션마다 `getMaxId()`를 호출하는 분기를 제거한다.
- [x] `mixed`의 새 INSERT는 실행 중 초기 읽기 범위를 넓히지 않는다는 주석과 문서를 현재 동작에 맞게 쓴다.
- [x] 기존 ramp-up 동작은 유지하되 warmup보다 긴 ramp-up을 거부한다.

### MT-031 — `read-write` 트랜잭션

대상: `LoadTestWorker.java`, `WorkMode.java`

- [x] SELECT와 UPDATE만 선택하는 `executeReadWrite()`를 추가한다.
- [x] 워커 로컬 난수로 `update-pct`를 적용한다.
- [x] 시작 전 모든 대상 테이블이 `isDenseFromOne()`이고 `rowCount>0`인지 확인한다.
- [x] SELECT는 행을 찾은 경우만 성공으로 기록하고, UPDATE는 영향 행 수가 1인 경우만 성공으로 기록한다.
- [x] 예상 행이 없으면 `miss`를 증가시키고 성공 latency/TPS에는 넣지 않는다.
- [x] UPDATE는 명시적 commit하고, 실패는 rollback한다.
- [x] `full`, `insert-only`, `select-only`, `update-only`, `delete-only`, `mixed`도 같은 tableName을 사용하도록 유지한다.

### MT-032 — 빈 결과와 오류 집계

대상: `LoadTestWorker.java`, `PerformanceCounter.java`

- [x] `executeRandomSelect()`의 `null` 반환을 성공 SELECT로 세지 않게 한다.
- [x] UPDATE/DELETE의 boolean 결과가 false이면 `miss`로 분리한다.
- [x] 실제 SQL 오류는 기존 error/rollback/backoff 경로를 유지한다.
- [x] 데이터 소모로 인한 miss와 DB 장애 error를 합산하지 않는다.
- [x] `full`의 verification failure는 기존 별도 지표를 유지한다.

## 6. 측정과 결과

### MT-040 — 테이블별 처리량

대상: `PerformanceCounter.java`, `MonitorThread.java`

- [x] `ConcurrentHashMap<String, LongAdder>` 등으로 테이블별 transaction/error/miss를 기록한다.
- [x] `recordTransaction()`에 tableName을 전달하는 경로를 추가한다.
- [x] 전체 TPS, post-warmup TPS, latency, time series의 기존 의미를 유지한다.
- [x] 최종 로그에 active table 수와 전체 miss를 추가한다.
- [x] 테이블별 time series는 만들지 않고 최종 요약만 만들어 파일 크기를 제한한다.

### MT-041 — 결과 export

대상: `MultiDBLoadTester.java`, `ResultExporter.java`

- [x] configuration에 table count, 총/테이블당 행 수, update pct, tablespace, 테이블별 워커 수를 넣는다.
- [x] JSON에 정렬된 `perTableStatistics`를 추가한다.
- [x] CSV에도 같은 테이블 요약 section을 추가하고 time series column은 기존 순서를 유지한다.
- [x] version은 0.2.7을 유지하고 비밀번호는 export하지 않는다.

## 7. 문서와 실행 스크립트

### MT-050 — 사용 문서 동기화

대상: `docs/planning/07-coding-convention.md`, `README.md`, `docs/guides/readme-ko.md`, `docs/guides/user-manual.md`, `docs/reference/api.md`, `docs/guides/performance-tuning.md`, `docs/guides/troubleshooting.md`, `docs/planning/02-trd.md`, `docs/reference/project-structure.md`, `docs/planning/task-history.md`

- [x] 새 CLI, `read-write`, 사전 적재, 테이블 이름, 예제를 추가한다.
- [x] Oracle 예제는 확인된 service name과 `--tablespace IOPS_DATA`를 사용한다. 실제 비밀번호는 쓰지 않는다.
- [x] `mixed`/`insert-only`/`delete-only`와 고정 데이터 `read-write`의 해석 차이를 설명한다.
- [x] `target-tps`가 상한이며 일정 도착률을 보장하지 않는다고 설명한다.
- [x] 성능 저하 시 client/DB/RAC 판별 자료를 기록한다.
- [x] 새 클래스를 architecture 문서에 반영하고, 기존 동작이 바뀐 주석과 Javadoc을 함께 정리한다.

### MT-051 — Oracle 실행 wrapper

대상: `java/run_oracle_test.sh`, 필요 시 다른 `run_*_test.sh`

- [x] `TABLE_COUNT`, `PRELOAD_ROWS`, `UPDATE_PCT`, `TABLESPACE`를 환경변수로 전달한다.
- [x] 기본 예시는 실제 서버 IP, 계정, 비밀번호를 하드코딩하지 않는다.
- [x] `SERVICE_NAME` 사용 경로를 우선하고 SID `XEPDB1`을 실제 서버 기본값으로 간주하지 않는다.
- [x] 나머지 wrapper도 같은 옵션을 지원하되 실서버 검증은 Oracle 완료 후로 미룬다.

## 8. 검증 작업

### MT-060 — 로컬 빌드와 DDL 검증

- [x] `java/build.sh` 성공.
- [x] 생성 JAR로 `--help`, `--version` 실행.
- [x] 더미 연결 옵션으로 `--print-ddl` 실행; DB 접속은 하지 않는다.
- [x] table-count 1에서 기존 이름, table-count 4에서 네 테이블과 네 ID 생성 객체 확인.
- [x] Oracle DDL에 `IOPS_DATA`, 테이블별 `NOORDER` sequence가 있고 hash partition이 없음을 확인.
- [x] Oracle, PostgreSQL, MySQL, Tibero DDL에 `PARTITION BY HASH`, `PARTITION OF`가 없음을 확인.
- [x] `bash -n java/build.sh java/run_*_test.sh` 통과.
- [x] 빌드 전 기존 `target`과 로그를 보존하고 새 검증 산출물은 커밋하지 않는다.

### MT-061 — Oracle 사전 점검과 전용 사용자

- [x] `.121/.122`에서 버전, RAC, PDB, service, instance를 확인한다.
- [x] 같은 RAC PDB인지 독립 DB인지 확인한 뒤 사용자 생성 횟수를 결정한다.
- [x] `IOPS_DATA` 여유 공간과 SGA를 보고 preload rows를 기록한다.
- [x] 새 로컬 사용자 `LOADTEST`를 최소 권한과 유한 quota로 만든다.
- [x] `LOADTEST` default tablespace를 `IOPS_DATA`로 설정한다.
- [x] Application Continuity와 driver/SQL 재시도 설정을 확인하고, replay 시 `NEXTVAL/CURRVAL` 및 `full` 트랜잭션의 중복 실행 가능성을 검증한다.
- [x] 기존 사용자/테이블/service 설정을 변경하거나 삭제하지 않는다.
- [x] `LOADTEST`와 관측 계정을 분리하고, GV$ 조회는 기존 관리자 계정의 읽기 전용 접근을 사용한다. `LOADTEST`에 DBA/카탈로그 권한을 추가하지 않는다.
- [x] 자격 증명을 Git, 결과 파일, pane 프롬프트에 남기지 않는다.

### MT-062 — Oracle 기능 시험

공통 초기값: 테이블 4개, 워커 4개, 테이블당 1,000행.

- [x] `--prepare-only --truncate --preload-rows 1000` 후 네 테이블의 `COUNT/MIN/MAX` 확인.
- [x] `read-write`의 update 0/20/100에서 error=0, miss=0, 측정 전후 행 수 동일 확인.
- [x] `full`, `insert-only`, `select-only`, `update-only`, `delete-only`, `mixed`를 각각 실행한다.
- [x] DELETE 계열은 재준비 후 실행하고 miss와 error가 구분되는지 확인한다.
- [x] table-count 1이 기존 단일 테이블과 호환되는지 확인한다.
- [x] `thread-count < table-count`와 `ramp-up > warmup`이 접속 전에 거부되는지 확인한다.
- [x] `select-only`, `update-only`, `delete-only`, `mixed`가 하나라도 빈 테이블이 있으면 시작하지 않는지 확인한다.
- [x] `--truncate`가 registry 외 객체를 건드리지 않는지 확인한다.

### MT-063 — Oracle 성능·안정성 시험

- [ ] 테이블 16개와 고정 preload rows를 사용해 워커 16/32/64/128을 순차 실행한다. 개별 run 안의 테이블은 항상 동시 부하다.
- [x] 각 run의 min/max pool 크기를 워커 수에 맞춰 고정하고, 준비 과정의 연결 증가가 측정에 섞이지 않는지 확인한다.
- [ ] update 0/20/100을 분리하고 warmup 60초, 측정 300초로 최소 3회 반복한다.
- [x] 워커 64개, update 20%, 30분 안정성 시험에서 처음/마지막 5분의 median TPS와 P95를 비교한다.
- [x] client CPU/GC/pool과 Oracle logical/physical reads, redo, waits, 노드별 `iostat`를 같은 시간대로 수집한다. GV$는 기존 관리자 계정의 읽기 전용 조회, OS 지표는 기존 OS 계정을 사용한다.
- [x] 노드별 직접 접속 후 RAC service 접속을 확인하고 세션 분배를 기록한다.
- [x] 성능 저하가 있으면 원인을 분류하기 전에는 코드나 DB 설정을 임의로 튜닝하지 않는다.
- [x] AWR/ASH는 사용권 확인 후에만 사용한다. `DIAGNOSTIC+TUNING` 확인 후 snapshot 269~270을 수집했다.

### MT-064 — 후속 DBMS와 종료 조건

- [ ] Oracle 기능 및 안정성 검토를 마친 후 PostgreSQL, MySQL, SQL Server, Tibero, DB2, SingleStore를 하나씩 검증한다.
- [ ] SingleStore pool 32 제한, Tibero driver fallback과 service-name→SID 변환, 외부 driver child-first 규칙을 재확인한다.
- [x] 문서와 코드가 일치하고 `git diff --check`가 통과한다.
- [x] 결과 JSON/CSV, 로그, `target` 산출물은 커밋하지 않는다.
- [x] 변경 단위별 로컬 커밋만 수행하고 push는 수행하지 않는다.

### MT-065 — SQL Server 실서버 검증

- [x] `192.168.0.192/PROD` 접속과 `dbo` 스키마, `db_owner` 권한 확인
- [x] 사용자 승인 후 `sqluser`의 `db_owner`와 기본 스키마 `dbo` 복구
- [x] 테이블 4개, 각 1,000행의 dense ID와 다음 identity 1001 확인
- [x] 전 7개 mode 실행 및 SQL error 0 확인
- [x] 테이블 16개, 각 10,000행의 dense ID와 다음 identity 10001 확인
- [x] `sys.partitions`에서 모든 테이블이 분할되지 않았음을 확인
- [x] 워커 16/32/64개 실행: 각 1,595.10/1,802.62/1,762.30 TPS, error/miss 0
- [x] 워커 64개 30분 안정성 시험과 DMV 지표 비교: 4,239,562 트랜잭션, 2,150.46 TPS, error/miss 0, 후반 median TPS 17.73% 상승

### MT-066 — Tibero 실서버 검증

- [x] `192.168.0.158:8629/TPROD`의 Tibero 6 FS07_PS04와 `app` 권한, 기본 tablespace `IOPS_DATA` 확인
- [x] 테이블 4개, 각 1,000행의 dense ID와 다음 sequence 값 1001 확인
- [x] 전 7개 mode 실행 및 SQL error 0 확인. DELETE 계열의 난수 재선택 miss는 error와 구분
- [x] 테이블 16개, 각 10,000행의 dense ID와 다음 sequence 값 10001, PK 16개와 인덱스 32개 확인
- [x] 워커 16/32/64개 실행: 각 1,387.50/1,473.64/1,469.40 TPS, error/miss 0, active tables 16/16
- [x] 워커 64개 30분 안정성 시험: 2,363,364 트랜잭션, post-warmup 977.14 TPS, error/miss 0, 후반 median TPS 26.21% 하락, 후반 median P95 23.70% 감소
- [x] 시험 후 모든 테이블의 `COUNT/MIN/MAX=10000/1/10000`, 클라이언트 Full GC 0과 CPU, 서버 대기 증가분 기록
- [x] 번들 Tibero 7.2 직접 접속 확인. 실제 `JDBC-12030`은 발생하지 않았으므로 자동 조건 발동은 미검증으로 기록하고, 강제 호출로 Tibero 6 물리 연결·URL 변환·child-first 로딩 검증

### MT-067 — MySQL 실서버 검증

- [x] `192.168.0.123:3306/prod`의 MySQL 8.4.5-commercial, `app` 권한, InnoDB와 `log_bin=1`, `sync_binlog=1`, `innodb_flush_log_at_trx_commit=1` 확인
- [x] CRLF로 인한 `java/run_mysql_test.sh`의 Linux shebang 실행 실패를 LF 정규화로 수정하고 `bash -n` 및 실제 wrapper 실행으로 확인
- [x] 테이블 4개, 각 1,000행의 dense ID와 다음 auto-increment 1001 확인. 캐시된 information_schema 값은 세션 통계 캐시 해제 후 재확인
- [x] 전 7개 mode 실행 및 SQL error/verification failure 0 확인. `delete-only` miss 332건과 `mixed` miss 7건은 삭제된 ID 재선택으로 error와 구분
- [x] 테이블 16개, 각 10,000행의 dense ID와 다음 auto-increment 10001, 비파티션 InnoDB, 테이블별 PK와 보조 인덱스 확인
- [x] 16 테이블 `full` 1,686 트랜잭션에서 generated key와 error/verification failure 0 확인
- [x] 워커 16/32/64개 실행: 각 38,617/50,488/44,385 트랜잭션, post-warmup 769.38/878.88/613.66 TPS, error/miss 0, active tables 16/16. 64 워커의 실제 최대 풀은 32
- [x] 워커 64개 30분 기준 시험: 1,614,821 트랜잭션, post-warmup 839.42 TPS, error/miss/connection 재생성 0, 후반 median TPS 17.72% 하락, 후반 median P95 33.28% 감소
- [x] 측정 후 모든 테이블의 `COUNT/MIN/MAX=10000/1/10000`, Full GC 0, 클라이언트·서버 CPU와 InnoDB 전후 누적 지표 기록
- [x] 메모리와 스왑, 버퍼 풀, 디스크 응답을 조사해 메모리 부족이 아님을 확인하고 commit 동기화 후보와 서버 전체 지표의 해석 제한을 문서화
- [x] Proxmox 디스크 이동 후 동일한 64 워커·32 풀·UPDATE 20%·30분 조건으로 비교. post-warmup TPS는 839.42→589.94(-29.72%), 전체 P95는 16.40→18.29ms(+11.53%), InnoDB 로그 대기 평균은 1.288→0.797ms로 감소
- [x] 시작 전 다른 사용자 부하가 없음을 확인하고 32 풀 기준선을 300초씩 3회 반복. median 1,004.14 TPS/P95 18.26ms, error/miss 0. InnoDB와 binlog 대기를 분리 수집
- [x] 완전 동기화 그룹 커밋 A/B: 1ms/count 0은 3회 median 1,077.41 TPS로 7.30% 향상에 그쳤고, 10ms/count 64와 10ms/count 0은 각각 605.36/546.58 TPS로 저하
- [x] 완전 동기화 풀 A/B: 48은 1회 1,199.92 TPS, 64는 3회 median 1,312.20 TPS/P95 16.48ms로 기준선 대비 30.68% 향상. 64의 범위는 971.69~1,315.39로 편차를 남김
- [x] 사용자 승인 아래 관리자 계정으로만 내구성 완화 5개 조합을 스크리닝하고 `app` 권한은 유지. P95는 낮아졌지만 TPS는 585.45~835.46으로 기준선 아래였으며 채택하지 않음
- [x] 17개 실행 모두 error/miss/verification failure 0과 active tables 16/16 확인. 전역 설정, dense ID, auto-increment, 소스의 풀 상한 32와 최종 JAR을 복원하고 표준 빌드 성공
- [x] 같은 임시 JAR에서 pool 32→64→32→64의 ABAB 30분 검증. median TPS는 999.04→1,140.64(+14.17%)지만 마지막 5분은 1,119.77→1,061.63(-5.19%), P95는 15.16→14.99ms로 큰 차이 없음
- [x] pool 64의 `sdb` median 사용률 89.39%, w_await 1.520ms로 32의 85.02%, 1.395ms보다 증가. `max_connections=151`, `Max_used_connections=66`, Full GC 0 확인
- [x] 후반 지속 처리량과 저장소 지표가 일관되지 않아 기본 풀 32 유지를 결정. 소스·JAR·전역 설정·dense ID를 복원하고 Proxmox 호스트 cache/controller는 변경하지 않음

### MT-068 — MySQL 기본 풀과 사용자 지정 풀 허용

- [x] `MySQLAdapter`의 32 하드 상한과 adjusted config 복사 경로를 제거하고 공통 Hikari 설정이 요청값을 그대로 사용하게 한다.
- [x] `MultiDBLoadTester`에서 MySQL만 기본 32/32를 적용하고 다른 DB의 100/200은 유지한다. max만 지정하면 min을 32와 max 중 작은 값으로, min만 지정하면 max를 32와 min 중 큰 값으로 조정한다. min>max는 거부한다.
- [x] 옵션 생략 32/32, max 64 지정 32/64, min/max 48 지정 48/48을 실제 MySQL에서 실행한다. max 64는 실제 Pool 64/64, 세 실행 모두 error/miss 0과 active tables 16/16을 확인한다.

### MT-069 — Oracle 물리 I/O 집중 프로파일

- [x] `DatabaseConfig`에 `ioIntensive`, `workUnit`을 추가하고 CLI `--io-intensive`, `--work-unit`을 검증한다. Oracle과 `read-write`만 허용하고 work unit은 1..4096, 기본값은 64다.
- [x] `TableRegistry`에 `io_test` 전용 이름을 추가해 기존 `load_test`를 재사용하거나 수정하지 않게 한다.
- [x] `OracleAdapter`에 PCTFREE 99, MINIMIZE RECORDS_PER_BLOCK과 범위 SELECT/UPDATE를 구현한다. 초기화용 행→MINIMIZE→TRUNCATE로 ORA-28603을 방지하고 실패 후 빈 테이블과 누락 PK/보조 인덱스를 복구한다. 딕셔너리 컬럼은 PCT_FREE를 사용한다.
- [x] 워커는 dense ID 범위 안에서 work unit 시작 ID를 고르고 정확한 행 수를 SELECT/UPDATE한 뒤 COMMIT한다. TPS는 work unit/sec이며 JSON에 `ioIntensive`와 `workUnit`을 기록한다.
- [x] 4개 테이블 각 256행, 다음 sequence 257, PCT_FREE 99, PK/IDX 복구를 확인한다. UPDATE 0/100/20%에서 각 1,266.29/676.52/857.62 TPS, P95 7.28/19.92/14.12ms, error/miss/verification failure 0, active tables 4/4를 확인한다.
- [x] cache/AWR은 변경하지 않았으므로 physical I/O 발생량과 외부 도구와의 성능 동등성은 주장하지 않는다. `io-intensive`는 캐시 자동 축소가 아니라 sparse layout과 범위 트랜잭션 프로파일로 문서화한다.
- [x] 0.2.8 표준 빌드와 최종 JAR으로 MySQL 기본 32/32·32/64와 Oracle work unit 64 smoke를 확인하고 JSON 버전 0.2.8, error/miss/verification failure 0을 검증했다.

### MT-070 — Cross-DB 물리 I/O 프로파일 확장

- [x] `AbstractDatabaseAdapter`에 공통 범위 SELECT/UPDATE와 io 전용 4,000자 적재를 추가하고 일반 `load_test`의 500자 경로는 유지한다.
- [x] MySQL은 InnoDB COMPACT, Oracle은 sparse layout, 다른 DB는 VARCHAR(4000) 계열 대형 행을 적용한다. SingleStore adjusted config에도 io 설정을 전달한다.
- [x] MySQL `ROW_FORMAT`의 `Compact` 표기를 `UPPER()` 비교로 처리하고, Oracle 기존 `io_test`는 컬럼과 기존 페이로드를 모두 4,000자로 맞춘다.
- [x] 7개 DB DDL을 생성하고 MySQL·Oracle·SQL Server의 4개 테이블, dense ID 256, 4,000자 페이로드와 다음 ID 257을 확인한다.
- [x] MySQL SELECT/UPDATE/mixed 1,904.16/121.70/595.13 TPS, Oracle 1,686.67/1,003.66/1,425.01 TPS, SQL Server 1,104.44/797.31/1,296.44 TPS를 기록한다. 모든 실행에서 error/miss/verification failure 0과 active tables 4/4를 확인한다.
- [x] Tibero는 당시 `JDBC-90400`과 `호스트로 갈 루트가 없음`을 기록했으며, 네트워크 복구 후 MT-071에서 Tibero 6/7 검증을 완료했다. PostgreSQL은 MT-072에서 실서버 검증을 완료했으며 DB2·SingleStore는 DDL 검증만 남긴다.
- [x] 0.2.9 표준 빌드와 최종 JAR·JSON·DDL을 검증하고 MySQL·Oracle·SQL Server smoke에서 error/miss/verification failure 0과 active tables 4/4를 확인한다.
- [ ] DB2·SingleStore 실서버 검증을 이어서 수행한다.

### MT-071 — Tibero 6/7 공통 접속과 I/O 프로파일 검증

- [x] Tibero 6 build 186930과 Tibero 7 build 322442에서 같은 JAR의 SID 직접 접속을 확인한다. SID/service name은 `DB_NAME`과 대소문자까지 일치시키고 `JDBC-12079`는 자동 대소문자 변환 대상이 아님을 문서화한다.
- [x] 두 서버의 service-name 접속에서 `JDBC-12030` 감지, 내장 Tibero 6 드라이버, child-first 로딩, service-name→SID 변환을 확인한다. 4 테이블 실부하에서도 error/miss 0과 active tables 4/4를 확인한다.
- [x] 두 버전의 일반 4 테이블 `read-write`와 4 테이블 I/O smoke에서 연속 ID, 4,000자 페이로드와 error/miss 0을 확인한다.
- [x] 16 테이블 각 10,000행, 32 워커, pool 32/64, work unit 64, warmup 30초, 측정 300초로 UPDATE 0/100/20%를 실행한다. 여섯 실행 모두 error/miss/verification failure 0과 active tables 16/16을 확인한다.
- [x] Tibero 6 결과는 UPDATE 0/100/20%에서 970.22/15.88/132.49 TPS, P95 1.21/227.77/20.26ms다. Tibero 7 결과는 946.72/84.47/381.21 TPS, P95 1.12/25.60/25.23ms다. 각 조건 1회이며 버전 간 성능 순위로 일반화하지 않는다.
- [x] Tibero 6은 APP 작업 세션 32개의 `WE_LOG_FLUSH_SPACE`, Tibero 7은 32개의 `WE_REDO_LOG_SWITCH`를 확인한다. 두 서버 모두 redo log 100MB 3개이며 설정은 변경하지 않는다.
- [x] 최초 40분 적재 작업의 시간 제한 종료 후 커밋된 행과 세션 해제를 확인하고, 기존 어댑터로 부족한 행만 재개한다. 최종 두 버전 모두 모든 테이블의 `COUNT/MIN/MAX=10000/1/10000`, 길이 4,000, PK 16개, 인덱스 32개, sequence 10001을 확인한다.
- [x] `cd java && ./build.sh`에서 21개 소스 컴파일과 0.2.9 JAR 생성을 확인한다. 테스트 소스 없음으로 Maven 테스트는 skipped다. 재빌드된 최종 JAR의 양쪽 service-name fallback 실부하에서도 error/miss 0과 active tables 4/4를 확인한다. 결과 로그/JSON, 임시 자격 증명, JShell 복구 스크립트와 target은 커밋하지 않는다.

### MT-072 — PostgreSQL 실서버 일반·I/O 검증

- [x] PostgreSQL 18.1 `192.168.0.131:5432/prod`에 `app`으로 접속하고 `app` 스키마 권한을 확인한다. 기존 `load_test`와 `load_test_p00`~`p15`는 변경하지 않는다.
- [x] `java/run_postgresql_test.sh`의 CRLF로 인한 Bash 예기치 않은 파일 끝 오류를 LF 정규화로 수정하고 `bash -n`과 실제 wrapper 실행으로 확인한다. Java 소스와 pom 버전은 변경하지 않는다.
- [x] 4 테이블 각 1,000행으로 전 7개 mode를 실행해 SQL error/verification failure 0을 확인한다. sequence 소비·삭제와 데이터 소진에 따른 miss를 SQL error와 구분하고, dense `read-write`는 error/miss 0과 active tables 4/4를 확인한다.
- [x] 일반 16 테이블 각 10,000행에서 16/32/64 워커 120초와 64 워커 30분을 `io-intensive`와 분리해 실행한다. 각각 1,576.72/1,544.14/1,231.88 TPS와 786.47 TPS, 모든 실행에서 error/miss/verification failure 0과 active tables 16/16을 기록한다.
- [x] 일반 실행 후 모든 테이블의 dense ID, 500자 페이로드, sequence 10001/false, PK와 보조 인덱스, partition table 0개를 확인한다. 각 조건 1회 측정으로 최적 워커 수나 열화 원인을 단정하지 않는다.
- [x] 별도 `io_test` 16개 각 10,000행, 32 워커, pool 32/64, work unit 64로 UPDATE 0/100/20%를 각 300초 순차 실행한다. 각각 632.35/649.00/821.51 work unit/s, P95 1.23/17.18/6.44ms, error/miss/verification failure 0과 active tables 16/16을 확인한다.
- [x] I/O 실행 후 dense ID와 4,000자 페이로드, PK 16개와 인덱스 32개, sequence 10001/false, partition table 0개를 확인한다. `pg_stat_database/wal/io` 전후 증가분을 기록하고 서버 전체 누적치와 클라이언트 행 수가 정확히 같지 않음을 명시한다.
- [x] UPDATE 100%의 WAL 증가분 5,453,469,616 bytes와 `tup_updated` 18,143,472를 원시 로그로 재계산한다. 클라이언트 계산은 18,142,912행이며 560 차이가 있으므로 정확히 일치한다고 주장하지 않는다. physical I/O와 SLOB 동등성도 단정하지 않는다.
- [x] 0.2.9 표준 빌드와 재빌드 JAR의 일반·I/O 실부하 smoke에서 error/miss/verification failure 0과 active tables 4/4를 확인한다. 결과 JSON/로그/target은 커밋하지 않는다.

## 9. 커밋 분할 제안

1. `feat: add multi-table concurrent workloads` — MT-001~MT-032. 어댑터와 모든 호출부를 함께 바꿔 컴파일이 끊기지 않게 한다.
2. `feat: add per-table workload metrics` — MT-040~MT-041.
3. `test: verify multi-table workload on Oracle 26ai` — 실제 검증 기록이 필요한 문서만 추가, 비밀번호/결과 원시 파일 제외.
4. `docs: document multi-table workload profiles` — MT-050~MT-051.

각 커밋 전에 해당 범위의 빌드와 실제 검증을 완료한다. Oracle 서버 시험 결과는 커밋 메시지에서 성공으로 단정하지 말고 측정값과 남은 제한을 분리해 기록한다.
