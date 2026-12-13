package dev.moon.hotwire.redefine;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

final class SiteNotes {
    private static final int VERSION = 1;

    private SiteNotes() {
    }

    static byte[] capture(String internalName) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(256);
        try (DataOutputStream data = new DataOutputStream(out)) {
            data.writeInt(VERSION);
            ClassState state = ClassState.find(internalName);
            data.writeBoolean(state != null);
            if (state != null) {
                writeSet(data, state.guarded);
                writeSet(data, state.present);
                writeSet(data, state.putIn);
                writeSet(data, state.behaving);
                writeSet(data, state.unsited);
                writeSet(data, state.sited);
                writeSet(data, state.examined);
                writeSet(data, state.getDirectMods());
                Map<String, String> why = state.getUnflippableWhy();
                Set<String> unflippable = new TreeSet<>(state.getUnflippable());
                data.writeInt(unflippable.size());
                for (String mixin : unflippable) {
                    data.writeUTF(mixin);
                    String reason = why.get(mixin);
                    data.writeBoolean(reason != null);
                    if (reason != null) {
                        data.writeUTF(reason);
                    }
                }
                writeSet(data, state.getSavesRun());
                Map<String, String> lost = new TreeMap<>(state.getSavesLost());
                data.writeInt(lost.size());
                for (Map.Entry<String, String> entry : lost.entrySet()) {
                    data.writeUTF(entry.getKey());
                    data.writeUTF(entry.getValue());
                }
                data.writeBoolean(state.rebuilt);
            }
            List<OwnMethods.OwnMethod> reached = OwnMethods.findNoted(internalName);
            data.writeInt(reached.size());
            for (OwnMethods.OwnMethod method : reached) {
                data.writeUTF(method.mixin());
                data.writeUTF(method.method());
                writeSet(data, method.declarers());
            }
            List<SetupHandlerStatics.Read> reads = SetupHandlerStatics.findNoted(internalName);
            data.writeInt(reads.size());
            for (SetupHandlerStatics.Read read : reads) {
                data.writeUTF(read.owner());
                data.writeUTF(read.field());
                data.writeUTF(read.mod());
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return out.toByteArray();
    }

    static boolean restore(String internalName, byte[] packed) {
        Notes read;
        try {
            read = read(internalName, packed);
        } catch (IOException | RuntimeException e) {
            return false;
        }
        if (read.state() != null) {
            ClassNotes noted = read.state();
            ClassState state = ClassState.of(internalName);
            state.guarded = noted.guarded();
            state.present = noted.present();
            state.putIn = noted.putIn();
            state.behaving = noted.behaving();
            state.unsited = noted.unsited();
            state.sited = noted.sited();
            state.examined = noted.examined();
            noted.directMods().forEach(state::addDirectMod);
            noted.unflippable().forEach((mixin, why) -> {
                HandlerGuards.UNFLIPPABLE.add(mixin);
                state.addUnflippable(mixin, why.isEmpty() ? null : why);
            });
            noted.savesRun().forEach(state::addSaveRun);
            noted.savesLost().forEach(state::addSaveLost);
            state.rebuilt = noted.rebuilt();
        }
        OwnMethods.restore(internalName, read.reached());
        SetupHandlerStatics.restore(read.setupReads());
        return true;
    }

    static String findDifference(String internalName, byte[] stored, byte[] now) {
        try {
            Notes was = read(internalName, stored);
            Notes is = read(internalName, now);
            List<String> differing = new ArrayList<>();
            if (!Objects.equals(was.state(), is.state())) {
                differing.add("record " + was.state() + " now " + is.state());
            }
            if (!was.reached().equals(is.reached())) {
                differing.add("methods reached " + was.reached() + " now " + is.reached());
            }
            if (!was.setupReads().equals(is.setupReads())) {
                differing.add("setup reads " + was.setupReads() + " now " + is.setupReads());
            }
            return String.join("; ", differing);
        } catch (IOException | RuntimeException e) {
            return "unreadable: " + e;
        }
    }

    private record ClassNotes(@Nullable Set<String> guarded, @Nullable Set<String> present, @Nullable Set<String> putIn,
            @Nullable Set<String> behaving, @Nullable Set<String> unsited, @Nullable Set<String> sited,
            @Nullable Set<String> examined, Set<String> directMods, Map<String, String> unflippable,
            Set<String> savesRun, Map<String, String> savesLost, boolean rebuilt) {
    }

    private record Notes(@Nullable ClassNotes state, List<OwnMethods.OwnMethod> reached,
            List<SetupHandlerStatics.Read> setupReads) {
    }

    private static Notes read(String internalName, byte[] packed) throws IOException {
        try (DataInputStream data = new DataInputStream(new ByteArrayInputStream(packed))) {
            if (data.readInt() != VERSION) {
                throw new IOException("notes of another version");
            }
            ClassNotes noted = null;
            if (data.readBoolean()) {
                Set<String> guarded = readSet(data);
                Set<String> present = readSet(data);
                Set<String> putIn = readSet(data);
                Set<String> behaving = readSet(data);
                Set<String> unsited = readSet(data);
                Set<String> sited = readSet(data);
                Set<String> examined = readSet(data);
                Set<String> directMods = findOrEmpty(readSet(data));
                Map<String, String> unflippable = new TreeMap<>();
                for (int count = data.readInt(), at = 0; at < count; at++) {
                    String mixin = readName(data);
                    unflippable.put(mixin, data.readBoolean() ? readName(data) : "");
                }
                Set<String> savesRun = findOrEmpty(readSet(data));
                Map<String, String> savesLost = new TreeMap<>();
                for (int count = data.readInt(), at = 0; at < count; at++) {
                    savesLost.put(readName(data), readName(data));
                }
                noted = new ClassNotes(guarded, present, putIn, behaving, unsited, sited, examined, directMods,
                        unflippable, savesRun, savesLost, data.readBoolean());
            }
            List<OwnMethods.OwnMethod> reached = new ArrayList<>();
            for (int count = data.readInt(), at = 0; at < count; at++) {
                String mixin = readName(data);
                String method = readName(data);
                reached.add(new OwnMethods.OwnMethod(mixin, method, findOrEmpty(readSet(data))));
            }
            List<SetupHandlerStatics.Read> setupReads = new ArrayList<>();
            for (int count = data.readInt(), at = 0; at < count; at++) {
                setupReads.add(new SetupHandlerStatics.Read(internalName, readName(data), readName(data),
                        readName(data)));
            }
            if (data.available() != 0) {
                throw new IOException("notes longer than they read");
            }
            return new Notes(noted, List.copyOf(reached), List.copyOf(setupReads));
        }
    }

    private static void writeSet(DataOutputStream data, @Nullable Set<String> set) throws IOException {
        data.writeBoolean(set != null);
        if (set == null) {
            return;
        }
        Set<String> ordered = new TreeSet<>(set);
        data.writeInt(ordered.size());
        for (String one : ordered) {
            data.writeUTF(one);
        }
    }

    private static @Nullable Set<String> readSet(DataInputStream data) throws IOException {
        if (!data.readBoolean()) {
            return null;
        }
        int count = data.readInt();
        Set<String> set = new HashSet<>(Math.max(4, count * 2));
        for (int at = 0; at < count; at++) {
            set.add(readName(data));
        }
        return Set.copyOf(set);
    }

    private static String readName(DataInputStream data) throws IOException {
        return data.readUTF().intern();
    }

    private static Set<String> findOrEmpty(@Nullable Set<String> set) {
        return set == null ? Set.of() : set;
    }
}
