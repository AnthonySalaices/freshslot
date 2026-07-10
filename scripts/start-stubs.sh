#!/usr/bin/env bash
# Start both FreshSlot stub instances in the background:
#   v1 on :8081 (current deployment)
#   v2 on :8082 (candidate deployment, with the deliberate capacity-endpoint drift)
# Usage: scripts/start-stubs.sh   (build first: mvn -B package)
set -euo pipefail
cd "$(dirname "$0")/.."

JAR=stub-server/target/stub-server.jar
if [[ ! -f "$JAR" ]]; then
  echo "Stub jar not found — building it first (mvn -B -ntp -pl stub-server -am package)..."
  mvn -q -B -ntp -pl stub-server -am -DskipTests package
fi

java -jar "$JAR" --port 8081 --version v1 > /tmp/freshslot-v1.log 2>&1 &
echo "freshslot v1 pid $! (log: /tmp/freshslot-v1.log)"
java -jar "$JAR" --port 8082 --version v2 > /tmp/freshslot-v2.log 2>&1 &
echo "freshslot v2 pid $! (log: /tmp/freshslot-v2.log)"

for port in 8081 8082; do
  for _ in $(seq 1 30); do
    if curl -sf "http://localhost:$port/health" > /dev/null 2>&1; then
      echo "http://localhost:$port/health is UP"
      continue 2
    fi
    sleep 0.5
  done
  echo "stub on :$port failed to become healthy" >&2
  exit 1
done
