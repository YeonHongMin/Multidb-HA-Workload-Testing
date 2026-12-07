# Multi-Database Load Tester (Java) v0.2.9

[문서 허브](docs/README.md) · [영문 README](README.md) · [사용자 매뉴얼](docs/guides/user-manual.md) · [변경 이력](CHANGELOG.md)

Oracle, PostgreSQL, MySQL, SQL Server, Tibero, IBM DB2, SingleStore를 지원하는 고성능 멀티스레드 데이터베이스 부하 테스트 도구 (HikariCP 기반)

## 주요 특징

- **7개 데이터베이스 지원**: Oracle, PostgreSQL, MySQL, SQL Server, Tibero, IBM DB2, SingleStore
- **HikariCP 커넥션 풀**: 고성능 JDBC 커넥션 풀링
- **고성능 멀티스레딩**: 최대 1000개 동시 세션 지원
- **7가지 작업 모드**: full, insert-only, select-only, update-only, delete-only, mixed, read-write
- **독립 다중 테이블**: `--table-count`로 DBMS별 hash partition 없이 동시 부하 분산
- **정확한 사전 적재**: `--preload-rows`로 테이블마다 명시적 ID 1..N의 고정 데이터셋 준비
- **DB별 물리 I/O 집중 프로파일**: `--io-intensive`로 전용 `io_test` 테이블과 범위 work unit 사용
- **1초 이내 트랜잭션 측정**: Sub-second TPS 실시간 모니터링
- **레이턴시 측정**: P50/P95/P99 응답시간 통계
- **워밍업 기간**: 통계 제외 워밍업 지원 (기본 30초)
- **스키마 재사용**: 기존 테이블/시퀀스 존재 시 자동 재사용
- **테이블 초기화**: `--truncate` 옵션으로 깨끗한 상태에서 테스트 (권장)
- **점진적 부하 증가**: Ramp-up 기능
- **TPS 제한**: Token Bucket 기반 Rate Limiting
- **배치 INSERT**: 대량 데이터 삽입 최적화
- **결과 내보내기**: CSV/JSON 형식 지원
- **Graceful Shutdown**: Ctrl+C 안전 종료
- **Leak Detection**: HikariCP 내장 커넥션 누수 감지

---

## 사전 요구사항 (Prerequisites)

### 1. Java Development Kit (JDK) 17+

이 도구는 Java 17 이상이 필요합니다.

#### 버전 확인

```bash
java -version
# openjdk version "17.0.x" 또는 이상 버전 필요
```

#### 설치 방법

**macOS (Homebrew)**

```bash
brew install openjdk@17
# 또는 최신 LTS 버전
brew install openjdk@21

# 환경 변수 설정
export JAVA_HOME=$(/usr/libexec/java_home -v 17)
export PATH=$JAVA_HOME/bin:$PATH
```

**Ubuntu/Debian**

```bash
sudo apt update
sudo apt install openjdk-17-jdk

# 환경 변수 설정 (~/.bashrc 또는 ~/.zshrc에 추가)
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
export PATH=$JAVA_HOME/bin:$PATH
```

**RHEL/CentOS/Rocky Linux**

```bash
sudo yum install java-17-openjdk-devel
# 또는
sudo dnf install java-17-openjdk-devel

# 환경 변수 설정
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk
export PATH=$JAVA_HOME/bin:$PATH
```

**Windows**

1. [Oracle JDK](https://www.oracle.com/java/technologies/downloads/) 또는 [Adoptium](https://adoptium.net/) 에서 JDK 17+ 다운로드
2. 설치 후 환경 변수 설정:
   - `JAVA_HOME`: JDK 설치 경로 (예: `C:\Program Files\Java\jdk-17`)
   - `PATH`에 `%JAVA_HOME%\bin` 추가

---

### 2. Apache Maven 3.6+

프로젝트 빌드를 위해 Maven이 필요합니다.

#### 버전 확인

```bash
mvn -version
# Apache Maven 3.6.x 또는 이상 버전 필요
```

#### 설치 방법

**macOS (Homebrew)**

```bash
brew install maven
```

**Ubuntu/Debian**

```bash
sudo apt update
sudo apt install maven
```

**RHEL/CentOS/Rocky Linux**

```bash
sudo yum install maven
# 또는
sudo dnf install maven
```

**Windows**

1. [Apache Maven](https://maven.apache.org/download.cgi) 에서 Binary zip 다운로드
2. 원하는 위치에 압축 해제 (예: `C:\Program Files\Apache\maven`)
3. 환경 변수 설정:
   - `MAVEN_HOME`: Maven 설치 경로
   - `PATH`에 `%MAVEN_HOME%\bin` 추가

---

### 3. 데이터베이스 요구사항

#### 지원 데이터베이스 버전

| 데이터베이스 | 최소 버전 | 권장 버전 | 기본 포트 |
| ------------ | --------- | --------- | --------- |
| Oracle       | 19c       | 21c+      | 1521      |
| PostgreSQL   | 11        | 15+       | 5432      |
| MySQL        | 5.7       | 8.0+      | 3306      |
| SQL Server   | 2016      | 2019+     | 1433      |
| Tibero       | 6         | 7         | 8629      |
| IBM DB2      | 11.1      | 11.5+     | 50000     |
| SingleStore  | 7.5       | 8.0+      | 3306      |

#### 데이터베이스 사용자 권한

테스트를 실행하려면 다음 권한이 필요합니다:

**Oracle**

```sql
-- 테스트 사용자 생성 (SYS 또는 SYSTEM으로 접속)
CREATE USER test_user IDENTIFIED BY test_pass;
GRANT CONNECT, RESOURCE TO test_user;
GRANT CREATE TABLE, CREATE SEQUENCE TO test_user;
GRANT UNLIMITED TABLESPACE TO test_user;
```

**PostgreSQL**

```sql
-- 테스트 데이터베이스 및 사용자 생성
CREATE USER test_user WITH PASSWORD 'test_pass';
CREATE DATABASE testdb OWNER test_user;
GRANT ALL PRIVILEGES ON DATABASE testdb TO test_user;
```

**MySQL**

```sql
-- 테스트 데이터베이스 및 사용자 생성
CREATE DATABASE testdb;
CREATE USER 'test_user'@'%' IDENTIFIED BY 'test_pass';
GRANT ALL PRIVILEGES ON testdb.* TO 'test_user'@'%';
FLUSH PRIVILEGES;

-- max_connections 설정 확인 (높은 스레드 수 사용 시)
SHOW VARIABLES LIKE 'max_connections';
-- 필요시 증가: SET GLOBAL max_connections = 500;
```

**SQL Server**

```sql
-- 테스트 데이터베이스 및 사용자 생성
CREATE DATABASE testdb;
USE testdb;
CREATE LOGIN test_user WITH PASSWORD = 'test_pass';
CREATE USER test_user FOR LOGIN test_user;
ALTER ROLE db_owner ADD MEMBER test_user;
```

**Tibero**

```sql
-- 테스트 사용자 생성
CREATE USER test_user IDENTIFIED BY test_pass;
GRANT CONNECT, RESOURCE TO test_user;
GRANT CREATE TABLE, CREATE SEQUENCE TO test_user;
```

**IBM DB2**

```sql
-- 테스트 데이터베이스 및 사용자 생성
CREATE DATABASE testdb;
CONNECT TO testdb;
CREATE USER test_user;
GRANT CONNECT, CREATETAB, IMPLICIT_SCHEMA ON DATABASE TO USER test_user;
```

**SingleStore**

```sql
-- 테스트 데이터베이스 및 사용자 생성
CREATE DATABASE testdb;
CREATE USER 'test_user'@'%' IDENTIFIED BY 'test_pass';
GRANT ALL PRIVILEGES ON testdb.* TO 'test_user'@'%';
```

#### 데이터베이스 서버 설정

높은 동시성 테스트를 위해 데이터베이스 서버 설정 조정이 필요할 수 있습니다:

**Oracle**

```sql
-- 최대 세션/프로세스 수 확인
SHOW PARAMETER sessions;
SHOW PARAMETER processes;

-- 증가 필요 시 (재시작 필요)
ALTER SYSTEM SET sessions=1000 SCOPE=SPFILE;
ALTER SYSTEM SET processes=500 SCOPE=SPFILE;
```

**PostgreSQL** (`postgresql.conf`)

```ini
max_connections = 500
shared_buffers = 256MB
```

**MySQL** (`my.cnf` 또는 `my.ini`)

```ini
[mysqld]
max_connections = 500
max_user_connections = 0
```

**SQL Server**

```sql
-- 기본적으로 32,767 연결 지원
-- 메모리 설정 확인
EXEC sp_configure 'max server memory';
```

---

### 4. 네트워크 요구사항

#### 방화벽 설정

테스트 클라이언트에서 데이터베이스 서버로의 접속을 위해 해당 포트가 열려 있어야 합니다:

| 데이터베이스 | 포트  | 방화벽 명령 (Linux)                             |
| ------------ | ----- | ----------------------------------------------- |
| Oracle       | 1521  | `firewall-cmd --add-port=1521/tcp --permanent`  |
| PostgreSQL   | 5432  | `firewall-cmd --add-port=5432/tcp --permanent`  |
| MySQL        | 3306  | `firewall-cmd --add-port=3306/tcp --permanent`  |
| SQL Server   | 1433  | `firewall-cmd --add-port=1433/tcp --permanent`  |
| Tibero       | 8629  | `firewall-cmd --add-port=8629/tcp --permanent`  |
| IBM DB2      | 50000 | `firewall-cmd --add-port=50000/tcp --permanent` |
| SingleStore  | 3306  | `firewall-cmd --add-port=3306/tcp --permanent`  |

#### 연결 테스트

```bash
# 포트 연결 테스트
nc -zv <호스트> <포트>
# 또는
telnet <호스트> <포트>

# 예시
nc -zv 192.168.0.100 1521
```

---

### 5. 시스템 리소스 요구사항

#### 최소 사양

| 항목   | 최소         | 권장     |
| ------ | ------------ | -------- |
| CPU    | 2코어        | 4코어+   |
| RAM    | 2GB          | 8GB+     |
| 디스크 | 1GB (설치용) | SSD 권장 |

#### JVM 메모리 설정

고부하 테스트 시 JVM 힙 메모리 조정이 필요합니다:

```bash
# 기본 실행 (2GB 힙)
java -Xms1g -Xmx2g -jar multi-db-load-tester-0.2.9.jar ...

# 고부하 테스트 (4GB 힙, 500+ 스레드)
java -Xms2g -Xmx4g -jar multi-db-load-tester-0.2.9.jar ...

# 초고부하 테스트 (8GB 힙, 1000+ 스레드)
java -Xms4g -Xmx8g -XX:+UseG1GC -jar multi-db-load-tester-0.2.9.jar ...
```

#### 스레드 수에 따른 권장 리소스

| 스레드 수 | RAM  | JVM 힙 | 커넥션 풀 |
| --------- | ---- | ------ | --------- |
| ~100      | 4GB  | 2GB    | 100-150   |
| ~200      | 8GB  | 4GB    | 200-250   |
| ~500      | 16GB | 8GB    | 500-600   |
| ~1000     | 32GB | 16GB   | 1000-1200 |

#### 파일 디스크립터 제한 (Linux/macOS)

고부하 테스트 시 파일 디스크립터 제한 증가가 필요할 수 있습니다:

```bash
# 현재 제한 확인
ulimit -n

# 임시 증가
ulimit -n 65535

# 영구 설정 (/etc/security/limits.conf)
*    soft    nofile    65535
*    hard    nofile    65535
```

---

### 6. JDBC 드라이버 (자동 포함)

모든 JDBC 드라이버가 `java/jre/` 디렉토리에 포함되어 있으며, 빌드 시 자동으로 JAR에 포함됩니다.

#### 포함된 드라이버

| 데이터베이스 | 드라이버 파일               | 위치                    |
| ------------ | --------------------------- | ----------------------- |
| Oracle       | ojdbc10.jar                 | `java/jre/oracle/`      |
| PostgreSQL   | postgresql-42.2.9.jar       | `java/jre/postgresql/`  |
| MySQL        | mysql-connector-j-9.5.0.jar | `java/jre/mysql/`       |
| SQL Server   | mssql-jdbc-13.2.1.jre11.jar | `java/jre/sqlserver/`   |
| Tibero       | tibero7-jdbc.jar + 내장 tibero6-jdbc.jar fallback | `java/jre/tibero/` |
| IBM DB2      | jcc-12.1.3.0.jar            | `java/jre/db2/`         |
| SingleStore  | singlestore-jdbc-1.2.1.jar  | `java/jre/singlestore/` |

#### 빌드 방법

```bash
cd java
./build.sh
```

빌드 스크립트가 자동으로:

1. 로컬 JDBC 드라이버를 Maven 로컬 저장소에 설치
2. 모든 드라이버를 포함한 실행 가능한 JAR 생성

> **Note**: 모든 JDBC 드라이버가 `java/jre/` 디렉토리에 포함되어 있습니다.

---

## 빠른 시작

### 1. 빌드

```bash
cd java
./build.sh
```

또는:

```bash
cd java
mvn clean package -DskipTests
```

### 2. 실행

```bash
# 기본 실행 (--truncate로 깨끗한 상태에서 시작, warmup 30초 기본값)
java -jar java/target/multi-db-load-tester-0.2.9.jar \
    --db-type oracle \
    --host localhost --port 1521 --sid XEPDB1 \
    --user test_user --password test_pass \
    --truncate \
    --thread-count 100 \
    --test-duration 60

# warmup 없이 실행
java -jar java/target/multi-db-load-tester-0.2.9.jar \
    --db-type oracle \
    --host localhost --port 1521 --sid XEPDB1 \
    --user test_user --password test_pass \
    --truncate \
    --thread-count 100 \
    --test-duration 60 \
    --warmup 0
```

> **Note**: `--truncate` 옵션은 테스트 전 테이블 데이터를 삭제하고 ID/시퀀스를 리셋합니다. `--warmup` 기본값은 30초입니다.

### 3. 도움말

```bash
java -jar java/target/multi-db-load-tester-0.2.9.jar --help
```

---

## 작업 모드 (--mode)

| 모드          | 설명                                       | 사용 사례                |
| ------------- | ------------------------------------------ | ------------------------ |
| `full`        | INSERT → SELECT → UPDATE → DELETE (기본값) | 전체 CRUD 사이클 검증    |
| `insert-only` | INSERT → COMMIT만                          | 최대 쓰기 처리량 측정    |
| `select-only` | SELECT만                                   | 읽기 성능 측정           |
| `update-only` | UPDATE → COMMIT                            | 업데이트 성능 측정       |
| `delete-only` | DELETE → COMMIT                            | 삭제 성능 측정           |
| `mixed`       | INSERT/SELECT/UPDATE/DELETE 혼합 (60:20:15:5) | 실제 워크로드 시뮬레이션 |
| `read-write`  | 기존 행에 대한 SELECT/UPDATE (`--update-pct`) | 고정 데이터셋 steady-state 측정 |

### ⚠️ 주의: update-only / delete-only / select-only 모드 사용 시

`update-only`, `delete-only`, `select-only`, `mixed`, `read-write` 모드는 **모든 대상 테이블에 기존 데이터가 필요**합니다. `read-write`는 추가로 테이블마다 ID 1부터 연속된 dense 데이터가 필요합니다.

v0.2부터 테이블이 이미 존재하면 **자동으로 재사용**됩니다 (DROP 없음).
따라서 별도 옵션 없이 연속 실행이 가능합니다.

#### 올바른 사용 예시

```bash
# 1단계: insert-only로 데이터 삽입 (--truncate로 깨끗한 상태에서 시작)
java -jar target/multi-db-load-tester-0.2.9.jar \
    --db-type oracle \
    --host 192.168.0.100 --port 1521 --sid ORCL \
    --user test --password pass \
    --truncate \
    --mode insert-only \
    --test-duration 60 \
    --warmup 10

# 2단계: update-only 실행 (--truncate 없이 기존 데이터 유지)
java -jar target/multi-db-load-tester-0.2.9.jar \
    --db-type oracle \
    --host 192.168.0.100 --port 1521 --sid ORCL \
    --user test --password pass \
    --mode update-only \
    --test-duration 60 \
    --warmup 10

# 3단계: delete-only 실행 (--truncate 없이 기존 데이터 유지)
java -jar target/multi-db-load-tester-0.2.9.jar \
    --db-type oracle \
    --host 192.168.0.100 --port 1521 --sid ORCL \
    --user test --password pass \
    --mode delete-only \
    --test-duration 60 \
    --warmup 10
```

> **Note**: 대부분의 테스트에서는 `--truncate` 옵션을 사용하여 일관된 초기 상태에서 시작하는 것을 권장합니다. update-only/delete-only/select-only 모드에서 기존 데이터가 필요한 경우에만 `--truncate`를 생략하세요.

---

## 다중 테이블과 고정 데이터셋

`--table-count N`은 한 사용자/schema에 독립 테이블 N개를 생성합니다. count 1은 기존 `load_test`, count 2 이상은 `load_test_0001` 형식을 사용합니다. Oracle, PostgreSQL, MySQL, Tibero의 명시적 hash partition은 사용하지 않습니다.

워커는 `(workerId - 1) % tableCount`로 테이블에 고정되며, `thread-count`는 `table-count` 이상이어야 합니다. `--preload-rows N`은 시퀀스가 아니라 명시적 ID 1..N을 적재하고 다음 ID 생성 값을 N+1로 맞춥니다.

```bash
# 16개 테이블에 각 250,000행 준비
java -jar target/multi-db-load-tester-0.2.9.jar \
    --db-type oracle --host <host> --service-name PDB1 \
    --user <user> --password <pass> --tablespace IOPS_DATA \
    --table-count 16 --preload-rows 250000 --prepare-only --truncate \
    --min-pool-size 16 --max-pool-size 16

# 준비한 데이터로 64개 워커, UPDATE 20% 실행
java -jar target/multi-db-load-tester-0.2.9.jar \
    --db-type oracle --host <host> --service-name PROD_PDB1 \
    --user <user> --password <pass> --tablespace IOPS_DATA \
    --table-count 16 --thread-count 64 --min-pool-size 64 --max-pool-size 64 \
    --mode read-write --update-pct 20 --warmup 60 --test-duration 1800
```

`read-write`는 INSERT/DELETE가 없으므로 행 수가 고정됩니다. `insert-only`와 `mixed`는 증가형, `delete-only`는 소모형 워크로드이므로 고정 데이터셋 결과와 직접 비교하지 않습니다. `--target-tps`는 전역 상한이며 일정한 요청 도착률을 보장하지 않습니다. 조회/수정/삭제 대상이 없는 경우는 error와 분리된 `miss`로 집계합니다.

### DB별 물리 I/O 집중 프로파일

`--io-intensive`는 지원 DB 어댑터의 `read-write`에서 사용할 수 있습니다. 기존 `load_test`와 분리된 `io_test`와 범위 SELECT/UPDATE work unit을 사용합니다. Oracle은 `PCTFREE 99`와 최소 records-per-block을 적용하고, MySQL은 InnoDB `COMPACT`와 4,000자 행을 사용하며, PostgreSQL·SQL Server·Tibero·DB2·SingleStore도 DB별 4,000자 레이아웃을 사용합니다. 기본 work unit은 64행이며 `--work-unit`으로 변경할 수 있습니다.

```bash
# 전용 물리 I/O 데이터셋 준비
java -jar target/multi-db-load-tester-0.2.9.jar \
    --db-type oracle --host <host> --service-name <service> \
    --user <user> --password <pass> --tablespace IOPS_DATA \
    --table-count 16 --preload-rows <rows-per-table> --prepare-only \
    --io-intensive --work-unit 64 --min-pool-size 16 --max-pool-size 16

# UPDATE 20%의 범위 work unit 실행
java -jar target/multi-db-load-tester-0.2.9.jar \
    --db-type oracle --host <host> --service-name <service> \
    --user <user> --password <pass> --tablespace IOPS_DATA \
    --table-count 16 --thread-count 64 --min-pool-size 64 --max-pool-size 64 \
    --mode read-write --update-pct 20 --warmup 60 --test-duration 300 \
    --io-intensive --work-unit 64
```

이 프로파일은 DB 캐시, redo, 내구성, OS direct-I/O 설정을 자동으로 바꾸지 않습니다. 실행 중 SELECT/UPDATE도 일반 버퍼 경로와 명시적 COMMIT을 사용합니다. 전용 시험 환경에서 실제 segment 크기와 DB 캐시, AWR의 physical read/write를 함께 확인해야 하며, 옵션만으로 물리 I/O가 보장되지는 않습니다. TPS는 개별 행이 아닌 **work unit/sec**이므로 단일 행 워크로드와 직접 비교하지 마십시오.

#### 사용 사례: 최대 commit 처리량과 commit+I/O 압박

다음 두 프로파일은 목적이 다릅니다. SQL 힌트나 자동 DB 튜닝이 아니라 워크로드 프리셋입니다. 데이터를 먼저 준비하고 전용 애플리케이션 계정으로 실행하며, 최대 달성 처리량을 재는 실행에서는 `--target-tps`를 지정하지 마십시오.

**1. 최대 완료 commit 처리량**

위 실행 예시의 워크로드 옵션을 다음으로 교체합니다.

```bash
--io-intensive --mode read-write --update-pct 100 --work-unit 1
```

성공한 work unit마다 행 1개를 UPDATE하고 명시적 COMMIT을 한 번 수행합니다. `error=0`, `miss=0`이면 post-warmup TPS는 클라이언트에서 완료한 UPDATE+COMMIT work unit/sec입니다. 이를 DB의 최대 commit/s로 부르기 전에 서버 측 commit과 로그 동기화 지표를 확인해야 합니다. 워커와 풀을 무조건 크게 잡기보다 단계적으로 늘리며 실제 처리량을 측정하십시오.

**2. commit당 더 큰 변경과 I/O 압박**

별도 실행에서 다음 프로파일을 사용합니다.

```bash
--io-intensive --mode read-write --update-pct 100 --work-unit 64
```

성공한 work unit마다 64행 범위를 UPDATE하고 한 번 COMMIT합니다. commit당 redo와 dirty buffer를 늘려 로그 동기화와 데이터파일 쓰기 압박을 키울 수 있습니다. `--work-unit 1`보다 commit/s가 낮아질 수도 있으며, 이것은 워크로드 차이에 따른 결과이지 곧바로 성능 저하를 뜻하지는 않습니다.

일반 단일 행 기준 실행이 필요하면 `--io-intensive` 없이 `--mode read-write --update-pct 100`을 사용하십시오. 이 경로는 다른 `load_test` 객체와 페이로드를 사용하므로 한 가지 변수만 바꾼 엄밀한 A/B 실험이 아니라 참조 워크로드로 해석해야 합니다.

비교 시 다음 기준을 지키십시오.

- 같은 비교 계열에서는 테이블 수, 테이블당 행 수, 워커, 풀, warmup, 실행 시간, DB 캐시와 내구성 설정을 고정합니다.
- `--work-unit 1`과 `--work-unit 64`는 서로 다른 워크로드로 구분합니다. 일반 단일 행 TPS와 직접 비교하거나 work unit TPS에 행 수를 곱해 동등한 row TPS로 주장하지 마십시오.
- Oracle은 user commits·redo size·`log file sync`, SQL Server는 로그 플러시·`WRITELOG`, MySQL은 redo/binlog 동기화 지표를 클라이언트 결과와 함께 확인합니다.
- physical read/write는 DB와 OS 지표로 확인합니다. 서버 전체 누적 지표에는 다른 활동이 섞일 수 있으므로 이 시험만의 부하로 단정하지 마십시오.
- 기준 측정에서는 redo·binlog·내구성 설정을 완화하지 마십시오. 별도로 승인된 설정 실험은 구분해 기록하고 종료 후 원복해야 합니다.

---

## 데이터베이스별 예제

### Oracle

```bash
# SID 형식
java -jar java/target/multi-db-load-tester-0.2.9.jar \
    --db-type oracle \
    --host 192.168.0.100 --port 1521 --sid ORCL \
    --user test_user --password pass \
    --truncate \
    --thread-count 200 \
    --test-duration 300 \
    --warmup 30

# Service Name 형식
java -jar java/target/multi-db-load-tester-0.2.9.jar \
    --db-type oracle \
    --host 192.168.0.100 --port 1521 --service-name XEPDB1 \
    --user test_user --password pass \
    --truncate \
    --thread-count 200 \
    --test-duration 300 \
    --warmup 30
```

### PostgreSQL

```bash
java -jar java/target/multi-db-load-tester-0.2.9.jar \
    --db-type postgresql \
    --host localhost --port 5432 --database testdb \
    --user test_user --password pass \
    --truncate \
    --thread-count 200 \
    --test-duration 300 \
    --warmup 30
```

### MySQL

```bash
java -jar java/target/multi-db-load-tester-0.2.9.jar \
    --db-type mysql \
    --host localhost --port 3306 --database testdb \
    --user root --password pass \
    --truncate \
    --thread-count 50 \
    --test-duration 300 \
    --warmup 30
```

> **Note**: MySQL 커넥션 풀 기본값은 32입니다. `--min-pool-size`와 `--max-pool-size`에 48, 64 등 명시한 값을 그대로 사용할 수 있습니다.

### SQL Server

```bash
java -jar java/target/multi-db-load-tester-0.2.9.jar \
    --db-type sqlserver \
    --host localhost --port 1433 --database testdb \
    --user sa --password pass \
    --truncate \
    --thread-count 200 \
    --test-duration 300 \
    --warmup 30
```

### Tibero

```bash
# SID 형식
java -jar java/target/multi-db-load-tester-0.2.9.jar \
    --db-type tibero \
    --host 192.168.0.140 --port 8629 --sid tibero \
    --user test_user --password pass \
    --truncate \
    --thread-count 200 \
    --test-duration 300 \
    --warmup 30

# Service Name 형식
java -jar java/target/multi-db-load-tester-0.2.9.jar \
    --db-type tibero \
    --host 192.168.0.140 --port 8629 --service-name tibero_svc \
    --user test_user --password pass \
    --truncate \
    --thread-count 200 \
    --test-duration 300 \
    --warmup 30
```

동일한 CLI로 Tibero 6과 7을 모두 지원합니다. SID나 service name은 서버의 `DB_NAME`과 대소문자까지 정확히 일치해야 하며, 일치하지 않으면 `JDBC-12079`가 발생합니다. 번들 Tibero 7 드라이버로 먼저 접속하고 `JDBC-12030`이 발생하면 내장 Tibero 6 드라이버로 자동 재접속하며 service-name URL을 SID 형식으로 변환합니다. 이 fallback은 서버 버전을 추측하는 것이 아니라 오류 코드로 동작하므로 Tibero 7 서버에서도 발생할 수 있습니다. `--driver-path`를 명시하면 외부 드라이버가 우선하고 auto-fallback은 적용되지 않습니다.

### IBM DB2

```bash
java -jar java/target/multi-db-load-tester-0.2.9.jar \
    --db-type db2 \
    --host localhost --port 50000 --database testdb \
    --user db2inst1 --password pass \
    --truncate \
    --thread-count 200 \
    --test-duration 300 \
    --warmup 30
```

### SingleStore

```bash
java -jar java/target/multi-db-load-tester-0.2.9.jar \
    --db-type singlestore \
    --host localhost --port 3306 --database testdb \
    --user root --password pass \
    --truncate \
    --thread-count 100 \
    --test-duration 300 \
    --warmup 30
```

> **Note**: SingleStore의 커넥션 풀 크기는 기본적으로 32개로 제한됩니다.

---

## 고급 기능

### 직접 JDBC URL 사용 (--jdbc-url)

복잡한 연결 문자열이나 RAC/SCAN 환경에서 직접 JDBC URL을 지정할 수 있습니다.

```bash
# Oracle RAC/SCAN 환경
java -jar java/target/multi-db-load-tester-0.2.9.jar \
    --db-type oracle \
    --jdbc-url "jdbc:oracle:thin:@//scan-ip:1521/SERVICE_NAME" \
    --user test --password pass \
    --truncate \
    --thread-count 100 \
    --test-duration 60

# Oracle TNS 형식
java -jar java/target/multi-db-load-tester-0.2.9.jar \
    --db-type oracle \
    --jdbc-url "jdbc:oracle:thin:@(DESCRIPTION=(ADDRESS=(PROTOCOL=TCP)(HOST=host1)(PORT=1521))(ADDRESS=(PROTOCOL=TCP)(HOST=host2)(PORT=1521))(LOAD_BALANCE=yes)(CONNECT_DATA=(SERVICE_NAME=PROD)))" \
    --user test --password pass \
    --thread-count 100

# PostgreSQL with SSL
java -jar java/target/multi-db-load-tester-0.2.9.jar \
    --db-type postgresql \
    --jdbc-url "jdbc:postgresql://localhost:5432/testdb?ssl=true&sslmode=require" \
    --user test --password pass \
    --thread-count 50

# MySQL with options
java -jar java/target/multi-db-load-tester-0.2.9.jar \
    --db-type mysql \
    --jdbc-url "jdbc:mysql://localhost:3306/testdb?useSSL=false&serverTimezone=UTC&rewriteBatchedStatements=true" \
    --user root --password pass \
    --thread-count 50

# SQL Server with instance name
java -jar java/target/multi-db-load-tester-0.2.9.jar \
    --db-type sqlserver \
    --jdbc-url "jdbc:sqlserver://localhost\\SQLEXPRESS;databaseName=testdb;encrypt=false" \
    --user sa --password pass \
    --thread-count 100

# Tibero
java -jar java/target/multi-db-load-tester-0.2.9.jar \
    --db-type tibero \
    --jdbc-url "jdbc:tibero:thin:@//192.168.0.100:8629/tibero" \
    --user test --password pass \
    --thread-count 100

# IBM DB2
java -jar java/target/multi-db-load-tester-0.2.9.jar \
    --db-type db2 \
    --jdbc-url "jdbc:db2://localhost:50000/testdb:currentSchema=DB2INST1;" \
    --user db2inst1 --password pass \
    --thread-count 100

# SingleStore
java -jar java/target/multi-db-load-tester-0.2.9.jar \
    --db-type singlestore \
    --jdbc-url "jdbc:singlestore://localhost:3306/testdb?allowPublicKeyRetrieval=true" \
    --user root --password pass \
    --thread-count 50
```

> **Note**: `--jdbc-url` 옵션 사용 시 `--host`, `--port`, `--database`, `--sid`, `--service-name` 옵션은 무시됩니다.

---

### 테이블 초기화 후 테스트 (--truncate)

```bash
# 기존 데이터 삭제 후 깨끗한 상태에서 테스트 시작
java -jar java/target/multi-db-load-tester-0.2.9.jar \
    --db-type oracle \
    --host localhost --port 1521 --sid XEPDB1 \
    --user test --password pass \
    --truncate \
    --thread-count 100 \
    --test-duration 60
```

> **Note**: `--truncate` 옵션은 테이블의 모든 데이터를 삭제하고 ID/시퀀스를 1부터 다시 시작합니다.

### 워밍업 + Ramp-up + Rate Limiting

```bash
java -jar java/target/multi-db-load-tester-0.2.9.jar \
    --db-type postgresql \
    --host localhost --port 5432 --database testdb \
    --user test --password pass \
    --truncate \
    --warmup 30 \
    --ramp-up 60 \
    --target-tps 5000 \
    --thread-count 200 \
    --test-duration 300
```

### 배치 INSERT

```bash
java -jar java/target/multi-db-load-tester-0.2.9.jar \
    --db-type mysql \
    --host localhost --port 3306 --database testdb \
    --user root --password pass \
    --truncate \
    --mode insert-only \
    --batch-size 100 \
    --thread-count 50
```

### 결과 내보내기

```bash
# JSON 형식
java -jar java/target/multi-db-load-tester-0.2.9.jar \
    --db-type oracle \
    --host localhost --port 1521 --sid XEPDB1 \
    --user test --password pass \
    --truncate \
    --output-format json \
    --output-file results/test_result.json

# CSV 형식
java -jar java/target/multi-db-load-tester-0.2.9.jar \
    --db-type oracle \
    --host localhost --port 1521 --sid XEPDB1 \
    --user test --password pass \
    --truncate \
    --output-format csv \
    --output-file results/test_result.csv
```

---

## 명령행 옵션

### 필수 옵션

| 옵션         | 설명                                                                               |
| ------------ | ---------------------------------------------------------------------------------- |
| `--db-type`  | 데이터베이스 타입 (oracle, postgresql, mysql, sqlserver, tibero, db2, singlestore) |
| `--host`     | 데이터베이스 호스트                                                                |
| `--user`     | 사용자명                                                                          |
| `--password` | 비밀번호                                                                           |

### 연결 옵션

| 옵션             | 설명                                                |
| ---------------- | --------------------------------------------------- |
| `--port`         | 포트 번호                                           |
| `--database`     | 데이터베이스명 (PostgreSQL, MySQL, SQL Server, DB2) |
| `--sid`          | SID (Oracle, Tibero) - SID 형식 접속                |
| `--service-name` | Service Name (Oracle, Tibero) - Service Name 형식 접속 |
| `--jdbc-url`     | 직접 JDBC URL 지정 (host/port/database 등 무시)     |

### 테스트 옵션

| 옵션              | 기본값 | 설명                                                               |
| ----------------- | ------ | ------------------------------------------------------------------ |
| `--thread-count`  | 100    | 워커 스레드 수                                                     |
| `--table-count`   | 1      | 독립 워크로드 테이블 수                                            |
| `--test-duration` | 300    | 테스트 시간 (초)                                                   |
| `--mode`          | full   | 작업 모드                                                          |
| `--truncate`      | false  | 테스트 전 테이블 TRUNCATE (데이터 삭제, 시퀀스/ID 리셋) - **권장** |
| `--preload-rows`  | 0      | 테이블마다 명시적 ID 1..N 사전 적재 행 수                          |
| `--prepare-only`  | false  | 스키마/데이터 준비 후 부하 없이 종료                                 |
| `--update-pct`    | 20     | read-write 모드의 UPDATE 비율 (0..100)                             |
| `--tablespace`    | IOPS_DATA | Oracle tablespace                                               |
| `--io-intensive`  | false   | DB별 물리 I/O 프로파일. 전용 `io_test` 사용, `read-write` 필수 |
| `--work-unit`     | `--io-intensive` 시 64 | 범위 SELECT/UPDATE work unit의 행 수 (1..4096) |

> **권장**: 일관된 테스트 결과를 위해 `--truncate` 옵션을 항상 사용하는 것을 권장합니다.

### 로그 파일

로그는 **실행 디렉터리 기준 `logs/`**에 기록됩니다. `java/`에서 실행하면 `java/logs/load_test.log`(전체 로그)와 `java/logs/load_test_error.log`(WARN 이상)이며, 리포 루트에서 실행하면 `logs/` 아래에 생성됩니다. 일별 rolling 파일과 `--output-file`로 지정한 CSV/JSON 결과도 같은 위치를 사용할 수 있습니다.

### 워밍업 및 부하 제어

| 옵션           | 기본값 | 설명                                             |
| -------------- | ------ | ------------------------------------------------ |
| `--warmup`     | 30     | 워밍업 기간 (초), 0으로 설정 시 워밍업 없이 시작 |
| `--ramp-up`    | 0      | 점진적 부하 증가 기간 (초)                       |
| `--target-tps` | 0      | 목표 TPS 제한 (0=무제한)                         |
| `--batch-size` | 1      | 배치 INSERT 크기                                 |

### HikariCP 풀 설정

| 옵션                         | 기본값 | 설명                                  |
| ---------------------------- | ------ | ------------------------------------- |
| `--min-pool-size`            | MySQL 32, 기타 100 | 최소 풀 크기. 명시한 값을 그대로 적용 |
| `--max-pool-size`            | MySQL 32, 기타 200 | 최대 풀 크기. MySQL 하드 상한 없음 |
| `--max-lifetime`             | 1800   | 커넥션 최대 수명 (초, 30분)           |
| `--leak-detection-threshold` | 60     | Leak 감지 임계값 (초)                 |
| `--idle-check-interval`      | 30     | 유휴 커넥션 검사 주기 (초)            |
| `--idle-timeout`             | 30     | 유휴 커넥션 제거 시간 (초)            |
| `--keepalive-time`           | 30     | 유휴 커넥션 검증 주기 (초, 최소 30초) |

> **Note**: HikariCP는 `keepalive-time`이 30초 미만이면 자동으로 비활성화합니다. 30초 이상으로 설정해야 합니다.

#### idle-timeout 설정 영향도

| 설정 방향 | 장점                                                               | 단점                                                             |
| --------- | ------------------------------------------------------------------ | ---------------------------------------------------------------- |
| **증가**  | 커넥션 재사용률 증가, 커넥션 생성 비용 감소, 피크 타임 대응력 향상 | 메모리 사용량 증가, DB 세션 리소스 점유, 죽은 커넥션 잔류 가능성 |
| **감소**  | 리소스 효율화, DB 세션 빠른 반환                                   | 커넥션 재생성 빈도 증가, 트래픽 변동 시 성능 저하                |

**환경별 권장값:**

| 환경                | idle-timeout | 이유                          |
| ------------------- | ------------ | ----------------------------- |
| 트래픽 변동 큰 환경 | 300~600초    | 피크 대비 커넥션 유지         |
| 안정적 트래픽       | 60~120초     | 리소스 효율화                 |
| DB 세션 제한 환경   | 30~60초      | DB 리소스 절약                |
| 부하 테스트         | 600초+       | 커넥션 재생성 오버헤드 최소화 |

> **Note**: `idle-timeout`은 `minPoolSize`를 초과하는 유휴 커넥션에만 적용됩니다.

#### keepalive-time 설정 영향도

| 설정 방향 | 장점                                                     | 단점                                         |
| --------- | -------------------------------------------------------- | -------------------------------------------- |
| **증가**  | DB 부하 감소 (검증 쿼리 빈도 감소), 네트워크 트래픽 감소 | 죽은 커넥션 감지 지연, HA Failover 대응 지연 |
| **감소**  | 빠른 장애 감지, HA 환경 빠른 복구                        | DB 부하 증가, 검증 쿼리 오버헤드             |

**환경별 권장값:**

| 환경             | keepalive-time              | 이유                |
| ---------------- | --------------------------- | ------------------- |
| HA/Failover 환경 | 30초 (기본값)               | 빠른 장애 감지 필요 |
| 안정적인 단일 DB | 60~120초                    | DB 부하 감소        |
| 방화벽 있는 환경 | 방화벽 타임아웃의 절반 이하 | 세션 끊김 방지      |

> **Note**: 현재 구현은 Worker 레벨에서 `Connection.isValid()` 검증을 수행하므로, `keepalive-time`을 늘려도 트랜잭션에서 죽은 커넥션을 사용할 위험은 낮습니다.

#### 설정 간 권장 관계

```
idle-timeout > keepalive-time (권장)
```

| 설정             | 역할                  | 권장값                    |
| ---------------- | --------------------- | ------------------------- |
| `keepalive-time` | 유휴 커넥션 검증 주기 | 30초                      |
| `idle-timeout`   | 유휴 커넥션 제거 시간 | keepalive-time × 2~3 이상 |
| `max-lifetime`   | 커넥션 최대 수명      | 1800초 (30분)             |

### 결과 출력

| 옵션                    | 기본값 | 설명                        |
| ----------------------- | ------ | --------------------------- |
| `--output-format`       | none   | 결과 형식 (csv, json)       |
| `--output-file`         | -      | 결과 파일 경로              |
| `--monitor-interval`    | 1.0    | 모니터 출력 간격 (초)       |
| `--sub-second-interval` | 100    | Sub-second 측정 윈도우 (ms) |

### 기타

| 옵션            | 설명                      |
| --------------- | ------------------------- |
| `--print-ddl`   | DDL 스크립트 출력 후 종료 |
| `-h, --help`    | 도움말 출력               |
| `-v, --version` | 버전 출력                 |

---

## 실행 스크립트

각 데이터베이스별 실행 스크립트가 제공됩니다:

```bash
cd java

# 권한 부여
chmod +x *.sh

# 실행
./run_oracle_test.sh
./run_postgresql_test.sh
./run_mysql_test.sh
./run_sqlserver_test.sh
./run_tibero_test.sh
./run_db2_test.sh
```

환경 변수로 설정 가능:

```bash
export ORACLE_HOST=192.168.0.100
export ORACLE_PORT=1521
export ORACLE_SID=ORCL
export ORACLE_USER=test_user
export ORACLE_PASSWORD=test_pass
export THREAD_COUNT=200
export TEST_DURATION=300

./run_oracle_test.sh
```

---

## 모니터링 출력 예시

### 테스트 시작 시 (스키마 설정)

```
# 첫 실행 - 스키마 생성
Setting up database schema...
Tibero schema created successfully

# 재실행 - 기존 스키마 재사용
Setting up database schema...
Tibero schema already exists - reusing existing schema
  (DROP objects manually to recreate, or use --truncate to clear data only)
```

### Warmup 기간 중

```
================================================================================
Warmup period: 30 seconds (Avg TPS will be calculated after warmup)
Total test duration: 30 seconds (warmup) + 120 seconds (measurement) = 150 seconds
================================================================================
[Monitor] [WARMUP]  TXN: 1,234 | INS: 1,234 | SEL: 1,234 | UPD: 1,234 | DEL: 1,234 | ERR: 0 | Avg TPS: - | RT TPS: 1234.00 | Lat(p50/p95/p99): 1.2/2.1/3.5ms | Pool: 95/100
```

### Warmup 종료 후 (측정 기간)

```
================================================================================
[Monitor] *** WARMUP COMPLETED *** Starting measurement phase...
================================================================================
[Monitor] [RUNNING] TXN: 1,523 | INS: 1,523 | SEL: 1,523 | UPD: 1,523 | DEL: 1,523 | ERR: 0 | Avg TPS: 1507.67 | RT TPS: 1523.00 | Lat(p50/p95/p99): 2.3/4.5/8.2ms | Pool: 95/100
```

### Warmup 없이 실행 (--warmup 0)

```
================================================================================
No warmup period. Test duration: 60 seconds
================================================================================
[Monitor] [RUNNING] TXN: 1,523 | INS: 1,523 | SEL: 1,523 | UPD: 1,523 | DEL: 1,523 | ERR: 0 | Avg TPS: 1507.67 | RT TPS: 1523.00 | Lat(p50/p95/p99): 2.3/4.5/8.2ms | Pool: 95/100
```

### 출력 항목 설명

| 항목                  | 설명                                                       |
| --------------------- | ---------------------------------------------------------- |
| `[WARMUP]`            | 워밍업 기간 중 표시                                        |
| `[RUNNING]`           | 측정 기간 중 표시 (워밍업 종료 후 또는 워밍업 없는 경우)   |
| `TXN/INS/SEL/UPD/DEL` | 해당 구간(interval) 동안의 변화량 (delta)                  |
| `ERR`                 | 해당 구간 동안의 에러 수                                   |
| `Avg TPS`             | 평균 TPS (Warmup 있으면 Post-Warmup TPS, 없으면 전체 평균) |
| `RT TPS`              | 실시간 TPS (최근 1초간 트랜잭션 수)                        |
| `Lat(p50/p95/p99)`    | 응답시간 백분위수 (밀리초)                                 |
| `Pool`                | 커넥션 풀 상태 (활성/전체)                                 |

> **Note**: `--mode full` 사용 시 INSERT, SELECT, UPDATE, DELETE가 모두 수행됩니다.

---

## 문제 해결

### HikariCP 커넥션 풀 오류

- `--max-pool-size` 값이 데이터베이스 `max_connections` 설정보다 작은지 확인
- 네트워크 연결 및 방화벽 설정 확인

### DB 재시작 후 커넥션 복구

**v0.2에서 개선된 사항:**

- 워커가 커넥션 사용 전 `Connection.isValid()` 메서드로 유효성 검증
- 유효하지 않은 커넥션 감지 시 즉시 새 커넥션 획득 (최대 3회 재시도)
- 연속 에러 발생 시 빠른 커넥션 재생성 (임계값: 2회, 대기: 100ms)

**HikariCP keepaliveTime 제한:**

- HikariCP는 `keepalive-time`이 **30초 미만이면 비활성화**합니다
- 30초 미만으로 설정하면 경고 메시지와 함께 무시됨:
  ```
  HikariPool-TIBERO - keepaliveTime is less than 30000ms, disabling it.
  ```
- 유휴 커넥션 검증이 필요하면 30초 이상으로 설정하세요

**동작 원리:**

1. 워커가 매 트랜잭션 전 `connection.isValid(2)` 호출 (2초 타임아웃)
2. 유효하지 않으면 커넥션 해제 후 새 커넥션 획득
3. 새 커넥션도 유효성 검증 후 사용 (최대 3회 재시도)
4. DB 재시작 후 빠르게 새 커넥션으로 전환

### Leak Detection 경고

- 워커가 매 트랜잭션마다 커넥션을 획득하고 반납하도록 변경되어, 정상 상황에서는 HikariCP의 "Apparent connection leak detected" 경고가 발생하지 않습니다.
- 경고가 계속 발생한다면 실제 장기 트랜잭션이나 커넥션 누수가 있는 것이므로 `--leak-detection-threshold`를 늘리거나 DB/네트워크를 점검하세요.

### MySQL 풀 크기 제한

- MySQL은 기본적으로 최대 32개 커넥션으로 제한됨
- MySQL 서버의 `max_connections` 설정도 함께 조정 필요

### OutOfMemoryError

- JVM 힙 크기 증가: `-Xmx4g`
- 스레드 수 감소

---

## 프로젝트 구조

```
.
├── README.md                          # 영문 프로젝트 진입점
├── README_ko.md                       # 한글 프로젝트 진입점
├── CHANGELOG.md                       # 릴리스 변경 이력
├── docs/                              # 문서 허브
│   ├── planning/                      # 요구사항·규칙·작업·측정 기록
│   ├── guides/                        # 사용·문제 해결 가이드
│   └── reference/                     # API·프로젝트 구조
└── java/                              # Java 소스
    ├── pom.xml                        # Maven 빌드 설정
    ├── build.sh                       # 빌드 스크립트
    ├── run_*_test.sh                  # 실행 스크립트
    └── src/main/java/com/loadtest/
        ├── MultiDBLoadTester.java     # 메인 클래스
        ├── DatabaseAdapter.java       # DB 어댑터 인터페이스
        ├── AbstractDatabaseAdapter.java # HikariCP 기반 추상 클래스
        ├── OracleAdapter.java         # Oracle 어댑터
        ├── PostgreSQLAdapter.java     # PostgreSQL 어댑터
        ├── MySQLAdapter.java          # MySQL 어댑터
        ├── SQLServerAdapter.java      # SQL Server 어댑터
        ├── TiberoAdapter.java         # Tibero 어댑터
        ├── DB2Adapter.java            # IBM DB2 어댑터
        ├── SingleStoreAdapter.java    # SingleStore 어댑터
        ├── LoadTestWorker.java        # 부하 테스트 워커
        ├── MonitorThread.java         # 모니터링 스레드
        ├── PerformanceCounter.java    # 성능 카운터
        ├── RateLimiter.java           # Rate Limiter
        ├── ResultExporter.java        # 결과 내보내기
        ├── DatabaseConfig.java        # DB 설정
        └── WorkMode.java              # 작업 모드
```

---

## 버전 히스토리

릴리스 기록은 [CHANGELOG.md](CHANGELOG.md), 상세 워크로드 측정값과 증거 로그는 [workload-plan.md](docs/planning/workload-plan.md)를 참조하세요.

---

## 라이선스

MIT License
