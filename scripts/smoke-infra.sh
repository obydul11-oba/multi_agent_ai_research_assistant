#!/usr/bin/env bash
# U00 acceptance test: prove PostgreSQL+pgvector, Redis Streams and S3 storage all work.
set -euo pipefail
cd "$(dirname "$0")/.."
set -a; source .env; set +a
DC="docker compose --env-file .env -f infra/compose.yaml"
fail() { echo "FAIL: $*"; exit 1; }

echo "1) PostgreSQL + pgvector + citext"
out=$($DC exec -T postgres psql -v ON_ERROR_STOP=1 -qtA -U "$POSTGRES_USER" -d "$POSTGRES_DB" <<'SQL'
CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS citext;
SELECT current_setting('server_version_num')::int / 10000,
       (SELECT extversion FROM pg_extension WHERE extname = 'vector'),
       ('[1,0,0]'::vector <=> '[0,1,0]'::vector);
SQL
) || fail "postgres"
echo "   major|pgvector|cosine distance = $out"
IFS='|' read -r pg_major vec_ver dist <<<"$out"
[ "$pg_major" -ge 18 ] || fail "expected PostgreSQL >= 18, got $pg_major"
[ "$dist" = "1" ] || fail "unexpected cosine distance $dist"

echo "2) Redis Streams"
$DC exec -T redis redis-cli DEL rw:smoke >/dev/null
$DC exec -T redis redis-cli XADD rw:smoke '*' type RUN >/dev/null
len=$($DC exec -T redis redis-cli XLEN rw:smoke | tr -d '\r')
$DC exec -T redis redis-cli DEL rw:smoke >/dev/null
[ "$len" = "1" ] || fail "XLEN returned $len"
echo "   XADD/XLEN ok; $($DC exec -T redis redis-cli INFO server | grep redis_version | tr -d '\r')"

echo "3) S3 storage (SeaweedFS)"
S3="curl -fsS --aws-sigv4 aws:amz:${S3_REGION}:s3 --user ${S3_ACCESS_KEY}:${S3_SECRET_KEY}"
code=$(curl -s -o /dev/null -w '%{http_code}' --aws-sigv4 "aws:amz:${S3_REGION}:s3" \
  --user "${S3_ACCESS_KEY}:${S3_SECRET_KEY}" -X PUT "${S3_ENDPOINT}/${S3_BUCKET}")
case "$code" in 200|409) ;; *) fail "create bucket returned HTTP $code";; esac
echo "smoke $(date -u +%FT%TZ)" > /tmp/rw-smoke.txt
$S3 -X PUT --data-binary @/tmp/rw-smoke.txt "${S3_ENDPOINT}/${S3_BUCKET}/smoke/test.txt" >/dev/null || fail "put object"
got=$($S3 "${S3_ENDPOINT}/${S3_BUCKET}/smoke/test.txt") || fail "get object"
[ "$got" = "$(cat /tmp/rw-smoke.txt)" ] || fail "object round-trip mismatch"
$S3 -X DELETE "${S3_ENDPOINT}/${S3_BUCKET}/smoke/test.txt" >/dev/null
# Unauthenticated access must be refused.
anon=$(curl -s -o /dev/null -w '%{http_code}' "${S3_ENDPOINT}/${S3_BUCKET}/")
[ "$anon" = "403" ] || fail "anonymous bucket listing returned HTTP $anon, expected 403"
echo "   bucket '${S3_BUCKET}' ready; put/get/delete ok; anonymous access refused"
rm -f /tmp/rw-smoke.txt

echo "ALL INFRA SMOKE TESTS PASSED"
