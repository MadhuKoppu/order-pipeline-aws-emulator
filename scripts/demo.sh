#!/usr/bin/env bash
# End-to-end demo for a screen recording:
#   1. place an order over HTTP
#   2. watch the consumer write its receipt to S3
#   3. send the SAME OrderPlaced event again and show it was skipped
#
# Prerequisites (separate terminal):
#   ./scripts/start-emulator.sh
#   source ./scripts/emulator-env.sh && ./scripts/make-truststore.sh
#   ./mvnw spring-boot:run -Dspring-boot.run.profiles=emulator
#
# Usage: ./scripts/demo.sh   (DEMO_PAUSE=0 to skip the pauses between steps)
set -euo pipefail

APP="${APP_URL:-http://localhost:8080}"
BUCKET="${RECEIPTS_BUCKET:-order-receipts}"
QUEUE="${ORDER_EVENTS_QUEUE:-order-events}"
PAUSE="${DEMO_PAUSE:-2}"

# shellcheck source=emulator-env.sh
source "$(dirname "${BASH_SOURCE[0]}")/emulator-env.sh" >/dev/null

bold() { printf '\n\033[1m==> %s\033[0m\n' "$*"; }
pause() { sleep "$PAUSE"; }
field() { grep -o "\"$1\":\"[^\"]*\"" | head -1 | cut -d'"' -f4; }
metric() {
  curl -fs "$APP/actuator/metrics/order.events?tag=outcome:$1" 2>/dev/null \
    | grep -o '"value":[0-9.]*' | cut -d: -f2 || echo 0
}
wait_for() { # wait_for <description> <command...>
  local what="$1"; shift
  for _ in $(seq 1 60); do "$@" >/dev/null 2>&1 && return 0; sleep 0.5; done
  echo "Timed out waiting for $what" >&2; exit 1
}

curl -fs "$APP/actuator/health" >/dev/null || { echo "App not reachable at $APP (start it with the emulator profile)" >&2; exit 1; }
QUEUE_URL="$(aws sqs get-queue-url --queue-name "$QUEUE" --query QueueUrl --output text)"

bold "1. POST /orders"
ORDER_JSON='{"customerId":"demo-customer","currency":"USD","lines":[{"sku":"SKU-RED-MUG","quantity":2,"unitPrice":19.99},{"sku":"SKU-TEA","quantity":1,"unitPrice":7.25}]}'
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
echo "outcomes so far: processed=$(metric processed) duplicate=$(metric duplicate)"
pause

bold "4. Send the SAME OrderPlaced event again (simulating an SQS redelivery / producer retry)"
# Rebuild the event body from the stored order: same fields, plus type and version.
EVENT="{\"type\":\"OrderPlaced\",\"version\":1,${ORDER#\{}"
BEFORE_DUP="$(metric duplicate)"
aws sqs send-message --queue-url "$QUEUE_URL" --message-body "$EVENT" --query MessageId --output text
wait_for "duplicate to be handled" bash -c "[ \"\$(curl -fs '$APP/actuator/metrics/order.events?tag=outcome:duplicate' | grep -o '\"value\":[0-9.]*' | cut -d: -f2)\" != '$BEFORE_DUP' ]"
pause

bold "5. Result: duplicate skipped, still exactly one receipt and one processed record"
echo "outcomes: processed=$(metric processed) duplicate=$(metric duplicate) (was $BEFORE_DUP)"
echo -n "receipt objects for this order: "
aws s3api list-objects-v2 --bucket "$BUCKET" --prefix "receipts/$ORDER_ID" --query 'length(Contents)'
echo "processed-events record:"
aws dynamodb get-item --table-name processed-events --consistent-read \
  --key "{\"orderId\":{\"S\":\"$ORDER_ID\"}}" --output json
echo "(look for \"Duplicate order event skipped\" with orderId=$ORDER_ID in the app's JSON logs)"
