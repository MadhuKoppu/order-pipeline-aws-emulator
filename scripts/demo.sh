#!/usr/bin/env bash
# End-to-end demo for a screen recording:
#   1. place an order over HTTP
#   2. watch the consumer write its receipt to S3
#   3. read the order's AI insight (risk level, reasons, summary)
#   4. send the SAME OrderPlaced event again and show it was skipped, with the
#      insight REUSED rather than generated a second time
#
# Prerequisites (separate terminal):
#   ./scripts/start-emulator.sh
#   source ./scripts/emulator-env.sh && ./scripts/make-truststore.sh
#   ./mvnw spring-boot:run -Dspring-boot.run.profiles=emulator
#
# Usage: ./scripts/demo.sh
#   DEMO_PAUSE=0      skip the pauses between steps
#   DEMO_REPLAYS=3    replay the event 3 times instead of once
#   DEMO_NOTE='...'   add a customerNote to the order (e.g. a prompt-injection attempt)
#   DEMO_WAIT_SECONDS=120  how long to wait for each step (a CPU-only local model is slow)
set -euo pipefail

APP="${APP_URL:-http://localhost:8080}"
BUCKET="${RECEIPTS_BUCKET:-order-receipts}"
QUEUE="${ORDER_EVENTS_QUEUE:-order-events}"
PAUSE="${DEMO_PAUSE:-2}"
REPLAYS="${DEMO_REPLAYS:-1}"
NOTE="${DEMO_NOTE:-}"
WAIT_SECONDS="${DEMO_WAIT_SECONDS:-30}"

# shellcheck source=emulator-env.sh
source "$(dirname "${BASH_SOURCE[0]}")/emulator-env.sh" >/dev/null

bold() { printf '\n\033[1m==> %s\033[0m\n' "$*"; }
pause() { sleep "$PAUSE"; }
field() { grep -o "\"$1\":\"[^\"]*\"" | head -1 | cut -d'"' -f4; }
# metric <name> <tag:value> -> integer count (0 if the meter does not exist yet)
metric() {
  local v
  v="$(curl -fs "$APP/actuator/metrics/$1?tag=$2" 2>/dev/null | grep -o '"value":[0-9.]*' | head -1 | cut -d: -f2)"
  printf '%.0f' "${v:-0}"
}
outcomes() {
  echo "order.events:     processed=$(metric order.events outcome:processed) duplicate=$(metric order.events outcome:duplicate)"
  echo "ai.insight.calls: llm=$(metric ai.insight.calls outcome:llm) fallback=$(metric ai.insight.calls outcome:fallback) reused=$(metric ai.insight.calls outcome:reused)"
}
wait_for() { # wait_for <description> <command...>
  local what="$1"; shift
  for _ in $(seq 1 $((WAIT_SECONDS * 2))); do "$@" >/dev/null 2>&1 && return 0; sleep 0.5; done
  echo "Timed out waiting for $what" >&2; exit 1
}
pretty() { python -m json.tool 2>/dev/null || cat; }

curl -fs "$APP/actuator/health" >/dev/null || { echo "App not reachable at $APP (start it with the emulator profile)" >&2; exit 1; }
QUEUE_URL="$(aws sqs get-queue-url --queue-name "$QUEUE" --query QueueUrl --output text)"

bold "1. POST /orders"
NOTE_JSON=""
if [[ -n "$NOTE" ]]; then
  NOTE_JSON=",\"customerNote\":$(printf '%s' "$NOTE" | python -c 'import json,sys; print(json.dumps(sys.stdin.read()))')"
fi
ORDER_JSON="{\"customerId\":\"demo-customer\",\"currency\":\"USD\",\"lines\":[{\"sku\":\"SKU-RED-MUG\",\"quantity\":2,\"unitPrice\":19.99},{\"sku\":\"SKU-TEA\",\"quantity\":1,\"unitPrice\":7.25}]${NOTE_JSON}}"
echo "$ORDER_JSON"
RESPONSE="$(curl -fsS -X POST "$APP/orders" -H 'Content-Type: application/json' -d "$ORDER_JSON")"
ORDER_ID="$(echo "$RESPONSE" | field orderId)"
echo "201 Created -> $RESPONSE"
pause

bold "2. GET /orders/$ORDER_ID (from DynamoDB)"
ORDER="$(curl -fsS "$APP/orders/$ORDER_ID")"
echo "$ORDER"
pause

bold "3. Consumer writes the receipt to s3://$BUCKET/receipts/$ORDER_ID.json"
wait_for "receipt" aws s3api head-object --bucket "$BUCKET" --key "receipts/$ORDER_ID.json"
aws s3 cp "s3://$BUCKET/receipts/$ORDER_ID.json" -; echo
pause

bold "4. GET /orders/$ORDER_ID/insight (stored once in DynamoDB order-insights)"
wait_for "insight" curl -fs "$APP/orders/$ORDER_ID/insight"
INSIGHT="$(curl -fsS "$APP/orders/$ORDER_ID/insight")"
echo "$INSIGHT" | pretty
outcomes
pause

bold "5. Send the SAME OrderPlaced event again x$REPLAYS (simulating SQS redeliveries / producer retries)"
# Rebuild the event body from the stored order: same fields, plus type and version.
EVENT="{\"type\":\"OrderPlaced\",\"version\":1,${ORDER#\{}"
BEFORE_DUP="$(metric order.events outcome:duplicate)"
BEFORE_REUSED="$(metric ai.insight.calls outcome:reused)"
for i in $(seq 1 "$REPLAYS"); do
  echo "replay $i: SQS MessageId $(aws sqs send-message --queue-url "$QUEUE_URL" --message-body "$EVENT" --query MessageId --output text)"
done
TARGET=$((BEFORE_DUP + REPLAYS))
wait_for "duplicates to be handled" bash -c "[ \"\$(curl -fs '$APP/actuator/metrics/order.events?tag=outcome:duplicate' | grep -o '\"value\":[0-9.]*' | cut -d: -f2 | cut -d. -f1)\" -ge $TARGET ]"
pause

bold "6. Result: duplicates skipped, insight REUSED (no new model call), one receipt, one insight"
outcomes
echo "(duplicate was $BEFORE_DUP, reused was $BEFORE_REUSED before the replays)"
echo -n "receipt objects for this order: "
aws s3api list-objects-v2 --bucket "$BUCKET" --prefix "receipts/$ORDER_ID" --query 'length(Contents)'
AFTER="$(curl -fsS "$APP/orders/$ORDER_ID/insight")"
if [[ "$AFTER" == "$INSIGHT" ]]; then
  echo "insight after replays: identical to step 4 (same createdAt $(echo "$AFTER" | field createdAt))"
else
  echo "insight CHANGED after replays:"; echo "$AFTER"
fi
echo "processed-events record:"
aws dynamodb get-item --table-name processed-events --consistent-read \
  --key "{\"orderId\":{\"S\":\"$ORDER_ID\"}}" --output json
echo "(look for \"Order insight reused\" and \"Duplicate order event skipped\" with orderId=$ORDER_ID in the app's JSON logs)"
