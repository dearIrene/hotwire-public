#!/usr/bin/env bash
# Runs the Modrinth tests against a fake Modrinth server on this computer.
# No internet needed. Needs a JDK (17 or newer) on the PATH.
set -euo pipefail
cd "$(dirname "$0")"

rm -rf build/test-classes
mkdir -p build/test-classes
javac --release 17 -Xlint:-options -d build/test-classes $(find agent/src/hotswap/modrinth tests/src -name '*.java')
echo "Compiled. Running the tests ..."
java -cp build/test-classes hotswap.modrinth.ModrinthTests
