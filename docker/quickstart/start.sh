#!/bin/bash
set -euo pipefail
umask 077
DOCINDEX_JDBC_PASSWORD=$(cat /credentials/postgres-password)
export DOCINDEX_JDBC_PASSWORD
if [[ ! -e http-token ]]; then
    od -An -N32 -tx1 /dev/urandom | tr -d ' \n' > http-token.tmp
    mv http-token.tmp http-token
fi
DOCINDEX_HTTP_TOKEN=$(cat http-token)
[[ "$DOCINDEX_HTTP_TOKEN" =~ ^[0-9a-f]{64}$ ]]
export DOCINDEX_HTTP_TOKEN

docindex migrate
docindex doctor
docindex collection create docs
exec docindex serve --worker
