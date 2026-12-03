#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
javac --release 17 -encoding UTF-8 -d "$out" app/src/main/java/tw/triplelink/boost/LocalFlowProxy.java tests/LocalFlowProxyTest.java
java -cp "$out" tw.triplelink.boost.LocalFlowProxyTest
