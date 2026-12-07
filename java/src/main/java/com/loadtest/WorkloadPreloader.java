package com.loadtest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

public class WorkloadPreloader {
    private static final Logger logger = LoggerFactory.getLogger(WorkloadPreloader.class);

    private final DatabaseAdapter dbAdapter;
    private final DatabaseConfig config;

    public WorkloadPreloader(DatabaseAdapter dbAdapter, DatabaseConfig config) {
        this.dbAdapter = dbAdapter;
        this.config = config;
    }

    public List<WorkloadTable> prepare(List<String> tableNames, int requestedBatchSize) throws SQLException {
        int parallelism = Math.max(1, Math.min(tableNames.size(),
                Math.min(config.getMaxPoolSize(), Runtime.getRuntime().availableProcessors())));
        int batchSize = Math.max(1000, requestedBatchSize);
        ExecutorService executor = Executors.newFixedThreadPool(parallelism);
        List<Future<WorkloadTable>> futures = new ArrayList<>();
        boolean completed = false;

        try {
            for (int i = 0; i < tableNames.size(); i++) {
                int tableIndex = i + 1;
                String tableName = tableNames.get(i);
                futures.add(executor.submit(() -> prepareTable(tableIndex, tableName, batchSize)));
            }

            List<WorkloadTable> tables = new ArrayList<>(tableNames.size());
            for (Future<WorkloadTable> future : futures) {
                try {
                    tables.add(future.get());
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof SQLException sqlException) {
                        throw sqlException;
                    }
                    throw new SQLException("Table preparation failed", cause);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new SQLException("Interrupted during table preparation", e);
                }
            }
            completed = true;
            return List.copyOf(tables);
        } finally {
            if (completed) {
                executor.shutdown();
            } else {
                executor.shutdownNow();
            }
            try {
                if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                    executor.shutdownNow();
                }
            } catch (InterruptedException e) {
                executor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
    }

    private WorkloadTable prepareTable(int tableIndex, String tableName, int batchSize) throws SQLException {
        Connection conn = null;
        try {
            conn = dbAdapter.getConnection();
            TableStats stats = dbAdapter.getTableStats(conn, tableName);
            long preloadRows = config.getPreloadRows();

            if (preloadRows > 0) {
                if (stats.isEmpty()) {
                    logger.info("Preloading {} rows into {} (batch: {})", preloadRows, tableName, batchSize);
                    for (long firstId = 1; firstId <= preloadRows; firstId += batchSize) {
                        int currentBatch = (int) Math.min(batchSize, preloadRows - firstId + 1);
                        dbAdapter.executePreloadBatch(conn, tableName, firstId, currentBatch, "Preload");
                        dbAdapter.commit(conn);
                    }
                } else if (stats.getRowCount() != preloadRows || !stats.isDenseFromOne()) {
                    throw new SQLException("Table " + tableName + " does not contain the requested dense " +
                            preloadRows + " rows; use --truncate or --prepare-only with a clean test schema");
                }

                dbAdapter.setNextId(conn, tableName, preloadRows + 1);
                dbAdapter.commit(conn);
                stats = dbAdapter.getTableStats(conn, tableName);
                if (stats.getRowCount() != preloadRows || !stats.isDenseFromOne()) {
                    throw new SQLException("Preload verification failed for " + tableName + ": " +
                            "count=" + stats.getRowCount() + ", min=" + stats.getMinId() +
                            ", max=" + stats.getMaxId());
                }
                logger.info("Prepared {}: rows={}, minId={}, maxId={}, nextId={}",
                        tableName, stats.getRowCount(), stats.getMinId(), stats.getMaxId(), preloadRows + 1);
            } else {
                logger.info("Using existing data in {}: rows={}, minId={}, maxId={}",
                        tableName, stats.getRowCount(), stats.getMinId(), stats.getMaxId());
            }

            dbAdapter.releaseConnection(conn, false);
            return new WorkloadTable(tableIndex, tableName, stats);
        } catch (SQLException | RuntimeException e) {
            dbAdapter.releaseConnection(conn, true);
            throw e;
        }
    }
}
