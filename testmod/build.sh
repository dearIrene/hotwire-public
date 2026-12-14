#!/usr/bin/env bash
# Builds the test mod against the REAL Forge 1.20.1 jars.
#
# Usage: ./build.sh <folder that contains the "minecraftforge" folder from the game's libraries>
# Example: ./build.sh /path/to/forge-libs
#
# Output: ../dist/hotswap-testmod-1.20.1.jar
set -euo pipefail
cd "$(dirname "$0")"

LIBS="${1:?Give the folder that contains the minecraftforge folder}"
FORGE_VERSION="1.20.1-47.4.29"
MF="$LIBS/minecraftforge"

CP="$MF/forge/$FORGE_VERSION/forge-$FORGE_VERSION-universal.jar"
CP="$CP:$MF/fmlcore/$FORGE_VERSION/fmlcore-$FORGE_VERSION.jar"
CP="$CP:$MF/javafmllanguage/$FORGE_VERSION/javafmllanguage-$FORGE_VERSION.jar"
CP="$CP:$MF/eventbus/6.2.33/eventbus-6.2.33.jar"
CP="$CP:$MF/forgespi/7.0.1/forgespi-7.0.1.jar"

rm -rf build
mkdir -p build/classes ../dist
javac --release 17 -proc:none -cp "$CP" -d build/classes src/hotswap/testmod/*.java
cp -r resources/. build/classes/
jar --create --file ../dist/hotswap-testmod-1.20.1.jar -C build/classes .
echo "Built dist/hotswap-testmod-1.20.1.jar"
