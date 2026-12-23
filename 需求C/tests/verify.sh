#!/usr/bin/env bash
set -euo pipefail
export SHOP_C_ORIGIN="${SHOP_C_ORIGIN:-http://127.0.0.1:${C_PORT:-8080}}"
for file in index.html api.js app.js style.css; do
  curl -fsS "$SHOP_C_ORIGIN/$file" | cmp - "frontend/$file"
done
node tests/integration-c.mjs
node tests/regression-b.mjs
sql() {
  docker compose exec -T db sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u"$MYSQL_USER" -N "$MYSQL_DATABASE"'
}
sql < tests/check.sql | tee /tmp/req-c-result.tsv
grep -qx PASS /tmp/req-c-result.tsv
