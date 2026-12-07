# 기술 요구사항 문서 (Technical Requirements Document)

## 프로젝트 개요

| 항목 | 내용 |
|------|------|
| **프로젝트명** | Multi-Database HA Workload Testing |
| **버전** | v0.2.9 |
| **목적** | 다중 데이터베이스 환경에서 고가용성(HA) 워크로드 부하 테스트 수행 |
| **언어** | Java 17+ |
| **빌드 도구** | Apache Maven 3.6+ |

---

## 지원 데이터베이스

| 데이터베이스 | 최소 버전 | 권장 버전 | JDBC 드라이버 | 기본 포트 |
|--------------|-----------|-----------|---------------|-----------|
| Oracle | 19c | 21c+ | ojdbc10 | 1521 |
| PostgreSQL | 11 | 15+ | postgresql-42.2.9 | 5432 |
| MySQL | 5.7 | 8.0+ | mysql-connector-j-9.5.0 | 3306 |
| SQL Server | 2016 | 2019+ | mssql-jdbc-13.2.1.jre11 | 1433 |
| Tibero | 6 | 7 | tibero7-jdbc (기본) + tibero6-jdbc (auto-fallback) | 8629 |
| IBM DB2 | 11.1 | 11.5+ | jcc-12.1.3.0 | 50000 |
| SingleStore | 7.5 | 8.0+ | singlestore-jdbc-1.2.1 | 3306 |

---

## 핵심 기능 요구사항

### 1. 커넥션 풀 관리

| 요구사항 ID | 설명 | 구현 상태 |
|-------------|------|-----------|
| CP-001 | HikariCP 기반 고성능 커넥션 풀링 | ✅ 완료 |
| CP-002 | 최소/최대 풀 크기 동적 설정 | ✅ 완료 |
| CP-003 | 커넥션 누수 감지 (Leak Detection) | ✅ 완료 |
| CP-004 | 유휴 커넥션 관리 (idle-timeout, keepalive-time) | ✅ 완료 |
| CP-005 | 커넥션 유효성 검증 (Connection.isValid()) | ✅ 완료 |

### 2. 부하 테스트 기능

| 요구사항 ID | 설명 | 구현 상태 |
|-------------|------|-----------|
| LT-001 | 7가지 작업 모드 지원 (full, insert-only, select-only, update-only, delete-only, mixed, read-write) | ✅ 완료 |
| LT-002 | 최대 1000개 동시 워커 스레드 지원 | ✅ 완료 |
| LT-003 | Token Bucket 기반 Rate Limiting | ✅ 완료 |
| LT-004 | 배치 INSERT 지원 | ✅ 완료 |
| LT-005 | 테스트 시간 설정 (test-duration) | ✅ 완료 |
| LT-006 | 독립 다중 테이블과 워커 고정 할당 (`--table-count`) | ✅ 완료 |
| LT-007 | 명시적 ID 사전 적재와 준비 전용 실행 (`--preload-rows`, `--prepare-only`) | ✅ 완료 |
| LT-008 | 고정 데이터셋 SELECT/UPDATE 비율 제어 (`read-write`, `--update-pct`) | ✅ 완료 |
| LT-009 | MySQL 기본 32 풀과 사용자 지정 min/max 허용 | ✅ 완료 |
| LT-010 | DB별 물리 I/O 집중 프로파일 (`--io-intensive`, `--work-unit`) | ✅ 완료 |

### 3. 모니터링 및 통계

| 요구사항 ID | 설명 | 구현 상태 |
|-------------|------|-----------|
| MN-001 | 실시간 TPS 모니터링 | ✅ 완료 |
| MN-002 | 레이턴시 백분위수 (P50/P95/P99) 측정 | ✅ 완료 |
| MN-003 | 워밍업 기간 통계 제외 | ✅ 완료 |
| MN-004 | CSV/JSON 형식 결과 내보내기 | ✅ 완료 |
| MN-005 | 1초 단위 실시간 모니터링 출력 | ✅ 완료 |
| MN-006 | 테이블별 트랜잭션/error/miss와 전체 miss 집계 | ✅ 완료 |

### 4. JDBC 드라이버 관리

| 요구사항 ID | 설명 | 구현 상태 |
|-------------|------|-----------|
| DR-001 | 외부 JDBC 드라이버 로딩 (`--driver-path` 옵션) | ✅ 완료 |
| DR-002 | child-first ClassLoader (DriverOverrideClassLoader) 기반 드라이버 오버라이드 | ✅ 완료 |
| DR-003 | Tibero 6 JDBC 드라이버 fat JAR 내 리소스 임베드 (`drivers/tibero6-jdbc.jar`) | ✅ 완료 |
| DR-004 | Tibero JDBC-12030 에러 감지 시 자동 fallback (Tibero 7 → Tibero 6 드라이버) | ✅ 완료 |
| DR-005 | 임베디드 드라이버 temp 파일 추출 및 자동 정리 (`deleteOnExit`) | ✅ 완료 |
| DR-006 | `--driver-path` 명시 시 auto-fallback 비활성화 (사용자 지정 우선) | ✅ 완료 |
| DR-007 | HikariCP DriverDataSource classloader 충돌 우회 (`SimpleDriverDataSource` 래퍼) | ✅ 완료 |
| DR-008 | Tibero 6 fallback 시 service name URL → SID URL 자동 변환 | ✅ 완료 |

### 5. 스키마 관리

| 요구사항 ID | 설명 | 구현 상태 |
|-------------|------|-----------|
| SM-001 | 테이블/시퀀스 자동 생성 | ✅ 완료 |
| SM-002 | 기존 스키마 자동 재사용 | ✅ 완료 |
| SM-003 | TRUNCATE 옵션으로 데이터 초기화 | ✅ 완료 |
| SM-004 | 시퀀스/ID 리셋 지원 | ✅ 완료 |
| SM-005 | DBMS별 hash partition 없는 독립 테이블 DDL과 테이블별 ID 생성 객체 | ✅ 완료 |
| SM-006 | 명시적 ID 1..N 검증과 다음 sequence/identity 값 설정 | ✅ 완료 |
| SM-007 | Oracle `io_test` sparse layout과 실패 후 빈 테이블·PK·인덱스 복구 | ✅ 완료 |
| SM-008 | MySQL COMPACT와 DB별 4,000자 레이아웃·페이로드 검증 | ✅ 완료 |

---

## 아키텍처 요구사항

### 시스템 아키텍처

```
┌─────────────────────────────────────────────────────────────────┐
│                    MultiDBLoadTester (메인)                      │
├─────────────────────────────────────────────────────────────────┤
│                                                                 │
│  ┌─────────────┐  ┌─────────────┐  ┌─────────────────────────┐  │
│  │ CLI Parser  │  │ DB Adapter  │  │   HikariCP Pool         │  │
│  │ (Commons    │  │ Factory     │  │   (Connection Pooling)  │  │
│  │  CLI)       │  │             │  │                         │  │
│  └─────────────┘  └─────────────┘  └─────────────────────────┘  │
│                                                                 │
│  ┌─────────────────────────────────────────────────────────────┐│
│  │                    Worker Thread Pool                       ││
│  │  ┌─────────┐ ┌─────────┐ ┌─────────┐       ┌─────────┐     ││
│  │  │Worker 1 │ │Worker 2 │ │Worker 3 │  ...  │Worker N │     ││
│  │  └─────────┘ └─────────┘ └─────────┘       └─────────┘     ││
│  └─────────────────────────────────────────────────────────────┘│
│                                                                 │
│  ┌─────────────┐  ┌─────────────┐  ┌─────────────────────────┐  │
│  │  Monitor    │  │ Rate        │  │   Performance           │  │
│  │  Thread     │  │ Limiter     │  │   Counter               │  │
│  └─────────────┘  └─────────────┘  └─────────────────────────┘  │
│                                                                 │
└─────────────────────────────────────────────────────────────────┘
```

### 디자인 패턴

| 패턴 | 적용 위치 | 설명 |
|------|-----------|------|
| Adapter Pattern | DatabaseAdapter 계층 | 다중 DB 추상화 |
| Builder Pattern | DatabaseConfig | 복잡한 설정 객체 생성 |
| Factory Pattern | DB Adapter 생성 | db-type 기반 어댑터 생성 |
| Template Method | AbstractDatabaseAdapter | 공통 로직 재사용 |

---

## 비기능 요구사항

### 성능 요구사항

| 항목 | 요구사항 |
|------|----------|
| 최대 동시 스레드 | 1,000개 |
| 모니터링 주기 | 1초 이하 |
| 커넥션 풀 최대 크기 | 데이터베이스 설정에 따라 조정 가능 |
| 메모리 사용량 | 스레드 수에 비례하여 조정 |

### 시스템 요구사항

| 항목 | 최소 | 권장 |
|------|------|------|
| CPU | 2코어 | 4코어+ |
| RAM | 2GB | 8GB+ |
| Disk | 1GB | SSD 권장 |
| JVM | Java 17 | Java 21 |

---

## 보안 요구사항

| 요구사항 ID | 설명 | 구현 상태 |
|-------------|------|-----------|
| SEC-001 | 비밀번호 CLI 입력 지원 | ✅ 완료 |
| SEC-002 | 환경변수를 통한 인증 정보 설정 | ✅ 완료 |

---

## 확장 계획

| 기능 | 우선순위 | 상태 |
|------|----------|------|
| 추가 DB 지원 (MongoDB, Redis 등) | Medium | 🔄 계획됨 |
| 웹 대시보드 | Low | 🔄 계획됨 |
| 분산 부하 테스트 | Low | 🔄 계획됨 |
| Prometheus 메트릭 내보내기 | Medium | 🔄 계획됨 |
