package dev.moon.hotwire.classfile;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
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
        ClassReader reader = new ClassReader(bytes);
        int at = reader.header + 6;
        at += 2 + 2 * reader.readUnsignedShort(at);
        int count = reader.readUnsignedShort(at);
        at += 2;
        char[] text = null;
        for (int field = 0; field < count; field++) {
            int start = at;
            int access = reader.readUnsignedShort(at);

            boolean read = wanted.test(access, (char) reader.readByte(reader.getItem(reader.readUnsignedShort(at + 4))
                    + 2));
            if (read && text == null) {
                text = new char[reader.getMaxStringLength()];
            }
            int attributes = reader.readUnsignedShort(at + 6);
            at += 8;
            String signature = null;
            for (int attribute = 0; attribute < attributes; attribute++) {
                if (read && "Signature".equals(reader.readUTF8(at, text))) {
                    signature = reader.readUTF8(at + 6, text);
                }
                at += 6 + reader.readInt(at + 2);
            }
            if (read) {
                visitor.visit(access, reader.readUTF8(start + 2, text), reader.readUTF8(start + 4, text), signature);
            }
        }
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
