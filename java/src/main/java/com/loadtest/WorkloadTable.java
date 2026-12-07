package com.loadtest;

public final class WorkloadTable {
    private final int tableIndex;
    private final String tableName;
    private final TableStats stats;

    public WorkloadTable(int tableIndex, String tableName, TableStats stats) {
        this.tableIndex = tableIndex;
        this.tableName = tableName;
        this.stats = stats;
    }

    public int getTableIndex() {
        return tableIndex;
    }

    public String getTableName() {
        return tableName;
    }

    public TableStats getStats() {
        return stats;
    }
}
