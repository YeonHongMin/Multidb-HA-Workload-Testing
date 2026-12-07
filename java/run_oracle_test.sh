#!/bin/bash
# Oracle Load Test Script (HikariCP)

SCRIPT_DIR="$(dirname "$0")"
JAR_FILE="$SCRIPT_DIR/target/multi-db-load-tester-0.2.9.jar"

ORACLE_HOST="${ORACLE_HOST:-localhost}"
ORACLE_PORT="${ORACLE_PORT:-1521}"
ORACLE_SERVICE_NAME="${ORACLE_SERVICE_NAME:-PDB1}"
ORACLE_USER="${ORACLE_USER:-test_user}"
ORACLE_PASSWORD="${ORACLE_PASSWORD:-test_pass}"

THREAD_COUNT="${THREAD_COUNT:-100}"
TABLE_COUNT="${TABLE_COUNT:-1}"
TEST_DURATION="${TEST_DURATION:-300}"
MODE="${MODE:-full}"
PRELOAD_ROWS="${PRELOAD_ROWS:-0}"
UPDATE_PCT="${UPDATE_PCT:-20}"
TABLESPACE="${TABLESPACE:-IOPS_DATA}"
PREPARE_ONLY="${PREPARE_ONLY:-false}"
MIN_POOL_SIZE="${MIN_POOL_SIZE:-100}"
MAX_POOL_SIZE="${MAX_POOL_SIZE:-200}"

if [ ! -f "$JAR_FILE" ]; then
    echo "Error: JAR file not found. Please run build.sh first."
    exit 1
fi

echo "=========================================="
echo "Oracle Load Test (HikariCP)"
echo "=========================================="
echo "Host: $ORACLE_HOST:$ORACLE_PORT"
echo "Service Name: $ORACLE_SERVICE_NAME"
echo "User: $ORACLE_USER"
echo "Threads: $THREAD_COUNT"
echo "Tables: $TABLE_COUNT"
echo "Duration: ${TEST_DURATION}s"
echo "Mode: $MODE"
echo "Pool Size: $MIN_POOL_SIZE - $MAX_POOL_SIZE"
echo "Tablespace: $TABLESPACE"
echo "=========================================="

ARGS=(
    --db-type oracle
    --host "$ORACLE_HOST"
    --port "$ORACLE_PORT"
    --service-name "$ORACLE_SERVICE_NAME"
    --user "$ORACLE_USER"
    --password "$ORACLE_PASSWORD"
    --thread-count "$THREAD_COUNT"
    --table-count "$TABLE_COUNT"
    --test-duration "$TEST_DURATION"
    --mode "$MODE"
    --preload-rows "$PRELOAD_ROWS"
    --update-pct "$UPDATE_PCT"
    --tablespace "$TABLESPACE"
    --min-pool-size "$MIN_POOL_SIZE"
    --max-pool-size "$MAX_POOL_SIZE"
)

if [ "$PREPARE_ONLY" = "true" ]; then
    ARGS+=(--prepare-only)
fi

java -Xms512m -Xmx2g -jar "$JAR_FILE" "${ARGS[@]}" "$@"
