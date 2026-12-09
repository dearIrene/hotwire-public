package dev.moon.hotwire.fabric;

import dev.moon.hotwire.api.Reason;
import dev.moon.hotwire.api.SwitchResult;
import dev.moon.hotwire.engine.HotwireEngine;
import dev.moon.hotwire.engine.ModPolicy;
import dev.moon.hotwire.fabric.version.Spellings;
import dev.moon.hotwire.switching.ServerRules;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.list.ModStatus;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModMetadata;
import net.minecraft.client.Minecraft;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ServerRulesChannel {
    @SuppressWarnings("ArrayRecordComponent")
    private record Rules(byte[] text) implements CustomPacketPayload {
        private static final Type<Rules> TYPE = new Type<>(Identifier.fromNamespaceAndPath("hotwire", "rules"));

        @Override
        public Type<Rules> type() {
            return TYPE;
        }
    }

    private record Answer(String word) implements CustomPacketPayload {
        private static final Type<Answer> TYPE = new Type<>(Identifier.fromNamespaceAndPath("hotwire",
                "rules_answer"));

        @Override
        public Type<Answer> type() {
            return TYPE;
        }
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(ServerRulesChannel.class);
    private static final String OK = "ok";
    private static final String CANNOT = "cannot";

    private final BiConsumer<String, Boolean> told;

    private final Path kept;
    private final Supplier<@Nullable HotwireEngine> engine;

    private boolean taken;
    private List<String> turnedOff = List.of();

    public ServerRulesChannel(BiConsumer<String, Boolean> told, Path kept,
            Supplier<@Nullable HotwireEngine> engine) {
        this.told = told;
        this.kept = kept;
        this.engine = engine;
    }

    public void register() {
        Spellings.findToGameRegistry().register(Rules.TYPE, StreamCodec.of((to, rules) -> to.writeBytes(rules.text()),
                ServerRulesChannel::read));
        Spellings.findToServerRegistry().register(Answer.TYPE, StreamCodec.of(
                (to, answer) -> to.writeBytes(answer.word().getBytes(StandardCharsets.UTF_8)),
                from -> new Answer(new String(read(from).text(), StandardCharsets.UTF_8))));
        ClientPlayNetworking.registerGlobalReceiver(Rules.TYPE, (rules, context) ->
                Minecraft.getInstance().execute(() -> this.take(rules.text())));
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> this.taken = false);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(this::leave));
    }

    private static Rules read(FriendlyByteBuf from) {
        try {
            byte[] text = new byte[Math.min(from.readableBytes(), ServerRules.MOST_BYTES + 1)];
            from.readBytes(text);
            return new Rules(text);
        } finally {
            from.skipBytes(from.readableBytes());
        }
    }

    private void take(byte[] text) {
        Minecraft game = Minecraft.getInstance();
        if (this.taken || game.getSingleplayerServer() != null || game.getConnection() == null) {
            return;
        }
        this.taken = true;
        List<ServerRules.Rule> rules = ServerRules.read(text);
        if (rules == null || rules.isEmpty()) {
            LOGGER.info("[Hotwire] the server's list of mods was not one Hotwire reads, and is left aside");
            return;
        }
        HotwireEngine engine = this.engine.get();
        if (engine == null) {
            this.answer(CANNOT);
            return;
        }
        List<ModStatus> mods = engine.getMods();
        Set<String> held = new HashSet<>();
        List<String> going = new ArrayList<>();
        List<String> staying = new ArrayList<>();
        for (ModStatus mod : mods) {
            if (rules.stream().anyMatch(rule -> rule.matches(mod.id(), mod.version()))) {
                held.add(mod.id());
                if (mod.on() && ModPolicy.isSwitchable(mod.id()) && !ModPolicy.isStaying(mod.id())) {
                    going.add(mod.id());
                } else if (mod.on()) {
                    staying.add(mod.name());
                }
            }
        }

        Set<String> rows = new HashSet<>();
        mods.forEach(mod -> rows.add(mod.id()));
        for (ModContainer loaded : FabricLoader.getInstance().getAllMods()) {
            ModMetadata data = loaded.getMetadata();
            if (!rows.contains(data.getId()) && rules.stream().anyMatch(rule -> rule.matches(data.getId(),
                    data.getVersion().getFriendlyString()))) {
                staying.add(data.getName());
            }
        }
        ServerRules.set(rules, held);
        LOGGER.info("[Hotwire] the server does not allow {} mods; {} of them are installed, {} can go off now and {}"
                + " cannot", rules.size(), held.size(), going.size(), staying.size());
        this.turnOff(engine, going, 0, new ArrayList<>(), staying);
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    private void turnOff(HotwireEngine engine, List<String> going, int alone, List<String> went, List<String> staying) {
        List<String> now = alone == 0 ? going : going.subList(alone - 1, alone);
        if (now.isEmpty() || (alone > 0 && went.containsAll(now))) {
            if (alone == 0 || alone >= going.size()) {
                going.stream().filter(id -> !went.contains(id)).forEach(id -> staying.add(engine.nameOfMod(id)));
                this.end(engine, went, staying);
            } else {
                this.turnOff(engine, going, alone + 1, went, staying);
            }
            return;
        }
        engine.switchForServer(true, List.copyOf(now)).whenComplete((result, thrown) ->
                Minecraft.getInstance().execute(() -> {
                    boolean clean = thrown == null && isClean(result);
                    if (clean) {
                        went.addAll(result.appliedNow());
                    }
                    if ((alone == 0 && (clean || going.size() == 1)) || alone >= going.size()) {
                        going.stream().filter(id -> !went.contains(id))
                                .forEach(id -> staying.add(engine.nameOfMod(id)));
                        this.end(engine, went, staying);
                    } else {
                        this.turnOff(engine, going, alone + 1, went, staying);
                    }
                }));
    }

    private static boolean isClean(SwitchResult result) {
        return result != null && result.reason() == Reason.NONE;
    }

    private void end(HotwireEngine engine, List<String> went, List<String> staying) {
        if (!went.isEmpty()) {
            Set<String> all = new LinkedHashSet<>(this.turnedOff);
            all.addAll(went);
            this.turnedOff = List.copyOf(all);
            try {
                Files.createDirectories(this.kept.getParent());
                Files.writeString(this.kept, String.join("\n", this.turnedOff),
                        StandardCharsets.UTF_8);
            } catch (IOException | RuntimeException e) {
            }
            this.told.accept(Lang.get("hotwire.server.off", went.stream().map(engine::nameOfMod)
                    .collect(Collectors.joining(", "))), false);
        }
        if (!staying.isEmpty()) {
            this.told.accept(Lang.get("hotwire.server.cannot", String.join(", ", staying)), true);
        }
        this.answer(staying.isEmpty() ? OK : CANNOT);
    }

    private void answer(String word) {
        if (Minecraft.getInstance().getConnection() != null) {
            ClientPlayNetworking.send(new Answer(word));
        }
        LOGGER.info("[Hotwire] answered the server's list of mods: {}", word);
    }

    private void leave() {
        this.taken = false;
        ServerRules.clear();
        List<String> back = this.turnedOff;
        this.turnedOff = List.of();
        if (!back.isEmpty() && Minecraft.getInstance().isRunning()) {
            this.bringBack(back);
        }
    }

    public void bringBackKept() {
        try {
            if (Files.exists(this.kept)) {
                List<String> back = Files.readAllLines(this.kept, StandardCharsets.UTF_8).stream()
                        .map(String::strip).filter(line -> !line.isEmpty()).toList();
                Files.delete(this.kept);
                if (!back.isEmpty()) {
                    this.bringBack(back);
                }
            }
        } catch (IOException | RuntimeException e) {
        }
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    private void bringBack(List<String> back) {
        HotwireEngine engine = this.engine.get();
        if (engine == null) {
            return;
        }
        List<String> off = engine.getMods().stream().filter(mod -> !mod.on() && back.contains(mod.id()))
                .map(ModStatus::id).toList();
        if (off.isEmpty()) {
            this.forget();
            return;
        }
        engine.switchForServer(false, off).whenComplete((result, thrown) -> Minecraft.getInstance().execute(() -> {
            this.forget();
            if (thrown == null && result != null && !result.appliedNow().isEmpty()) {
                this.told.accept(Lang.get("hotwire.server.back", result.appliedNow().stream()
                        .map(engine::nameOfMod).collect(Collectors.joining(", "))), false);
            }
        }));
    }

    private void forget() {
        try {
            Files.deleteIfExists(this.kept);
        } catch (IOException | RuntimeException e) {
        }
    }
}
