#!/usr/bin/env bash
# Builds the single Forge mod jar into the dist folder:  dist/hotswap-1.20.1.jar
# (plus the old standalone companion tools into dist/dev for debugging).
# Needs a JDK (17 or newer) on the PATH.
set -euo pipefail
cd "$(dirname "$0")"

rm -rf build dist
mkdir -p build/agent-classes build/attacher-classes build/embedded build/stub-classes build/client-stub-classes \
         build/mod-classes build/jar-root build/companion-classes dist/dev

# 1. The agent (runs inside the game). Java 8 so it works with every Minecraft version.
javac --release 8 -Xlint:-options -d build/agent-classes $(find agent/src -name '*.java')

# 2. The attach helper (runs as a separate Java process). Needs the JDK attach API.
javac --release 17 -d build/attacher-classes attacher/src/hotswap/attach/Attacher.java

# 3. Pack agent + helper into one jar. It is embedded inside the mod jar below.
cp -r build/agent-classes/. build/embedded/
cp -r build/attacher-classes/. build/embedded/
jar --create --file build/hotswap-agent-embedded.bin --manifest agent/MANIFEST.MF -C build/embedded .

# 4. The Forge mod classes. Forge's @Mod annotation is only a compile-time stand-in here.
javac --release 8 -Xlint:-options -d build/stub-classes mod/stubs/net/minecraftforge/fml/common/Mod.java
# Minecraft's screen classes, as compile-only stand-ins (no Minecraft code is shipped).
javac --release 8 -Xlint:-options -d build/client-stub-classes $(find mod/client-stubs -name '*.java')
javac --release 8 -Xlint:-options -cp "build/stub-classes:build/client-stub-classes:build/agent-classes:/opt/gradle-8.14.3/lib/asm-9.7.1.jar:/opt/gradle-8.14.3/lib/asm-tree-9.7.1.jar" \
  -d build/mod-classes mod/src/hotswap/mod/*.java

# 5. The final mod jar: mod classes + agent classes (for the failure message) + embedded
#    agent jar + Forge metadata. The stand-in annotation is deliberately NOT included.
cp -r build/mod-classes/. build/jar-root/
cp -r build/agent-classes/. build/jar-root/
cp -r mod/resources/. build/jar-root/
cp build/hotswap-agent-embedded.bin build/jar-root/
jar --create --file dist/hotswap-1.20.1.jar --manifest mod/MANIFEST.MF -C build/jar-root .

# 6. Old companion tools (optional, for debugging).
javac --release 17 -d build/companion-classes companion/src/hotswap/companion/Main.java
jar --create --file dist/dev/hotswap-companion.jar --manifest companion/MANIFEST.MF -C build/companion-classes .
cp build/hotswap-agent-embedded.bin dist/dev/hotswap-agent.jar

echo "Built:"
ls -1 dist dist/dev
