#!/bin/sh
set -eu
if [ "$#" -eq 0 ]; then set -- clean verify; fi
docker run --rm -v "$PWD:/workspace" -w /workspace maven:3.9.9-eclipse-temurin-17 mvn -B "$@"
