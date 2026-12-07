package com.loadtest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;

public class LoadTestWorker implements Callable<Integer> {
    private static final Logger logger = LoggerFactory.getLogger(LoadTestWorker.class);
    private static final long ERROR_LOG_INTERVAL_MS = 10000;

    private final DatabaseAdapter dbAdapter;
    private final Instant endTime;
    private final WorkMode mode;
    private final String tableName;
    private final long minId;
    private final long maxId;
    private final int batchSize;
    private final int updatePct;
    private final boolean ioIntensive;
    private final int workUnit;
    private final RateLimiter rateLimiter;
    private final PerformanceCounter perfCounter;
    private final AtomicBoolean shutdownRequested;
    private final String threadName;
    private final Random random = new Random();
    private int transactionCount = 0;
    private long lastErrorLogTime = 0;
    private int suppressedErrorCount = 0;
    private static final int MAX_CONNECTION_RETRIES = 3;
    private static final long MAX_BACKOFF_MS = 5000;
    private long currentBackoffMs = 100;

    public LoadTestWorker(int workerId, DatabaseAdapter dbAdapter, Instant endTime,
                          WorkMode mode, WorkloadTable workloadTable, int batchSize, int updatePct,
                          boolean ioIntensive, int workUnit, RateLimiter rateLimiter,
                          PerformanceCounter perfCounter, AtomicBoolean shutdownRequested) {
        this.dbAdapter = dbAdapter;
        this.endTime = endTime;
        this.mode = mode;
        this.tableName = workloadTable.getTableName();
        this.minId = workloadTable.getStats().getMinId();
        this.maxId = workloadTable.getStats().getMaxId();
        this.batchSize = batchSize;
        this.updatePct = updatePct;
        this.ioIntensive = ioIntensive;
        this.workUnit = workUnit;
        this.rateLimiter = rateLimiter;
        this.perfCounter = perfCounter;
        this.shutdownRequested = shutdownRequested;
        this.threadName = String.format("Worker-%04d", workerId);
    }

    private Connection getValidConnection() throws SQLException {
        for (int retry = 0; retry < MAX_CONNECTION_RETRIES; retry++) {
            try {
                Connection conn = dbAdapter.getConnection();
                try {
                    if (conn.isValid(2)) {
                        currentBackoffMs = 100;
                        return conn;
                    }
                    logger.debug("[{}] Got invalid connection from pool, retry {}/{}",
                            threadName, retry + 1, MAX_CONNECTION_RETRIES);
                    dbAdapter.releaseConnection(conn, true);
                    perfCounter.incrementConnectionRecreate();
                } catch (SQLException e) {
                    logger.debug("[{}] Connection validation failed: {}", threadName, e.getMessage());
                    dbAdapter.releaseConnection(conn, true);
                    perfCounter.incrementConnectionRecreate();
                }
            } catch (SQLException e) {
                logger.debug("[{}] Failed to get connection: {}", threadName, e.getMessage());
            }

            if (retry < MAX_CONNECTION_RETRIES - 1) {
                try {
                    Thread.sleep(currentBackoffMs);
                    currentBackoffMs = Math.min(currentBackoffMs * 2, MAX_BACKOFF_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new SQLException("Interrupted while waiting for connection");
                }
            }
        }
        return dbAdapter.getConnection();
    }

    private void resetBackoff() {
        currentBackoffMs = 100;
    }

    private void logError(String operation, String message) {
        if (message != null && (
                message.contains("Connection is closed") ||
                message.contains("connection is closed") ||
                message.contains("Already closed") ||
                message.contains("No operations allowed after connection closed") ||
                message.contains("Connection is not available") ||
                message.contains("request timed out"))) {
            logger.debug("[{}] {} (suppressed): {}", threadName, operation, message);
            return;
        }

        long now = System.currentTimeMillis();
        if (now - lastErrorLogTime > ERROR_LOG_INTERVAL_MS) {
            if (suppressedErrorCount > 0) {
                logger.warn("[{}] {} error (suppressed {} similar errors): {}",
                        threadName, operation, suppressedErrorCount, message);
            } else {
                logger.warn("[{}] {} error: {}", threadName, operation, message);
            }
            lastErrorLogTime = now;
            suppressedErrorCount = 0;
        } else {
            suppressedErrorCount++;
            logger.debug("[{}] {} error: {}", threadName, operation, message);
        }
    }

    private boolean executeInsert(Connection conn) {
        long startTime = System.nanoTime();
        try {
            String randomData = dbAdapter.generateRandomData(500);

            if (batchSize > 1) {
                int count = dbAdapter.executeBatchInsert(conn, tableName, threadName, batchSize);
                perfCounter.incrementInsert(count);
            } else {
                dbAdapter.executeInsert(conn, tableName, threadName, randomData);
                perfCounter.incrementInsert();
            }

            dbAdapter.commit(conn);

            double latencyMs = (System.nanoTime() - startTime) / 1_000_000.0;
            perfCounter.recordTransaction(tableName, latencyMs);
            transactionCount++;
            return true;
        } catch (SQLException e) {
            logError("Insert", e.getMessage());
            perfCounter.incrementError(tableName);
            dbAdapter.rollback(conn);
            return false;
        }
    }

    private boolean executeSelect(Connection conn) {
        long startTime = System.nanoTime();
        try {
            Object[] result = dbAdapter.executeRandomSelect(conn, tableName, minId, maxId);
            perfCounter.incrementSelect();
            if (result == null) {
                perfCounter.incrementMiss(tableName);
                return true;
            }

            double latencyMs = (System.nanoTime() - startTime) / 1_000_000.0;
            perfCounter.recordTransaction(tableName, latencyMs);
            transactionCount++;
            return true;
        } catch (SQLException e) {
            logError("Select", e.getMessage());
            perfCounter.incrementError(tableName);
            return false;
        }
    }

    private boolean executeUpdate(Connection conn) {
        long startTime = System.nanoTime();
        try {
            long recordId = dbAdapter.getRandomId(minId, maxId);
            if (recordId <= 0) {
                perfCounter.incrementMiss(tableName);
                return true;
            }
            boolean updated = dbAdapter.executeUpdate(conn, tableName, recordId);
            if (!updated) {
                perfCounter.incrementMiss(tableName);
                return true;
            }
            dbAdapter.commit(conn);
            perfCounter.incrementUpdate();

            double latencyMs = (System.nanoTime() - startTime) / 1_000_000.0;
            perfCounter.recordTransaction(tableName, latencyMs);
            transactionCount++;
            return true;
        } catch (SQLException e) {
            logError("Update", e.getMessage());
            perfCounter.incrementError(tableName);
            dbAdapter.rollback(conn);
            return false;
        }
    }

    private boolean executeSelectWorkUnit(Connection conn) {
        long startTime = System.nanoTime();
        try {
            int rows = dbAdapter.executeSelectWorkUnit(conn, tableName, firstWorkUnitId(), workUnit);
            perfCounter.incrementSelect();
            if (rows != workUnit) {
                perfCounter.incrementMiss(tableName);
                return true;
            }

            double latencyMs = (System.nanoTime() - startTime) / 1_000_000.0;
            perfCounter.recordTransaction(tableName, latencyMs);
            transactionCount++;
            return true;
        } catch (SQLException e) {
            logError("Select work unit", e.getMessage());
            perfCounter.incrementError(tableName);
            return false;
        }
    }

    private boolean executeUpdateWorkUnit(Connection conn) {
        long startTime = System.nanoTime();
        try {
            int rows = dbAdapter.executeUpdateWorkUnit(conn, tableName, firstWorkUnitId(), workUnit);
            if (rows != workUnit) {
                dbAdapter.rollback(conn);
                perfCounter.incrementMiss(tableName);
                return true;
            }
            dbAdapter.commit(conn);
            perfCounter.incrementUpdate();

            double latencyMs = (System.nanoTime() - startTime) / 1_000_000.0;
            perfCounter.recordTransaction(tableName, latencyMs);
            transactionCount++;
            return true;
        } catch (SQLException e) {
            logError("Update work unit", e.getMessage());
            perfCounter.incrementError(tableName);
            dbAdapter.rollback(conn);
            return false;
        }
    }

    private long firstWorkUnitId() {
        long maxFirstId = maxId - workUnit + 1;
        return minId + random.nextLong(maxFirstId - minId + 1);
    }

    private boolean executeDelete(Connection conn) {
        long startTime = System.nanoTime();
        try {
            long recordId = dbAdapter.getRandomId(minId, maxId);
            if (recordId <= 0) {
                perfCounter.incrementMiss(tableName);
                return true;
            }
            boolean deleted = dbAdapter.executeDelete(conn, tableName, recordId);
            if (!deleted) {
                perfCounter.incrementMiss(tableName);
                return true;
            }
            dbAdapter.commit(conn);
            perfCounter.incrementDelete();

            double latencyMs = (System.nanoTime() - startTime) / 1_000_000.0;
            perfCounter.recordTransaction(tableName, latencyMs);
            transactionCount++;
            return true;
        } catch (SQLException e) {
            logError("Delete", e.getMessage());
            perfCounter.incrementError(tableName);
            dbAdapter.rollback(conn);
            return false;
        }
    }

    private boolean executeMixed(Connection conn) {
        double rand = random.nextDouble();
        if (rand < 0.60) {
            return executeInsert(conn);
        } else if (rand < 0.80) {
            return executeSelect(conn);
        } else if (rand < 0.95) {
            return executeUpdate(conn);
        } else {
            return executeDelete(conn);
        }
    }

    private boolean executeReadWrite(Connection conn) {
        boolean update = random.nextInt(100) < updatePct;
        if (ioIntensive) {
            return update ? executeUpdateWorkUnit(conn) : executeSelectWorkUnit(conn);
        }
        return update ? executeUpdate(conn) : executeSelect(conn);
    }

    private boolean executeFull(Connection conn) {
        long startTime = System.nanoTime();
        try {
            String randomData = dbAdapter.generateRandomData(500);

            long newId = dbAdapter.executeInsert(conn, tableName, threadName, randomData);
            perfCounter.incrementInsert();
            dbAdapter.commit(conn);

            Object[] result = dbAdapter.executeSelect(conn, tableName, newId);
            perfCounter.incrementSelect();

            if (result == null || !result[0].equals(newId)) {
                perfCounter.incrementVerificationFailure();
                return false;
            }

            boolean updated = dbAdapter.executeUpdate(conn, tableName, newId);
            if (!updated) {
                perfCounter.incrementVerificationFailure();
                return false;
            }
            perfCounter.incrementUpdate();
            dbAdapter.commit(conn);

            boolean deleted = dbAdapter.executeDelete(conn, tableName, newId);
            if (!deleted) {
                perfCounter.incrementVerificationFailure();
                return false;
            }
            perfCounter.incrementDelete();
            dbAdapter.commit(conn);

            double latencyMs = (System.nanoTime() - startTime) / 1_000_000.0;
            perfCounter.recordTransaction(tableName, latencyMs);
            transactionCount++;
            return true;
        } catch (SQLException e) {
            logError("Transaction", e.getMessage());
            perfCounter.incrementError(tableName);
            dbAdapter.rollback(conn);
            return false;
        }
    }

    @Override
    public Integer call() {
        Thread.currentThread().setName(threadName);
        logger.info("[{}] Starting (mode: {}, table: {})", threadName, mode.getValue(), tableName);

        int consecutiveErrors = 0;

        while (Instant.now().isBefore(endTime)) {
            if (shutdownRequested.get()) {
                break;
            }

            if (rateLimiter != null && !rateLimiter.acquire(500)) {
                continue;
            }

            Connection connection = null;
            try {
                connection = getValidConnection();

                boolean success;
                switch (mode) {
                    case INSERT_ONLY -> success = executeInsert(connection);
                    case SELECT_ONLY -> success = executeSelect(connection);
                    case UPDATE_ONLY -> success = executeUpdate(connection);
                    case DELETE_ONLY -> success = executeDelete(connection);
                    case MIXED -> success = executeMixed(connection);
                    case READ_WRITE -> success = executeReadWrite(connection);
                    default -> success = executeFull(connection);
                }

                if (!success) {
                    consecutiveErrors++;
                    dbAdapter.releaseConnection(connection, true);
                    connection = null;
                    if (consecutiveErrors >= 2) {
                        Thread.sleep(currentBackoffMs);
                        currentBackoffMs = Math.min(currentBackoffMs * 2, MAX_BACKOFF_MS);
                        consecutiveErrors = 0;
                    }
                } else {
                    consecutiveErrors = 0;
                    resetBackoff();
                    dbAdapter.releaseConnection(connection, false);
                    connection = null;
                }

            } catch (Exception e) {
                logError("Connection", e.getMessage());
                perfCounter.incrementError(tableName);
                if (connection != null) {
                    dbAdapter.releaseConnection(connection, true);
                    connection = null;
                    perfCounter.incrementConnectionRecreate();
                }
                try {
                    Thread.sleep(currentBackoffMs);
                    currentBackoffMs = Math.min(currentBackoffMs * 2, MAX_BACKOFF_MS);
                    consecutiveErrors = 0;
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }

        logger.info("[{}] Completed. Table: {}, Transactions: {}", threadName, tableName, transactionCount);
        return transactionCount;
    }
}
