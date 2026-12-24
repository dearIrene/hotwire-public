package dev.moon.hotwire.classfile;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import org.jspecify.annotations.Nullable;

public final class RecordCounts {
    public static final ClassFileTransformer TRANSFORMER = new ClassFileTransformer() {
        @Override
        public byte @Nullable [] transform(@Nullable ClassLoader loader, @Nullable String name,
                @Nullable Class<?> redefining, @Nullable ProtectionDomain domain, byte[] bytes) {
            return redefining != null && redefining.isRecord() ? repair(bytes) : null;
        }
    };

    private RecordCounts() {
    }

    public static byte @Nullable [] repair(byte[] bytes) {
        int[] starts = PoolStarts.take(bytes);
        try {
            int at = ClassSlices.read(bytes).getMethodsEnd();
            int attributes = PoolStarts.readShort(bytes, at);
            at += 2;
            for (int attribute = 0; attribute < attributes; attribute++) {
                int end = at + 6 + readInt(bytes, at + 2);
                if (PoolStarts.isText(bytes, starts[PoolStarts.readShort(bytes, at)], "Record")) {
                    return repair(bytes, starts, at + 6, end);
                }
                at = end;
            }
            return null;
        } finally {
            PoolStarts.giveBack(starts);
        }
    }

    private static byte @Nullable [] repair(byte[] bytes, int[] starts, int from, int end) {
        byte[] right = bytes.clone();
        boolean changed = false;
        int at = from + 2;
        for (int component = PoolStarts.readShort(bytes, from); component > 0; component--) {
            int countAt = at + 4;
            at += 6;
            int count = 0;
            while (at + 6 <= end && isKept(bytes, starts, PoolStarts.readShort(bytes, at))) {
                at += 6 + readInt(bytes, at + 2);
                count++;
            }
            changed |= count != PoolStarts.readShort(bytes, countAt);
            right[countAt] = (byte) (count >> 8);
            right[countAt + 1] = (byte) count;
        }
        return changed && at == end ? right : null;
    }

    private static boolean isKept(byte[] bytes, int[] starts, int name) {
        return PoolStarts.isText(bytes, starts[name], "Signature")
                || PoolStarts.isText(bytes, starts[name], "RuntimeVisibleAnnotations")
                || PoolStarts.isText(bytes, starts[name], "RuntimeVisibleTypeAnnotations");
    }

    private static int readInt(byte[] bytes, int at) {
        return PoolStarts.readShort(bytes, at) << 16 | PoolStarts.readShort(bytes, at + 2);
    }
}
