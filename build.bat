@echo off
rem Builds the single Forge mod jar into the dist folder:  dist\hotswap-1.20.1.jar
rem (plus the old standalone companion tools into dist\dev for debugging).
rem Needs a JDK 17 or newer on the PATH.
setlocal
cd /d "%~dp0"

if exist build rmdir /s /q build
if exist dist rmdir /s /q dist
mkdir build\agent-classes build\attacher-classes build\embedded build\stub-classes build\client-stub-classes
mkdir build\mod-classes build\jar-root build\companion-classes dist\dev

rem 1. The agent (runs inside the game). Java 8 so it works with every Minecraft version.
dir /s /b agent\src\*.java > build\agent-sources.txt
javac --release 8 -Xlint:-options -d build\agent-classes @build\agent-sources.txt
if errorlevel 1 goto fail

rem 2. The attach helper (runs as a separate Java process). Needs the JDK attach API.
javac --release 17 -d build\attacher-classes attacher\src\hotswap\attach\Attacher.java
if errorlevel 1 goto fail

rem 3. Pack agent + helper into one jar. It is embedded inside the mod jar below.
xcopy /E /I /Y /Q build\agent-classes build\embedded >nul
xcopy /E /I /Y /Q build\attacher-classes build\embedded >nul
jar --create --file build\hotswap-agent-embedded.bin --manifest agent\MANIFEST.MF -C build\embedded .
if errorlevel 1 goto fail

rem 4. The Forge mod classes. Forge's @Mod annotation is only a compile-time stand-in here.
javac --release 8 -Xlint:-options -d build\stub-classes mod\stubs\net\minecraftforge\fml\common\Mod.java
if errorlevel 1 goto fail
dir /s /b mod\client-stubs\*.java > build\client-stub-sources.txt
javac --release 8 -Xlint:-options -d build\client-stub-classes @build\client-stub-sources.txt
if errorlevel 1 goto fail
javac --release 8 -Xlint:-options -cp "build\stub-classes;build\client-stub-classes;build\agent-classes" -d build\mod-classes mod\src\hotswap\mod\*.java
if errorlevel 1 goto fail

rem 5. The final mod jar. The stand-in annotation is deliberately NOT included.
xcopy /E /I /Y /Q build\mod-classes build\jar-root >nul
xcopy /E /I /Y /Q build\agent-classes build\jar-root >nul
xcopy /E /I /Y /Q mod\resources build\jar-root >nul
copy /Y build\hotswap-agent-embedded.bin build\jar-root\ >nul
jar --create --file dist\hotswap-1.20.1.jar --manifest mod\MANIFEST.MF -C build\jar-root .
if errorlevel 1 goto fail

rem 6. Old companion tools (optional, for debugging).
javac --release 17 -d build\companion-classes companion\src\hotswap\companion\Main.java
if errorlevel 1 goto fail
jar --create --file dist\dev\hotswap-companion.jar --manifest companion\MANIFEST.MF -C build\companion-classes .
copy /Y build\hotswap-agent-embedded.bin dist\dev\hotswap-agent.jar >nul

echo.
echo Built dist\hotswap-1.20.1.jar
goto end

:fail
echo.
echo Build failed. Make sure a JDK 17 or newer is installed and on your PATH.
exit /b 1

:end
endlocal
