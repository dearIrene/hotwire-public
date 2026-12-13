# Hotwire for server owners

Your server can tell Hotwire which mods it doesn't allow. Hotwire turns those mods off for the player while they're on your server, and won't let them be turned on, added or updated until they leave. When the player leaves, the mods come back on.

There's nothing to install on the client beyond Hotwire itself, and no server mod is required: any server that can send a plugin message can do this.

## How it works

1. A player with Hotwire joins. Their game tells your server it listens on the channel `hotwire:rules`.
2. Your server sends the list on `hotwire:rules`.
3. Hotwire turns off every listed mod that's running, tells the player which ones and why, and locks them.
4. Hotwire answers on `hotwire:rules_answer` with one word.

## The list

Plain UTF-8 text, one mod per line. A line is a mod's id, or an id and a version or range of versions joined by `@`:

```
freecam
xaeroplus
litematica@0.26.1
minihud@>=0.34.0 <0.36.0
tweakeroo@<0.25
```

- `freecam` means any version of Freecam.
- `litematica@0.26.1` means that version only. Other versions stay allowed.
- `minihud@>=0.34.0 <0.36.0` means every version from 0.34.0 up to, but not including, 0.36.0. Ranges are written the way mods write them in `fabric.mod.json`: `>=`, `>`, `<=`, `<`, `~`, `^`, with a space between two that must both hold.
- To name several separate versions of one mod, give each its own line.
- A mod's id is the `id` in its `fabric.mod.json`. The version is the `version` from the same file, written exactly as it is there.
- At most 128 lines and 8192 bytes. A list that's longer, or has a line Hotwire can't read, is ignored whole.
- Hotwire takes one list per connection. To change it for a player, they reconnect.

## The answer

| Answer | Meaning |
|---|---|
| `ok` | None of the listed mods is running in this player's game now. |
| `cannot` | At least one listed mod is running and couldn't be turned off while the game runs. |

Hotwire doesn't say which mods the player has. The answer is the same word whether a listed mod was turned off or was never installed.

Some mods can't be turned off without a restart, such as Sodium. For those the answer is `cannot`, and the player is told the server may not let them stay. What you do then is up to you: the example below kicks with a message.

## What the player sees

- When mods are turned off: "This server doesn't allow Freecam, so Hotwire turned it off while you play here. It comes back on when you leave."
- When they try to turn one on, or add it: "Freecam isn't allowed on this server, so it stays off while you play here."
- When they leave: "You left the server, so Freecam is back on."

## What a list can't do

A list can only keep mods off. It can't turn a mod on, add one, download anything, or name Hotwire itself.

## Good to know

- A listed mod runs for the first few seconds after joining, until its off is done. If that matters for your server, hold the player somewhere harmless until the answer arrives.
- This reaches players who have Hotwire. A player without it never registers the channel and gets no list.

## Example plugin (Paper, Spigot, Purpur)

The whole plugin is one class. Its source, `plugin.yml` and `config.yml` are in [examples/server-rules](examples/server-rules).

```java
public final class HotwireRules extends JavaPlugin implements Listener, PluginMessageListener {
    private static final String RULES = "hotwire:rules";
    private static final String ANSWER = "hotwire:rules_answer";

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getServer().getMessenger().registerOutgoingPluginChannel(this, RULES);
        getServer().getMessenger().registerIncomingPluginChannel(this, ANSWER, this);
        getServer().getPluginManager().registerEvents(this, this);
    }

    // A player's game says it listens on hotwire:rules: it has Hotwire, so it gets the list.
    @EventHandler
    public void onChannel(PlayerRegisterChannelEvent event) {
        if (event.getChannel().equals(RULES)) {
            String list = String.join("\n", getConfig().getStringList("mods"));
            event.getPlayer().sendPluginMessage(this, RULES, list.getBytes(StandardCharsets.UTF_8));
        }
    }

    // Hotwire's answer: "ok" or "cannot".
    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        String answer = new String(message, StandardCharsets.UTF_8);
        getLogger().info(player.getName() + " answered the mod list: " + answer);
        if (answer.equals("cannot") && getConfig().getBoolean("kick-if-cannot")) {
            player.kickPlayer(getConfig().getString("kick-message"));
        }
    }
}
```

`config.yml`:

```yaml
mods:
  - freecam
  - xaeroplus
  - litematica@0.26.1
kick-if-cannot: true
kick-message: "This server doesn't allow one of your mods. Remove it and join again."
```

On a Fabric server, send the same bytes as a custom payload on `hotwire:rules` once the player's game can receive it (`ServerPlayNetworking.canSend`).
