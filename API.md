# Hotwire API

Other mods can switch mods through Hotwire. You get the same switch the player gets from Hotwire's screen so it follows the same rules and shows the same messages.

## Setting it up

The API lives in a jar inside Hotwire's jar, `META-INF/jars/hotwire-core.jar`, so compile against that one and never bundle it:

```groovy
repositories {
    maven { url "https://api.modrinth.com/maven" }
}
configurations {
    hotwire
}
dependencies {
    hotwire "maven.modrinth:irenehotwire:VERSION"
    compileOnly files({ zipTree(configurations.hotwire.singleFile).matching { include "META-INF/jars/hotwire-core.jar" }.singleFile })
}
```

Hotwire stays optional so check for it first, and keep everything that names Hotwire's classes in one class of its own so your mod still loads without it:

```java
final class HotwireCompat {
    static void turnOff(String modId) {
        HotwireApi.getInstance().turnOff(List.of(modId));
    }
}

if (FabricLoader.getInstance().isModLoaded("hotwire")) {
    HotwireCompat.turnOff("zoomify");
}
```

Theres a tiny example mod in [examples/api-example](examples/api-example) that toggles a mod with a command, copy from it.

Call it from any thread you want. Every future completes on the game thread so you can touch your screen in `thenAccept`.

**NEVER call `.join()` on a future from the game thread, that freezes the game.**

Switches, plans and update checks never fail their future, if something went wrong it's in what you get back. The store's lookups and `writeReport` do fail if Modrinth or the disk did.

## The prompt

Before your mod lets players switch anything you must show Hotwire's opening prompt. If you don't then Hotwire will scream in chat and name your mod.

```java
api.showPrompt();   // shows Hotwire's prompt over your screen
```

If you'd rather draw it in your own theme then take it as text:

```java
OpeningPrompt prompt = api.findOpeningPrompt();   // null once the player accepted it
prompt.getTitle();
prompt.getLines();            // show every line as it is
prompt.getWaitSeconds();      // how long our prompt keeps the accept button disabled, pick your own wait if you want
prompt.getAcceptText();
prompt.getOpenHotwireText();
prompt.accept();              // when the player presses accept
prompt.acceptAndOpenHotwire();
```

How it works:

- Call one of the two before `turnOff`, `turnOn` or `planChange`, once per game session is enough
- Both count as showing it, even when the player accepted it long ago and nothing shows
- The player only sees it again when Hotwire gets a big update
- Reading stuff (`getMods`, `getStatus`, the store's pages) doesn't need it
- Adding a mod from Modrinth is refused until the player accepted it
- Hotwire can't see your screen, so `accept()` is taken on trust: call it only when the player pressed your accept button

Adding mods and fetching packs from Modrinth also needs the warning Hotwire's own store shows before its first download. Updates of mods the player already has don't, same as Hotwire's own Updates panel. Same deal, take it as text if your mod has its own store:

```java
OpeningPrompt warning = api.findDownloadsWarning();   // null once the player read it
warning.accept();                                     // when the player presses accept
```

## Your own onboarding

If your mod has its own onboarding then tell Hotwire to stay out of the way:

```java
api.skipOnboarding();   // marks Hotwire's tour, first choices and key card as seen, nothing opens
api.isOnboardingSeen(); // false in a fresh instance, until the player made those first choices or a mod skipped them
```

Call it as early as you want, even before Hotwire started. The opening prompt isn't part of this, the player still reads that once.

If you want to show an urgent Hotwire update yourself:

```java
UrgentHotwire urgent = api.findUrgentHotwire();   // null when there's none
urgent.version();
urgent.message();
api.hideUrgentNotice();   // Hotwire won't open its screen for it this session, call it every session
```

## Switching

```java
SwitchPreview preview = api.previewOff(List.of("zoomify"));   // what would go with it, nothing changes yet
api.turnOff(List.of("zoomify")).thenAccept(result -> {
    if (result.isDone()) {
        // result.switched() has every mod that went off, zoomify and whatever went with it
    }
});
api.turnOn(List.of("zoomify"));
```

A switch ends one of four ways:

- `DONE`, every mod you asked for is off or on and so is everything that went with it
- `REFUSED`, nothing changed because a mod can't switch or Hotwire isn't ready yet
- `NEEDS_REOPEN`, nothing changed because the open world is in the way. Plan the same switch with `planChange` and the player can accept it with the world saved and opened again around it
- `FAILED`, it went wrong and the game log says why

`result.message()` is what Hotwire told the player so show it if you want. Hotwire doesn't open its own screen over yours for a switch you asked for. `result.reason()` is the same thing for your code, like `NOT_READY` or `WORLD_LOCKED`, and previews and plans have one too.

## What you can't switch

Your own mod, any mod it needs and any mod whose code is part of the call. Hotwire tells which mod is asking from the stack so there is no way around this. Hotwire itself, Fabric API, Sodium, Lithium, Phosphor, FerriteCore, Ixeris, C2ME, ModernFix and VulkanMod never switch either.

`api.getMods()` gives you every installed mod as Hotwire's list shows it, seen from your mod. `switchable` says whether you may switch it and `blocked` says why not in the player's words so you can show it in your own list. You can read it every frame.

A mod nested in another mod's jar has a row too. It goes on and off with the mod that carries it, so it isn't switchable on its own. `blocked` names that mod and `nestedIn` has its id, also while it's off.

## Changing many mods at once

Turning mods off and on, updating them and adding them all go through one call. Everything you ask for is judged together so two mods that only work at each other's new versions can update as a pair. If you ask for one of a pair then the plan pulls the other in when it has to and says so in its lines.

```java
api.planChange(new ChangeRequest()
        .off("zoomify")
        .on("sodium-extra")
        .update("sodium", "lithium")   // to the newest on Modrinth
        .add("iris")                   // from Modrinth by id or slug, add("iris", versionId) for one version
        .jar(pickedJar)                // a jar the player picked, an update if the mod is installed and an add if not
        .tag("my-mod")                 // optional, see below
        .byPlayer()                    // optional too, the player pressed it on your page
).thenAccept(plan -> {
    plan.getLines();               // show every line as it is
    plan.getBlockers();            // only the lines that keep it from changing right now, empty when nothing does
    plan.canApply();
    plan.getReason();              // why, so you can pick your buttons
    plan.needsReopen();
    plan.accept();                 // when the player presses, tells you how it went like a switch does
    plan.canWaitForNextStart();
    plan.acceptAtNextStart();      // adds and updates only
    plan.cancel();
});
```

Nothing changes until the plan is accepted but updates and adds get downloaded for it. Adding a mod is always the player's call so show them the lines and let them press.

The reasons are:

- `NONE`, nothing stands in the way
- `NOT_READY`, Hotwire is starting or can't change classes on this Java
- `NEEDS_MOD`, a mod is missing or too old and nothing you asked for brings it
- `NEEDS_RESTART`, some of it only happens at the next start
- `NEEDS_REOPEN`, the world gets saved and opened again around it
- `WORLD_LOCKED`, the world is locked against switching
- `INSTALLED`, the mod you're adding is already there
- `REFUSED`, a mod can't change or couldn't be fetched and the lines say why
- `FAILED`, it went wrong and the game log says why
- `FAULTS`, a `DONE` switch where a step on the way failed. Hotwire wrote a report to hotwire/reports, so show it as a warning
- `SEARCHING`, Hotwire is looking for a broken mod right now so nothing else can change until that's over

More reasons can come later so have a default in your switch.

What a change did is on its result. `appliedNow()` has every mod it changed in the running game and `atNextStart()` has the ones waiting for the next start.

A mod that was off since an earlier launch (`offSinceStart` in `getMods()`) comes back from its jar when you turn it on.

`library()` says a mod is badged a library in its Mod Menu metadata. Hotwire's own list hides those until its Libraries button is pressed, and it's known for a mod off since an earlier launch too.

With `byPlayer()` the switch counts as the player's own, same as one on Hotwire's screen. It goes into the profile they're on and the history says it was them. Without it it's your mod's switch, their profile stays as it is and the history has your mod's name.

If you give the request a tag then every download its plan starts carries it in `StoreDownload.tag()`, so you can pause or stop your own downloads and nobody else's.

### Managing your own files

Call `ownFiles()` when your mod manages its own jars and only wants Hotwire to update the running game (ask `api.hasRevision(6)` first):

```java
api.planChange(new ChangeRequest()
        .off("oldmod")
        .jar(newJar)
        .ownFiles()
).thenAccept(plan -> {
    if (plan.canApply()) {
        plan.accept().thenAccept(result -> updateYourFiles());
    }
});
```

For the mods you name and the jars you pass, Hotwire skips copying into `mods`, queuing close-time swaps, and renaming to `.disabled`. Other mods pulled in by the plan (such as dependents) are still handled normally.

Accept the plan before modifying or deleting running jars, and keep jars passed to `.jar()` in place for the rest of the session. `acceptAtNextStart()`, `.add()`, and `.update()` are refused with `ownFiles()`; `atNextStart()` still lists what needs a restart.

## The store

You can put the Modrinth store in your own theme, everything Hotwire's store does you can do too. Anywhere it says `idOrSlug` you can pass a project's id or its slug.

```java
StoreQuery query = StoreQuery.of("zoom");          // empty for the most downloaded
api.searchStore(query).thenAccept(page -> {});     // 20 at a time, says if the player has each and if it has an update
api.searchStore(query.withOffset(20));             // the next page
api.searchStore(query.withKind(StoreKind.SHADER)); // mods, resource packs, shaders or data packs
api.searchStore(query.withCategory("optimization"));
api.getStoreCategories(StoreKind.MOD);
api.findStoreProject(query, "zoomify").thenAccept(project -> {});
```

You can browse other versions and loaders (fabric, quilt, forge or neoforge) with `query.withBrowsing("1.20.1", "forge")` and `findStoreGameVersions()`, those can only be saved though.

To add a mod to the running game use `planChange` with `.add("zoomify")`. The store's other buttons:

```java
api.queueForNextStart("zoomify");            // into the mods folder for the next start
api.saveToDownloads(query, "zoomify");       // into .minecraft/hotwire/downloads
api.openDownloads();                         // opens that folder
api.fetchPack(StoreKind.SHADER, "complementary-reimagined").thenAccept(result -> {});
api.findPackState(StoreKind.SHADER, "complementary-reimagined");
api.togglePack(StoreKind.SHADER, "complementary-reimagined").thenAccept(result -> {});
api.addPack(StoreKind.RESOURCE_PACK, file).thenAccept(result -> {});   // a pack or shader from the player's disk
api.getStoreDownloads();   // read it every frame
api.pauseDownload(download.id());
api.resumeDownload(download.id());
api.stopDownload(download.id());
```

The first three take a version's id as one more argument if you don't want the newest.

`togglePack` ends once the pack is really on or off. The game needs a few seconds to load a world's data packs, so show that it's working until then. If the game can't load the pack you get `FAILED` with why.

`getStoreDownloads` has every download going, that's mods and updates and packs and Hotwire's own update, oldest first. One that ended stays in the list for a moment so you can show how it went.

- `name()`, the file
- `fraction()`, 0 to 1 for your bar. `done()` and `total()` are the bytes and `total()` is 0 if Modrinth didn't say the size
- `state()`, one of `WAITING`, `GETTING`, `PAUSED`, `DONE`, `FAILED` or `STOPPED`
- `over()` and `ok()`, whether it ended and whether it worked
- `id()`, for the three calls above
- `tag()`, the tag of the request that started it

Pausing lets go of the connection and keeps what came, resuming goes on from there and stopping throws away what came. Stopping a mod's download stops the libraries it came with too since the mod is no use without them. All three return false once the download is over.

## Updates

```java
api.checkUpdates().thenAccept(found -> {
    found.updates();   // id, name, installed version, new version and Modrinth project id of each
    found.failure();   // why it couldn't ask Modrinth, empty when it could
});
```

If `failure()` isn't empty then you don't know if there are updates so don't tell the player there are none.

`api.isUpdateCheckOn()` is false when the player turned "Check for updates" off. While it's off, only call `checkUpdates()` when the player asks for a check.

Hotwire itself:

```java
api.findNewerHotwire();   // the version, empty when there's none
api.updateHotwire().thenAccept(result -> {});   // fetched and queued for the next start
```

When an update can't go in place Hotwire runs the new version as a copy under an id of its own until the next start. `getMods()` lists the copy with `copyOf()` set to the mod it stands in for so keep its settings under that id.

## Waiting for the next start

```java
api.getPendingTasks();             // every row of Pending tasks, kind() says what each one is
api.cancelPendingTask("zoomify");  // false if it couldn't
api.cancelPendingTask("zoomify", PendingTask.Kind.COPIED);   // a mod can have two rows, this takes back the one you mean
api.isAddedThisSession("zoomify");
api.revertPendingTask("zoomify");      // a REVERTABLE row's kept version goes back in at the close
api.cleanUpEarlierVersions("");        // deletes kept jars for good, "" for every mod's
```

Each row also has the versions and jars it moves, when it was queued and why the last close failed if it did, so you can show "Revert to 1.2.0" like the Pending page does.

## Following along

```java
api.getStatus();        // starting, ready, busy or unavailable, with progress and why, read it every frame
api.getProgress();      // for a progress bar, read it every frame
api.awaitIdle();        // completes once nothing is switching, adding or updating
api.openScreen();       // open Hotwire duh
api.findIcon("zoomify");   // the icon file's bytes from the mod's jar, empty when it has none

Registration heard = api.addListener(result -> refreshMyList());   // fires after any switch, yours or the player's
heard.remove();                                                     // when you don't want it anymore
```

`UNAVAILABLE` means this Java can't change loaded classes so Hotwire won't be ready this session.

```java
api.findHistory("zoomify");   // its last switches, newest first: off or on, when, why and by whom
api.getHistory();             // everyone's
```

When Hotwire switches to a profile itself (before joining a server the profile is for) your listener fires like for any switch, and the newest history entry of the mods it switched says `PROFILE` with the profile's name. A profile you switch to with `planProfile` is your switch: its entries say `MOD` with your mod's name, as `planChange`'s do, and the player is on that profile after it, even when its mods already matched.

A lifecycle listener hears every change from every path, even the player's own clicks on Hotwire's screen:

```java
api.addLifecycleListener(new ModLifecycleListener() {
    public void prepareOff(List<String> ids) { }     // still on and safe to call, save their settings here
    public void finishOff(List<String> ids) { }      // off with their objects out, only the mods that really went off
    public void finishOn(List<String> ids) { }       // back on with the objects they had
    public void prepareStart(List<String> ids) { }   // added mods, live copies, mods off since launch, and new entrypoints of an update
    public void finishStart(List<String> ids, boolean ok) { }
    public void finishUpdate(List<String> ids) { }   // new code in place under the same ids
});
api.addLifecycleListener("zoomify", listener);       // only the changes zoomify is part of
```

Every call runs on the game thread and Hotwire waits for it, up to 5 seconds. A `prepareOff` still running after that refuses the off and names your mod, since that's where settings get saved. `ids` is the whole change with the mods going along. A switch that fails after `prepareOff` answers with `finishOn` for the mods that stayed on so you never get stuck with half your pages gone. While your mod is off its listeners aren't called.

An update can run a mod as a live copy, with its classes renamed under `hotwire_live`. If you save class names (a HUD's class, say) save the mod's own name and look the class up when you load:

```java
api.findOwnName(hud.getClass());           // the name in the mod's own jar, save this
api.findRunningClass("occopy.CopyHud");    // the class it runs as now, empty when it isn't there
```

## Hotwire's other pages

The rest of what Hotwire's screen shows, for a page of your own. Every call that changes something waits for the opening prompt like switching does.

```java
api.getProfiles();                          // name, mods it keeps on, servers, whether packs and shader follow it, and
                                            // active() for the one the player is on
api.findCurrentProfile();                   // null for none
api.planProfile("PvP");                     // a ChangePlan like planChange, accept() puts the player on it. Its lines
                                            // also say when packs or the shader change
api.saveProfile("PvP");                     // from the mods on now; these answer "" or why not
api.renameProfile("PvP", "PvP 2");
api.deleteProfile("PvP 2");
api.addProfileServer("PvP", "play.example.net");   // "singleplayer" for the player's own worlds
api.removeProfileServer("PvP", "play.example.net");
api.setProfileLooks("PvP", true, false);    // resource packs follow it, the shader doesn't
api.setProfileMod("PvP", "zoomify", false); // out of the profile, nothing switches

api.getSettings();                          // the Settings page's groups, developer settings left out
api.chooseSetting(id, 1);                   // by the choice's index, false if it couldn't

api.getPlayers();                           // others in this world and the mods they share
api.addPlayersListener(() -> redraw());     // a player joined, left or changed their mods
api.isSharingMods();                        // the player's "Share my mods" box, setSharingMods(true) ticks it
api.planMatchPlayer(uuid);                  // Match all, as a plan
api.findDependents("sodium");               // what a pick of it brings along ("picked +2 that need them")

api.getSwitchCache();                       // the Cache page's numbers, empty without a switch cache
api.fillSwitchCache(true);                  // false pauses
api.clearSwitchCache();
api.setSwitchCacheLimit(256L << 20);        // in bytes, between 16 MB and 1 GB

api.deleteMod("zoomify");                   // its jar goes to the Recycle Bin or Trash, ask the player first
```

`deleteMod` only takes a mod that's off and has its own jar in the mods folder. If the game still holds the file then it goes when the game closes and the mod is in `atNextStart()`.

Show the prompt first, then the choices, then call `skipOnboarding()`. `ModState` also says `crashedOff()` (warn before turning it back on, it may crash again until a restart) and `authors()`, read from the jar so you have them for a mod that's been off since launch.

### Find the broken mod

The search Hotwire's screen runs, for your own page. It's one search at a time and the same one on both, so an answer on either moves it on. Your mod and what it needs stay on through it.

```java
api.planBrokenModSearch(Set.of("sodium"));  // what it would test, what it leaves out and why, rounds at most
api.startBrokenModSearch(Set.of("sodium")); // "" once it runs, else why not
api.addBrokenModListener(() -> redraw());   // on the game's thread, each time it moves

api.findBrokenModSearch().ifPresent(search -> {
    search.getPhase();         // SWITCHING, ASKING, RESTORING or DONE
    search.getQuestion();      // while ASKING: why these mods are off, then the question
    search.answer(true);       // still broken; false for fixed. Not sure yet? Don't answer, the round waits
    search.needsWorldReopen(); // the search waits for the player, see below
    search.getOutcome();       // once DONE: FOUND, TIED, NONE, STOPPED or FAILED
    search.getEndLines();      // what Hotwire's end says, title first
    search.leaveOff();         // or turnBackOn(), either ends it
    search.writeReport("why"); // the report for the mod's author, as a path
});

api.findCutOffSearch();        // mods a search left off when the game closed in the middle of it
api.turnCutOffBackOn();        // or leaveCutOffOff()
```

Some mods can only switch with the world saved and opened again. When `needsWorldReopen()` is true the search waits until the player decided, so ask them or it never goes on:

- `allowWorldReopen()`, yes, for the rest of this search too
- `stop()`, no, while it's looking (`SWITCHING`)
- `leaveWorldClosed()`, no, while it's turning everything back on (`RESTORING`). What's off then stays off and Hotwire offers it again later

Nothing else can switch mods while a search runs, the player's answer would count for the wrong ones. Your calls get `SEARCHING` until it's over.

`getRevision()` goes up when a call is added, so if you need a newer one ask `api.hasRevision(2)` first. Revision 2 added `finishOff`, `findDownloadsWarning`, `findOwnName` and `findRunningClass`. Revision 4 added everything under Hotwire's other pages, Find the broken mod among them, the history, the pending task details with `revertPendingTask` and `cleanUpEarlierVersions`, and `crashedOff` and `authors` on `ModState`. Revision 5 added `isLiveUpdateOn` and `setLiveUpdates`. Revision 6 added `ownFiles()` on `ChangeRequest`. Revision 7 added `byPlayer()` on `ChangeRequest`, `nestedIn` on `ModState`, `active` on `Profile`, the `SEARCHING` reason, `deleteMod`, `addPack`, `setProfileMod`, `isOnboardingSeen`, `isSharingMods`, `setSharingMods`, `addPlayersListener`, `setSwitchCacheLimit`, `cancelPendingTask` with a kind, and `leaveWorldClosed` and `writeReport(why)` on a search.

`needsWorldReopen` and `allowWorldReopen` came in the middle of revision 4, so ask `api.hasRevision(5)` before you use them.

If something goes wrong on your side `api.writeReport("why")` writes a Hotwire report zip and gives you its path.
