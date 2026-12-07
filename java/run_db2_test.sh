#!/bin/bash
# IBM DB2 Load Test Script (HikariCP)

SCRIPT_DIR="$(dirname "$0")"
JAR_FILE="$SCRIPT_DIR/target/multi-db-load-tester-0.2.9.jar"

# Default values - modify as needed
DB2_HOST="${DB2_HOST:-localhost}"
DB2_PORT="${DB2_PORT:-50000}"
DB2_DATABASE="${DB2_DATABASE:-testdb}"
DB2_USER="${DB2_USER:-db2inst1}"
DB2_PASSWORD="${DB2_PASSWORD:-test_pass}"

THREAD_COUNT="${THREAD_COUNT:-100}"
TABLE_COUNT="${TABLE_COUNT:-1}"
TEST_DURATION="${TEST_DURATION:-300}"
MODE="${MODE:-full}"
PRELOAD_ROWS="${PRELOAD_ROWS:-0}"
UPDATE_PCT="${UPDATE_PCT:-20}"
PREPARE_ONLY="${PREPARE_ONLY:-false}"
PREPARE_ONLY_ARGS=()
if [ "$PREPARE_ONLY" = "true" ]; then PREPARE_ONLY_ARGS=(--prepare-only); fi
MIN_POOL_SIZE="${MIN_POOL_SIZE:-100}"
MAX_POOL_SIZE="${MAX_POOL_SIZE:-200}"

# Check if JAR exists
if [ ! -f "$JAR_FILE" ]; then
    echo "Error: JAR file not found. Please run build.sh first."
    exit 1
fi

echo "=========================================="
echo "IBM DB2 Load Test (HikariCP)"
echo "=========================================="
echo "Host: $DB2_HOST:$DB2_PORT"
echo "Database: $DB2_DATABASE"
echo "User: $DB2_USER"
echo "Threads: $THREAD_COUNT"
echo "Duration: ${TEST_DURATION}s"
echo "Mode: $MODE"
echo "Pool Size: $MIN_POOL_SIZE - $MAX_POOL_SIZE"
echo "=========================================="

java -Xms512m -Xmx2g \
    -jar "$JAR_FILE" \
    --db-type db2 \
    --host "$DB2_HOST" \
    --port "$DB2_PORT" \
    --database "$DB2_DATABASE" \
    --user "$DB2_USER" \
    --password "$DB2_PASSWORD" \
    --thread-count "$THREAD_COUNT" \
    --test-duration "$TEST_DURATION" \
    --mode "$MODE" \
    --table-count "$TABLE_COUNT" \
    --preload-rows "$PRELOAD_ROWS" \
    --update-pct "$UPDATE_PCT" \
    "${PREPARE_ONLY_ARGS[@]}" \
    --min-pool-size "$MIN_POOL_SIZE" \
    --max-pool-size "$MAX_POOL_SIZE" \
    "$@"
