# 코딩 규칙 및 에이전트 지침

코딩 에이전트용 프로젝트 지침. 제품 설명은 [README.md](../../README.md), 기술 요구는 [02-trd.md](02-trd.md)를 기준으로 한다. 모든 저장소 경로는 루트 기준으로 적는다.

## 이 레포

Java 17 CLI 부하 테스트 도구. HikariCP로 Oracle / PostgreSQL / MySQL / SQL Server / Tibero / IBM DB2 / SingleStore에 동시 트랜잭션을 넣고 TPS·레이턴시를 측정한다.

현재 버전: **0.2.9** (`java/pom.xml`, JAR 파일명 기준). `MultiDBLoadTester.VERSION` 상수가 문서와 어긋나면 pom 버전을 따른다.

웹앱·프론트엔드·테스트 프레임워크 없음. 변경은 `java/src/main/java/com/loadtest/` 와 문서가 중심이다.

## 레이아웃

```
java/
  pom.xml
  build.sh                          # 로컬 JDBC를 Maven local에 설치 후 shade JAR 생성
  run_*_test.sh                     # DB별 실행 래퍼
  jre/<vendor>/*.jar                # 번들 JDBC 드라이버 (Maven Central이 아님)
  src/main/java/com/loadtest/       # 유일한 애플리케이션 패키지
  target/multi-db-load-tester-0.2.9.jar
```

진입점: `com.loadtest.MultiDBLoadTester`. CLI는 Apache Commons CLI, long option만 사용.

## 경로

이 트리는 Linux와 동기화된다. 문서·스크립트·코드·커밋 모두 레포 기준 상대 경로만 쓴다.

- 사용: `java/build.sh`, `java/jre/oracle/ojdbc10.jar`, `logs/load_test.log`
- 금지: `F:\...`, `C:\...`, `/home/...`, `/mnt/...`, `pwd`로 풀어 낸 호스트 절대 경로

스크립트는 `cd "$(dirname "$0")"` 또는 `"$(dirname "$0")/target/..."`처럼 `$0` 상대 위치를 쓰고, `$(cd ... && pwd)`로 절대 경로를 만들지 않는다. Linux에서 실행하는 셸 스크립트는 LF 줄바꿈으로 저장하고 변경 후 `bash -n`으로 확인한다.

## 빌드 / 실행

작업 디렉터리는 `java/`.

```bash
cd java
./build.sh          # JDBC install:install-file + mvn clean package
```

`mvn package`만 돌리면 `version=local` JDBC 의존성이 없어 실패한다. 드라이버 JAR은 `java/jre/`에 있고 `build.sh`가 로컬 Maven repo에 심는다.

실행 예:

```bash
java -jar target/multi-db-load-tester-0.2.9.jar \
  --db-type oracle --host <host> --user <user> --password <pass> \
  --sid ORCL --thread-count 100 --test-duration 300 --mode full --truncate
```

필수 옵션: `--db-type`, `--user`, `--password`. `--jdbc-url`이 없으면 `--host`도 필수.

작업 모드 (`WorkMode`): `full`, `insert-only`, `select-only`, `update-only`, `delete-only`, `mixed`, `read-write`. SELECT/UPDATE/DELETE/MIXED/READ_WRITE는 기존 행이 필요하고, READ_WRITE는 테이블마다 1부터 시작하는 dense ID가 필요하다.

## 아키텍처

| 클래스 | 역할 |
|--------|------|
| `MultiDBLoadTester` | CLI, 어댑터 팩토리, 워커/모니터 오케스트레이션, shutdown hook |
| `DatabaseAdapter` | DB 작업 계약 |
| `AbstractDatabaseAdapter` | HikariCP 풀, 외부 드라이버 로딩, 공통 CRUD |
| `*Adapter` | DB별 URL, DDL, 시퀀스/ID, dialect |
| `DatabaseConfig` | 빌더 설정 객체 |
| `TableRegistry` | 다중 테이블/시퀀스/인덱스 이름과 식별자 검증 |
| `WorkloadTable`, `TableStats` | 테이블별 ID 범위와 행 수 |
| `WorkloadPreloader` | 명시적 ID 1..N 사전 적재와 다음 ID 설정 |
| `LoadTestWorker` | 스레드당 고정 테이블 트랜잭션 루프 |
| `MonitorThread` | 실시간 TPS 출력 |
| `PerformanceCounter` | TPS, P50/P95/P99. warmup 구간은 평균에서 제외 |
| `RateLimiter` | Token bucket (`--target-tps`) |
| `ResultExporter` | CSV/JSON |

새 DB를 넣을 때:

1. `DatabaseAdapter`를 구현하는 `XxxAdapter` 추가 (가능하면 `AbstractDatabaseAdapter` 상속).
2. `MultiDBLoadTester.createAdapter()`에 분기 추가.
3. `java/jre/<vendor>/`에 JDBC JAR, `build.sh`와 `pom.xml`에 `install-file` + `version=local` 의존성.
4. `run_<vendor>_test.sh`와 `README.md`, `docs/planning/02-trd.md`, `docs/reference/project-structure.md` 갱신.

공통 Hikari 설정·누수 감지·외부 `--driver-path` 로딩은 추상 클래스에 두고, dialect/DDL/시퀀스만 서브클래스에 둔다.

## 건드리면 안 깨지는 제약

- Hikari `autoCommit=false`. 트랜잭션은 워커가 명시적으로 commit/rollback.
- 다중 테이블은 `(workerId - 1) % tableCount`로 고정 할당한다. Oracle/PostgreSQL/MySQL/Tibero의 명시적 hash partition은 사용하지 않는다.
- MySQL 풀 기본값은 min/max 32다. 하드 상한은 없으며 사용자가 명시한 값을 그대로 사용한다.
- `--io-intensive`는 `io_test` 전용 객체와 기본 64행 work unit을 사용한다. Oracle은 `PCTFREE 99`, 그 외 DB는 대형 행 레이아웃을 사용한다. DB 캐시나 내구성 설정은 자동으로 바꾸지 않으며 TPS는 행이 아닌 work unit 기준이다.
- `--preload-rows`는 시퀀스에 의존하지 않고 명시적 ID 1..N을 적재한다. 측정 중 주기적 `MAX(ID)` 조회는 금지한다.
- `--driver-path`는 child-first `DriverOverrideClassLoader`. 지정하면 Tibero auto-fallback을 타지 않는다.
- Tibero 기본은 번들 Tibero 7. `JDBC-12030`이면 fat JAR 안의 `drivers/tibero6-jdbc.jar`로 fallback. Hikari `DriverDataSource`를 우회하려고 `TiberoAdapter.SimpleDriverDataSource`를 쓴다. fallback 때 service-name URL(`@//host:port/svc`)은 SID URL(`@host:port:sid`)로 바꾼다. fallback은 서버 버전 추측이 아니라 오류 코드 기반이므로 Tibero 7 서버에서도 발생할 수 있다. SID/service name은 서버 `DB_NAME`과 대소문자까지 일치해야 하며 자동으로 대소문자를 바꾸지 않는다.
- SingleStore 풀 최대는 32. 그 이상은 어댑터에서 막는다.
- 통계의 Average TPS / latency는 warmup 이후만 사용한다 (`postWarmup`).
- shade JAR 메인 클래스는 `com.loadtest.MultiDBLoadTester`. 서명 파일(`META-INF/*.SF|DSA|RSA`)은 shade에서 제외한다.

## 문서 / git

문서 허브: `docs/README.md`. 루트에는 `README.md`와 `CHANGELOG.md`만 둔다.

- 기획·설계: `docs/planning/`
- 사용 가이드: `docs/guides/`
- API·구조 참조: `docs/reference/`
- 현재 작업: `docs/planning/08-tasks.md`
- 측정 근거: `docs/planning/workload-plan.md`
- 장기 이력: `docs/planning/task-history.md`

버전·지원 DB·CLI 옵션이 바뀌면 pom, run 스크립트의 JAR 파일명, README, TRD, CHANGELOG와 관련 가이드를 같이 맞춘다.

`.gitignore`가 `*.json`과 `*.csv`를 무시한다. 결과 파일은 커밋하지 말고, 설정 JSON을 추가해야 하면 ignore 예외가 필요하다.
