package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassHeader;
import dev.moon.hotwire.classfile.FieldTable;
import dev.moon.hotwire.classfile.PoolStarts;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;

public final class FieldFacts {
    private static final ClassFacts.Codec<Read> CODEC = new ClassFacts.Codec<>() {
        @Override
        public void write(DataOutputStream out, Read read, ClassFacts.Names names) throws IOException {
            List<ClassHeader.Member> fields = read.fields();
            out.writeByte(read.named());
            out.writeShort(fields.size());
            for (ClassHeader.Member field : fields) {
                names.write(out, field.name());
                names.write(out, field.desc());
                out.writeShort(field.access());
                out.writeBoolean(field.plainOnly());
            }
            ClassFacts.NAME_SET.write(out, read.captures(), names);
        }

        @Override
        public Read read(DataInputStream in, ClassFacts.Names names) throws IOException {
            int named = in.readByte();
            int count = in.readUnsignedShort();
            List<ClassHeader.Member> fields = new ArrayList<>(count);
            for (int field = 0; field < count; field++) {
                String name = names.read(in);
                String desc = names.read(in);
                int access = in.readUnsignedShort();
                fields.add(new ClassHeader.Member(name, desc, access, in.readBoolean()));
            }
            return new Read(List.copyOf(fields), named, ClassFacts.NAME_SET.read(in, names));
        }
    };

    private record Read(List<ClassHeader.Member> fields, int named, Set<String> captures) {
    }

    private final ClassFacts facts;
    private final ClassFacts.Kind<Read> fields;
    private final ClassFacts.Kind<Set<String>> instanceTypes;
    private final Function<Class<?>, byte @Nullable []> running;

    public FieldFacts(ClassFacts facts, Function<Class<?>, byte @Nullable []> running) {
        this.facts = facts;
        this.running = running;
        this.fields = facts.kind("fields 3", "the field lists", ClassFacts.Source.DEFINED,
                name -> name.startsWith("dev/moon/hotwire/classfile/FieldTable")
                        || name.startsWith("dev/moon/hotwire/classfile/PoolStarts")
                        || name.startsWith("dev/moon/hotwire/classfile/PlainTypes")
                        || name.startsWith("dev/moon/hotwire/classfile/ClassHeader")
                        || name.startsWith("dev/moon/hotwire/redefine/ClassBytes")
                        || name.startsWith("dev/moon/hotwire/redefine/FieldFacts"), CODEC);
        this.instanceTypes = facts.kind("instance types 1", "the instance field types", ClassFacts.Source.DEFINED,
                name -> name.startsWith("dev/moon/hotwire/classfile/FieldTable")
                        || name.startsWith("dev/moon/hotwire/classfile/PoolStarts")
                        || name.startsWith("dev/moon/hotwire/classfile/ClassHeader")
                        || name.startsWith("dev/moon/hotwire/redefine/FieldFacts"), ClassFacts.NAME_SET);
    }

    public @Nullable List<ClassHeader.Member> find(Class<?> type) {
        Read read = this.read(type);
        return read == null ? null : read.fields();
    }

    public int findNamed(Class<?> type) {
        Read read = this.read(type);
        return read == null ? -1 : read.named();
    }

    private @Nullable Read read(Class<?> type) {
        return this.fields.find(type, (one, size, crc) -> {
            byte[] unarmed = this.facts.findUnarmed(one);
            byte[] bytes = unarmed != null ? unarmed : this.running.apply(one);

            if (bytes == null) {
                return null;
            }
            List<ClassHeader.Member> fields = FieldTable.findFields(bytes);
            return new ClassFacts.Worked<>(new Read(fields, ClassBytes.findNamed(bytes), readCaptures(bytes)),
                    (unarmed != null || ClassFacts.isOf(bytes, size, crc)) && !namesSession(fields));
        });
    }

    static boolean namesSession(List<ClassHeader.Member> fields) {
        for (ClassHeader.Member field : fields) {
            String name = field.name();
            if (name.length() > DefinedClasses.TOKEN_LENGTH + 2 && name.startsWith("fd")
                    && name.charAt(DefinedClasses.TOKEN_LENGTH + 2) == '$' && isHex(name, 2)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isHex(String name, int from) {
        for (int at = from; at < from + DefinedClasses.TOKEN_LENGTH; at++) {
            char one = name.charAt(at);
            if (!((one >= '0' && one <= '9') || (one >= 'a' && one <= 'f'))) {
                return false;
            }
        }
        return true;
    }

    public @Nullable Set<String> findInstanceTypes(Class<?> type) {
        return this.instanceTypes.find(type, (one, size, crc) -> {
            byte[] unarmed = this.facts.findUnarmed(one);
            byte[] bytes = unarmed != null ? unarmed : this.running.apply(one);
            return bytes == null ? null : new ClassFacts.Worked<>(Set.copyOf(FieldTable.findInstanceTypes(bytes)),
                    unarmed != null || ClassFacts.isOf(bytes, size, crc));
        });
    }

    public @Nullable Set<String> findCaptures(Class<?> type) {
        if (this.facts.isRebuilt(type)) {
            byte[] bytes = this.running.apply(type);
            return bytes == null ? null : readCaptures(bytes);
        }
        Read read = this.read(type);
        return read == null ? null : read.captures();
    }

    private static final int LONG = 5;
    private static final int DOUBLE = 6;
    private static final int INVOKE_DYNAMIC = 18;

    static Set<String> readCaptures(byte[] bytes) {
        Set<String> found = Set.of();
        int size = PoolStarts.readShort(bytes, 8);
        int[] starts = PoolStarts.take(bytes);
        for (int index = 1; index < size; index++) {
            int start = starts[index];
            if (bytes[start] == LONG || bytes[start] == DOUBLE) {
                index++;
            } else if (bytes[start] == INVOKE_DYNAMIC) {
                int named = starts[PoolStarts.readShort(bytes, start + 3)];
                String desc = PoolStarts.readText(bytes, starts[PoolStarts.readShort(bytes, named + 3)]);
                Type made = Type.getReturnType(desc);
                if (!isObject(made)) {
                    continue;
                }
                for (Type held : Type.getArgumentTypes(desc)) {
                    if (isObject(held)) {
                        found = found.isEmpty() ? new HashSet<>() : found;
                        found.add(made.getInternalName() + ">" + held.getInternalName());
                    }
                }
            }
        }
        PoolStarts.giveBack(starts);
        return Set.copyOf(found);
    }

    private static boolean isObject(Type type) {
        return type.getSort() == Type.OBJECT && !type.getInternalName().equals("java/lang/String");
    }

    public byte @Nullable [] findRunning(Class<?> type) {
        return this.running.apply(type);
    }

    public ClassFacts getFacts() {
        return this.facts;
    }

    public void endLook() {
        this.facts.endLook();
    }
}
