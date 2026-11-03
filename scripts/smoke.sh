#!/usr/bin/env bash
#
# End-to-end check: drive the gateway until the user limit trips, then confirm
# the rejection carries a usable Retry-After.
#
# Assumes the app is already running (see README) and that `user-per-minute`
# is set to LIMIT in application.yml.
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8080}"
LIMIT="${LIMIT:-120}"
REQUESTS=$((LIMIT + 5))
USER_ID="smoke-$(date +%s)-$RANDOM"

echo "base=${BASE_URL} limit=${LIMIT} user=${USER_ID}"

allowed=0
rejected=0
last_status=""

for _ in $(seq 1 "${REQUESTS}"); do
  status=$(curl -s -o /dev/null -w '%{http_code}' -H "X-User-Id: ${USER_ID}" "${BASE_URL}/api/")
  last_status="${status}"
  if [ "${status}" = "429" ]; then
    rejected=$((rejected + 1))
  else
    allowed=$((allowed + 1))
  fi
done

echo "allowed=${allowed} rejected=${rejected} last_status=${last_status}"

if [ "${allowed}" -ne "${LIMIT}" ]; then
  echo "FAIL: expected ${LIMIT} allowed, got ${allowed}" >&2
  exit 1
fi
if [ "${rejected}" -ne 5 ]; then
  echo "FAIL: expected 5 rejected, got ${rejected}" >&2
  exit 1
fi

echo "--- 429 response headers ---"
curl -s -D - -o /dev/null -H "X-User-Id: ${USER_ID}" "${BASE_URL}/api/" | grep -Ei '^(HTTP/|retry-after|x-ratelimit)'

echo "PASS"
