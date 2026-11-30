#!/usr/bin/env bash
#
# Smoke test for the test stack: checks over HTTP what this branch changed about
# product status and visibility. Run it after
#
#   docker compose -f docker-compose.test.yml up -d --build
#
# It creates one category and one product, takes them through the status
# changes, and deletes them again, so it leaves the database as it found it.
# Point it somewhere else with BASE=... if the stack is on other ports; it
# refuses to run against anything but loopback unless ALLOW_REMOTE=1, because
# it writes.
set -uo pipefail

BASE=${BASE:-http://127.0.0.1:8081}
DB_CONTAINER=${DB_CONTAINER:-elcafe-test-db}
DB_USER=${DB_USER:-elcafe_test}
DB_NAME=${DB_NAME:-elcafe_test}
RESTAURANT_ID=${RESTAURANT_ID:-1}
ADMIN_EMAIL=${ADMIN_EMAIL:-admin@jangirovs.uz}
# Seeded by V2__seed_data.sql. Set ADMIN_PASSWORD to override. Assigned rather
# than defaulted inline because the value contains '$'.
ADMIN_PASSWORD=${ADMIN_PASSWORD:-}
[ -n "$ADMIN_PASSWORD" ] || ADMIN_PASSWORD='$lL%UJxdnR$9G^$E'

case "$BASE" in
  http://127.0.0.1:*|http://localhost:*) ;;
  *) if [ "${ALLOW_REMOTE:-0}" != "1" ]; then
       echo "refusing to write to $BASE; set ALLOW_REMOTE=1 if you meant it" >&2
       exit 2
     fi ;;
esac

command -v python3 >/dev/null 2>&1 || { echo "need python3 to read JSON" >&2; exit 2; }

TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
PASS=0
FAIL=0
PRODUCT_NAME="SmokeTest Product $$"

ok()   { PASS=$((PASS+1)); printf '  \033[32mok\033[0m   %s\n' "$1"; }
bad()  { FAIL=$((FAIL+1)); printf '  \033[31mFAIL\033[0m %s\n' "$1"; [ -s "$TMP/body" ] && sed -n '1,4p' "$TMP/body" | sed 's/^/        /'; }
skip() { printf '  \033[33mskip\033[0m %s\n' "$1"; }

# Read one scalar out of the response body by key path.
jget() {
  python3 -I -c '
import json, sys
try:
    d = json.load(open(sys.argv[1]))
except Exception:
    print(""); raise SystemExit
for k in sys.argv[2:]:
    if isinstance(d, list):
        d = d[int(k)] if d else None
    elif isinstance(d, dict):
        d = d.get(k)
    else:
        d = None
    if d is None:
        break
print("" if d is None else d)
' "$TMP/body" "$@"
}

# req METHOD PATH [JSON] -> prints status code, body in $TMP/body
req() {
  local method=$1 path=$2 data=${3-}
  local -a args=(-sS -o "$TMP/body" -w '%{http_code}' -X "$method" "$BASE$path")
  [ -n "${TOKEN:-}" ] && args+=(-H "Authorization: Bearer $TOKEN")
  if [ -n "$data" ]; then
    args+=(-H 'Content-Type: application/json' --data "$data")
  fi
  curl "${args[@]}"
}

# expect_visible LABEL PATH / expect_hidden LABEL PATH. Both insist on a 200:
# without that, any failed request looks like a hidden product.
expect_visible() {
  local label=$1 path=$2 code
  code=$(req GET "$path")
  if [ "$code" != "200" ]; then bad "$label: request failed with $code"
  elif grep -q "$PRODUCT_NAME" "$TMP/body"; then ok "$label shows it"
  else bad "$label does not show it"; fi
}

expect_hidden() {
  local label=$1 path=$2 code
  code=$(req GET "$path")
  if [ "$code" != "200" ]; then bad "$label: request failed with $code"
  elif grep -q "$PRODUCT_NAME" "$TMP/body"; then bad "$label still shows the draft"
  else ok "$label hides it"; fi
}

psql_q() { docker exec -i "$DB_CONTAINER" psql -qtAX -U "$DB_USER" -d "$DB_NAME" -c "$1" 2>/dev/null; }

echo "waiting for $BASE to come up"
for i in $(seq 1 90); do
  code=$(curl -sS -o /dev/null -w '%{http_code}' "$BASE/actuator/health" 2>/dev/null)
  [ "$code" = "200" ] && break
  sleep 2
done
[ "${code:-}" = "200" ] || { echo "backend never became healthy (last status: ${code:-none})" >&2; exit 1; }

echo
echo "login"
TOKEN=""
code=$(req POST /api/v1/auth/login \
  "$(python3 -I -c 'import json,sys; print(json.dumps({"email": sys.argv[1], "password": sys.argv[2]}))' \
      "$ADMIN_EMAIL" "$ADMIN_PASSWORD")")
TOKEN=$(jget data accessToken)
if [ "$code" = "200" ] && [ -n "$TOKEN" ]; then ok "signed in as $ADMIN_EMAIL"; else
  bad "login failed (status $code)"; echo; echo "cannot continue without a token" >&2; exit 1
fi

echo
echo "setup"
code=$(req POST /api/v1/categories \
  "{\"restaurantId\":$RESTAURANT_ID,\"name\":\"SmokeTest Category $$\",\"sortOrder\":99}")
CATEGORY_ID=$(jget data id)
if [ -n "$CATEGORY_ID" ]; then ok "created category $CATEGORY_ID"; else
  bad "could not create a category (status $code)"; exit 1
fi

echo
echo "a new product is created live, not draft"
code=$(req POST /api/v1/products \
  "{\"categoryId\":$CATEGORY_ID,\"name\":\"$PRODUCT_NAME\",\"price\":25000,\"inStock\":true}")
PRODUCT_ID=$(jget data id)
STATUS=$(jget data status)
if [ -z "$PRODUCT_ID" ]; then bad "could not create a product (status $code)"; exit 1; fi
ok "created product $PRODUCT_ID"
[ "$STATUS" = "LIVE" ] && ok "status is LIVE" || bad "status is '$STATUS', expected LIVE"

echo
echo "a live product is visible to customers"
expect_visible "public menu" "/api/v1/menu/public/$RESTAURANT_ID"
expect_visible "consumer product list" "/api/v1/consumer/menu/restaurant/$RESTAURANT_ID/products"
expect_visible "consumer category list" "/api/v1/consumer/menu/category/$CATEGORY_ID/products"

echo
echo "editing without a status does not change the status"
code=$(req PUT "/api/v1/products/$PRODUCT_ID" \
  "{\"categoryId\":$CATEGORY_ID,\"name\":\"$PRODUCT_NAME\",\"price\":27000,\"inStock\":true}")
STATUS=$(jget data status)
[ "$STATUS" = "LIVE" ] && ok "still LIVE after an edit" \
  || bad "an edit set the status to '$STATUS' (this is the regression the branch fixes)"

echo
echo "a draft product is hidden from customers"
code=$(req PATCH "/api/v1/products/$PRODUCT_ID/toggle-status")
STATUS=$(jget data status)
[ "$STATUS" = "DRAFT" ] && ok "toggled to DRAFT" || bad "toggle gave '$STATUS', expected DRAFT"

expect_hidden "public menu" "/api/v1/menu/public/$RESTAURANT_ID"
expect_hidden "consumer product list" "/api/v1/consumer/menu/restaurant/$RESTAURANT_ID/products"
expect_hidden "consumer category list" "/api/v1/consumer/menu/category/$CATEGORY_ID/products"

code=$(req GET "/api/v1/consumer/menu/product/$PRODUCT_ID")
[ "$code" = "404" ] && ok "fetching the draft by id gives 404" \
  || bad "fetching the draft by id gave $code, expected 404 (an id must not bypass the menu)"

echo
echo "the admin still sees the draft"
expect_visible "admin product list" "/api/v1/products/restaurant/$RESTAURANT_ID"

echo
echo "deleting a product that has been sold is refused"
# Repoint one existing order line at this product rather than building an order,
# which would need a shift, a table and a payment. Skipped on a fresh database,
# which has no order lines at all.
MOVED_ITEM=$(psql_q "SELECT id FROM order_items ORDER BY id LIMIT 1")
if [ -n "$MOVED_ITEM" ]; then
  ORIGINAL_PRODUCT=$(psql_q "SELECT product_id FROM order_items WHERE id = $MOVED_ITEM")
  psql_q "UPDATE order_items SET product_id = $PRODUCT_ID WHERE id = $MOVED_ITEM" >/dev/null
  code=$(req DELETE "/api/v1/products/$PRODUCT_ID")
  MESSAGE=$(jget message)
  if [ "$code" = "409" ]; then ok "refused with 409"; else bad "gave $code, expected 409"; fi
  case "$MESSAGE" in
    *"already been sold"*) ok "message explains it has been sold" ;;
    *) bad "message was: $MESSAGE" ;;
  esac
  psql_q "UPDATE order_items SET product_id = $ORIGINAL_PRODUCT WHERE id = $MOVED_ITEM" >/dev/null
else
  skip "no order lines in this database (restore a dump to cover this)"
fi

echo
echo "cleanup"
code=$(req DELETE "/api/v1/products/$PRODUCT_ID")
[ "$code" = "200" ] && ok "deleted the unsold product" || bad "delete gave $code"
req DELETE "/api/v1/categories/$CATEGORY_ID" >/dev/null

echo
printf '%s passed, %s failed\n' "$PASS" "$FAIL"
[ "$FAIL" -eq 0 ] || exit 1
