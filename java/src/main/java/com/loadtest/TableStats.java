package com.loadtest;

public final class TableStats {
    private final long rowCount;
    private final long minId;
    private final long maxId;

    public TableStats(long rowCount, long minId, long maxId) {
        this.rowCount = rowCount;
        this.minId = minId;
        this.maxId = maxId;
    }

    public long getRowCount() {
        return rowCount;
    }

    public long getMinId() {
        return minId;
    }

    public long getMaxId() {
        return maxId;
    }

    public boolean isEmpty() {
        return rowCount == 0;
    }

    public boolean isDenseFromOne() {
        return rowCount > 0 && minId == 1 && maxId == rowCount;
    }
}
