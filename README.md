# Hotswap - stage 1: the hook (single Forge mod jar)

One jar, `hotswap-1.20.1.jar`. Put it in your `mods` folder like any other mod. When the game
loads it, it hooks itself and shows a message in chat.

## Install

1. Copy `hotswap-1.20.1.jar` into your Minecraft `mods` folder (Forge 1.20.1).
2. Start the game and join a world.
3. In the chat you should see a green line:
   `[Hotswap] Hooked successfully. Ready to load mods.`

If you are at the main menu when the hook finishes, the message waits and appears as soon as
you join a world (it waits up to an hour).

## Test mod

`hotswap-testmod-1.20.1.jar` is a tiny mod built against the real Forge API. Put it in `mods`
as well. When Forge runs its setup event it prints `[HotswapTest] ...` and adds a line to
`hotswaptest-ran.txt` in the game folder. It is the payload for the upcoming sideloader, and
for now it proves that a mod built this way is accepted by your Forge.

## How it works

- The mod starts a small separate Java process that attaches to the game and loads the agent.
  A separate process is needed because Java does not let a program attach to itself.
- That helper needs a Java that includes the `jdk.attach` module. Launcher-bundled Javas
  sometimes lack it, so the mod tries the game's Java, then `JAVA_HOME`, then `java` on the
  PATH, then the usual Windows install folders. To force one, add this to the game's JVM
  arguments: `-Dhotswap.java=C:\path\to\java.exe`

## If something is wrong

- **Red chat message** `Could not hook the game: ...`: the reason is in the message. The full
  trail is in `hotswap-agent.log` (the message prints its exact path).
- **Nothing in chat at all**: open `hotswap-agent.log` in the game's folder. If the file does
  not exist, Forge did not load the mod; look in `logs/latest.log` or the crash report for lines
  mentioning `hotswap`.

## Building (only if you change the code)

Needs a JDK 17 or newer. Run `build.bat` (Windows) or `./build.sh`. The mod jar is created in
`dist/`. `dist/dev/` holds the old separate companion program used in the earlier test.

## Layout

```
agent/      code that runs inside the game (Java 8 compatible)
attacher/   the helper process that attaches the agent
mod/        the Forge mod class, the self-hook, mods.toml
companion/  old standalone attach program (debugging only)
```

## The Hotswap menu (press H)

Press **H** in the game (when no other screen is open) to open the menu:

- **Store** tab: type a mod name and press Enter or Search. Press the green **Get** button on a result to download it into your `mods` folder, with its required dependencies. Restart the game to load it.
- **Installed** tab: every mod Forge has loaded, with its version and ID. Each mod has an **Off** button. Off mods are moved out of `mods` when you close the game (Forge keeps a mod's file locked while the game runs). Mods that are turned off are listed at the bottom with an **On** button, which moves them back into `mods`. Restart the game to load them.
- Both lists scroll: use the mouse wheel, or click the bar on the right.

To change the key, use Options → Controls. The menu does not load on servers.
