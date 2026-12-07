# Changelog

This file records notable changes to Multi-Database Load Tester. The project version is defined by `java/pom.xml`.

## [Unreleased]

### Changed

- Restored the Korean project README as `README_ko.md`. `README.md` remains the English entry point, and Korean documents use the `_ko.md` suffix.

## [0.2.9] - 2026-12-07

### Cross-DB Physical I/O Profiles

- Added common range SELECT/UPDATE work units and dedicated 4,000-character `io_test` payloads while preserving the standard 500-character `load_test` path.
- Added InnoDB `COMPACT` layout, case-normalized row-format validation, and Oracle column/payload migration to 4,000 characters.
- Verified MySQL SELECT/UPDATE/mixed at 1,904.16/121.70/595.13 TPS, Oracle at 1,686.67/1,003.66/1,425.01 TPS, and SQL Server at 1,104.44/797.31/1,296.44 TPS, all with 0 errors/misses/verification failures.
- Completed Tibero 6/7 16-table `io-intensive` runs at UPDATE 0/100/20%, all with 0 errors/misses and 16/16 active tables; verified dense IDs, 4,000-character payloads, PKs, indexes, and next sequences.
- Completed PostgreSQL 18.1 real-server validation across all 7 modes, independent standard and `io-intensive` workloads, 16-table scaling, and a 30-minute standard run, all with 0 errors and preserved dense datasets.
- Recorded PostgreSQL standard 16/32/64-worker results of 1,576.72/1,544.14/1,231.88 TPS and 786.47 TPS for the 30-minute run. Separate UPDATE 0/100/20% I/O profiles reached 632.35/649.00/821.51 work unit/s.
- DB2 and SingleStore have DDL-only verification until test connection details are available.

### Changed

- Reorganized documentation under `docs/planning`, `docs/guides`, and `docs/reference`.
- Kept only `README.md` and `CHANGELOG.md` at the repository root and added a documentation index at `docs/README.md`.
- Added reconstructed PRO-PRJ project context, product requirements, and coding-convention documents without changing product behavior.
- Documented separate `--work-unit 1` maximum-commit-rate and `--work-unit 64` commit+I/O stress use cases, including comparison and server-metric requirements.
- Verified the existing Tibero 7-first driver and `JDBC-12030` fallback against Tibero 6 build 186930 and Tibero 7 build 322442, including exact-case SID and service-name connections with real workloads.
- Documented that Tibero SID/service names must match `DB_NAME` including case (`JDBC-12079`) and that service-name fallback can occur with either server version.
- Recorded Tibero 6 `WE_LOG_FLUSH_SPACE` and Tibero 7 `WE_REDO_LOG_SWITCH` stalls without changing DB settings. Recovered an expired 40-minute preload task by resuming only the remaining committed-dataset shortfall with the existing adapter.

### Fixed

- Normalized `java/run_postgresql_test.sh` to LF line endings. Its committed CRLF endings caused Bash `unexpected end of file` before any database connection; `bash -n` and real standard/I/O wrapper runs now pass.
- Normalized the DB2, SQL Server, and Tibero launchers to LF so all database wrappers pass `bash -n`, and aligned the SingleStore launcher version header with 0.2.9.
- Fixed the SingleStore launcher to forward additional CLI arguments with quoted arrays instead of dropping them in `eval`; `--print-ddl`, `--io-intensive`, and other overrides now reach the Java process without splitting values.

## [0.2.8] - 2026-12-05

### Configurable MySQL Pools and Oracle Physical I/O Profile

- Preserved the MySQL 32/32 default while allowing explicit pool sizes such as 32/48 and 32/64; verified actual 48/48 and 64/64 Hikari pools with 0 errors.
- Added Oracle `--io-intensive` and `--work-unit` with separate `io_test` tables, sparse block layout, range SELECT/UPDATE, and missing-schema-object recovery.
- Verified 4 tables with 256 dense rows each: 31,938 SELECT work units at 1,266.29 TPS, 16,624 UPDATE work units at 676.52 TPS, and a mixed run at 857.62 TPS, all with 0 errors/misses/verification failures.

## [0.2.7] - 2026-12-03

### Version Consistency and Concurrent Multi-Table Workloads

- Aligned Maven, CLI/result metadata, launch scripts, and user documentation on version 0.2.7.
- Restored CLI and exported result version values that had been rolled back to 0.2.5.
- Added independent multi-table DDL, fixed worker-to-table assignment, and removed explicit hash partitions from Oracle/PostgreSQL/MySQL/Tibero.
- Added exact explicit-ID preload, `prepare-only`, fixed-set `read-write`, and configurable UPDATE percentage.
- Added per-table transactions/errors/misses and global miss reporting in console, CSV, and JSON output.
- Verified all 7 modes on Oracle 26ai RAC with a dedicated least-privilege user and independent non-partitioned tables in `IOPS_DATA`.
- Oracle 30-minute run: 4,178,071 transactions, 2,195.02 TPS, 0 errors/misses, all 16 tables active; first/last 5-minute median TPS was 3,116.19/1,965.79, with commit, physical I/O, and RAC waits documented in AWR and OS logs.
- SQL Server 2025 verification: all 7 modes passed with 0 SQL errors; 16/32/64 workers reached 1,595.10/1,802.62/1,762.30 TPS across 16 independent non-partitioned tables.
- SQL Server 30-minute run: 4,239,562 transactions, 2,150.46 TPS, 0 errors/misses; last 5-minute median TPS improved 17.73% from the first 5 minutes.
- Tibero 6 FS07_PS04 verification: all 7 modes passed with 0 SQL errors; 16/32/64 workers reached 1,387.50/1,473.64/1,469.40 TPS across 16 independent non-partitioned tables in `IOPS_DATA`.
- Tibero 30-minute run: 2,363,364 transactions, 977.14 post-warmup TPS, 0 errors/misses; first/last 5-minute median TPS was 1,203.45/888.00 (-26.21%), with dense IDs preserved and server waits documented in `docs/planning/workload-plan.md`.
- MySQL 8.4.5 verification: all 7 modes passed with 0 SQL errors; 16/32/64 workers reached 769.38/878.88/613.66 TPS across 16 independent non-partitioned InnoDB tables, with the 64-worker run capped at a 32-connection pool.
- MySQL 30-minute baseline: 1,614,821 transactions, 839.42 post-warmup TPS, 0 errors/misses; first/last 5-minute median TPS was 901.79/742.02 (-17.72%), with dense IDs preserved, no memory pressure, and commit I/O evidence documented in `docs/planning/workload-plan.md`.
- MySQL post-migration comparison: 1,472,650 transactions and 589.94 post-warmup TPS (-29.72%) despite lower InnoDB log waits; one shared-server A/B run is not enough to attribute the change to MySQL or the new disk, so repeat and group-commit tests remain documented in `docs/planning/08-tasks.md`.

## [0.2.6] - 2026-06-18

### HikariCP Connection Leak Fix

- Refactored `LoadTestWorker` to borrow and release a pooled connection per transaction, instead of holding a single connection for the worker's entire lifetime.
- Eliminates HikariCP "Apparent connection leak detected" warnings under normal operation.
- The connection is released on every path (success, failure, no-data, and exception), so it never exceeds `--leak-detection-threshold`.
- DB-agnostic change in the worker loop, so it applies equally to all 7 databases.
- Verified against SQL Server: 16,308 transactions, 0 errors, 0 leak warnings.

## [0.2.5] - 2025-02-20

### Tibero 6 JDBC Driver Auto-Fallback

- Automatic detection of `JDBC-12030` when connecting to a Tibero 6 server, with fallback to the built-in Tibero 6 driver.
- Embedded `tibero6-jdbc.jar` as a resource in the fat JAR.
- Added automatic Tibero 6/7 connections without `--driver-path`; an explicit external driver still takes priority.
- Added `SimpleDriverDataSource` to avoid the HikariCP `DriverDataSource` classloader conflict.
- Added automatic conversion from service-name URL to SID format for Tibero 6 fallback.
- Verified against Tibero 6: 355 TPS, 0 errors.

## [0.2.4] - 2025-01-06

### Service Names and Direct JDBC URLs

- Added `--service-name` for Oracle and Tibero service-name connections, separately from `--sid`.
- Added `--jdbc-url` for all supported databases, including RAC/SCAN, TNS, and SSL connection strings.
- When `--jdbc-url` is used, `--host`, `--port`, `--database`, `--sid`, and `--service-name` are ignored.

```bash
# SID format
java -jar multi-db-load-tester-0.2.9.jar --db-type oracle --host localhost \
    --port 1521 --sid ORCL --user test --password pass

# Service Name format
java -jar multi-db-load-tester-0.2.9.jar --db-type oracle --host localhost \
    --port 1521 --service-name XEPDB1 --user test --password pass

# Direct JDBC URL
java -jar multi-db-load-tester-0.2.9.jar --db-type oracle \
    --jdbc-url "jdbc:oracle:thin:@//scan-ip:1521/SERVICE" \
    --user test --password pass
```

## [0.2.3] - 2025-12-29

### SingleStore Support

- Integrated SingleStore JDBC driver 1.2.1 and added `SingleStoreAdapter.java`.
- Preserved the SingleStore connection-pool limit of 32.
- Added `run_singlestore_test.sh` and expanded supported databases from 6 to 7.

## [0.2.2] - 2025-12-19

### Result Statistics

- Changed `Average TPS` and latency statistics to use post-warmup measurements.

## [0.2] - 2025-12-15

### Schema, Connections, and Monitoring

- Added `--truncate` to delete table data and reset IDs/sequences before testing.
- Added `--idle-timeout` and `--keepalive-time` for HikariCP idle connection management.
- Added connection validation and faster reacquisition after DB restarts.
- Changed monitoring counters to interval deltas and added `[WARMUP]` and `[RUNNING]` states.
- Changed the default warmup from 0 to 30 seconds and excluded warmup from average TPS.
- Reused existing tables/sequences instead of deleting them.
- Fixed average TPS output when `--warmup 0` is used.

## [0.1] - 2025-12-14

### Initial Release

- Supported Oracle, PostgreSQL, MySQL, SQL Server, Tibero, and IBM DB2.
- Added HikariCP pooling, 6 operation modes, warmup, ramp-up, rate limiting, and batch INSERT.
- Added CSV/JSON export and real-time TPS and P50/P95/P99 monitoring.
