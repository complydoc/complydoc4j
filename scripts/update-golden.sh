#!/usr/bin/env bash
# Rewrite the conformance suite's golden data from a complydoc checkout: the Python
# package's own answers, which the Java version is checked against.
#
#   scripts/update-golden.sh ../complydoc
#
# To update the packaged rules as well, use make golden COMPLYDOC=../complydoc.
set -euo pipefail
complydoc="${1:?usage: update-golden.sh <complydoc checkout>}"
golden="$(cd "$(dirname "$0")/.." && pwd)/complydoc4j-conformance/src/test/resources/golden"
(cd "$complydoc" && uv run --group integrations python src/scripts/java_conformance.py "$golden")
