package com.loadtest;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Map;

public interface DatabaseAdapter {

    void createConnectionPool(DatabaseConfig config);

    Connection getConnection() throws SQLException;

    void releaseConnection(Connection connection, boolean isError);

    void closePool();

    Map<String, Object> getPoolStats();

    long executeInsert(Connection conn, String tableName, String threadId, String randomData) throws SQLException;

    int executeBatchInsert(Connection conn, String tableName, String threadId, int batchSize) throws SQLException;

    void executePreloadBatch(Connection conn, String tableName, long firstId, int batchSize, String threadId) throws SQLException;

    void setNextId(Connection conn, String tableName, long nextId) throws SQLException;

    Object[] executeSelect(Connection conn, String tableName, long recordId) throws SQLException;

    Object[] executeRandomSelect(Connection conn, String tableName, long minId, long maxId) throws SQLException;

    boolean executeUpdate(Connection conn, String tableName, long recordId) throws SQLException;

    default int executeSelectWorkUnit(Connection conn, String tableName, long firstId, int workUnit) throws SQLException {
        throw new SQLFeatureNotSupportedException("Range work units are not supported by " + getClass().getSimpleName());
    }

    default int executeUpdateWorkUnit(Connection conn, String tableName, long firstId, int workUnit) throws SQLException {
        throw new SQLFeatureNotSupportedException("Range work units are not supported by " + getClass().getSimpleName());
    }

    boolean executeDelete(Connection conn, String tableName, long recordId) throws SQLException;

    TableStats getTableStats(Connection conn, String tableName) throws SQLException;

    long getRandomId(long minId, long maxId);

    void commit(Connection conn) throws SQLException;

    void rollback(Connection conn);

    String getDDL(String tableName, DatabaseConfig config);

    void setupSchema(Connection conn, String tableName, DatabaseConfig config) throws SQLException;

    void truncateTable(Connection conn, String tableName) throws SQLException;

    String buildJdbcUrl(DatabaseConfig config);

    String getDriverClassName();

    default String generateRandomData(int length) {
        String chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
        StringBuilder sb = new StringBuilder(length);
        java.util.concurrent.ThreadLocalRandom random = java.util.concurrent.ThreadLocalRandom.current();
        for (int i = 0; i < length; i++) {
            sb.append(chars.charAt(random.nextInt(chars.length())));
        }
        return sb.toString();
    }
}
