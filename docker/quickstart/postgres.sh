#!/bin/bash
set -euo pipefail
# The official entrypoint drops privileges and re-reads POSTGRES_PASSWORD_FILE.
if [[ ! -e "$POSTGRES_PASSWORD_FILE" ]]; then
    if [[ -s "$PGDATA/PG_VERSION" ]]; then
        echo "Restore the original db-credentials volume before starting this database." >&2
        exit 1
    fi
    umask 077
    od -An -N32 -tx1 /dev/urandom | tr -d ' \n' > "$POSTGRES_PASSWORD_FILE.tmp"
    chown postgres:10001 "$POSTGRES_PASSWORD_FILE.tmp"
    chmod 0440 "$POSTGRES_PASSWORD_FILE.tmp"
    mv "$POSTGRES_PASSWORD_FILE.tmp" "$POSTGRES_PASSWORD_FILE"
    umask 022
fi
[[ $(wc -c < "$POSTGRES_PASSWORD_FILE") -eq 64 ]]
exec docker-entrypoint.sh "$@"
