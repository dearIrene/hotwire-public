package example;

import java.nio.charset.StandardCharsets;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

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

    @EventHandler
    public void onChannel(PlayerRegisterChannelEvent event) {
        if (event.getChannel().equals(RULES)) {
            String list = String.join("\n", getConfig().getStringList("mods"));
            event.getPlayer().sendPluginMessage(this, RULES, list.getBytes(StandardCharsets.UTF_8));
        }
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        String answer = new String(message, StandardCharsets.UTF_8);
        getLogger().info(player.getName() + " answered the mod list: " + answer);
        if (answer.equals("cannot") && getConfig().getBoolean("kick-if-cannot")) {
            player.kickPlayer(getConfig().getString("kick-message"));
        }
    }
}
