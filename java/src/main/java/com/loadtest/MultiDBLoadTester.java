package com.loadtest;

import org.apache.commons.cli.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Multi-Database Load Tester v0.2.9 (HikariCP Version)
 *
 * 지원 데이터베이스: Oracle, PostgreSQL, MySQL, SQL Server, Tibero, IBM DB2, SingleStore
 */
public class MultiDBLoadTester {
    private static final Logger logger = LoggerFactory.getLogger(MultiDBLoadTester.class);
    private static final String VERSION = "0.2.9";

    private final DatabaseConfig config;
    private DatabaseAdapter dbAdapter;
    private PerformanceCounter perfCounter;
    private final AtomicBoolean shutdownRequested = new AtomicBoolean(false);

    public MultiDBLoadTester(DatabaseConfig config) {
        this.config = config;
        this.dbAdapter = createAdapter(config.getDbType());
    }

    private DatabaseAdapter createAdapter(String dbType) {
        return switch (dbType.toLowerCase()) {
            case "oracle" -> new OracleAdapter();
            case "postgresql", "postgres", "pg" -> new PostgreSQLAdapter();
            case "mysql" -> new MySQLAdapter();
            case "sqlserver", "mssql" -> new SQLServerAdapter();
            case "tibero" -> new TiberoAdapter();
            case "db2" -> new DB2Adapter();
            case "singlestore" -> new SingleStoreAdapter();
            default -> throw new IllegalArgumentException("Unsupported database type: " + dbType);
        };
    }

    public void printDDL() {
        for (String tableName : TableRegistry.tableNames(config.getTableCount(), config.isIoIntensive())) {
            System.out.println("\n" + "=".repeat(80));
            System.out.println("DDL for " + config.getDbType().toUpperCase() + " - " + tableName);
            System.out.println("=".repeat(80));
            System.out.println(dbAdapter.getDDL(tableName, config));
        }
        System.out.println("=".repeat(80) + "\n");
    }

    public void runLoadTest(int threadCount, int durationSeconds, WorkMode mode,
                            boolean truncateTable, boolean prepareOnly, double monitorInterval,
                            int subSecondIntervalMs, int warmupSeconds, int rampUpSeconds,
                            int targetTps, int batchSize,
                            String outputFormat, String outputFile) {

        logger.info("Starting load test: {} threads, {} tables, {}s (mode: {})",
                threadCount, config.getTableCount(), durationSeconds, mode.getValue());
        if (config.isIoIntensive()) {
            logger.info("I/O-intensive profile: workUnit={}, tablePrefix=io_test", config.getWorkUnit());
        }

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            if (!shutdownRequested.get()) {
                shutdownRequested.set(true);
                logger.info("\n[Shutdown] Graceful shutdown requested. Finishing current transactions...");
            }
        }));

        dbAdapter.createConnectionPool(config);
        try {
            List<String> tableNames = TableRegistry.tableNames(config.getTableCount(), config.isIoIntensive());
            prepareSchema(tableNames, truncateTable);
            List<WorkloadTable> tables;
            try {
                tables = new WorkloadPreloader(dbAdapter, config).prepare(tableNames, batchSize);
            } catch (SQLException e) {
                throw new IllegalStateException("Data preparation failed: " + e.getMessage(), e);
            }

            if (prepareOnly) {
                logger.info("Preparation completed for {} tables", tables.size());
                return;
            }

            validateTables(mode, tables);
            perfCounter = new PerformanceCounter(subSecondIntervalMs);

            Instant now = Instant.now();
            Instant warmupEndTime = warmupSeconds > 0 ? now.plus(warmupSeconds, ChronoUnit.SECONDS) : null;
            Instant endTime = now.plus(durationSeconds + warmupSeconds, ChronoUnit.SECONDS);

            if (warmupSeconds > 0) {
                perfCounter.setWarmupEndTime(warmupEndTime.toEpochMilli());
                logger.info("================================================================================");
                logger.info("Warmup period: {} seconds (Avg TPS will be calculated after warmup)", warmupSeconds);
                logger.info("Total test duration: {} seconds (warmup) + {} seconds (measurement) = {} seconds",
                        warmupSeconds, durationSeconds, warmupSeconds + durationSeconds);
                logger.info("================================================================================");
            } else {
                logger.info("================================================================================");
                logger.info("No warmup period. Test duration: {} seconds", durationSeconds);
                logger.info("================================================================================");
            }

            RateLimiter rateLimiter = targetTps > 0 ? new RateLimiter(targetTps) : null;
            if (targetTps > 0) {
                logger.info("Target TPS: {}", targetTps);
            }

            MonitorThread monitor = new MonitorThread(
                    monitorInterval, endTime, dbAdapter, perfCounter, shutdownRequested);
            monitor.start();

            int totalTransactions = 0;
            long rampUpDelayMs = rampUpSeconds > 0 ? (rampUpSeconds * 1000L) / threadCount : 0;
            Map<String, Integer> tableWorkerCounts = getTableWorkerCounts(threadCount, tables);

            ExecutorService executor = Executors.newFixedThreadPool(threadCount,
                    r -> new Thread(r, "Worker"));
            List<Future<Integer>> futures = new ArrayList<>();

            try {
                for (int i = 0; i < threadCount; i++) {
                    if (rampUpDelayMs > 0 && i > 0) {
                        Thread.sleep(rampUpDelayMs);
                        if (shutdownRequested.get()) {
                            break;
                        }
                    }

                    WorkloadTable table = tables.get(i % tables.size());
                    LoadTestWorker worker = new LoadTestWorker(
                            i + 1, dbAdapter, endTime, mode, table, batchSize, config.getUpdatePct(),
                            config.isIoIntensive(), config.getWorkUnit(), rateLimiter, perfCounter, shutdownRequested);

                    futures.add(executor.submit(worker));
                }

                for (Future<Integer> future : futures) {
                    try {
                        totalTransactions += future.get();
                    } catch (Exception e) {
                        logger.error("Worker failed: {}", e.getMessage());
                    }
                }

            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                executor.shutdown();
                try {
                    executor.awaitTermination(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    executor.shutdownNow();
                    Thread.currentThread().interrupt();
                }
            }

            monitor.stopMonitor();
            try {
                monitor.join(5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            monitor.logFinalSnapshot();

            printFinalStats(threadCount, durationSeconds, totalTransactions, mode,
                    warmupSeconds, targetTps, batchSize, tables, tableWorkerCounts);

            if (outputFormat != null && outputFile != null) {
                exportResults(outputFormat, outputFile, threadCount, durationSeconds, mode,
                        tables, tableWorkerCounts);
            }
        } finally {
            dbAdapter.closePool();
        }
    }

    private void prepareSchema(List<String> tableNames, boolean truncateTable) {
        logger.info("Setting up {} database tables...", tableNames.size());
        try (Connection conn = dbAdapter.getConnection()) {
            for (String tableName : tableNames) {
                dbAdapter.setupSchema(conn, tableName, config);
            }
            if (truncateTable) {
                for (String tableName : tableNames) {
                    logger.info("Truncating {}", tableName);
                    dbAdapter.truncateTable(conn, tableName);
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Schema preparation failed: " + e.getMessage(), e);
        }
    }

    private void validateTables(WorkMode mode, List<WorkloadTable> tables) {
        boolean needsData = mode == WorkMode.SELECT_ONLY || mode == WorkMode.UPDATE_ONLY ||
                mode == WorkMode.DELETE_ONLY || mode == WorkMode.MIXED || mode == WorkMode.READ_WRITE;
        if (!needsData) {
            return;
        }
        for (WorkloadTable table : tables) {
            TableStats stats = table.getStats();
            if (stats.isEmpty()) {
                throw new IllegalStateException("Mode " + mode.getValue() + " requires existing rows in every table; " +
                        table.getTableName() + " is empty. Use --preload-rows or --prepare-only first.");
            }
            if (mode == WorkMode.READ_WRITE && !stats.isDenseFromOne()) {
                throw new IllegalStateException("Mode read-write requires dense IDs starting at 1 in " +
                        table.getTableName() + "; use --truncate --preload-rows <N>");
            }
            if (config.isIoIntensive() && stats.getRowCount() < config.getWorkUnit()) {
                throw new IllegalStateException("Table " + table.getTableName() +
                        " has fewer rows than work-unit=" + config.getWorkUnit());
            }
        }
    }

    private Map<String, Integer> getTableWorkerCounts(int threadCount, List<WorkloadTable> tables) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (int i = 0; i < threadCount; i++) {
            String tableName = tables.get(i % tables.size()).getTableName();
            counts.merge(tableName, 1, Integer::sum);
        }
        return counts;
    }

    private void printFinalStats(int threadCount, int durationSeconds, int totalTransactions,
                                 WorkMode mode, int warmupSeconds, int targetTps, int batchSize,
                                 List<WorkloadTable> tables, Map<String, Integer> tableWorkerCounts) {
        Map<String, Object> stats = perfCounter.getStats();
        Map<String, Double> latencyStats = perfCounter.getLatencyStats();
        long totalRows = tables.stream().mapToLong(table -> table.getStats().getRowCount()).sum();

        System.out.println("\n" + "=".repeat(80));
        System.out.println("LOAD TEST COMPLETED (HikariCP)");
        System.out.println("=".repeat(80));
        System.out.println("Configuration:");
        System.out.printf("  - Database: %s%n", config.getDbType().toUpperCase());
        System.out.printf("  - Host: %s%n", config.getHost());
        System.out.printf("  - Mode: %s%n", mode.getValue());
        System.out.printf("  - Tables: %d (initial rows: %,d)%n", tables.size(), totalRows);
        if ("oracle".equalsIgnoreCase(config.getDbType())) {
            System.out.printf("  - Tablespace: %s%n", config.getTablespace());
        }
        System.out.printf("  - Threads: %d%n", threadCount);
        if (mode == WorkMode.READ_WRITE) System.out.printf("  - Update Pct: %d%%%n", config.getUpdatePct());
        if (config.isIoIntensive()) System.out.printf("  - I/O Intensive Work Unit: %d rows%n", config.getWorkUnit());
        System.out.printf("  - Duration: %ds%n", durationSeconds);
        if (warmupSeconds > 0) System.out.printf("  - Warmup: %ds%n", warmupSeconds);
        if (targetTps > 0) System.out.printf("  - Target TPS: %d%n", targetTps);
        if (batchSize > 1) System.out.printf("  - Batch Size: %d%n", batchSize);
        System.out.println("-".repeat(80));
        System.out.println("Results:");
        System.out.printf("  - Total Transactions: %,d%n", stats.get("totalTransactions"));
        System.out.printf("  - Total Inserts: %,d%n", stats.get("totalInserts"));
        System.out.printf("  - Total Selects: %,d%n", stats.get("totalSelects"));
        System.out.printf("  - Total Updates: %,d%n", stats.get("totalUpdates"));
        System.out.printf("  - Total Deletes: %,d%n", stats.get("totalDeletes"));
        System.out.printf("  - Total Errors: %,d%n", stats.get("totalErrors"));
        System.out.printf("  - Total Misses: %,d%n", stats.get("totalMisses"));
        System.out.printf("  - Active Tables: %d/%d%n", stats.get("activeTables"), tables.size());
        System.out.printf("  - Elapsed Time: %.2fs%n", stats.get("elapsedSeconds"));
        if (warmupSeconds > 0) {
            System.out.printf("  - Average TPS: %.2f%n", stats.get("postWarmupTps"));
        } else {
            System.out.printf("  - Average TPS: %.2f%n", stats.get("avgTps"));
        }
        System.out.println("-".repeat(80));
        System.out.println("Latency:");
        System.out.printf("  - Average: %.2fms%n", latencyStats.get("avg"));
        System.out.printf("  - P50: %.2fms%n", latencyStats.get("p50"));
        System.out.printf("  - P95: %.2fms%n", latencyStats.get("p95"));
        System.out.printf("  - P99: %.2fms%n", latencyStats.get("p99"));
        System.out.printf("  - Min: %.2fms%n", latencyStats.get("min"));
        System.out.printf("  - Max: %.2fms%n", latencyStats.get("max"));
        System.out.println("-".repeat(80));
        System.out.println("Per-table statistics:");
        for (Map.Entry<String, Map<String, Object>> entry
                : perfCounter.getPerTableStatistics(tableWorkerCounts).entrySet()) {
            Map<String, Object> tableStats = entry.getValue();
            System.out.printf("  - %s: workers=%d, tx=%,d, errors=%,d, misses=%,d%n",
                    entry.getKey(), tableStats.get("workers"), tableStats.get("transactions"),
                    tableStats.get("errors"), tableStats.get("misses"));
        }
        System.out.println("=".repeat(80));
    }

    private void exportResults(String format, String filepath, int threadCount,
                               int durationSeconds, WorkMode mode, List<WorkloadTable> tables,
                               Map<String, Integer> tableWorkerCounts) {
        Map<String, Object> stats = perfCounter.getStats();
        Map<String, Double> latencyStats = perfCounter.getLatencyStats();
        List<Map<String, Object>> timeSeries = perfCounter.getTimeSeries();
        Map<String, Map<String, Object>> perTableStatistics = perfCounter.getPerTableStatistics(tableWorkerCounts);

        Map<String, Object> configMap = new LinkedHashMap<>();
        configMap.put("dbType", config.getDbType());
        configMap.put("host", config.getHost());
        configMap.put("mode", mode.getValue());
        configMap.put("threadCount", threadCount);
        configMap.put("tableCount", tables.size());
        configMap.put("initialTotalRows", tables.stream().mapToLong(table -> table.getStats().getRowCount()).sum());
        configMap.put("preloadRowsPerTable", config.getPreloadRows());
        configMap.put("updatePct", config.getUpdatePct());
        configMap.put("ioIntensive", config.isIoIntensive());
        if (config.isIoIntensive()) {
            configMap.put("workUnit", config.getWorkUnit());
        }
        if ("oracle".equalsIgnoreCase(config.getDbType())) {
            configMap.put("tablespace", config.getTablespace());
        }
        configMap.put("durationSeconds", durationSeconds);
        configMap.put("minPoolSize", config.getMinPoolSize());
        configMap.put("maxPoolSize", config.getMaxPoolSize());

        if ("csv".equalsIgnoreCase(format)) {
            ResultExporter.exportCsv(filepath, stats, timeSeries, configMap, perTableStatistics);
        } else if ("json".equalsIgnoreCase(format)) {
            ResultExporter.exportJson(filepath, stats, timeSeries, configMap, latencyStats, perTableStatistics);
        }
    }

    public static void main(String[] args) {
        File logsDir = new File("logs");
        if (!logsDir.exists()) {
            logsDir.mkdirs();
        }

        Options options = buildOptions();
        CommandLineParser parser = new DefaultParser();

        try {
            CommandLine cmd = parser.parse(options, args);

            if (cmd.hasOption("help")) {
                printHelp(options);
                return;
            }

            if (cmd.hasOption("version")) {
                System.out.println("Multi-Database Load Tester v" + VERSION + " (HikariCP)");
                return;
            }

            boolean hasJdbcUrl = cmd.hasOption("jdbc-url");
            if (!cmd.hasOption("db-type") || !cmd.hasOption("user") || !cmd.hasOption("password")) {
                System.err.println("Error: Required options missing: --db-type, --user, --password");
                printHelp(options);
                System.exit(1);
            }
            if (!hasJdbcUrl && !cmd.hasOption("host")) {
                System.err.println("Error: --host is required when --jdbc-url is not specified");
                printHelp(options);
                System.exit(1);
            }

            boolean mysqlPoolDefaults = "mysql".equalsIgnoreCase(cmd.getOptionValue("db-type"));
            int minPoolSize = Integer.parseInt(cmd.getOptionValue("min-pool-size", mysqlPoolDefaults ? "32" : "100"));
            int maxPoolSize = Integer.parseInt(cmd.getOptionValue("max-pool-size", mysqlPoolDefaults ? "32" : "200"));
            if (mysqlPoolDefaults && !cmd.hasOption("min-pool-size") && cmd.hasOption("max-pool-size")) {
                minPoolSize = Math.min(minPoolSize, maxPoolSize);
            }
            if (mysqlPoolDefaults && !cmd.hasOption("max-pool-size") && cmd.hasOption("min-pool-size")) {
                maxPoolSize = Math.max(maxPoolSize, minPoolSize);
            }
            if (minPoolSize < 1 || maxPoolSize < 1 || minPoolSize > maxPoolSize) {
                throw new IllegalArgumentException("min-pool-size must be between 1 and max-pool-size");
            }
            boolean ioIntensive = cmd.hasOption("io-intensive");
            int workUnit = Integer.parseInt(cmd.getOptionValue("work-unit", ioIntensive ? "64" : "1"));

            DatabaseConfig config = DatabaseConfig.builder()
                    .dbType(cmd.getOptionValue("db-type"))
                    .host(cmd.getOptionValue("host"))
                    .port(cmd.hasOption("port") ? Integer.parseInt(cmd.getOptionValue("port")) : 0)
                    .database(cmd.getOptionValue("database"))
                    .sid(cmd.getOptionValue("sid"))
                    .serviceName(cmd.getOptionValue("service-name"))
                    .jdbcUrl(cmd.getOptionValue("jdbc-url"))
                    .user(cmd.getOptionValue("user"))
                    .password(cmd.getOptionValue("password"))
                    .minPoolSize(minPoolSize)
                    .maxPoolSize(maxPoolSize)
                    .maxLifetimeSeconds(Integer.parseInt(cmd.getOptionValue("max-lifetime", "1800")))
                    .leakDetectionThresholdSeconds(Integer.parseInt(cmd.getOptionValue("leak-detection-threshold", "60")))
                    .idleCheckIntervalSeconds(Integer.parseInt(cmd.getOptionValue("idle-check-interval", "30")))
                    .idleTimeoutSeconds(Integer.parseInt(cmd.getOptionValue("idle-timeout", "30")))
                    .keepaliveTimeSeconds(Integer.parseInt(cmd.getOptionValue("keepalive-time", "30")))
                    .driverPath(cmd.getOptionValue("driver-path"))
                    .tableCount(Integer.parseInt(cmd.getOptionValue("table-count", "1")))
                    .preloadRows(Long.parseLong(cmd.getOptionValue("preload-rows", "0")))
                    .updatePct(Integer.parseInt(cmd.getOptionValue("update-pct", "20")))
                    .tablespace(cmd.getOptionValue("tablespace", "IOPS_DATA"))
                    .ioIntensive(ioIntensive)
                    .workUnit(workUnit)
                    .build();

            validateCommonOptions(cmd, config);
            MultiDBLoadTester tester = new MultiDBLoadTester(config);

            if (cmd.hasOption("print-ddl")) {
                tester.printDDL();
                return;
            }

            int threadCount = Integer.parseInt(cmd.getOptionValue("thread-count", "100"));
            int warmupSeconds = Integer.parseInt(cmd.getOptionValue("warmup", "30"));
            int rampUpSeconds = Integer.parseInt(cmd.getOptionValue("ramp-up", "0"));
            WorkMode mode = WorkMode.fromString(cmd.getOptionValue("mode", "full"));
            validateRunOptions(cmd, config, threadCount, warmupSeconds, rampUpSeconds, mode);

            tester.runLoadTest(
                    threadCount,
                    Integer.parseInt(cmd.getOptionValue("test-duration", "300")),
                    mode,
                    cmd.hasOption("truncate"),
                    cmd.hasOption("prepare-only"),
                    Double.parseDouble(cmd.getOptionValue("monitor-interval", "1.0")),
                    Integer.parseInt(cmd.getOptionValue("sub-second-interval", "100")),
                    warmupSeconds,
                    rampUpSeconds,
                    Integer.parseInt(cmd.getOptionValue("target-tps", "0")),
                    Integer.parseInt(cmd.getOptionValue("batch-size", "1")),
                    cmd.getOptionValue("output-format"),
                    cmd.getOptionValue("output-file")
            );

        } catch (ParseException e) {
            System.err.println("Error: " + e.getMessage());
            printHelp(options);
            System.exit(1);
        } catch (RuntimeException e) {
            System.err.println("Error: " + e.getMessage());
            System.exit(1);
        }
    }

    private static void validateCommonOptions(CommandLine cmd, DatabaseConfig config) {
        TableRegistry.tableNames(config.getTableCount(), config.isIoIntensive());
        if (config.getPreloadRows() < 0) {
            throw new IllegalArgumentException("preload-rows must be zero or greater");
        }
        if (config.getUpdatePct() < 0 || config.getUpdatePct() > 100) {
            throw new IllegalArgumentException("update-pct must be between 0 and 100");
        }
        if (!"oracle".equalsIgnoreCase(config.getDbType()) && cmd.hasOption("tablespace")) {
            throw new IllegalArgumentException("tablespace is only supported for Oracle");
        }
        if ("oracle".equalsIgnoreCase(config.getDbType())) {
            TableRegistry.validateTablespace(config.getTablespace());
        }
        if (config.getWorkUnit() < 1 || config.getWorkUnit() > 4096) {
            throw new IllegalArgumentException("work-unit must be between 1 and 4096");
        }
        if (!config.isIoIntensive() && cmd.hasOption("work-unit")) {
            throw new IllegalArgumentException("work-unit requires io-intensive");
        }
        if (config.isIoIntensive() && config.getPreloadRows() > 0 &&
                config.getPreloadRows() < config.getWorkUnit()) {
            throw new IllegalArgumentException("preload-rows must be greater than or equal to work-unit");
        }
    }

    private static void validateRunOptions(CommandLine cmd, DatabaseConfig config, int threadCount,
                                           int warmupSeconds, int rampUpSeconds, WorkMode mode) {
        if (threadCount < 1) {
            throw new IllegalArgumentException("thread-count must be greater than zero");
        }
        if (threadCount < config.getTableCount()) {
            throw new IllegalArgumentException("thread-count must be greater than or equal to table-count");
        }
        if (warmupSeconds < 0 || rampUpSeconds < 0) {
            throw new IllegalArgumentException("warmup and ramp-up must be zero or greater");
        }
        if (rampUpSeconds > warmupSeconds) {
            throw new IllegalArgumentException("ramp-up must be less than or equal to warmup");
        }
        if (config.isIoIntensive() && mode != WorkMode.READ_WRITE) {
            throw new IllegalArgumentException("io-intensive requires --mode read-write");
        }
        if (mode != WorkMode.READ_WRITE && cmd.hasOption("update-pct")) {
            logger.warn("update-pct is only used by read-write mode and will be ignored");
        }
    }

    private static Options buildOptions() {
        Options options = new Options();

        options.addOption(Option.builder().longOpt("db-type")
                .hasArg().desc("Database type: oracle, postgresql, mysql, sqlserver, tibero, db2, singlestore").build());
        options.addOption(Option.builder().longOpt("host")
                .hasArg().desc("Database host").build());
        options.addOption(Option.builder().longOpt("user")
                .hasArg().desc("Database user").build());
        options.addOption(Option.builder().longOpt("password")
                .hasArg().desc("Database password").build());

        options.addOption(Option.builder().longOpt("port")
                .hasArg().desc("Database port").build());
        options.addOption(Option.builder().longOpt("database")
                .hasArg().desc("Database name (PostgreSQL, MySQL, SQL Server)").build());
        options.addOption(Option.builder().longOpt("sid")
                .hasArg().desc("SID (Oracle, Tibero) - legacy SID format").build());
        options.addOption(Option.builder().longOpt("service-name")
                .hasArg().desc("Service Name (Oracle, Tibero) - service name format").build());
        options.addOption(Option.builder().longOpt("jdbc-url")
                .hasArg().desc("Direct JDBC URL (overrides host/port/database/sid/service-name)").build());
        options.addOption(Option.builder().longOpt("driver-path")
                .hasArg().desc("External JDBC driver JAR path (overrides bundled driver)").build());

        options.addOption(Option.builder().longOpt("thread-count")
                .hasArg().desc("Number of worker threads (default: 100)").build());
        options.addOption(Option.builder().longOpt("table-count")
                .hasArg().desc("Number of independent workload tables (default: 1)").build());
        options.addOption(Option.builder().longOpt("test-duration")
                .hasArg().desc("Test duration in seconds (default: 300)").build());
        options.addOption(Option.builder().longOpt("mode")
                .hasArg().desc("Work mode: full, insert-only, select-only, update-only, delete-only, mixed, read-write (default: full)").build());
        options.addOption(Option.builder().longOpt("truncate")
                .desc("Truncate workload tables before test").build());
        options.addOption(Option.builder().longOpt("preload-rows")
                .hasArg().desc("Preload exact dense rows per table (default: 0)").build());
        options.addOption(Option.builder().longOpt("prepare-only")
                .desc("Prepare schema and data, then exit without running load").build());
        options.addOption(Option.builder().longOpt("update-pct")
                .hasArg().desc("UPDATE percentage for read-write mode (default: 20)").build());
        options.addOption(Option.builder().longOpt("tablespace")
                .hasArg().desc("Oracle tablespace (default: IOPS_DATA)").build());
        options.addOption(Option.builder().longOpt("io-intensive")
                .desc("Physical I/O profile with dedicated io_test tables and range work units").build());
        options.addOption(Option.builder().longOpt("work-unit")
                .hasArg().desc("Rows per io-intensive work unit (default: 64)").build());

        options.addOption(Option.builder().longOpt("warmup")
                .hasArg().desc("Warmup period in seconds (default: 30)").build());
        options.addOption(Option.builder().longOpt("ramp-up")
                .hasArg().desc("Ramp-up period within warmup in seconds (default: 0)").build());
        options.addOption(Option.builder().longOpt("target-tps")
                .hasArg().desc("Target TPS limit, 0 for unlimited (default: 0)").build());
        options.addOption(Option.builder().longOpt("batch-size")
                .hasArg().desc("Batch insert size (default: 1)").build());

        options.addOption(Option.builder().longOpt("output-format")
                .hasArg().desc("Output format: csv, json").build());
        options.addOption(Option.builder().longOpt("output-file")
                .hasArg().desc("Output file path").build());

        options.addOption(Option.builder().longOpt("monitor-interval")
                .hasArg().desc("Monitor output interval in seconds (default: 1.0)").build());
        options.addOption(Option.builder().longOpt("sub-second-interval")
                .hasArg().desc("Sub-second measurement window in ms (default: 100)").build());

        options.addOption(Option.builder().longOpt("min-pool-size")
                .hasArg().desc("Minimum pool size (default: 32 for MySQL, 100 otherwise)").build());
        options.addOption(Option.builder().longOpt("max-pool-size")
                .hasArg().desc("Maximum pool size (default: 32 for MySQL, 200 otherwise)").build());
        options.addOption(Option.builder().longOpt("max-lifetime")
                .hasArg().desc("Connection max lifetime in seconds (default: 1800)").build());
        options.addOption(Option.builder().longOpt("leak-detection-threshold")
                .hasArg().desc("Leak detection threshold in seconds (default: 60)").build());
        options.addOption(Option.builder().longOpt("idle-check-interval")
                .hasArg().desc("Idle connection check interval in seconds (default: 30)").build());
        options.addOption(Option.builder().longOpt("idle-timeout")
                .hasArg().desc("Idle connection timeout in seconds (default: 30)").build());
        options.addOption(Option.builder().longOpt("keepalive-time")
                .hasArg().desc("Keepalive interval for idle connections in seconds (default: 30, min: 30)").build());

        options.addOption(Option.builder().longOpt("print-ddl")
                .desc("Print DDL and exit").build());
        options.addOption(Option.builder("h").longOpt("help")
                .desc("Show help").build());
        options.addOption(Option.builder("v").longOpt("version")
                .desc("Show version").build());

        return options;
    }

    private static void printHelp(Options options) {
        HelpFormatter formatter = new HelpFormatter();
        formatter.setWidth(100);
        System.out.println();
        System.out.println("Multi-Database Load Tester v" + VERSION + " (HikariCP)");
        System.out.println("High-performance database load testing tool with HikariCP connection pool");
        System.out.println();
        formatter.printHelp("java -jar multi-db-load-tester.jar", options, true);
        System.out.println();
        System.out.println("Examples:");
        System.out.println("  # Oracle multi-table read-write test");
        System.out.println("  java -jar multi-db-load-tester.jar --db-type oracle --host localhost \\");
        System.out.println("      --port 1521 --service-name PDB1 --user test --password pass \\");
        System.out.println("      --table-count 16 --preload-rows 10000 --truncate --tablespace IOPS_DATA \\");
        System.out.println("      --thread-count 64 --mode read-write --update-pct 20 --test-duration 300");
        System.out.println();
        System.out.println("  # Prepare schema and data without running load");
        System.out.println("  java -jar multi-db-load-tester.jar --db-type oracle --host localhost \\");
        System.out.println("      --service-name PDB1 --user test --password pass \\");
        System.out.println("      --table-count 4 --preload-rows 1000 --prepare-only --truncate");
        System.out.println();
        System.out.println("  # Direct JDBC URL");
        System.out.println("  java -jar multi-db-load-tester.jar --db-type oracle \\");
        System.out.println("      --jdbc-url \"jdbc:oracle:thin:@//scan-ip:1521/SERVICE\" \\");
        System.out.println("      --user test --password pass --thread-count 100");
        System.out.println();
    }
}
