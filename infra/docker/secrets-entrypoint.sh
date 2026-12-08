#!/bin/sh
# Docker secrets (Ch.25.1 "secret manager or Docker secrets; never in Git, images or logs"): for every variable
# NAME_FILE=/run/secrets/x, export NAME with that file's content, then run the command. Nothing is printed.
set -eu
for var in $(env | sed -n 's/^\([A-Z0-9_]*\)_FILE=.*/\1/p'); do
  file=$(printenv "${var}_FILE")
  if [ -r "$file" ]; then
    export "$var=$(cat "$file")"
    unset "${var}_FILE"
  fi
done
exec "$@"
