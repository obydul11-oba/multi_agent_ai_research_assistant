#!/bin/sh
# Container entrypoint of every image (api, runtime). Nothing is printed: values may be secrets.
#
# 1. Docker secrets (Ch.25.1 "secret manager or Docker secrets; never in Git, images or logs"): for every variable
#    NAME_FILE=/run/secrets/x, export NAME with that file's content.
# 2. Platform settings (Render, D103), each only when the target is not already set:
#    DATABASE_URL=postgresql://user:pass@host:port/db  -> DB_URL=jdbc:postgresql://host:port/db (the api; user and
#        password come separately as POSTGRES_USER and POSTGRES_PASSWORD), and with RUNTIME_DB_PASSWORD the runtime's
#        RUNTIME_DATABASE_URL as a key=value connection string for the role rw_runtime (any password characters).
#    REDIS_HOST[, REDIS_PORT]                           -> REDIS_URL=redis://host:port/0
#    X_HOSTPORT=host:port                               -> X_URL=http://host:port (e.g. CORE_API_URL, RUNTIME_URL)
set -eu
for var in $(env | sed -n 's/^\([A-Z0-9_]*\)_FILE=.*/\1/p'); do
  file=$(printenv "${var}_FILE")
  if [ -r "$file" ]; then
    export "$var=$(cat "$file")"
    unset "${var}_FILE"
  fi
done

if [ -n "${DATABASE_URL:-}" ]; then
  rest=${DATABASE_URL##*@}                # host:port/db?params
  hostport=${rest%%/*}
  db=${rest#*/}; db=${db%%\?*}
  host=${hostport%%:*}
  port=5432; [ "$hostport" != "$host" ] && port=${hostport##*:}
  [ -n "${DB_URL:-}" ] || export DB_URL="jdbc:postgresql://$host:$port/$db"
  if [ -z "${RUNTIME_DATABASE_URL:-}" ] && [ -n "${RUNTIME_DB_PASSWORD:-}" ]; then
    export RUNTIME_DATABASE_URL="host=$host port=$port dbname=$db user=${RUNTIME_DB_USER:-rw_runtime} password='$RUNTIME_DB_PASSWORD'"
  fi
fi

if [ -z "${REDIS_URL:-}" ] && [ -n "${REDIS_HOST:-}" ]; then
  export REDIS_URL="redis://$REDIS_HOST:${REDIS_PORT:-6379}/0"
fi

for var in $(env | sed -n 's/^\([A-Z0-9_]*\)_HOSTPORT=.*/\1/p'); do
  if [ -z "$(printenv "${var}_URL" || true)" ]; then
    export "${var}_URL=http://$(printenv "${var}_HOSTPORT")"
  fi
done

exec "$@"
