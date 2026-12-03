#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
javac --release 17 -encoding UTF-8 --add-modules jdk.httpserver -d "$out" app/src/main/java/tw/triplelink/boost/SpeedTestEngine.java tests/SpeedTestEngineTest.java
java --add-modules jdk.httpserver -cp "$out" tw.triplelink.boost.SpeedTestEngineTest
