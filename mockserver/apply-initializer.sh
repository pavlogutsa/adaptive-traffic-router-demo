#!/usr/bin/env bash
set -euo pipefail

MOCKSERVER_URL="${MOCKSERVER_URL:-http://localhost:1080}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

curl -sS -X PUT "${MOCKSERVER_URL}/mockserver/expectation" \
  -H "Content-Type: application/json" \
  --data-binary @"${SCRIPT_DIR}/initializer.json" >/dev/null

echo "MockServer initializer applied."
