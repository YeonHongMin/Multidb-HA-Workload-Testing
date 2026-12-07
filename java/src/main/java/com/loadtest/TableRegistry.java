package com.loadtest;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

public final class TableRegistry {
    public static final int MAX_TABLE_COUNT = 1024;
    private static final Pattern TABLE_NAME_PATTERN = Pattern.compile("(?i)(?:load_test|io_test)(?:_[0-9]{4})?");
    private static final Pattern TABLESPACE_PATTERN = Pattern.compile("[A-Za-z][A-Za-z0-9_$#]{0,29}");

    private TableRegistry() {
    }

    public static List<String> tableNames(int tableCount) {
        return tableNames(tableCount, false);
    }

    public static List<String> tableNames(int tableCount, boolean ioIntensive) {
        validateTableCount(tableCount);
        List<String> names = new ArrayList<>(tableCount);
        for (int i = 1; i <= tableCount; i++) {
            names.add(tableName(i, tableCount, ioIntensive));
        }
        return List.copyOf(names);
    }

    public static String tableName(int tableIndex, int tableCount) {
        return tableName(tableIndex, tableCount, false);
    }

    public static String tableName(int tableIndex, int tableCount, boolean ioIntensive) {
        validateTableCount(tableCount);
        if (tableIndex < 1 || tableIndex > tableCount) {
            throw new IllegalArgumentException("Table index out of range: " + tableIndex);
        }
        String prefix = ioIntensive ? "io_test" : "load_test";
        return tableCount == 1 ? prefix : String.format("%s_%04d", prefix, tableIndex);
    }

    public static String validateTableName(String tableName) {
        if (tableName == null || !TABLE_NAME_PATTERN.matcher(tableName).matches()) {
            throw new IllegalArgumentException("Invalid workload table name: " + tableName);
        }
        return tableName;
    }

    public static String sequenceName(String tableName) {
        return validateTableName(tableName) + "_seq";
    }

    public static String primaryKeyName(String tableName) {
        return "pk_" + validateTableName(tableName);
    }

    public static String threadIndexName(String tableName) {
        return "idx_" + validateTableName(tableName) + "_thread";
    }

    public static String validateTablespace(String tablespace) {
        if (tablespace == null || !TABLESPACE_PATTERN.matcher(tablespace).matches()) {
            throw new IllegalArgumentException("Invalid tablespace name: " + tablespace);
        }
        return tablespace.toUpperCase();
    }

    private static void validateTableCount(int tableCount) {
        if (tableCount < 1 || tableCount > MAX_TABLE_COUNT) {
            throw new IllegalArgumentException("table-count must be between 1 and " + MAX_TABLE_COUNT);
        }
    }
}
