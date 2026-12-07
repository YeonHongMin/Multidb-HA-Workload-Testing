package com.loadtest;

import java.sql.*;
import java.util.Locale;

/**
 * Oracle JDBC 어댑터 (HikariCP 기반)
 */
public class OracleAdapter extends AbstractDatabaseAdapter {

    @Override
    public String buildJdbcUrl(DatabaseConfig config) {
        // service_name이 설정된 경우 service_name 형식 사용
        if (config.getServiceName() != null && !config.getServiceName().isEmpty()) {
            return String.format("jdbc:oracle:thin:@//%s:%d/%s",
                    config.getHost(),
                    config.getDefaultPort(),
                    config.getServiceName());
        }
        // SID 형식 사용 (기존 방식)
        String sid = config.getSid() != null ? config.getSid() : config.getDatabase();
        return String.format("jdbc:oracle:thin:@%s:%d:%s",
                config.getHost(),
                config.getDefaultPort(),
                sid);
    }

    @Override
    public String getDriverClassName() {
        return "oracle.jdbc.OracleDriver";
    }

    @Override
    protected String getValidationQuery() {
        return "SELECT 1 FROM DUAL";
    }

    @Override
    public long executeInsert(Connection conn, String tableName, String threadId, String randomData) throws SQLException {
        String table = table(tableName);
        String sequence = TableRegistry.sequenceName(table);
        String sql = "INSERT INTO " + table + " (ID, THREAD_ID, VALUE_COL, RANDOM_DATA, CREATED_AT) "
                + "VALUES (" + sequence + ".NEXTVAL, ?, ?, ?, SYSTIMESTAMP)";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, threadId);
            ps.setString(2, "TEST_" + threadId);
            ps.setString(3, randomData);
            ps.executeUpdate();
        }

        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT " + sequence + ".CURRVAL FROM DUAL")) {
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
                + "VALUES (" + sequence + ".NEXTVAL, ?, ?, ?, SYSTIMESTAMP)";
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
        String sql = "UPDATE " + table + " SET VALUE_COL = ?, UPDATED_AT = SYSTIMESTAMP WHERE ID = ?";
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
        recreateSequence(conn, TableRegistry.sequenceName(table(tableName)), nextId);
        logger.info("Oracle sequence {} next value set to {}", TableRegistry.sequenceName(table(tableName)), nextId);
    }

    @Override
    public String getDDL(String tableName, DatabaseConfig config) {
        String table = table(tableName);
        String tablespace = TableRegistry.validateTablespace(config.getTablespace());
        return "-- Oracle DDL\n"
                + sequenceSql(TableRegistry.sequenceName(table), 1) + ";\n"
                + tableSql(table, tablespace, config.isIoIntensive()) + ";\n"
                + (config.isIoIntensive() ? sparseTableInitializationSql(table) : "")
                + primaryKeySql(table, tablespace) + ";\n"
                + indexSql(table, tablespace) + ";\n";
    }

    @Override
    public void setupSchema(Connection conn, String tableName, DatabaseConfig config) throws SQLException {
        String table = table(tableName);
        String sequence = TableRegistry.sequenceName(table);
        String tablespace = TableRegistry.validateTablespace(config.getTablespace());
        try (Statement stmt = conn.createStatement()) {
            boolean tableExists = catalogExists(stmt,
                    "SELECT COUNT(*) FROM USER_TABLES WHERE TABLE_NAME = '" + table.toUpperCase(Locale.ROOT) + "'");
            boolean sequenceExists = catalogExists(stmt,
                    "SELECT COUNT(*) FROM USER_SEQUENCES WHERE SEQUENCE_NAME = '" + sequence.toUpperCase(Locale.ROOT) + "'");

            if (!sequenceExists) {
                long sequenceStart = 1;
                if (tableExists) {
                    TableStats stats = getTableStats(conn, table);
                    if (!stats.isEmpty()) {
                        sequenceStart = stats.getMaxId() + 1;
                    }
                }
                stmt.execute(sequenceSql(sequence, sequenceStart));
                logger.info("Oracle sequence {} created with start value {}", sequence, sequenceStart);
            }
            if (!tableExists) {
                stmt.execute(tableSql(table, tablespace, config.isIoIntensive()));
                if (config.isIoIntensive()) {
                    initializeSparseTable(stmt, table);
                }
                stmt.execute(primaryKeySql(table, tablespace));
                stmt.execute(indexSql(table, tablespace));
                logger.info("Oracle table {} created", table);
            } else {
                if (config.isIoIntensive()) {
                    if (!catalogExists(stmt, "SELECT COUNT(*) FROM USER_TABLES WHERE TABLE_NAME = '"
                            + table.toUpperCase(Locale.ROOT) + "' AND PCT_FREE = 99")) {
                        throw new SQLException("I/O-intensive table " + table + " must use PCTFREE 99");
                    }
                    if (!catalogExists(stmt, "SELECT COUNT(*) FROM USER_TAB_COLUMNS WHERE TABLE_NAME = '"
                            + table.toUpperCase(Locale.ROOT) + "' AND COLUMN_NAME = 'RANDOM_DATA' AND DATA_LENGTH >= 4000")) {
                        stmt.execute("ALTER TABLE " + table + " MODIFY RANDOM_DATA VARCHAR2(4000)");
                    }
                    stmt.execute("UPDATE " + table
                            + " SET RANDOM_DATA = LPAD(RANDOM_DATA, 4000, 'X') WHERE LENGTH(RANDOM_DATA) < 4000");
                    if (getTableStats(conn, table).isEmpty()) {
                        initializeSparseTable(stmt, table);
                    }
                    if (!catalogExists(stmt, "SELECT COUNT(*) FROM USER_CONSTRAINTS WHERE TABLE_NAME = '"
                            + table.toUpperCase(Locale.ROOT) + "' AND CONSTRAINT_NAME = '"
                            + TableRegistry.primaryKeyName(table).toUpperCase(Locale.ROOT)
                            + "' AND CONSTRAINT_TYPE = 'P'")) {
                        stmt.execute(primaryKeySql(table, tablespace));
                    }
                    if (!catalogExists(stmt, "SELECT COUNT(*) FROM USER_INDEXES WHERE INDEX_NAME = '"
                            + TableRegistry.threadIndexName(table).toUpperCase(Locale.ROOT) + "'")) {
                        stmt.execute(indexSql(table, tablespace));
                    }
                }
                logger.info("Oracle table {} already exists - reusing", table);
            }
            conn.commit();
        }
    }

    @Override
    public void truncateTable(Connection conn, String tableName) throws SQLException {
        String table = table(tableName);
        String sequence = TableRegistry.sequenceName(table);
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("TRUNCATE TABLE " + table);
        }
        recreateSequence(conn, sequence, 1);
        logger.info("Oracle table {} truncated and sequence {} reset to 1", table, sequence);
    }

    private void recreateSequence(Connection conn, String sequence, long startWith) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            boolean sequenceExists = catalogExists(stmt,
                    "SELECT COUNT(*) FROM USER_SEQUENCES WHERE SEQUENCE_NAME = '"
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
                + " INCREMENT BY 1 CACHE 1000 NOORDER NOCYCLE";
    }

    private static void initializeSparseTable(Statement stmt, String table) throws SQLException {
        stmt.execute("INSERT INTO " + table + " (ID, THREAD_ID) VALUES (0, 'layout')");
        stmt.execute("ALTER TABLE " + table + " MINIMIZE RECORDS_PER_BLOCK");
        stmt.execute("TRUNCATE TABLE " + table);
    }

    private static String sparseTableInitializationSql(String table) {
        return "INSERT INTO " + table + " (ID, THREAD_ID) VALUES (0, 'layout');\n"
                + "ALTER TABLE " + table + " MINIMIZE RECORDS_PER_BLOCK;\n"
                + "TRUNCATE TABLE " + table + ";\n";
    }

    private static String tableSql(String table, String tablespace, boolean ioIntensive) {
        return "CREATE TABLE " + table + " ("
                + "ID NUMBER(19) NOT NULL, "
                + "THREAD_ID VARCHAR2(50) NOT NULL, "
                + "VALUE_COL VARCHAR2(200), "
                + "RANDOM_DATA VARCHAR2(" + (ioIntensive ? "4000" : "1000") + "), "
                + "STATUS VARCHAR2(20) DEFAULT 'ACTIVE', "
                + "CREATED_AT TIMESTAMP DEFAULT SYSTIMESTAMP, "
                + "UPDATED_AT TIMESTAMP DEFAULT SYSTIMESTAMP"
                + ") " + (ioIntensive ? "PCTFREE 99 " : "") + "TABLESPACE " + tablespace;
    }

    private static String primaryKeySql(String table, String tablespace) {
        return "ALTER TABLE " + table
                + " ADD CONSTRAINT " + TableRegistry.primaryKeyName(table)
                + " PRIMARY KEY (ID) USING INDEX TABLESPACE " + tablespace;
    }

    private static String indexSql(String table, String tablespace) {
        return "CREATE INDEX " + TableRegistry.threadIndexName(table)
                + " ON " + table + "(THREAD_ID, CREATED_AT) TABLESPACE " + tablespace;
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
