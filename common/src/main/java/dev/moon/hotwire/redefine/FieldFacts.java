package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassHeader;
import dev.moon.hotwire.classfile.FieldTable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

public final class FieldFacts {
    private static final ClassFacts.Codec<List<ClassHeader.Member>> CODEC = new ClassFacts.Codec<>() {
        @Override
        public void write(DataOutputStream out, List<ClassHeader.Member> fields, ClassFacts.Names names)
                throws IOException {
            out.writeShort(fields.size());
            for (ClassHeader.Member field : fields) {
                names.write(out, field.name());
                names.write(out, field.desc());
                out.writeShort(field.access());
                out.writeBoolean(field.plainOnly());
            }
        }

        @Override
        public List<ClassHeader.Member> read(DataInputStream in, ClassFacts.Names names) throws IOException {
            int count = in.readUnsignedShort();
            List<ClassHeader.Member> fields = new ArrayList<>(count);
            for (int field = 0; field < count; field++) {
                String name = names.read(in);
                String desc = names.read(in);
                int access = in.readUnsignedShort();
                fields.add(new ClassHeader.Member(name, desc, access, in.readBoolean()));
            }
            return List.copyOf(fields);
        }
    };

    private final ClassFacts facts;
    private final ClassFacts.Kind<List<ClassHeader.Member>> fields;
    private final ClassFacts.Kind<Set<String>> instanceTypes;
    private final Function<Class<?>, byte @Nullable []> running;

    public FieldFacts(ClassFacts facts, Function<Class<?>, byte @Nullable []> running) {
        this.facts = facts;
        this.running = running;
        this.fields = facts.kind("fields 1", "the field lists", ClassFacts.Source.DEFINED,
                name -> name.startsWith("dev/moon/hotwire/classfile/FieldTable")
                        || name.startsWith("dev/moon/hotwire/classfile/PlainTypes")
                        || name.startsWith("dev/moon/hotwire/classfile/ClassHeader")
                        || name.startsWith("dev/moon/hotwire/redefine/FieldFacts"), CODEC);
        this.instanceTypes = facts.kind("instance types 1", "the instance field types", ClassFacts.Source.DEFINED,
                name -> name.startsWith("dev/moon/hotwire/classfile/FieldTable")
                        || name.startsWith("dev/moon/hotwire/classfile/ClassHeader")
                        || name.startsWith("dev/moon/hotwire/redefine/FieldFacts"), ClassFacts.NAME_SET);
    }

    public @Nullable List<ClassHeader.Member> find(Class<?> type) {
        return this.fields.find(type, (one, size, crc) -> {
            byte[] bytes = this.running.apply(one);

            if (bytes == null) {
                return null;
            }
            List<ClassHeader.Member> fields = FieldTable.findFields(bytes);
            return new ClassFacts.Worked<>(fields, ClassFacts.isOf(bytes, size, crc) && !namesSession(fields));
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
            byte[] bytes = this.running.apply(one);
            return bytes == null ? null : new ClassFacts.Worked<>(Set.copyOf(FieldTable.findInstanceTypes(bytes)),
                    ClassFacts.isOf(bytes, size, crc));
        });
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
