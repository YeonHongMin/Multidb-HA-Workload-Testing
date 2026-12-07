# 다중 테이블 동시 워크로드 개선 계획

| 항목 | 내용 |
|---|---|
| 문서 상태 | 실행 — Oracle·SQL Server·Tibero·MySQL 검증 완료, PostgreSQL 검증 예정 |
| 대상 버전 | 0.2.9 |
| 작성일 | 2026-12-03 |
| 상세 구현 작업 | [08-tasks.md](08-tasks.md) |

초기 계획 후 다중 테이블 구현과 Oracle·SQL Server·Tibero·MySQL 실서버 검증을 수행했다. 작업별 완료 상태와 남은 검증은 [08-tasks.md](08-tasks.md)에 기록한다.

## 1. 해결하려는 문제

현재 도구는 모든 워커가 하나의 `LOAD_TEST` 테이블만 사용한다. Oracle, PostgreSQL, MySQL, Tibero는 그 테이블을 16개 hash partition으로 만들지만, 다른 DBMS는 같은 물리 구조를 제공하지 않으므로 단일 도구의 워크로드가 DBMS별로 달라진다.

코드에서 확인한 추가 왜곡 지점은 다음과 같다.

- `OracleAdapter.java`: 공유 `LOAD_TEST_SEQ`, `ORDER` 시퀀스, `TABLESPACE USERS`, 16개 hash partition을 사용한다.
- `PostgreSQLAdapter.java`: 부모 테이블과 16개 파티션을 생성하므로 독립 테이블 16개와 동일하지 않다.
- `TiberoAdapter.java`: Oracle과 같은 16개 hash partition과 공유 `ORDER` 시퀀스를 사용한다.
- `MySQLAdapter.java`: InnoDB 테이블을 16개 hash partition으로 생성한다.
- `DB2Adapter.java`: 독립 테이블이 아니라 공유 `LOAD_TEST_SEQ`를 사용한다.
- `LoadTestWorker.java`: 모든 워커가 같은 `maxId`로 시작하고, 데이터가 필요한 모드에서는 워커마다 100 트랜잭션마다 `MAX(ID)`를 다시 조회한다.
- `MultiDBLoadTester.java`: 테이블 전체의 최대 ID 하나만 읽으므로 테이블별 데이터 범위를 표현할 수 없다.
- SELECT/UPDATE용 정확한 사전 적재 옵션이 없고, `mixed`는 INSERT 60%/DELETE 5%라 데이터가 계속 증가한다.
- `target-tps`는 상한 제어이지, DB가 느려져도 일정한 도착률을 보장하는 open-loop 부하가 아니다.

## 2. SLOB 조사 결과

### 2.1 핵심 요약

SLOB는 테이블을 순회하면서 순차 부하를 주는 방식이 아니라, 데이터를 먼저 적재한 후 여러 세션이 각자의 테이블과 인덱스에 동시에 접근하는 방식이다. 다중 테이블 자체가 시간에 따른 성능 저하를 일으키는 것은 아니다. 테이블 수, 데이터 크기, 읽기/쓰기 비율, 동시 세션 수를 고정하면 steady-state를 측정할 수 있으며, 이때 TPS 저하는 숨겨야 할 도구 결함이 아니라 원인을 분석해야 할 측정 결과다.

이 프로젝트는 SLOB를 그대로 이식하지 않고, **독립 데이터셋·사전 적재·고정 working set·동시 세션·SELECT/UPDATE 비율 제어** 원칙만 가져온다.

### 2.2 상세 발견

- SLOB 1의 기본 모델은 각 schema user가 자신의 테이블과 인덱스에 SQL을 실행해 애플리케이션 데이터 공유를 줄이는 구조다. 설정 시 데이터를 생성하고, 실행 시 reader/writer 세션을 동시에 띄운다[1].
- SLOB 2는 기본적으로 세션이 private schema의 자체 테이블·인덱스를 사용한다고 명시한다. `UPDATE_PCT`, `RUN_TIME`, `SCALE`, `WORK_UNIT`, 동시 적재 설정을 제공하며, 공유 데이터 접근은 기본이 아니라 별도 옵션이다[2].
- PostgreSQL용 pgio도 같은 원칙을 사용한다. 예를 들어 schema 32개와 schema당 thread 8개면 총 256개 세션이 동시에 실행된다. 적재 단계와 측정 단계가 분리되어 있다[3].
- SLOB의 physical I/O 시험과 logical I/O 시험은 캐시 조건이 다르다. working set을 크게 한다고 physical I/O가 보장되는 것은 아니므로 DB 통계와 OS I/O 통계로 실제 physical read/write를 확인해야 한다[1][3].
- Oracle은 benchmark의 ramp-up에서 연결, 캐시 초기화, 초기 parse를 마친 후 steady-state를 측정하고, ramp-down에서 리소스를 정리하도록 안내한다[4].

### 2.3 이 프로젝트에 적용할 기준

- **순차 실행 금지**: 테이블 1을 테스트한 뒤 테이블 2를 테스트하는 방식은 사용하지 않는다.
- **준비와 측정 분리**: DDL, TRUNCATE, 정확한 행 수 적재, ID 범위 조회는 측정 시작 전에 완료한다.
- **고정 할당**: 각 워커는 실행 동안 하나의 테이블에 고정한다. 트랜잭션마다 테이블을 순환하지 않는다.
- **고정 비교 조건**: 동시성 단계를 비교할 때 테이블 수와 테이블당 행 수를 유지해 총 working set이 바뀌지 않게 한다.
- **읽기/쓰기 고정**: steady-state 비교용 `read-write` 모드는 기존 행에 대한 SELECT와 UPDATE만 사용한다.
- **증가/감소 워크로드 분리**: `insert-only`, `mixed`, `delete-only`는 각각 증가형·혼합 증가형·소모형 시험으로 표시하고 고정 데이터셋 시험과 직접 비교하지 않는다.
- **성능 저하 기록**: 응답 시간 상승과 TPS 하락을 임의로 보정하지 않는다. 클라이언트 왜곡과 DB 병목을 구분할 근거를 함께 수집한다.

## 3. 아키텍처 결정

### 3.1 독립 테이블 모델

한 테스트 사용자/schema 안에 독립 테이블을 만든다. SLOB의 private schema 모델을 참고하되, 사용자를 여러 개 만들지는 않는다.

- `--table-count 1`: 기존 `load_test` 및 관련 객체 이름을 사용한다. 하위 호환용 기본값이다.
- `--table-count N>1`: `load_test_0001`부터 `load_test_NNNN`까지 생성한다.
- Oracle/Tibero/DB2는 테이블별 시퀀스를 사용한다. PostgreSQL은 테이블별 BIGSERIAL, 그 외 DBMS는 테이블별 identity/auto-increment를 사용한다.
- PK와 보조 인덱스 이름에도 같은 번호를 붙여 충돌을 방지한다.
- Oracle, PostgreSQL, MySQL, Tibero의 명시적 hash partition DDL은 제거한다.
- Oracle의 기본 tablespace는 `IOPS_DATA`로 하고 `--tablespace`로만 다른 값을 허용한다. 새 테스트 사용자의 default tablespace와 quota도 `IOPS_DATA`로 설정한다.
- 테이블 이름과 tablespace는 검증된 식별자만 사용한다. 임의 SQL 식별자를 그대로 연결하지 않는다.

기본값을 1로 두는 것은 기존 스키마와 실행 습관을 보호하기 위한 결정이다. 다중 테이블 성능 비교의 표준 프로파일은 명시적으로 `--table-count 16`을 사용한다.

### 3.2 워커 할당

```text
tableIndex = (workerId - 1) % tableCount
```

- 모든 워커는 같은 warmup/measurement 경계와 종료 시각을 공유한다. ramp-up 동안의 순차 시작은 측정에서 제외한다.
- `thread-count < table-count`이면 일부 테이블이 쉬므로 실행을 거부한다.
- `thread-count`가 `table-count`로 나누어떨어지지 않으면 허용하되, 테이블별 워커 수와 처리량을 결과에 기록한다.
- 가장 낮은 공유 수준의 baseline은 테이블당 워커 1개다. 테이블당 2/4/8개 워커는 공유 데이터 경합을 의도적으로 늘리는 시험이다.
- 전체 `target-tps`는 기존처럼 전역 상한으로 유지한다. 테이블별 독립 TPS 상한으로 해석하지 않는다.

### 3.3 ID 범위와 사전 적재

측정 전 테이블별로 `COUNT(*)`, `MIN(ID)`, `MAX(ID)`를 한 번만 읽는다. 측정 중인 워커의 주기적 `MAX(ID)` 조회는 제거한다.

- `--preload-rows N`: Java가 지정한 명시적 ID 1..N으로 테이블마다 정확히 N개의 dense ID 행을 준비한다. 시퀀스의 연속성에 의존하지 않는다.
- `--prepare-only`: schema와 데이터만 준비하고 부하 없이 종료한다.
- 테이블이 비어 있으면 batch로 N개를 적재하고, 이미 정확한 dense N개가 있으면 재사용한다. 두 경우 모두 runtime sequence/identity의 다음 값을 `N+1`로 맞춘다.
- 그 외 행 수나 ID 분포이면 `--truncate` 또는 기존 데이터 사용 여부를 명확히 하도록 실패시킨다. 암묵적으로 기존 테이블을 DROP하지 않는다.
- 적재 처리량과 측정 TPS를 분리한다. 준비 시간은 post-warmup TPS에 포함하지 않는다.
- `mixed`의 새 INSERT는 해당 실행의 초기 읽기 ID 범위에 추가하지 않는다. 다음 실행의 준비 단계에서 다시 통계를 읽는다.
- `select-only`, `update-only`, `delete-only`, `mixed`는 모든 대상 테이블에 기존 행이 있어야 시작한다. 빈 테이블에서 miss만 발생시키며 종료를 기다리지 않는다.
- `read-write`는 여기에 더해 모든 테이블의 dense ID를 요구한다. 그 외 mode의 비연속 ID는 허용하되 miss를 기록한다.
- DELETE로 생긴 빈 ID와 조회/수정 미스를 성공 트랜잭션으로 세지 않고 별도 `miss` 지표로 남긴다.

### 3.4 고정 데이터셋 `read-write` 모드

새 `WorkMode.READ_WRITE`를 추가한다.

- `--update-pct 0`: SELECT 100%.
- `--update-pct 20`: 기본값. UPDATE 20%, 나머지는 SELECT.
- `--update-pct 100`: UPDATE 100%.
- INSERT와 DELETE는 실행하지 않으므로 측정 중 행 수가 변하지 않는다.
- dense ID가 확인된 기존 데이터가 필요하다. 빈 테이블에서 대기하며 반복하지 않고 준비 오류로 종료한다.
- 단일 행 PK 접근을 공통 SQL로 사용한다. SLOB의 block 단위 `WORK_UNIT`을 DBMS마다 동일하다고 주장하지 않는다.

### 3.5 측정 단계

```text
PREPARE → WARMUP [ RAMP-UP → 전체 워커 가동 ] → RUNNING → RAMP-DOWN
```

- schema 생성과 사전 적재 후 `PerformanceCounter`의 측정 시계를 시작한다.
- ramp-up은 warmup 안의 하위 단계다. WARMUP 중에는 일부 워커만 가동될 수 있지만, RUNNING 시작 전에 ramp-up을 끝내 모든 테이블을 동시에 가동한다.
- `ramp-up > warmup`이면 전체 테이블 동시 가동 전에 측정이 시작되므로 실행을 거부한다.
- warmup 이후의 TPS와 latency는 기존 `postWarmup` 원칙을 유지한다.
- 종료 시 진행 중인 트랜잭션을 마무리하고 커넥션과 executor를 정리한다.
- HikariCP `autoCommit=false`와 명시적 commit/rollback 제약은 유지한다.

## 4. 성능 저하 질문에 대한 답

**여러 테이블에 연속으로 부하를 준다고 성능이 점점 느려지는 것은 아니다.** 순차가 아니라 동시에 고정 부하를 주는 설계이므로 테이블 순서에 따른 cache 상태 차이와 후반 테이블의 측정 시간 부족을 피한다.

다만 아래 변화는 실제로 후반 성능을 떨어뜨릴 수 있다.

| 관측 현상 | 확인할 원인 | 판별 자료 |
|---|---|---|
| INSERT 계열에서 후반 TPS 하락 | 행·인덱스 증가, redo, checkpoint, 공간 할당 | 테이블 크기, redo 크기, DBWR/LGWR wait, storage 지연 |
| SELECT/UPDATE가 느려짐 | working set과 cache 경계, physical I/O 증가 | logical/physical reads, cache hit, `iostat`, 관련 wait |
| 특정 테이블만 느려짐 | 워커 수 불균형, lock, hot block/row | 테이블별 TPS/error/miss, session wait, lock 통계 |
| 전체 TPS가 주기적으로 출렁임 | checkpoint, vacuum, GC, connection 재생성 | DB 이벤트와 클라이언트 GC/pool 지표의 시간 상관 |
| 도구만 느려지고 DB는 한가함 | 클라이언트 CPU/GC, RNG, pool 경합, 측정 코드 | client CPU/GC, Hikari active/pending, DB active session |
| `mixed`/`delete-only` 후반 미스 증가 | 데이터 증가 또는 소멸, ID 공백 | 행 수, miss, 실제 영향 행 수 |
| RAC 한 노드만 포화 | service 분배와 affinity | `GV$` 세션/통계, 노드별 CPU/I/O, service 연결 수 |

따라서 “TPS가 일정해야 한다”를 도구의 유일한 정상 조건으로 삼지 않는다. 도구가 보장해야 할 것은 **고정된 동시성·데이터·작업 비율과 정확한 측정**이다. 달성 TPS가 하락하면 그것이 DB의 실제 병목인지, 도구가 만든 왜곡인지 위 자료로 판정한다.

## 5. 결과와 관측 항목

- 설정: 테이블 수, 테이블당/총 행 수, 워커 수, 테이블별 워커 수, update 비율, tablespace, warmup/ramp-up.
- 전체: TPS, P50/P95/P99, operation 수, error, miss, connection 재생성.
- 테이블별 요약: 할당 워커 수, 완료 트랜잭션, error, miss. 시계열은 전체 값을 유지해 결과 파일 크기를 제한한다.
- Oracle: logical/physical reads, redo, top waits, active sessions, 노드별 통계. 부하용 `LOADTEST`가 아니라 기존 관측용 관리자 계정으로 읽기 전용 조회한다.
- OS: CPU, run queue, `iostat -x`, 메모리, 클라이언트 GC.
- AWR/ASH는 사용권이 확인된 경우에만 수집한다. 그렇지 않으면 `GV$SYSSTAT`, `GV$SYSTEM_EVENT`, `GV$SESSION_WAIT` 등 허용된 동적 성능 뷰와 OS 지표를 사용한다.

## 6. Oracle 26ai 우선 실행 계획

### 6.1 실행 조건

- 대상: `192.168.0.121`, `192.168.0.122`.
- 다른 DBMS 실서버 시험은 Oracle 기능·안정성 검증이 끝난 후 진행한다.
- `multi-grok` pane에는 비밀번호 없이 읽기 전용 분석/검토를 맡기고, 부모 세션이 출력과 상태를 모니터링한다.
- 비밀번호는 문서, 스크립트, Git, pane 프롬프트, 결과 파일에 저장하지 않는다.
- Git은 로컬 커밋만 수행하고 push 등 온라인 작업은 수행하지 않는다.

### 6.2 사전 점검

1. 두 노드의 Oracle 26ai 버전, instance/database 이름, RAC 여부, PDB와 service를 확인한다.
2. `IOPS_DATA`의 존재, 같은 PDB에서의 가시성, 여유 공간, datafile 위치를 확인한다.
3. SGA/buffer cache와 여유 공간을 근거로 테이블당 행 수를 정한다. 임의의 대용량 값을 먼저 지정하지 않는다.
4. RAC 같은 PDB라면 사용자는 한 번만 만든다. 독립 DB라면 각각 별도 baseline으로 취급한다.
5. 대상 PDB에 새 로컬 사용자 `LOADTEST`를 만든다. 이미 있으면 DROP하지 않고 중단한다.
6. `CREATE SESSION`, `CREATE TABLE`, `CREATE SEQUENCE`와 계산된 `IOPS_DATA` quota만 부여한다. DBA 권한과 `UNLIMITED TABLESPACE`는 부여하지 않는다.
7. `LOADTEST`의 default tablespace는 `IOPS_DATA`로 설정하고, 실제 JDBC는 확인된 service name을 사용한다.
8. Application Continuity와 driver/SQL 재시도 설정을 확인한다. replay 가능성이 있는 `NEXTVAL/CURRVAL` 및 `full` 트랜잭션의 중복 실행 여부를 baseline 전에 검증하고, service 설정은 임의로 변경하지 않는다.
9. 부하 계정과 관측 계정을 분리한다. `LOADTEST`에는 카탈로그/GV$ 권한을 추가하지 않고, 기존 관리자 계정의 읽기 전용 조회와 기존 OS 계정의 `iostat`를 사용한다.

### 6.3 단계별 시험

| 단계 | 조건 | 목적 |
|---|---|---|
| Smoke | 테이블 4개, 워커 4개, 테이블당 1,000행 | DDL, sequence, CRUD, truncate, 결과 검증 |
| 전 모드 기능 | 같은 소규모 데이터; DELETE 계열은 매번 재준비 | 7개 mode의 테이블 할당과 정확성 확인 |
| 동시성 baseline | 테이블 16개, 워커 16/32/64/128개 | 테이블당 1/2/4/8 워커 확장성 |
| 읽기/쓰기 | `update-pct` 0/20/100 | logical/physical read와 redo 부하 분리 |
| 안정성 | 고정 데이터, 워커 64개, update 20%, 30분 | 후반 성능 저하와 주기적 병목 확인 |
| 노드/RAC | 노드별 직접 접속 후 확인된 RAC service 접속 | 노드 차이와 service 분배 확인 |

초기 baseline은 warmup 60초, 측정 300초로 한다. 동시성을 바꿔도 테이블 수와 테이블당 행 수는 고정한다. 각 run의 min/max pool 크기는 워커 수에 맞춰 고정하고 실행 중 변경하지 않는다. physical I/O 시험과 logical I/O 시험을 구분하고, 공유 buffer cache를 무단으로 flush하지 않는다.

### 6.4 수락 기준

- `java/build.sh`가 성공하고 생성 JAR의 `--help`, `--version`, `--print-ddl`이 동작한다.
- 요청한 모든 테이블과 테이블별 ID 생성 객체가 만들어지고, Oracle/PostgreSQL/MySQL/Tibero DDL에 명시적 hash partition이 없다.
- `read-write`에서 준비된 행 수가 측정 전후로 같고, error와 miss가 0이다.
- 모든 테이블에 워커가 배정되고 테이블별 누적 트랜잭션이 기록된다.
- SELECT/UPDATE의 실제 반환/영향 행이 없는 경우를 성공으로 세지 않는다.
- 같은 조건을 최소 3회 반복해 결과와 서버 지표를 비교한다.
- 30분 시험에서 처음 5분과 마지막 5분의 median TPS/P95를 보고한다. TPS 10% 하락은 조사 경고 기준이며 SLOB 공식 기준은 아니다.
- 하락이 있어도 부하 조건과 측정이 정확하면 도구 실패로 단정하지 않고, DB 병목과 클라이언트 왜곡을 구분해 결론을 남긴다.
- Oracle 수락 전 다른 DBMS 실서버 시험으로 넘어가지 않는다.

### 6.5 Oracle 실행 결과

- 전용 사용자 `LOADTEST`를 `PROD/PDB1`에 최소 권한과 8GB quota로 생성하고, 16개 테이블에 각 250,000행을 준비했다. 모든 테이블은 `IOPS_DATA`의 비파티션 테이블이다.
- 전 7개 mode를 실행했고 SQL error는 0이었다. DELETE와 ID 공백에 따른 miss는 error와 분리해 기록했다.
- 16 테이블, 400만 행, 64 워커, UPDATE 20%, warmup 60초, 측정 1,800초 시험에서 총 4,178,071 트랜잭션, post-warmup 2,195.02 TPS, error/miss 0, active tables 16/16을 기록했다. 측정 후에도 각 테이블의 `COUNT/MIN/MAX`는 `250000/1/250000`이었다.
- 처음 5분 median TPS는 3,116.19, 마지막 5분은 1,965.79로 36.92% 하락했다. median P95는 23.4ms에서 56.8ms로 142.74% 증가했다.
- AWR snapshot 269~270(14.27분)의 주요 대기는 `log file sync` 4,631.5초/14.57ms와 `db file sequential read` 3,612.8초/12.18ms였다. DB Time의 Commit 33.2%, User I/O 26.6%, Cluster 15.8%, DB CPU 23.7%로 확인됐다.
- 마지막 5분 `rac121`은 physical reads가 84,976 증가했고, `log file sync`와 `db file sequential read`의 누적 대기 시간이 각각 1,372.03초, 1,229.43초 증가했다. 같은 구간 부하 중 CPU idle은 2% 미만이고 주요 디스크 사용률은 약 55~62%, await는 약 5~7ms였다. 클라이언트는 Full GC 0과 stable heap을 유지했다.
- 따라서 이번 하락은 다중 테이블 자체가 아니라 부하가 집중된 DB 노드의 commit/physical I/O와 RAC 대기로 판단한다. 코드나 DB 설정을 바꾸지 않고 원시 로그를 남겼다.
- 안정성 시험의 64개 세션은 모두 `PROD1`에 연결됐다. `PROD2`는 별도 직접 접속으로 검증했으므로, 이 결과를 RAC 양 노드 균형 시험으로 해석하지 않는다.

증거 로그: `java/logs/oracle-rw-stability-30m.console.log`, `java/logs/oracle-rw-stability-30m.json`, `java/logs/oracle-stability-269-270.awr.log`, `java/logs/oracle-final5-db-before.log`, `java/logs/oracle-final5-db-after.log`, `java/logs/oracle-rac121-final5-iostat.log`.

### 6.6 SQL Server 실행 결과

- SQL Server 2025 `PROD/dbo`에서 `sqluser`로 검증했다. 권한과 기본 스키마가 변경된 상태를 확인한 뒤 사용자 승인으로 `db_owner`와 `dbo`를 복구했다.
- 4개 테이블과 16개 테이블 모두 비파티션 독립 테이블이며, 각각 1,000/10,000개의 dense ID와 다음 identity 1001/10001을 확인했다.
- 전 7개 mode에서 SQL error 0을 확인했다. 16개 테이블, 각 10,000행 기준 16/32/64 워커 결과는 각각 63,604/67,926/68,282 트랜잭션, 1,595.10/1,802.62/1,762.30 TPS, error/miss 0이다.
- 64 워커 30분 시험에서 총 4,239,562 트랜잭션, post-warmup 2,150.46 TPS, error/miss 0, active tables 16/16을 기록했다. 모든 테이블의 `COUNT/MIN/MAX`는 `10000/1/10000`으로 유지됐다.
- 처음 5분 median TPS는 1,654.18, 마지막 5분은 1,947.42로 17.73% 상승했다. median P95는 8.37ms에서 10.55ms로 26.05% 증가했지만 처리량은 향상됐다.
- 서버 전체 누적 DMV에서는 `WRITELOG` 대기와 데이터/로그 파일의 write stall 증가가 확인됐다. 이 값은 테스트 세션만의 수치가 아니므로 단일 원인으로 단정하지 않는다. 클라이언트는 Full GC 0, connection 재생성 0을 기록했다.

증거 로그: `java/logs/sqlserver-rw-stability-30m.console.log`, `java/logs/sqlserver-rw-stability-30m.json`, `java/logs/sqlserver-stability-dmv-before.log`, `java/logs/sqlserver-stability-dmv-after.log`.

### 6.7 Tibero 실행 결과

- `192.168.0.158:8629/TPROD`의 Tibero 6 FS07_PS04(build 303662)에서 `app` 사용자로 검증했다. 필요한 테이블/시퀀스 권한이 있고 기본 tablespace는 `IOPS_DATA`다.
- 새로 만든 4개와 16개 테이블은 모두 비파티션 독립 객체다. 테이블마다 각각 1,000/10,000개의 dense ID, 다음 sequence 값 1001/10001, PK와 보조 인덱스를 확인했다.
- 전 7개 mode에서 SQL error와 verification failure는 0이었다. `mixed`의 miss 5건과 `delete-only`의 miss 998건은 이미 삭제된 ID를 난수로 다시 선택한 경우로, SQL error와 구분한다. `read-write`는 모든 실행에서 miss 0이다.
- 16개 테이블, 각 10,000행 기준 16/32/64 워커 결과는 각각 78,767/95,794/91,946 트랜잭션, 1,387.50/1,473.64/1,469.40 TPS, median이 아닌 전체 P95 4.88/5.53/5.83ms, error/miss 0, active tables 16/16이다. 32에서 64 워커로 늘려도 처리량은 늘지 않았다.
- 64 워커, UPDATE 20%, warmup 60초, 측정 1,800초 시험에서 총 2,363,364 트랜잭션, post-warmup 977.14 TPS, error/miss 0, active tables 16/16, connection 재생성 0을 기록했다. 시험 후 모든 테이블의 `COUNT/MIN/MAX`는 `10000/1/10000`으로 유지됐다.
- 기존 SQL Server와 같은 구간 계산법으로 처음 5분 median TPS는 1,203.45, 마지막 5분은 888.00으로 26.21% 하락했다. median P95는 5.40ms에서 4.12ms로 23.70% 감소했다. 처리량 하락이 후반 레이턴시 악화로 이어지지는 않았다.
- 여기서 구간 TPS는 JSON `realtimeTps` 필드가 아니라 연속 모니터 표본의 `totalTransactions` 증가분을 실제 `elapsedSeconds` 차이로 나눈 값이다. P95도 같은 구간 표본에서 계산한다. 따라서 콘솔의 전체 Average TPS 977.16 및 전체 P95 4.17ms, JSON의 `realtimeTps` median과 구분한다.
- 수집한 서버 전체 누적 대기의 증가분은 `WE_LOG_FLUSH_COMMIT` 427,039회/1,551,879 `TIME_WAITED`, `WE_JC_REDO_WRITE` 315,366회/737,386, `WE_JC_DBWR_WRITE_OS` 327,317회/778,494다. 서버 전체 값이므로 테스트만의 단일 원인으로 단정하지 않는다. Tibero 6의 이벤트 이름 열은 Oracle의 `EVENT`가 아닌 `NAME`이다.
- 클라이언트는 Full GC 0, median CPU 114.40%(8 CPU 환경에서 약 1.14 core), 최대 120.17%로 CPU 포화가 아니었다. 현재 하락의 원인을 캐시나 특정 DB 대기 하나로 단정하지 않으며 반복 시험이 필요하다.
- 번들 Tibero 7.2 드라이버가 Tibero 6 서버에 직접 접속돼 `JDBC-12030`과 자동 fallback 조건은 발생하지 않았다. 별도 강제 호출에서는 내장 JAR 추출, child-first 로딩, service-name→SID 변환, Tibero 6 물리 연결의 `SELECT 1`, `autoCommit=false`와 풀 종료를 확인했다. 자동 조건 발동 자체는 미검증으로 남긴다.

증거 로그: `java/logs/tibero-rw-stability-30m.console.log`, `java/logs/tibero-rw-stability-30m.json`, `java/logs/tibero-stability-dmv-before.log`, `java/logs/tibero-stability-dmv-after.log`, `java/logs/tibero-stability-data-after.log`, `java/logs/tibero-stability-client-gc.log`, `java/logs/tibero-stability-client-cpu.log`, `java/logs/tibero6-forced-fallback-pool.log`.

### 6.8 MySQL 실행 결과

#### 디스크 이동 전 기준 측정

- `192.168.0.123:3306/prod`의 MySQL 8.4.5-commercial에서 `app` 사용자로 검증했다. 기존 `prod`의 다른 테이블은 변경하지 않았다. 모든 테스트 테이블은 InnoDB이며 어댑터의 풀 최대 크기는 32다.
- 새로 만든 4개와 16개 테이블은 비파티션 독립 객체다. 테이블마다 각각 1,000/10,000개의 dense ID, 다음 auto-increment 1001/10001, PK와 보조 인덱스를 확인했다. `information_schema`의 이전 auto-increment 표시는 세션 `information_schema_stats_expiry=0`으로 해제한 뒤 실제 값이 맞는지 확인했다. 16 테이블 `full` 실행 1,686 트랜잭션에서 generated key 검증과 SQL error/verification failure 0도 확인했다.
- 전 7개 mode에서 SQL error와 verification failure는 0이었다. `delete-only` miss 332건과 `mixed` miss 7건은 이미 삭제된 ID를 난수로 다시 선택한 경우다. `read-write`는 error/miss 0이고 실행 후에도 `COUNT/MIN/MAX=1000/1/1000`을 유지했다.
- 16개 테이블, 각 10,000행 기준 16/32/64 워커 결과는 각각 38,617/50,488/44,385 트랜잭션, post-warmup 769.38/878.88/613.66 TPS, 전체 P95 17.39/17.99/16.39ms, error/miss 0, active tables 16/16이다. 64 워커의 실제 최대 풀은 32였다.
- 64 워커, UPDATE 20%, warmup 60초, 측정 1,800초 시험에서 총 1,614,821 트랜잭션, post-warmup 839.42 TPS, 전체 P95 16.40ms, error/miss/connection 재생성 0, active tables 16/16을 기록했다. 시험 후 모든 테이블의 `COUNT/MIN/MAX`는 `10000/1/10000`으로 유지됐다.
- 기존 SQL Server·Tibero와 같은 구간 계산법으로 처음 5분 median TPS는 901.79, 마지막 5분은 742.02로 17.72% 하락했다. median P95는 27.58ms에서 18.40ms로 33.28% 감소했다. 구간 TPS는 `realtimeTps`의 median이 아니라 non-warmup 연속 표본의 `totalTransactions` 증가분을 실제 `elapsedSeconds` 차이로 나눈 값이며, 처음은 종료 시각 360초 미만, 마지막은 1,560초 초과 구간을 사용한다.
- VM은 8 CPU와 23GB 메모리였고 약 19.8GB 사용 가능, swap 사용 0이었다. InnoDB 버퍼 풀 16GB에 비해 16개 테스트 테이블의 데이터·인덱스는 약 66MB였다. 전후 `Innodb_buffer_pool_read_requests`는 7,213,162 증가한 반면 물리 `Innodb_buffer_pool_reads`는 1만 증가했고 `Innodb_buffer_pool_wait_free=0`이므로 메모리 부족으로는 설명되지 않는다.
- `log_bin=1`, `sync_binlog=1`, `innodb_flush_log_at_trx_commit=1`이었다. 서버 전체 누적 지표의 전후 증가분은 `Innodb_os_log_fsyncs` 361,566회, `wait/io/file/innodb/innodb_log_file` 1,138,886 waits/1,466.768초, `innodb_data_file` 167,520 waits/88.187초다. 시험 중 `sdb` 표본의 쓰기 응답은 약 1.6ms, 사용률은 80~88%였다. 커밋 동기화가 주요 후보지만 서버 전체 값이므로 binlog를 포함한 각 요소의 단독 기여도는 단정하지 않는다.
- 클라이언트는 Full GC 0, median CPU 120.97%, 최대 125.63%였고 서버 `mysqld`는 median 35.20%, 최대 52.30%였다. 양쪽 모두 8 CPU 환경이므로 CPU 포화도 아니다. 내구성이나 DB 설정은 변경하지 않았다.

증거 로그: `java/logs/mysql-rw-stability-30m.console.log`, `java/logs/mysql-rw-stability-30m.json`, `java/logs/mysql-stability-status-before.log`, `java/logs/mysql-stability-status-after.log`, `java/logs/mysql-stability-data-after.log`, `java/logs/mysql-stability-resource-check.log`, `java/logs/mysql-stability-io-check.log`, `java/logs/mysql-stability-client-gc.log`, `java/logs/mysql-stability-client-cpu.log`, `java/logs/mysql-stability-server-cpu.log`.

#### Proxmox 디스크 이동 후 비교 측정

- 같은 VM과 MySQL 설정에서 16 테이블, 64 워커, 32 풀, UPDATE 20%, warmup 60초, 측정 1,800초를 반복했다. `log_bin=1`, `sync_binlog=1`, `innodb_flush_log_at_trx_commit=1`, 16GB 버퍼 풀과 16개 테이블이 그대로인 것을 실행 전에 확인했다.
- 총 1,472,650 트랜잭션, post-warmup 589.94 TPS, 전체 P95 18.29ms, error/miss/connection 재생성 0, active tables 16/16이었다. 측정 후 모든 테이블의 `COUNT/MIN/MAX`도 `10000/1/10000`으로 유지됐다.

| 지표 | 이동 전 | 이동 후 | 변화 |
|---|---:|---:|---:|
| Post-warmup TPS | 839.42 | 589.94 | -29.72% |
| 전체 P95 | 16.40ms | 18.29ms | +11.53% |
| 처음 5분 median TPS | 901.79 | 647.32 | -28.22% |
| 마지막 5분 median TPS | 742.02 | 474.68 | -36.03% |
| 처음 5분 median P95 | 27.58ms | 14.95ms | -45.79% |
| 마지막 5분 median P95 | 18.40ms | 13.63ms | -25.92% |

- 이동 후 시험 안에서도 처음 대비 마지막 5분 median TPS는 26.67% 하락하고 median P95는 8.83% 감소했다. 초기 워밍업의 큰 처리량이 측정 구간 전체로 이어지지 않았으므로 총 트랜잭션만으로 판단하지 않고 post-warmup 값을 비교한다.
- 서버 전체 `innodb_log_file` 대기의 평균은 1.288ms에서 0.797ms로, `innodb_data_file`은 0.526ms에서 0.215ms로 낮아졌다. 로그 파일 대기 총증가분도 1,466.768초에서 838.101초로 줄었다. 저장소 대기 개선에도 처리량이 하락했으므로 디스크만으로 결과를 설명할 수 없다.
- 이동 후 전체 `iostat`에서 `sdb` median 쓰기 응답은 1.38ms, median 사용률은 65.01%, 최대 사용률은 99.96%였다. 이동 전에는 짧은 표본만 수집했으므로 median을 직접 비교하지 않는다. 이동 후 클라이언트 median CPU는 117.90%, 서버는 19.73%였고 Full GC 0이었다.
- 따라서 이번 한 번의 이동 전후 비교로 MySQL 엔진이나 새 디스크가 느리다고 단정하지 않고, 같은 32 풀 조건으로 300초 실행을 3회 반복하면서 InnoDB와 binlog 대기를 함께 수집했다. 그 결과는 다음 절에 기록한다.
- 당시 `binlog_group_commit_sync_delay=0`, `binlog_group_commit_sync_no_delay_count=0`, `binlog_format=ROW`, `innodb_flush_method=O_DIRECT`, `innodb_use_fdatasync=1`, `innodb_doublewrite=ON`이었다. 후속 시험에서는 완전 동기화를 유지한 그룹 커밋 후보를 비교하고, 내구성 완화는 별도 승인과 원복 조건으로만 스크리닝했다. 완화 결과는 완전 동기화 조건과 동등한 결과로 해석하지 않는다.

비교 증거 로그: `java/logs/mysql-postmove-rw-stability-30m.console.log`, `java/logs/mysql-postmove-rw-stability-30m.json`, `java/logs/mysql-postmove-status-before.log`, `java/logs/mysql-postmove-status-after.log`, `java/logs/mysql-postmove-data-after.log`, `java/logs/mysql-postmove-server-iostat.log`, `java/logs/mysql-postmove-client-gc.log`, `java/logs/mysql-postmove-client-cpu.log`, `java/logs/mysql-postmove-server-cpu.log`, `java/logs/mysql-postmove-tuning-baseline.log`.

#### 반복 A/B 튜닝 시험

같은 16 테이블·각 10,000행·64 워커·UPDATE 20%·warmup 60초·측정 300초로 17개 실행을 완료했다. `root` 관리자만 GLOBAL 설정을 바꾸고 부하 계정 `app`의 권한은 변경하지 않았다. 모든 실행에서 error/miss/verification failure 0, active tables 16/16을 확인했다. 총 트랜잭션에는 초기 warmup 급증이 포함되므로 post-warmup TPS를 사용하고, non-warmup 시계열의 연속 표본 증가분으로도 같은 경향을 확인했다.

완전 동기화(`sync_binlog=1`, `innodb_flush_log_at_trx_commit=1`) 결과는 다음과 같다. 반복 1회 항목은 스크리닝 결과다.

| 구성 | 반복 | Median post-warmup TPS | TPS 범위 | Median P95 |
|---|---:|---:|---:|---:|
| pool 32, delay 0/count 0 (기준선) | 3 | 1,004.14 | 1,002.49~1,078.38 | 18.26ms |
| pool 48, delay 0/count 0 | 1 | 1,199.92 | 1,199.92 | 14.18ms |
| pool 64, delay 0/count 0 | 3 | 1,312.20 | 971.69~1,315.39 | 16.48ms |
| pool 32, delay 1000µs/count 0 | 3 | 1,077.41 | 762.53~1,128.39 | 17.25ms |
| pool 32, delay 10000µs/count 64 | 1 | 605.36 | 605.36 | 22.93ms |
| pool 32, delay 10000µs/count 0 | 1 | 546.58 | 546.58 | 20.17ms |

- 풀 64는 기준선보다 median TPS가 30.68% 높고 median P95는 9.73% 낮았다. 다만 한 번은 971.69 TPS로 기준선 아래였으므로 고정 개선폭으로 일반화하지 않는다. 풀 48은 1회만 측정했다.
- 1ms 그룹 커밋 지연은 median TPS 7.30% 향상에 그쳤고 반복 편차가 컸다. 10ms 지연은 두 건수 조건 모두 처리량이 낮고 P95가 높아 채택하지 않는다.
- 기준선의 binlog 파일 대기 평균은 실행별 2.095~2.198ms였고, 1ms 지연에서는 1.800~1.861ms로 낮아졌다. 대기 감소가 같은 비율의 TPS 향상으로 이어지지는 않았다.
- `sdb`의 실행별 median을 다시 집계하면 기준선은 쓰기 응답 1.71ms/사용률 85.40%, 풀 64는 2.14ms/91.96%였다. 풀 확대는 처리량을 높였지만 저장소 포화도 함께 증가시켰다.

내구성 완화는 모두 pool 32, delay 0/count 0에서 1회씩 측정한 스크리닝이다.

| `innodb_flush_log_at_trx_commit` / `sync_binlog` | Post-warmup TPS | P95 |
|---|---:|---:|
| 2 / 1 | 650.17 | 7.36ms |
| 1 / 0 | 827.08 | 4.91ms |
| 1 / 1000 | 585.45 | 5.18ms |
| 2 / 0 | 835.46 | 0.98ms |
| 2 / 1000 | 712.28 | 1.00ms |

- SELECT/UPDATE를 포함한 트랜잭션 P95는 크게 낮아졌지만 지속 TPS는 기준선 median보다 낮았다. 완화 설정은 내구성이 낮으므로 완전 동기화 결과와 동등 조건의 개선으로 제시하지 않는다.
- 풀 시험에만 `MySQLAdapter.MYSQL_MAX_POOL_SIZE`를 임시로 64로 바꿔 빌드했고, 시험 후 소스와 JAR을 32로 복원해 `java/build.sh`에 성공했다. 후속 0.2.8에서는 하드 상한을 제거하고 기본값 32만 유지하면서 명시한 풀 크기를 허용한다.
- 종료 후 `sync_binlog=1`, `innodb_flush_log_at_trx_commit=1`, delay 0/count 0을 확인했다. 16개 테이블의 `COUNT/MIN/MAX=10000/1/10000`과 다음 auto-increment 10001도 유지됐다. Proxmox 호스트 cache/controller 변경은 시험하지 않았다.
- 단기 결과만으로 풀 64를 채택하지 않고, 같은 JAR에서 요청 풀만 바꾼 32/64 ABAB 30분 검증을 추가로 수행했다. 결과는 다음 절과 같다.

증거 로그: `java/logs/mysql-ab-<case>-r<N>.json`, 같은 이름의 `.console.log`, `-status-before.log`, `-status-after.log`, `-iostat.log`, `java/logs/mysql-ab-original-settings.log`, `java/logs/mysql-ab-final-verify.log`, `java/logs/mysql-ab-restore-build.log`, `java/logs/mysql-ab-restore-pool32-check.console.log`.

#### 풀 32/64 ABAB 30분 검증

완전 동기화와 앞의 데이터·워커 조건을 유지하고 pool 32→64→32→64 순서로 각각 30분씩 실행했다. 네 실행 모두 같은 임시 JAR을 사용했고 `root`는 관리자 조회에만 사용했으며 `app` 권한은 변경하지 않았다. error/miss/verification failure 0, active tables 16/16이었다.

| 실행 | 총 트랜잭션 | Post-warmup TPS | P95 | 처음 5분 TPS/P95 | 마지막 5분 TPS/P95 |
|---|---:|---:|---:|---:|---:|
| pool 32 r1 | 2,136,892 | 963.18 | 15.81ms | 931.37 / 15.09ms | 1,133.44 / 15.50ms |
| pool 64 r1 | 2,761,818 | 1,191.34 | 15.01ms | 1,464.00 / 16.65ms | 994.05 / 15.27ms |
| pool 32 r2 | 2,246,714 | 1,034.89 | 14.52ms | 1,220.02 / 19.62ms | 1,106.09 / 16.18ms |
| pool 64 r2 | 2,558,339 | 1,089.94 | 14.97ms | 1,264.31 / 20.03ms | 1,129.22 / 16.33ms |

- 두 회차 median은 pool 32가 999.04 TPS/15.16ms, pool 64가 1,140.64 TPS/14.99ms다. pool 64의 전체 TPS는 14.17% 높지만 P95 차이는 1.14%에 불과하다.
- 처음 5분 median TPS는 pool 64가 26.82% 높지만, 마지막 5분은 1,119.77→1,061.63으로 5.19% 낮다. 회차별 전체 TPS 이익도 23.69%와 5.32%로 달라 단기 시험의 30.68% 향상은 재현되지 않았다. 마지막 5분 P95는 15.84ms와 15.80ms로 사실상 같다.
- 구간 TPS는 non-warmup 첫 행을 제외한 나머지 행들의 연속 `totalTransactions` 증가분을 실제 `elapsedSeconds` 차이로 나눈 median이다. 처음은 종료 시각 360초 미만, 마지막은 1,560초 초과다.

| 풀 | `sdb` median w_await | median aqu-sz | median 사용률 |
|---|---:|---:|---:|
| 32 | 1.395ms | 1.520 | 85.02% |
| 64 | 1.520ms | 1.690 | 89.39% |

- `iostat`의 첫 since-boot 표본은 제외했다. pool 64에서 저장소 사용률과 큐가 증가했고 binlog 파일 평균 대기도 pool 32의 2.225ms에서 2.252ms로 높아져, 연결을 늘려도 개별 동기화 비용은 줄지 않았다.
- 서버 CPU median은 pool 32가 34.97%, pool 64가 46.99%였고 클라이언트 Full GC는 모두 0이다. `max_connections=151`, 종료 시 `Max_used_connections=66`으로 연결 한도 자체는 병목이 아니었다.
- **기본 풀은 32를 유지하고 64는 명시할 때만 허용한다.** 전체 평균 이익이 후반 지속 처리량으로 이어지지 않으므로 기본값 확대보다 초기 급증 후 steady-state로 전환되는 저장소·체크포인트 동작을 먼저 분석해야 한다. Proxmox 호스트 cache/controller는 변경하지 않았다.
- 시험 후 소스와 JAR을 32로 복원하고 표준 빌드와 요청 풀 40 smoke를 확인했다. 전역 설정과 16개 테이블의 dense ID, 다음 auto-increment 10001도 그대로다.

증거 로그: `java/logs/mysql-long-pool{32,64}-r{1,2}.{json,console.log}`와 같은 접두사의 `-status-{before,after}.log`, `-iostat.log`, `-server-cpu.log`, `-client-cpu.log`, `-client-gc.log`, `java/logs/mysql-long-precheck.log`, `java/logs/mysql-long-final-verify.log`, `java/logs/mysql-long-restore-build.log`, `java/logs/mysql-long-restore-pool32-check.console.log`.

### 6.9 MySQL 풀 설정과 Oracle 물리 I/O 프로파일 (0.2.8)

#### MySQL 풀 설정

- MySQL 하드 상한 32를 제거하고 CLI 기본값만 32/32로 유지한다. `--max-pool-size 64`만 지정하면 최소값은 32, 최대값은 64가 되고, min/max를 명시하면 그 값을 그대로 적용한다. 다른 DB의 기본 min/max 100/200은 바꾸지 않는다.
- 실제 MySQL 실행에서 옵션 생략 시 32/32, max 64 지정 시 32/64, min/max 48 지정 시 48/48을 확인했다. max 64 실행은 Hikari `Pool: 64/64`까지 도달했고 세 실행 모두 error/miss 0, active tables 16/16이었다.

증거 로그: `java/logs/mysql-pool-default32.console.log`, `java/logs/mysql-pool-explicit48.console.log`, `java/logs/mysql-pool-explicit64.console.log`.

#### 외부 코드 검토와 프로파일 결정

- 공식 SLOB 2.5.4 배포 코드를 다운로드해 `runit.sh`, `setup.sh`, `slob.sql`, `simple.ora`를 검토했다[5]. `runit.sh`가 cache를 자동으로 줄이는 것이 아니라 `simple.ora`의 `db_cache_size=128M`처럼 DB 시작 설정에서 작은 cache를 사용함을 확인했다. 실행 중에는 일반 SELECT/UPDATE와 COMMIT을 사용하고, 적재 시에만 `APPEND`를 사용한다.
- 이 프로젝트는 이를 그대로 모방하지 않고 **물리 I/O 집중 프로파일**로 분리한다. DB cache나 내구성 파라미터는 자동으로 변경하지 않으며, runtime도 일반 버퍼 경로와 명시적 COMMIT을 유지한다.
- Oracle `--io-intensive`는 일반 `load_test`와 분리된 `io_test`를 사용한다. `PCTFREE 99`와 `MINIMIZE RECORDS_PER_BLOCK`으로 block-sparse layout을 만들고 기본 64행 범위 SELECT/UPDATE를 1 work unit으로 실행한다. `--work-unit 1..4096`을 지원하며 `read-write`에서만 허용한다. TPS는 개별 행이 아닌 work unit/sec다.

#### 실서버 검증과 오류 수정

- 처음에는 `MINIMIZE RECORDS_PER_BLOCK`을 빈 테이블에 적용해 `ORA-28603`이 발생했다. 초기화용 행 1개를 INSERT한 뒤 속성을 설정하고 즉시 TRUNCATE하도록 수정했고, print-DDL도 같은 순서로 맞췄다. 실패 후 남은 빈 테이블도 같은 초기화로 복구한다.
- 첫 실패로 생긴 0001/0002의 PK·보조 인덱스 누락도 발견해, 기존 `io_test` 재사용 시 `USER_CONSTRAINTS`와 `USER_INDEXES`를 확인하고 누락된 객체를 복구하도록 수정했다. 딕셔너리 컬럼은 DDL 키워드 `PCTFREE`가 아니라 `PCT_FREE`를 사용한다.
- 4개 테이블에 각 256개의 dense ID를 준비하고 다음 sequence 257, PCT_FREE 99, PK·보조 인덱스 4개씩을 확인했다. 세 실행 모두 error/miss/verification failure 0, active tables 4/4였다.

| Workload | 총 work unit | Post-warmup TPS | P95 | SELECT/UPDATE |
|---|---:|---:|---:|---|
| UPDATE 0% | 31,938 | 1,266.29 | 7.28ms | 31,938 / 0 |
| UPDATE 100% | 16,624 | 676.52 | 19.92ms | 0 / 16,624 |
| UPDATE 20% | 61,074 | 857.62 | 14.12ms | 48,734 / 12,340 |

- 실행 후에도 모든 테이블의 `COUNT/MIN/MAX=256/1/256`과 PCT_FREE 99가 유지됐다. cache 크기와 AWR은 변경하거나 수집하지 않았으므로, 이번 검증은 기능과 트랜잭션 정확성이며 physical I/O 발생량이나 SLOB와의 성능 동등성을 주장하지 않는다.

증거 로그: `java/logs/oracle-io-intensive-ddl.log`, `java/logs/oracle-io-prepare-fixed.console.log`, `java/logs/oracle-io-prepare-recover.console.log`, `java/logs/oracle-io-intensive-schema-check.log`, `java/logs/oracle-io-{select,update,mixed}-4t.{json,console.log}`, `java/logs/oracle-io-intensive-final-check.log`.

### 6.10 Cross-DB 물리 I/O 프로파일 확장 (0.2.9)

- `AbstractDatabaseAdapter`에 공통 범위 SELECT/UPDATE를 구현해 모든 DB가 같은 논리 work unit을 사용한다. Oracle의 sparse block layout은 유지하고, MySQL은 InnoDB `COMPACT`, 다른 DB는 `VARCHAR(4000)` 계열의 대형 행을 사용한다. `io_test` 적재 페이로드는 4,000자이며 일반 `load_test`의 500자와 DDL은 변경하지 않는다.
- MySQL의 정보 스키마 `ROW_FORMAT`은 `Compact`로 반환될 수 있어 재사용 검사를 `UPPER(ROW_FORMAT)='COMPACT'`로 수정했다. Oracle의 기존 `io_test`는 컬럼을 4,000으로 확장할 뿐 아니라 짧은 기존 페이로드도 LPAD로 4,000자로 맞춘다.
- 7개 DB의 `io_test` DDL을 생성해 대형 행과 식별자를 확인했다. MySQL·Oracle·SQL Server는 각 4개 테이블, 256개 dense ID와 4,000자 페이로드, 다음 ID 257을 실제로 확인했다. 모든 실행에서 error/miss/verification failure 0, active tables 4/4였다.

| DB | Workload | 총 work unit | Post-warmup TPS | P95 |
|---|---|---:|---:|---:|
| MySQL | UPDATE 0% | 56,514 | 1,904.16 | 0.76ms |
| MySQL | UPDATE 100% | 2,576 | 121.70 | 134.16ms |
| MySQL | UPDATE 20% | 14,869 | 595.13 | 61.38ms |
| Oracle | UPDATE 0% | 32,844 | 1,686.67 | 5.02ms |
| Oracle | UPDATE 100% | 20,077 | 1,003.66 | 12.68ms |
| Oracle | UPDATE 20% | 35,046 | 1,425.01 | 7.42ms |
| SQL Server | UPDATE 0% | 30,695 | 1,104.44 | 2.08ms |
| SQL Server | UPDATE 100% | 15,338 | 797.31 | 13.39ms |
| SQL Server | UPDATE 20% | 33,144 | 1,296.44 | 6.23ms |

- MySQL과 Oracle, SQL Server의 최종 `COUNT/MIN/MAX=256/1/256`과 페이로드 4,000자를 확인했다. 이 값들은 DB별 구현과 저장소가 달라 성능 순위로 사용하지 않는다.
- Tibero는 당시 `192.168.0.158:8629` 연결 단계에서 `JDBC-90400 Communication error`와 `호스트로 갈 루트가 없음`이 발생했다. 네트워크 복구 후 6.11에서 Tibero 6과 7 검증을 완료했다. PostgreSQL은 6.12에서 실서버 검증을 완료했으며 DB2·SingleStore는 DDL 검증만 남아 있다.
- cache/AWR은 변경하거나 수집하지 않았으므로 physical I/O 발생량과 DB 간 성능 동등성은 주장하지 않는다.

증거 로그: `java/logs/io-cross-{oracle,mysql,postgresql,sqlserver,tibero,db2,singlestore}-ddl.log`, `java/logs/mysql-io-{select,update,mixed}-4t.{json,console.log}`, `java/logs/oracle-io-cross-{select,update,mixed}-4t.{json,console.log}`, `java/logs/sqlserver-io-{select,update,mixed}-4t.{json,console.log}`, 각 `-schema-check.log`, `-final-check.log`, `java/logs/tibero-io-prepare.console.log`.

### 6.11 Tibero 6/7 접속과 물리 I/O 프로파일 검증

- 같은 0.2.9 JAR으로 Tibero 6 build 186930과 Tibero 7 build 322442에 접속했다. SID 형식은 번들 Tibero 7 드라이버가 두 서버에 직접 연결됐다. service-name 형식은 두 서버 모두 `JDBC-12030` 감지 후 내장 Tibero 6 드라이버와 SID URL로 자동 전환됐다. 따라서 fallback은 서버 버전 추측이 아니라 오류 코드 기반이다.
- Tibero 6의 `TPROD`와 Tibero 7의 `tprod`처럼 SID/service name은 서버 `DB_NAME`과 대소문자까지 일치해야 한다. 잘못된 대소문자는 `JDBC-12079`이며 자동 변환하지 않는다.
- 두 버전의 4 테이블 일반 `read-write`와 4 테이블 I/O smoke에서 error/miss 0을 확인했다. service-name fallback으로 4 테이블 5초 실부하를 다시 실행한 결과도 Tibero 6은 3,387건, Tibero 7은 8,637건, error/miss 0, active tables 4/4였다. 이 짧은 smoke는 성능 비교에 사용하지 않는다.
- 16 테이블 각 10,000행, 32 워커, min/max pool 32/64, work unit 64, warmup 30초, 측정 300초로 UPDATE 0/100/20%를 각각 실행했다.

| DB | Workload | 총 work unit | Post-warmup TPS | P95 | P99 |
|---|---|---:|---:|---:|---:|
| Tibero 6 | UPDATE 0% | 597,176 | 970.22 | 1.21ms | 3.24ms |
| Tibero 6 | UPDATE 100% | 14,431 | 15.88 | 227.77ms | 98,886.99ms |
| Tibero 6 | UPDATE 20% | 57,575 | 132.49 | 20.26ms | 41.03ms |
| Tibero 7 | UPDATE 0% | 481,500 | 946.72 | 1.12ms | 1.49ms |
| Tibero 7 | UPDATE 100% | 35,929 | 84.47 | 25.60ms | 64.87ms |
| Tibero 7 | UPDATE 20% | 137,496 | 381.21 | 25.23ms | 34.43ms |

- 여섯 실행 모두 error/miss/verification failure 0, active tables 16/16이었다. 종료 후 두 버전 모두 모든 테이블의 `COUNT/MIN/MAX=10000/1/10000`, 페이로드 길이 4,000, PK 16개, 인덱스 32개, sequence `LAST_NUMBER=10001`을 확인했다.
- Tibero 7의 UPDATE 100% 정지 구간에서는 APP 작업 세션 32개가 `WE_REDO_LOG_SWITCH`를 기다렸다. Tibero 6에서는 `V$EVENT_NAME.EVENT#=23` 조인으로 32개의 `WE_LOG_FLUSH_SPACE`를 확인했다. 두 서버 모두 redo log는 100MB 3개였다. 로그 스위치와 로그 버퍼 공간 대기를 같은 원인으로 단정하지 않으며 DB 설정은 변경하지 않았다.
- 최초 Tibero 6 적재는 40분 프로세스 시간 제한으로 종료됐다. 첫 8개는 완료됐고 나머지 8개는 각 6,000행이었다. APP 세션 해제를 확인한 뒤 같은 `TiberoAdapter.executePreloadBatch()`로 부족한 4,000행씩만 적재하고 전체 dense 상태를 검증했다. 측정은 시간 제한 2시간의 새 작업에서 완료했으며 제품 Java 소스는 변경하지 않았다.
- 각 조건 1회 측정이고 서버·저장소와 대기 구간에 차이가 있으므로 이 표를 Tibero 6과 7의 일반적인 성능 순위로 사용하지 않는다. 옵션만으로 physical I/O 발생량이나 SLOB와의 동등성이 입증되지도 않는다.
- `cd java && ./build.sh` 후 재생성된 최종 JAR로도 두 서버의 service-name fallback 실부하를 반복해 error/miss 0과 active tables 4/4를 확인했다.

증거 로그: `java/logs/tibero{6,7}-{connection,service}-baseline.console.log`, `java/logs/tibero{6,7}-service-workload-smoke.{json,console.log}`, `java/logs/tibero{6,7}-io-16-update{0,100,20}.{json,console.log}`, `java/logs/tibero6-resume-preload.console.log`, `java/logs/tibero{6,7}-update100-*waits.log`, `java/logs/tibero{6,7}-io-16-final-*.log`.

### 6.12 PostgreSQL 18.1 일반·I/O 부하 검증

- `192.168.0.131:5432/prod`, PostgreSQL 18.1 primary에서 `app` 계정과 `app` 스키마를 사용했다. 기존 `load_test`와 `load_test_p00`~`p15`는 보존하고 현재 도구의 `load_test_0001`~`0016`과 `io_test_0001`~`0016`만 생성·재준비했다. Java 소스와 pom 버전은 변경하지 않았다.
- 커밋된 `run_postgresql_test.sh`가 CRLF라 `bash -n`에서 예기치 않은 파일 끝 오류가 재현됐다. 내용 변경 없이 LF로 정규화한 뒤 문법 검사와 실제 wrapper 실행을 통과했다.
- 4 테이블 각 1,000행으로 전 7개 mode를 실행해 SQL error와 verification failure 0을 확인했다. `full`의 sequence 소비·삭제와 DELETE 계열의 데이터 소모로 select/update/delete/mixed에서 miss가 관측됐으며 SQL 오류와 구분했다. dense 데이터를 다시 준비한 `read-write`는 error/miss/verification failure 0과 active tables 4/4였다.
- 일반 부하는 16 테이블 각 10,000행, UPDATE 20%로 `io-intensive`와 분리해 실행했다. 16/32/64 워커는 pool도 같은 크기로 고정하고 warmup 10초, 측정 120초를 사용했다. 30분 실행은 64 워커와 pool 64, warmup 30초다.

| 일반 read-write | 총 transaction | Post-warmup TPS | P95 | P99 |
|---|---:|---:|---:|---:|
| 16 workers, 120s | 264,140 | 1,576.72 | 3.53ms | 5.28ms |
| 32 workers, 120s | 294,979 | 1,544.14 | 3.95ms | 5.77ms |
| 64 workers, 120s | 246,825 | 1,231.88 | 3.84ms | 5.47ms |
| 64 workers, 1,800s | 1,746,850 | 786.47 | 4.26ms | 26.35ms |

- 네 일반 실행 모두 error/miss/verification failure 0과 active tables 16/16이었다. 최종 16개 테이블 모두 `COUNT/MIN/MAX=10000/1/10000`, 페이로드 500자, sequence `last_value=10001/is_called=false`, 테이블당 PK 1개를 포함한 인덱스 2개, partition table 0개를 확인했다. 각 조건 1회 측정이므로 최적 워커 수나 장시간 열화 원인을 일반화하지 않는다.
- `io-intensive`는 일반 부하 종료와 APP 세션 해제를 확인한 뒤 별도 `io_test` 16개 각 10,000행으로 준비했다. 32 워커, pool 32/64, work unit 64, warmup 30초, 측정 300초로 UPDATE 0/100/20%를 순차 실행했다.

| I/O workload | 총 work unit | Post-warmup TPS | P95 | P99 |
|---|---:|---:|---:|---:|
| UPDATE 0% | 491,156 | 632.35 | 1.23ms | 25.70ms |
| UPDATE 100% | 283,483 | 649.00 | 17.18ms | 58.65ms |
| UPDATE 20% | 401,942 | 821.51 | 6.44ms | 8.87ms |

- 세 I/O 실행 모두 error/miss/verification failure 0과 active tables 16/16이었다. 최종 16개 `io_test`의 dense ID와 4,000자 페이로드, PK 16개와 전체 인덱스 32개, sequence `last_value=10001/is_called=false`, partition table 0개를 확인했다.
- 각 조건 전후의 `pg_stat_database`, `pg_stat_wal`, `pg_stat_io`를 원시 로그에서 다시 계산했다. UPDATE 100%의 WAL 증가분은 5,453,469,616 bytes, `tup_updated` 증가분은 18,143,472였다. 같은 실행의 클라이언트 UPDATE는 283,483×64=18,142,912행으로 서버 값과 560 차이가 난다. UPDATE 20%의 서버 `tup_updated`는 5,143,392, 클라이언트 계산은 5,142,720으로 일치하지 않는다. 따라서 서버 전체 누적치를 클라이언트의 정확한 행 수와 동일시하지 않는다.
- UPDATE 0/100/20%의 `pg_stat_database.blks_read` 증가분은 25/0/0이었으나 이것만으로 storage physical I/O가 없었다고 단정하지 않는다. 서버 전체 누적치이며 다른 활동 기여분을 배제할 수 없고 OS 디스크 지연은 분석하지 않았다. SLOB와의 동등성도 주장하지 않는다.
- `cd java && ./build.sh`에서 21개 소스 컴파일과 0.2.9 JAR 생성에 성공했다. 테스트 소스가 없어 Maven 테스트는 skipped다. 재빌드한 JAR의 일반·I/O 4 테이블 실부하 smoke도 error/miss/verification failure 0과 active tables 4/4를 확인했다. 짧은 smoke TPS는 성능 비교에 사용하지 않는다.

증거 로그: `java/logs/postgresql-smoke-*`, `java/logs/postgresql-scale-w{16,32,64}.{json,console.log}`, `java/logs/postgresql-endurance-w64-30min.{json,console.log}`, `java/logs/postgresql-normal-final-schema-check.log`, `java/logs/postgresql-io-update{0,100,20}.{json,console.log}`, `java/logs/postgresql-io-update{0,100,20}-{before,after}-server-stats.log`, `java/logs/postgresql-io-final-schema-check.log`, `java/logs/postgresql-final-jar-{normal,io}-smoke.{json,console.log}`.

## 7. 구현 단계

1. **공통 다중 테이블 기반**: 설정, 테이블 registry, adapter 계약, DDL/CRUD의 테이블 인자화.
2. **준비와 측정 분리**: per-table 통계, 정확한 사전 적재, `prepare-only`, 주기적 MAX 조회 제거.
3. **고정 동시 부하**: 워커 고정 할당, `read-write`, update 비율, miss 집계.
4. **Oracle 검증**: 새 사용자와 `IOPS_DATA`, 소규모 기능 시험, 동시성·안정성·노드별 시험.
5. **문서와 후속 DBMS**: 사용법/결과 해석 문서를 갱신하고 Oracle 수락 후 나머지 어댑터를 하나씩 검증한다.

인터페이스 변경으로 모든 어댑터의 컴파일은 첫 단계에서 맞춰야 하지만, Oracle 이외 DB의 DDL/CRUD 실서버 검증은 단계 5로 미룬다.

## 8. 범위와 제약

이번 범위에 포함하지 않는다.

- 테이블을 하나씩 순차 실행하는 방식.
- DBMS별 hash partition 유지 또는 자동 선택.
- SLOB 코드 자체의 이식이나 공식 SLOB와의 동등성 주장.
- constant arrival rate를 보장하는 open-loop scheduler.
- 다중 클라이언트 분산 실행과 HA failover 시험.
- Oracle 수락 전 다른 DBMS 실서버 시험.

독립 테이블은 명시적 partition 차이를 제거하지만, 각 DBMS의 남은 날 저장·분산·로그 구조까지 동일하게 만들지는 않는다. DBMS 간 절대 TPS 순위보다 동일 논리 워크로드에서의 확장성과 병목을 비교한다.

## 9. 출처

[1] Kevin Closson, Quick Reference README File For SLOB — https://kevinclosson.net/2012/05/13/quick-reference-readme-file-for-slob-the-silly-little-oracle-benchmark/

[2] Kevin Closson, SLOB 2 README — https://kevinclosson.net/wp-content/uploads/2013/12/slob2_readme-2012-05-04.pdf

[3] Kevin Closson, pgio — The SLOB Method for PostgreSQL — https://github.com/therealkevinc/pgio

[4] Oracle Database 19c, Performance and Scalability — Benchmarking Your Application — https://docs.oracle.com/en/database/oracle/oracle-database/19/adfns/performance-and-scalability.html

[5] Kevin Closson, Official SLOB 2.5.4 distribution — https://github.com/therealkevinc/SLOB_2.5.4

## 10. 한계·불확실성

- SLOB 문서는 2012/2013년, pgio는 2019년 자료다. 설계 원칙은 확인했지만 Oracle 26ai에서의 적용 결과는 실제 시험이 필요하다.
- SLOB의 여러 private schema와 이 계획의 한 schema 내 여러 테이블은 객체 소유·권한·세션 구조가 다르다.
- Oracle 공식 문서는 19c 문서이며 steady-state 방법론만 인용했다. 26ai 전용 동작은 서버에서 확인한다.
- RAC `PROD`/`PDB1`, service와 `IOPS_DATA` 여유 공간은 확인했다. AWR/ASH 사용권은 별도 확인 전까지 사용하지 않는다.
- 10% 안정성 경고 값은 프로젝트의 초기 운영 기준이지 SLOB나 Oracle의 공식 임계값이 아니다.
