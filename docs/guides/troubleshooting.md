# 문제 해결 가이드
# 멀티 데이터베이스 워크로드 테스트 도구

## 문서 정보
| 항목 | 설명 |
|------|-------------|
| 문서 버전 | 1.0 |
| 프로젝트 버전 | v0.2.9 |
| 최종 업데이트 | 2026-12-06 |
| 문서 관리자 | 개발팀 |

---

## 1. 개요

본 문서는 멀티 데이터베이스 워크로드 테스트 도구 사용 시 발생할 수 있는 일반적인 문제들과 해결 방법을 설명합니다.

### 1.1 로그와 다중 테이블 준비 오류

로그는 실행 디렉터리 기준 `logs/load_test.log`와 `logs/load_test_error.log`입니다. `java/`에서 실행하면 `java/logs/` 아래입니다.

- `requires existing rows in every table`: 데이터 필요 mode의 테이블이 비어 있습니다. `--preload-rows <N>`으로 준비하거나 `--prepare-only`를 먼저 실행합니다.
- `requires dense IDs starting at 1`: `read-write` 대상 ID가 연속되지 않습니다. `--truncate --preload-rows <N>`으로 테스트 소유 테이블을 다시 준비합니다.
- `thread-count must be greater than or equal to table-count`: 모든 테이블에 워커를 배정할 수 있게 스레드 수를 늘리거나 테이블 수를 줄입니다.
- `ramp-up must be less than or equal to warmup`: 측정 시작 전에 모든 워커를 가동할 수 있도록 warmup을 늘립니다.
- `ORA-00959`: Oracle tablespace가 없습니다. `--tablespace`와 계정 quota를 확인합니다. 기본값은 `IOPS_DATA`입니다.
- SQL Server `CREATE TABLE permission denied`: 로그인 성공과 DB 작업 권한은 다릅니다. `sys.database_principals`의 `default_schema_name`과 `db_owner` 역할을 먼저 확인하고, 관리자 승인 후 기본 스키마를 `dbo`로 복구하고 필요한 역할을 부여합니다.
- miss가 증가: SQL error와 다릅니다. 이전 FULL/DELETE로 생긴 ID 공백이나 데이터 소모 여부를 확인하고, 고정 비교가 필요하면 dense 데이터를 다시 준비합니다.
- Linux에서 실행 wrapper가 `문법 오류: 예기치 않은 파일의 끝`을 출력: DB 접속 전 스크립트 문제일 수 있습니다. `file java/run_postgresql_test.sh`로 CRLF 여부를 확인하고 셸 스크립트를 LF로 저장한 뒤 `bash -n java/run_postgresql_test.sh`로 검증합니다.

---

## 2. 연결 관련 문제

### 2.1 데이터베이스 연결 실패

#### 증상
```
Error: Failed to create connection pool
SQLState: 08001
VendorCode: 0
Message: Connection refused
```

#### 원인
- 데이터베이스가 실행 중이지 않음
- 잘못된 호스트/포트 정보
- 방화벽 문제
- 네트워크 연결 불가

#### 해결 방법

1. **데이터베이스 상태 확인**
```bash
# PostgreSQL
psql -h localhost -p 5432 -U testuser -d testdb

# MySQL
mysql -h localhost -P 3306 -u testuser -p

# Oracle
sqlplus testuser/password@localhost:1521/XEPDB1

# SQL Server
sqlcmd -S localhost -U testuser -P password
```

2. **포트 확인**
```bash
netstat -an | findstr "5432"  # Windows
netstat -an | grep 5432       # Linux/macOS
telnet localhost 5432
```

3. **방화벽 확인**
```bash
# Linux
sudo ufw status
sudo ufw allow 5432

# Windows Firewall
netsh advfirewall firewall add rule name="PostgreSQL" dir=in action=allow protocol=TCP localport=5432
```

4. **연결 테스트**
```bash
java -jar multi-db-load-tester.jar --db-type postgresql \
    --host localhost --port 5432 --database testdb \
    --user testuser --password testpass --print-ddl
```

---

### 2.2 인증 실패

#### 증상
```
Error: FATAL: password authentication failed
SQLState: 28P01
```

#### 원인
- 잘못된 사용자명/비밀번호
- 사용자에게 데이터베이스 접근 권한 없음
- 인증 방식 불일치

#### 해결 방법

1. **자격 증명 확인**
```bash
# PostgreSQL
psql -U testuser -d testdb -h localhost

# MySQL
mysql -u testuser -p -h localhost
```

2. **사용자 권한 확인**
```sql
-- PostgreSQL
GRANT ALL PRIVILEGES ON DATABASE testdb TO testuser;
GRANT ALL PRIVILEGES ON ALL TABLES IN SCHEMA public TO testuser;

-- MySQL
GRANT ALL PRIVILEGES ON testdb.* TO 'testuser'@'%';
FLUSH PRIVILEGES;

-- Oracle
GRANT CONNECT, RESOURCE TO testuser;
```

3. **인증 방식 확인 (PostgreSQL)**
```sql
-- pg_hba.conf 수정
# TYPE  DATABASE  USER  ADDRESS  METHOD
host    all       all   all       md5
```

---

### 2.3 커넥션 풀 고갈

#### 증상
```
Connection timeout after 30000ms (waiting for pool)
HikariPool-1 - Connection is not available
```

#### 원인
- `--max-pool-size`가 너무 낮음
- 너무 많은 스레드 실행
- 커넥션 누수 발생

#### 해결 방법

1. **풀 크기 증가**
```bash
java -jar multi-db-load-tester.jar \
    --max-pool-size 500 \
    --thread-count 400 \
    ...
```

2. **스레드 수 감소**
```bash
java -jar multi-db-load-tester.jar \
    --thread-count 100 \
    --max-pool-size 200 \
    ...
```

3. **커넥션 누수 감지 활성화**
```bash
java -jar multi-db-load-tester.jar \
    --leak-detection-threshold 30 \
    ...
```

4. **풀 모니터링**
- 로그에서 커넥션 풀 상태 확인
```log
Pool Stats: Active=195, Idle=5, Total=200, WaitTimeMs=25
```

---

## 3. 성능 관련 문제

### 3.1 낮은 TPS

#### 증상
```
Average TPS: 150 (예상: 5000)
```

#### 원인
- 데이터베이스 리소스 부족 (CPU, 메모리, I/O)
- 인덱스 누락
- 트랜잭션 로그 병목
- 네트워크 지연

#### 해결 방법

1. **데이터베이스 리소스 확인**
```sql
-- PostgreSQL
SELECT * FROM pg_stat_activity;

-- MySQL
SHOW PROCESSLIST;

-- Oracle
SELECT * FROM v$session;
```

2. **인덱스 확인**
```sql
-- PostgreSQL
EXPLAIN ANALYZE SELECT * FROM load_test WHERE id = 1000;

-- MySQL
EXPLAIN SELECT * FROM load_test WHERE id = 1000;
```

3. **트랜잭션 로그 최적화**
```sql
-- PostgreSQL
ALTER SYSTEM SET wal_buffers = '256MB';
ALTER SYSTEM SET checkpoint_completion_target = 0.9;

-- MySQL
SET GLOBAL innodb_log_buffer_size = 268435456;
```

4. **배치 크기 증가**
```bash
java -jar multi-db-load-tester.jar \
    --batch-size 100 \
    --mode insert-only \
    ...
```

5. **워밍업 기간 증가**
```bash
java -jar multi-db-load-tester.jar \
    --warmup 60 \
    ...
```

---

### 3.2 높은 레이턴시

#### 증상
```
Latency: P95=850ms, P99=2100ms (목표: P95<100ms)
```

#### 원인
- 쿼리 최적화 필요
- 커넥션 풀 대기 시간 길음
- 데이터베이스 잠금
- 디스크 I/O 병목

#### 해결 방법

1. **쿼리 분석 및 최적화**
```sql
-- PostgreSQL
EXPLAIN ANALYZE SELECT * FROM load_test ORDER BY id LIMIT 100;

-- MySQL
EXPLAIN SELECT * FROM load_test ORDER BY id LIMIT 100;
```

2. **커넥션 풀 튜닝**
```bash
java -jar multi-db-load-tester.jar \
    --min-pool-size 200 \
    --max-pool-size 400 \
    --idle-timeout 10 \
    ...
```

3. **잠금 모니터링**
```sql
-- PostgreSQL
SELECT * FROM pg_stat_activity WHERE wait_event_type = 'Lock';

-- MySQL
SHOW ENGINE INNODB STATUS;
```

4. **디스크 I/O 확인**
```bash
# Linux
iostat -x 1

# Windows
typeperf -s "\PhysicalDisk(*)\*"
```

---

### 3.3 메모리 부족

#### 증상
```
Exception in thread "main" java.lang.OutOfMemoryError: Java heap space
```

#### 원인
- JVM 힙 크기 부족
- 너무 많은 스레드
- 대규모 데이터 처리

#### 해결 방법

1. **JVM 힙 크기 증가**
```bash
java -Xmx4g -Xms2g -jar multi-db-load-tester.jar ...
```

2. **스레드 수 감소**
```bash
java -jar multi-db-load-tester.jar \
    --thread-count 50 \
    ...
```

3. **GC 로깅 활성화**
```bash
java -Xmx4g -Xms2g \
    -XX:+PrintGCDetails \
    -XX:+PrintGCTimeStamps \
    -jar multi-db-load-tester.jar ...
```

4. **메모리 사용량 모니터링**
```bash
# Linux
jmap -heap <pid>
jstat -gcutil <pid> 1000

# Windows
jmap -heap <pid>
```

---

## 4. 데이터베이스 특정 문제

### 4.1 Oracle

#### ORA-12541: TNS:no listener
```
Error: ORA-12541: TNS:no listener
```

**해결 방법**
```bash
# 리스너 시작
lsnrctl start

# 리스너 상태 확인
lsnrctl status
```

#### ORA-01000: maximum open cursors exceeded
```
Error: ORA-01000: maximum open cursors exceeded
```

**해결 방법**
```sql
-- 최대 커서 수 증가
ALTER SYSTEM SET open_cursors = 1000 SCOPE=BOTH;

-- 현재 설정 확인
SHOW PARAMETER open_cursors;
```

---

#### ORA-28603: 빈 테이블에서 MINIMIZE RECORDS_PER_BLOCK 실패

`io_test`를 수동으로 만들 때 빈 테이블에 바로 `ALTER TABLE ... MINIMIZE RECORDS_PER_BLOCK`을 실행하면 `ORA-28603`이 발생합니다. 도구는 초기화용 행을 INSERT한 뒤 MINIMIZE를 적용하고 즉시 TRUNCATE하므로 데이터 행은 남지 않습니다.

```sql
INSERT INTO io_test (ID, THREAD_ID) VALUES (0, 'layout');
ALTER TABLE io_test MINIMIZE RECORDS_PER_BLOCK;
TRUNCATE TABLE io_test;
```

기존 `io_test` 재사용 시 `PCT_FREE=99`와 PK·보조 인덱스를 확인하고, 실패로 남은 빈 테이블과 누락 객체는 자동 복구합니다. 딕셔너리 컬럼은 DDL 키워드 `PCTFREE`가 아니라 `PCT_FREE`입니다. 이 옵션은 DB cache를 자동으로 줄이지 않으며 physical I/O는 AWR과 OS 지표로 별도 확인해야 합니다.

### 4.2 PostgreSQL

#### FATAL: remaining connection slots are reserved
```
Error: FATAL: remaining connection slots are reserved for non-replication superuser connections
```

**해결 방법**
```sql
-- 최대 커넥션 수 증가
ALTER SYSTEM SET max_connections = 200;

-- 슈퍼유저 예약 슬롯 증가
ALTER SYSTEM SET superuser_reserved_connections = 3;

-- 재시작 필요
```

#### FATAL: database "testdb" does not exist
```
Error: FATAL: database "testdb" does not exist
```

**해결 방법**
```sql
-- 데이터베이스 생성
CREATE DATABASE testdb;

-- 사용자 생성 및 권한 부여
CREATE USER testuser WITH PASSWORD 'testpass';
GRANT ALL PRIVILEGES ON DATABASE testdb TO testuser;
```

---

### 4.3 MySQL

#### Too many connections
```
Error: Too many connections
```

**해결 방법**
```sql
-- 최대 커넥션 수 확인
SHOW VARIABLES LIKE 'max_connections';

-- 최대 커넥션 수 증가
SET GLOBAL max_connections = 500;

-- 영구 설정 (my.cnf)
[mysqld]
max_connections = 500
```

#### Connection timeout
```
Error: Communications link failure due to underlying exception
```

**해결 방법**
```bash
# 연결 타임아웃 증가
java -jar multi-db-load-tester.jar \
    --max-lifetime 3600 \
    --idle-timeout 60 \
    ...
```

#### Linux에서 MySQL 실행 스크립트가 시작되지 않음

```
/bin/bash: ./run_mysql_test.sh: cannot execute: required file not found
```

스크립트가 CRLF 형식이면 Linux가 shebang을 `/bin/bash\r`로 해석할 수 있습니다. 파일 형식을 확인하고 LF로 변환한 뒤 문법을 검사합니다.

```bash
file run_mysql_test.sh
sed -i 's/\r$//' run_mysql_test.sh
bash -n run_mysql_test.sh
```

#### AUTO_INCREMENT가 이전 값으로 보임

MySQL의 `information_schema.tables.AUTO_INCREMENT`는 캐시된 통계를 보일 수 있습니다. 사전 적재 후 `COUNT/MIN/MAX`가 `N/1/N`인데 다음 값이 이전 `N+1`로 보이면, 세션 통계 캐시를 해제하고 다시 확인합니다.

```sql
SET SESSION information_schema_stats_expiry = 0;
SELECT table_name, auto_increment
FROM information_schema.tables
WHERE table_schema = DATABASE()
  AND table_name REGEXP '^load_test_[0-9]{4}$'
ORDER BY table_name;
```

이 조회는 세션에만 적용되며 서버 전역 설정은 바꾸지 않습니다. 실제 INSERT와 generated key 검증도 함께 수행해야 합니다.

#### io_test 재사용 검사에서 InnoDB COMPACT 오류

MySQL의 `information_schema.ROW_FORMAT`은 환경에 따라 `Compact`로 반환될 수 있습니다. 재사용 검사는 대소문자를 정규화한 `UPPER(ROW_FORMAT) = 'COMPACT'`를 사용해야 하며, 실제 스키마와 `random_data` 길이 4,000자도 함께 확인합니다. 일반 `load_test`는 이 검사의 대상이 아닙니다.

#### SELECT와 비교해 커밋 작업 TPS가 낮음

다중 테이블이어도 InnoDB의 커밋 비용은 남습니다. `log_bin=1`, `sync_binlog=1`, `innodb_flush_log_at_trx_commit=1`이면 매 커밋에서 binlog와 redo log의 동기화 비용이 발생합니다. 메모리 크기만 보고 판단하지 말고 디스크 응답과 InnoDB 로그 대기의 전후 증가분을 함께 확인합니다.

```sql
SELECT @@log_bin, @@sync_binlog, @@innodb_flush_log_at_trx_commit;
SELECT EVENT_NAME, COUNT_STAR, SUM_TIMER_WAIT
FROM performance_schema.events_waits_summary_global_by_event_name
WHERE EVENT_NAME LIKE 'wait/io/file/innodb%'
   OR EVENT_NAME LIKE 'wait/io/file/sql/binlog%';
```

이 값은 서버 전체 누적치이므로 한 번의 조회로 테스트만의 원인으로 단정하지 않습니다. 내구성 설정을 낮추면 측정 조건이 달라지므로 비교 중에는 임의로 변경하지 않습니다. GLOBAL 설정은 별도 관리자 계정으로만 변경하고, 부하 계정에 `SUPER`나 `SYSTEM_VARIABLES_ADMIN`을 부여하지 않습니다.

개선 순서는 다음과 같습니다.

1. 같은 워커·풀·데이터·내구성 조건으로 최소 3회 반복하고, 공유 서버의 다른 활동이 없는 시간대나 전용 인스턴스에서 비교합니다. 총 트랜잭션에 초기 warmup 급증이 포함될 수 있으므로 post-warmup TPS와 시계열을 함께 확인합니다.
2. 풀 확대는 처음/마지막 구간과 저장소 사용률을 함께 평가합니다. 단기 시험에서 pool 64는 median TPS가 30.68% 높았지만, 2026-12-05의 ABAB 30분 검증에서는 14.17% 높은 데 그쳤고 마지막 5분 median TPS는 5.19% 낮았습니다. `sdb` median 사용률도 85.02%에서 89.39%로 높아졌습니다. 기본값은 32로 유지하고 48/64 등 명시한 풀 크기는 허용하지만, 후반 지속 처리량과 P95가 개선되지 않았으므로 기본값을 64로 올리지는 않습니다.
3. 완전 동기화가 필요하면 `sync_binlog=1`과 `innodb_flush_log_at_trx_commit=1`을 유지합니다. 같은 시험에서 1ms 그룹 커밋 지연은 median TPS가 7.30% 높았지만 반복 편차가 컸고, 10ms 지연은 오히려 저하됐습니다. 후보값을 서버에 바로 적용하지 말고 A/B로 결정합니다.
4. 복제나 시점 복구에 binlog가 필요 없거나 일정 범위의 커밋 손실을 허용하는 경우에만 binlog 정책, `sync_binlog`, `innodb_flush_log_at_trx_commit` 완화를 검토합니다. 스크리닝에서는 P95가 낮아졌지만 지속 TPS는 향상되지 않았습니다. 데이터 손실 위험이 있는 설정을 처리량 개선 목적으로 적용하지 않으며, 완화 후 결과는 완전 동기화 조건과 동등한 결과로 비교하지 않습니다.

---

### 4.4 SQL Server

#### Login failed for user
```
Error: Login failed for user 'testuser'
```

**해결 방법**
```sql
-- 사용자 생성
CREATE LOGIN testuser WITH PASSWORD = 'testpass';

-- 데이터베이스 사용자 생성
USE testdb;
CREATE USER testuser FOR LOGIN testuser;

-- 권한 부여
ALTER ROLE db_owner ADD MEMBER testuser;
```

#### TCP/IP 연결 실패
```
Error: The TCP/IP connection to the host localhost, port 1433 has failed
```

**해결 방법**
1. SQL Server Configuration Manager에서 TCP/IP 활성화
2. 방화벽에서 포트 1433 허용
```bash
netsh advfirewall firewall add rule name="SQL Server" \
    dir=in action=allow protocol=TCP localport=1433
```

---

### 4.5 Tibero

#### JDBC-90400: 호스트로 갈 루트가 없음

`192.168.0.158:8629`에서 `JDBC-90400 Communication error`와 `호스트로 갈 루트가 없음`이 확인되면 JDBC나 `io_test` DDL 이전의 네트워크 문제입니다. VM 기동 상태와 IP, 라우팅, 방화벽을 먼저 확인하고, 동일 오류를 반복하거나 다른 주소를 추측하지 마십시오. 네트워크 복구 전에는 prepare/SELECT/UPDATE/mixed 검증을 수행할 수 없습니다.

### 4.5.1 기존 문제들

#### Connection refused
```
Error: Connection refused
```

**해결 방법**
```bash
# Tibero 서버 상태 확인
tbdown -v
tbboot -v

# 리스너 시작
tbboot nomount
tbmount
```

#### JDBC-12030: 드라이버/프로토콜 불일치 (Auto-Fallback)
```
Error: JDBC-12030:Unable to handle unexpected incoming message type 348.
```

**원인**
- 일부 Tibero 7 JDBC 드라이버와 Tibero 6 서버 조합의 프로토콜 버전 불일치
- 번들 Tibero 7 드라이버의 service-name 접속 협상에서도 발생할 수 있으며, 이 경우 Tibero 7 서버에서도 fallback이 정상 동작
- 모든 Tibero 7/6 조합에서 발생하는 것은 아니며, Tibero 7.2 드라이버가 Tibero 6 FS07_PS04 서버의 SID 형식으로 직접 연결되는 경우도 확인됨
- 서버 버전을 추측하지 않고 실제 `JDBC-12030`이 발생한 경우에만 auto-fallback이 동작

**해결 방법 (v0.2.5 자동 처리)**

v0.2.5부터 **Auto-Fallback**이 내장되어 있어 별도 조치 없이 자동으로 해결됩니다:
1. Tibero 7 번들 드라이버로 연결 시도
2. `JDBC-12030` 에러 감지
3. 내장된 `tibero6-jdbc.jar`를 temp 파일로 추출
4. child-first classloader + `SimpleDriverDataSource` 래퍼로 Tibero 6 드라이버 로드
5. service name URL을 SID 형식으로 자동 변환
6. Tibero 6 드라이버로 재연결 성공

```
# 로그 출력 예시
Tibero 7 driver incompatible with server. Auto-fallback to embedded Tibero 6 driver...
Extracted embedded Tibero 6 driver to: /tmp/tibero6-jdbc-xxx.jar
Tibero 6 driver loaded via child-first classloader: /tmp/tibero6-jdbc-xxx.jar
Converted service name URL to SID format for Tibero 6: jdbc:tibero:thin:@host:port:sid
Successfully connected using Tibero 6 driver (auto-fallback)
```

수동으로 외부 드라이버를 지정하려면 `--driver-path` 옵션을 사용하세요:
```bash
java -jar multi-db-load-tester-0.2.9.jar \
    --db-type tibero \
    --host localhost --port 8629 --sid tibero \
    --driver-path /path/to/tibero6-jdbc.jar \
    --user <user> --password <pass>
```

#### 대기 이벤트 조회

Tibero 6의 `V$SYSTEM_EVENT`는 Oracle의 `EVENT` 대신 `NAME` 열을 사용합니다. 값은 서버 전체 누적치이므로 부하 전후의 차이를 비교해야 합니다.

```sql
SELECT NAME, CLASS, TOTAL_WAITS, TIME_WAITED
FROM V$SYSTEM_EVENT
ORDER BY TIME_WAITED DESC;
```

Tibero 6의 `V$SESSION.WAIT_EVENT`는 숫자이므로 `V$EVENT_NAME.EVENT#`와 비교해 이름을 확인합니다. Tibero 7에서는 `LAST_WAIT_EVENT`로 이름을 직접 확인할 수 있습니다. 범위 UPDATE의 긴 정지가 발생하면 행 잠금만 추정하지 말고 `WE_LOG_FLUSH_SPACE`, `WE_REDO_LOG_SWITCH`, `WE_LOG_FLUSH_COMMIT`을 구분하십시오. 로그 버퍼 공간 대기와 redo 로그 스위치 대기는 다른 상태이며, 측정 중에는 설정을 바꾸지 말고 APP 세션 수와 대기 유형을 먼저 기록합니다.

```sql
-- Tibero 6: 현재 대기 중인 APP 세션과 이벤트 번호
SELECT SID, SERIAL#, STATE, WAIT_EVENT, SQL_ID
FROM V$SESSION
WHERE USERNAME = 'APP' AND STATE = 'WAITING';

SELECT EVENT#, NAME, CLASS
FROM V$EVENT_NAME
WHERE EVENT# = 23; -- WE_LOG_FLUSH_SPACE
```

---

#### JDBC-12079: DB_NAME 불일치
```
Error: Failed to initialize pool: JDBC-12079:The requested DB_NAME does not match with the server DB_NAME.
```

SID나 service name이 서버의 실제 `DB_NAME`과 대소문자까지 일치하는지 확인하십시오. 예를 들어 대문자 `TPROD`와 소문자 `tprod`는 자동으로 상호 변환되지 않습니다. 이 오류는 드라이버 버전 fallback 대상이 아니므로 접속 식별자를 정확히 지정해야 합니다.

#### 데이터베이스 이름 오류
```
Error: ORA-12154: TNS:could not resolve the connect identifier
```

**해결 방법**
- `--sid` 옵션 사용 (SID 형식)
```bash
java -jar multi-db-load-tester.jar \
    --db-type tibero \
    --host localhost \
    --port 8629 \
    --sid tibero \
    ...
```

- `--service-name` 옵션 사용 (Service Name 형식)
```bash
java -jar multi-db-load-tester.jar \
    --db-type tibero \
    --host localhost \
    --port 8629 \
    --service-name tibero_svc \
    ...
```

- `--jdbc-url` 옵션 사용 (직접 URL 지정)
```bash
java -jar multi-db-load-tester.jar \
    --db-type tibero \
    --jdbc-url "jdbc:tibero:thin:@//localhost:8629/tibero" \
    ...
```

---

### 4.6 SingleStore

#### Authentication failed
```
Error: Access denied for user 'testuser'@'localhost'
```

**해결 방법**
```sql
-- 사용자 생성
CREATE USER 'testuser'@'%' IDENTIFIED BY 'testpass';

-- 권한 부여
GRANT ALL PRIVILEGES ON testdb.* TO 'testuser'@'%';
FLUSH PRIVILEGES;
```

#### Pool size limitation
```
Error: SingleStore pool size limited to 32
```

**해결 방법**
- SingleStore는 기본적으로 풀 크기가 32개로 제한됨
```bash
java -jar multi-db-load-tester.jar \
    --max-pool-size 32 \
    --thread-count 30 \
    ...
```

---

## 5. 테스트 실행 관련 문제

### 5.1 테스트 중단되지 않음

#### 증상
- Ctrl+C를 눌러도 테스트가 종료되지 않음

#### 원인
- 워커 스레드가 중단되지 않음
- 커넥션이 올바르게 반환되지 않음

#### 해결 방법
```bash
# 프로세스 강제 종료 (마지막 수단)
# Linux/macOS
kill -9 <pid>

# Windows
taskkill /F /PID <pid>

# JVM 옵션으로 우아한 종료 개선
java -Djava.awt.headless=true -jar multi-db-load-tester.jar ...
```

---

### 5.2 결과 파일 생성 실패

#### 증상
```
Error: Failed to export results to file
```

#### 원인
- 파일 경로가 존재하지 않음
- 쓰기 권한 없음
- 디스크 공간 부족

#### 해결 방법

1. **디렉토리 생성**
```bash
# Linux/macOS
mkdir -p results
chmod 755 results

# Windows
mkdir results
```

2. **권한 확인**
```bash
# Linux/macOS
ls -la results/

# Windows
icacls results
```

3. **디스크 공간 확인**
```bash
# Linux
df -h

# Windows
wmic logicaldisk get size,freespace,caption
```

---

### 5.3 DDL 출력 오류

#### 증상
```
Error: Failed to print DDL
```

#### 원인
- 잘못된 데이터베이스 유형
- 어댑터 구현 누락

#### 해결 방법

1. **지원하는 데이터베이스 유형 확인**
```bash
java -jar multi-db-load-tester.jar --help
```

2. **올바른 데이터베이스 유형 사용**
```bash
# 올바른 유형
--db-type postgresql
--db-type mysql
--db-type oracle
--db-type sqlserver
--db-type tibero
--db-type db2
--db-type singlestore
```

---

## 6. 로그 및 디버깅

### 6.1 로그 레벨 설정

#### logback.xml 수정
```xml
<configuration>
    <appender name="STDOUT" class="ch.qos.logback.core.ConsoleAppender">
        <encoder>
            <pattern>%d{yyyy-MM-dd HH:mm:ss} [%thread] %-5level %logger{36} - %msg%n</pattern>
        </encoder>
    </appender>

    <!-- DEBUG 레벨로 변경 -->
    <logger name="com.loadtest" level="DEBUG"/>

    <root level="INFO">
        <appender-ref ref="STDOUT"/>
    </root>
</configuration>
```

### 6.2 HikariCP 로깅

```xml
<!-- HikariCP 내부 로깅 -->
<logger name="com.zaxxer.hikari" level="DEBUG"/>
```

### 6.3 JDBC 로깅

```bash
# JDBC 드라이버 로깅 활성화
java -Djava.util.logging.config.file=logging.properties \
    -jar multi-db-load-tester.jar ...
```

---

## 7. 벤치마킹 모범 사례

### 7.1 테스트 계획 수립

1. **워밍업 필수**
   - 최소 30초 워밍업 기간 설정
   - 캐시 워밍 및 JIT 컴파일 고려

2. **테스트 기간**
   - 최소 5분 이상 권장
   - 단기 테스트는 불안정한 결과 초래

3. **반복 테스트**
   - 동일한 조건으로 3회 이상 테스트
   - 결과의 평균과 표준 편차 계산

---

### 7.2 커넥션 풀 튜닝

```bash
# 일반적인 튜닝 가이드라인
--min-pool-size: 스레드 수의 50-80%
--max-pool-size: 스레드 수의 1.2-1.5배
--idle-timeout: 10-30초
--keepalive-time: 30초 (최소)
--max-lifetime: 1800-3600초
```

---

### 7.3 워밍업 및 램프업

```bash
# 점진적 부하 증가
java -jar multi-db-load-tester.jar \
    --warmup 60 \
    --ramp-up 30 \
    --thread-count 200 \
    ...
```

---

## 8. 일반적인 질문 (FAQ)

### Q1: 어떤 데이터베이스가 지원되나요?
A: Oracle, PostgreSQL, MySQL, SQL Server, Tibero, IBM DB2, SingleStore

### Q2: 최대 몇 개의 스레드까지 지원되나요?
A: 이론적으로 제한 없으나, 실제로는 500-1000개의 스레드가 권장됩니다.

### Q3: DB 재시장 시 테스트가 중단되나요?
A: 아니요, 자동으로 재연결을 시도합니다.

### Q4: 결과는 어디에 저장되나요?
A: `--output-file` 옵션으로 지정된 경로에 CSV 또는 JSON 형식으로 저장됩니다.

### Q5: 워밍업 기간은 왜 필요한가요?
A: JVM 최적화(JIT), 데이터베이스 캐시 워밍업, 커넥션 풀 안정화를 위해 필요합니다.

### Q6: 배치 INSERT는 언제 사용하나요?
A: 대량의 INSERT 작업 시 성능을 최적화하기 위해 사용합니다.

### Q7: 토큰 버킷(TPS 제한)은 어떻게 작동하나요?
A: 지정된 TPS를 초과하지 않도록 요청을 제어합니다.

### Q8: 테스트 결과는 어떻게 해석하나요?
A: Post-Warmup TPS가 주요 지표입니다. P95/P99 레이턴시도 함께 고려해야 합니다.

---

## 9. 지원

### 9.1 버그 보고

버그를 보고할 때 다음 정보를 포함해주세요:
- OS 및 버전
- Java 버전 (`java -version`)
- 데이터베이스 유형 및 버전
- 사용된 명령행 인자
- 전체 스택 트레이스
- 로그 파일

### 9.2 로그 위치

- 표준 출력: 콘솔
- 로그 파일: `logs/` 디렉토리

### 9.3 추가 리소스

- [README.md](../../README.md): 빠른 시작 가이드
- [프로젝트 구조](../reference/project-structure.md)
- [API 참조](../reference/api.md)

---

**문서 종료**
