#!/usr/bin/env bash
set -euo pipefail

APP_URL="${APP_URL:-http://localhost:8080}"

if [[ $# -ne 1 ]]; then
  echo "Usage: $0 <config-json-file>"
  exit 1
fi

curl -sS -X POST "${APP_URL}/mockserver/config" \
  -H "Content-Type: application/json" \
  --data-binary @"$1" \
  | sed 's/^/response: /'
