package dev.moon.hotwire.classfile;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;

public final class FieldTable {
    private FieldTable() {
    }

    public interface Wanted {
        boolean test(int access, char kind);
    }

    public interface Visitor {
        void visit(int access, String name, String desc, @Nullable String signature);
    }

    public static void read(byte[] bytes, Wanted wanted, Visitor visitor) {
        int[] starts = PoolStarts.take(bytes);
        int at = starts[0] + 6;
        at += 2 + 2 * PoolStarts.readShort(bytes, at);
        int count = PoolStarts.readShort(bytes, at);
        at += 2;
        for (int field = 0; field < count; field++) {
            int access = PoolStarts.readShort(bytes, at);
            int name = starts[PoolStarts.readShort(bytes, at + 2)];
            int desc = starts[PoolStarts.readShort(bytes, at + 4)];

            boolean read = wanted.test(access, (char) bytes[desc + 3]);
            int attributes = PoolStarts.readShort(bytes, at + 6);
            at += 8;
            String signature = null;
            for (int attribute = 0; attribute < attributes; attribute++) {
                if (read && PoolStarts.isText(bytes, starts[PoolStarts.readShort(bytes, at)], "Signature")) {
                    signature = PoolStarts.readText(bytes, starts[PoolStarts.readShort(bytes, at + 6)]);
                }
                at += 6 + (PoolStarts.readShort(bytes, at + 2) << Short.SIZE | PoolStarts.readShort(bytes, at + 4));
            }
            if (read) {
                visitor.visit(access, PoolStarts.readText(bytes, name), PoolStarts.readText(bytes, desc), signature);
            }
        }
        PoolStarts.giveBack(starts);
    }

    public static List<ClassHeader.Member> findFields(byte[] bytes) {
        List<ClassHeader.Member> found = new ArrayList<>();
        read(bytes, (access, kind) -> true, (access, name, desc, signature) -> found.add(new ClassHeader.Member(name,
                desc, access, PlainTypes.holdsPlainOnly(desc, signature))));
        return List.copyOf(found);
    }

    public static List<ClassHeader.Member> findStaticReferences(List<ClassHeader.Member> fields) {
        List<ClassHeader.Member> found = new ArrayList<>();
        for (ClassHeader.Member field : fields) {
            char kind = field.desc().charAt(0);
            if ((field.access() & Opcodes.ACC_STATIC) != 0 && (kind == 'L' || kind == '[')) {
                found.add(field);
            }
        }
        return found;
    }

    public static List<String> findInstanceTypes(byte[] bytes) {
        List<String> found = new ArrayList<>();
        read(bytes, (access, kind) -> (access & Opcodes.ACC_STATIC) == 0 && (kind == 'L' || kind == '['),
                (access, name, desc, signature) -> found.add(signature != null ? signature : desc));
        return List.copyOf(found);
    }
}
