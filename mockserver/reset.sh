#!/usr/bin/env bash
set -euo pipefail

MOCKSERVER_URL="${MOCKSERVER_URL:-http://localhost:1080}"

curl -sS -X PUT "${MOCKSERVER_URL}/mockserver/reset" >/dev/null
echo "MockServer expectations reset."
