#!/bin/sh
set -eu
cd "$(dirname "$0")"
mkdir -p reports
if [ -f relaylab.jar ]; then export PACKAGE_DIR=.; fi
docker compose run --rm --no-deps cli "$@"
