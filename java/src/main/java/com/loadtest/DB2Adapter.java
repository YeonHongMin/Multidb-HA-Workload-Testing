package com.loadtest;

import java.sql.*;
import java.util.Locale;

/**
 * IBM DB2 JDBC 어댑터 (HikariCP 기반)
 */
public class DB2Adapter extends AbstractDatabaseAdapter {

    @Override
    public String buildJdbcUrl(DatabaseConfig config) {
        return String.format("jdbc:db2://%s:%d/%s",
                config.getHost(),
                config.getDefaultPort(),
                config.getDatabase());
    }

    @Override
    public String getDriverClassName() {
        return "com.ibm.db2.jcc.DB2Driver";
    }

    @Override
    protected String getValidationQuery() {
        return "SELECT 1 FROM SYSIBM.SYSDUMMY1";
    }

    @Override
    public long executeInsert(Connection conn, String tableName, String threadId, String randomData) throws SQLException {
        String table = table(tableName);
        String sequence = TableRegistry.sequenceName(table);
        String sql = "INSERT INTO " + table + " (ID, THREAD_ID, VALUE_COL, RANDOM_DATA, CREATED_AT) "
                + "VALUES (NEXT VALUE FOR " + sequence + ", ?, ?, ?, CURRENT TIMESTAMP)";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, threadId);
            ps.setString(2, "TEST_" + threadId);
            ps.setString(3, randomData);
            ps.executeUpdate();
        }

        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(
                     "SELECT PREVIOUS VALUE FOR " + sequence + " FROM SYSIBM.SYSDUMMY1")) {
            if (rs.next()) {
                return rs.getLong(1);
            }
        }
        return -1;
    }

    @Override
    public int executeBatchInsert(Connection conn, String tableName, String threadId, int batchSize) throws SQLException {
        String table = table(tableName);
        String sequence = TableRegistry.sequenceName(table);
        String sql = "INSERT INTO " + table + " (ID, THREAD_ID, VALUE_COL, RANDOM_DATA, CREATED_AT) "
                + "VALUES (NEXT VALUE FOR " + sequence + ", ?, ?, ?, CURRENT TIMESTAMP)";
        String randomData = generateRandomData(500);

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < batchSize; i++) {
                ps.setString(1, threadId);
                ps.setString(2, "TEST_" + threadId);
                ps.setString(3, randomData);
                ps.addBatch();
            }
            ps.executeBatch();
        }
        return batchSize;
    }

    @Override
    public Object[] executeSelect(Connection conn, String tableName, long recordId) throws SQLException {
        String table = table(tableName);
        String sql = "SELECT ID, THREAD_ID, VALUE_COL FROM " + table + " WHERE ID = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, recordId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return new Object[]{rs.getLong(1), rs.getString(2), rs.getString(3)};
                }
            }
        }
        return null;
    }

    @Override
    public Object[] executeRandomSelect(Connection conn, String tableName, long minId, long maxId) throws SQLException {
        long recordId = getRandomId(minId, maxId);
        if (recordId <= 0) {
            return null;
        }
        return executeSelect(conn, tableName, recordId);
    }

    @Override
    public boolean executeUpdate(Connection conn, String tableName, long recordId) throws SQLException {
        String table = table(tableName);
        String sql = "UPDATE " + table + " SET VALUE_COL = ?, UPDATED_AT = CURRENT TIMESTAMP WHERE ID = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, "UPDATED_" + recordId);
            ps.setLong(2, recordId);
            return ps.executeUpdate() > 0;
        }
    }

    @Override
    public boolean executeDelete(Connection conn, String tableName, long recordId) throws SQLException {
        String table = table(tableName);
        String sql = "DELETE FROM " + table + " WHERE ID = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, recordId);
            return ps.executeUpdate() > 0;
        }
    }

    @Override
    public void setNextId(Connection conn, String tableName, long nextId) throws SQLException {
        requireNextId(nextId);
        String sequence = TableRegistry.sequenceName(table(tableName));
        recreateSequence(conn, sequence, nextId);
        logger.info("DB2 sequence {} next value set to {}", sequence, nextId);
    }

    @Override
    public String getDDL(String tableName, DatabaseConfig config) {
        String table = table(tableName);
        return "-- IBM DB2 DDL\n"
                + sequenceSql(TableRegistry.sequenceName(table), 1) + ";\n"
                + tableSql(table, config.isIoIntensive()) + ";\n"
                + indexSql(table) + ";\n";
    }

    @Override
    public void setupSchema(Connection conn, String tableName, DatabaseConfig config) throws SQLException {
        String table = table(tableName);
        String sequence = TableRegistry.sequenceName(table);
        try (Statement stmt = conn.createStatement()) {
            boolean tableExists = catalogExists(stmt,
                    "SELECT COUNT(*) FROM SYSCAT.TABLES WHERE TABSCHEMA = CURRENT SCHEMA AND TABNAME = '"
                            + table.toUpperCase(Locale.ROOT) + "'");
            boolean sequenceExists = catalogExists(stmt,
                    "SELECT COUNT(*) FROM SYSCAT.SEQUENCES WHERE SEQSCHEMA = CURRENT SCHEMA AND SEQNAME = '"
                            + sequence.toUpperCase(Locale.ROOT) + "'");

            if (!sequenceExists) {
                stmt.execute(sequenceSql(sequence, 1));
                logger.info("DB2 sequence {} created", sequence);
            }
            if (!tableExists) {
                stmt.execute(tableSql(table, config.isIoIntensive()));
                stmt.execute(indexSql(table));
                logger.info("DB2 table {} created", table);
            } else {
                logger.info("DB2 table {} already exists - reusing", table);
            }
            conn.commit();
        }
    }

    @Override
    public void truncateTable(Connection conn, String tableName) throws SQLException {
        String table = table(tableName);
        String sequence = TableRegistry.sequenceName(table);
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("TRUNCATE TABLE " + table + " IMMEDIATE");
        }
        recreateSequence(conn, sequence, 1);
        logger.info("DB2 table {} truncated and sequence {} reset to 1", table, sequence);
    }

    private void recreateSequence(Connection conn, String sequence, long startWith) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            boolean sequenceExists = catalogExists(stmt,
                    "SELECT COUNT(*) FROM SYSCAT.SEQUENCES WHERE SEQSCHEMA = CURRENT SCHEMA AND SEQNAME = '"
                            + sequence.toUpperCase(Locale.ROOT) + "'");
            if (sequenceExists) {
                stmt.execute("DROP SEQUENCE " + sequence);
            }
            stmt.execute(sequenceSql(sequence, startWith));
            conn.commit();
        }
    }

    private static String sequenceSql(String sequence, long startWith) {
        return "CREATE SEQUENCE " + sequence
                + " START WITH " + startWith
                + " INCREMENT BY 1 CACHE 1000 NO CYCLE ORDER";
    }

    private static String tableSql(String table, boolean ioIntensive) {
        return "CREATE TABLE " + table + " ("
                + "ID BIGINT NOT NULL, "
                + "THREAD_ID VARCHAR(50) NOT NULL, "
                + "VALUE_COL VARCHAR(200), "
                + "RANDOM_DATA VARCHAR(" + (ioIntensive ? "4000" : "1000") + "), "
                + "STATUS VARCHAR(20) DEFAULT 'ACTIVE', "
                + "CREATED_AT TIMESTAMP DEFAULT CURRENT TIMESTAMP, "
                + "UPDATED_AT TIMESTAMP DEFAULT CURRENT TIMESTAMP, "
                + "CONSTRAINT " + TableRegistry.primaryKeyName(table) + " PRIMARY KEY (ID)"
                + ")";
    }

    private static String indexSql(String table) {
        return "CREATE INDEX " + TableRegistry.threadIndexName(table)
                + " ON " + table + "(THREAD_ID, CREATED_AT)";
    }

    private static boolean catalogExists(Statement stmt, String sql) throws SQLException {
        try (ResultSet rs = stmt.executeQuery(sql)) {
            return rs.next() && rs.getInt(1) > 0;
        }
    }

    private static String table(String tableName) {
        return TableRegistry.validateTableName(tableName).toLowerCase(Locale.ROOT);
    }

    private static void requireNextId(long nextId) throws SQLException {
        if (nextId < 1) {
            throw new SQLException("nextId must be positive: " + nextId);
        }
    }
}
