#!/usr/bin/env bash
# Run one server mode (platform|virtual) against a list of scenarios.
# Usage: scripts/run_suite.sh platform s1 s2 s3 s3fixed
#        scripts/run_suite.sh virtual s4sync s4lock
set -euo pipefail

MODE="${1:?mode required: platform|virtual}"
shift
LAB="$(cd "$(dirname "$0")/.." && pwd)"
JAVA="${JAVA:-java}"
NODE="${NODE:-node}"
CONCURRENCY="${CONCURRENCY:-300}"
WARMUP="${WARMUP:-5}"
DURATION="${DURATION:-15}"
SUFFIX="${SUFFIX:-}"

cd "$LAB"

if [ "$MODE" = "platform" ]; then
  VFLAG=false
elif [ "$MODE" = "virtual" ]; then
  VFLAG=true
else
  echo "unknown mode: $MODE" >&2
  exit 1
fi

LOG="results/logs/server-${MODE}.log"
"$JAVA" -Xms256m -Xmx512m -jar build/libs/virtual-threads-hikaricp-lab-0.1.0.jar \
  --spring.threads.virtual.enabled=${VFLAG} > "$LOG" 2>&1 &
SPID=$!
trap 'kill $SPID 2>/dev/null || true' EXIT

for i in $(seq 1 40); do
  if curl -s -m 1 http://127.0.0.1:8080/api/stats >/dev/null 2>&1; then
    break
  fi
  sleep 1
done

echo "server started: mode=$MODE pid=$SPID virtualEnabled=$VFLAG"
curl -s http://127.0.0.1:8080/api/stats; echo

for scenario in "$@"; do
  case "$scenario" in
    s1) URL="http://127.0.0.1:8080/api/s1/io" ;;
    s2) URL="http://127.0.0.1:8080/api/s2/db" ;;
    s3) URL="http://127.0.0.1:8080/api/s3/tx-http" ;;
    s3fixed) URL="http://127.0.0.1:8080/api/s3/tx-http-fixed" ;;
    s4sync) URL="http://127.0.0.1:8080/api/s4/sync" ;;
    s4lock) URL="http://127.0.0.1:8080/api/s4/lock" ;;
    *) echo "unknown scenario: $scenario" >&2; exit 1 ;;
  esac
  echo "=== RUN mode=$MODE scenario=$scenario $(date -Is)"
  "$NODE" loadtest/loadtest.mjs \
    --url "$URL" \
    --concurrency "$CONCURRENCY" \
    --warmup "$WARMUP" \
    --duration "$DURATION" \
    --out "results/raw/${scenario}-${MODE}${SUFFIX}.json"
  sleep 2
done

kill "$SPID" 2>/dev/null || true
wait "$SPID" 2>/dev/null || true
trap - EXIT
echo "=== DONE mode=$MODE"
