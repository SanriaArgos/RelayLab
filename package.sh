#!/bin/sh
set -eu
mkdir -p dist/relaylab
cp target/relaylab.jar docker-compose.yml run.sh README.md check-report.py dist/relaylab/
cp -r target/lib dist/relaylab/
mkdir -p dist/relaylab/licenses
for jar in dist/relaylab/lib/*.jar; do
    name=$(basename "$jar" .jar)
    mkdir -p "dist/relaylab/licenses/$name"
    unzip -Z1 "$jar" | grep -Ei '(^|/)(license|notice|copying)([._-].*)?$' | while IFS= read -r entry; do
        unzip -p "$jar" "$entry" > "dist/relaylab/licenses/$name/$(basename "$entry")"
    done
done
(cd dist && zip -qr relaylab-v1.0.zip relaylab && sha256sum relaylab-v1.0.zip > relaylab-v1.0.zip.sha256)
