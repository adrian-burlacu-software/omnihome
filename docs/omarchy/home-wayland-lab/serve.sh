#!/usr/bin/env bash
set -euo pipefail
base="$(cd "$(dirname "$0")" && pwd)/.build"
if [[ -n ${2:-} ]]; then export WL_SNAPSHOT=$2; fi
exec java -Djava.library.path="$base" -cp "$base/test.jar:$(cat "$base/stdlib")" ServerKt "$1"
