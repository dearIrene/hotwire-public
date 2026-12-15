package dev.moon.hotwire.switching;

import dev.moon.hotwire.classfile.ClassHeader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;

final class ShippedClasses {
    record Shipped(long version, int size, List<String> above) {
    }

    private final Function<String, byte @Nullable []> read;
    private final LongSupplier version;
    private final Map<String, Shipped> known = new ConcurrentHashMap<>();

    ShippedClasses(Function<String, byte @Nullable []> read, LongSupplier version) {
        this.read = read;
        this.version = version;
    }

    Shipped find(String internalName) {
        long now = this.version.getAsLong();
        Shipped shipped = this.known.get(internalName);
        if (shipped != null && shipped.version() == now) {
            return shipped;
        }
        byte[] bytes = this.read.apply(internalName);
        if (bytes == null) {
            return new Shipped(now, 0, List.of());
        }
        shipped = new Shipped(now, bytes.length, findAbove(bytes));
        this.known.put(internalName, shipped);
        return shipped;
    }

    private static List<String> findAbove(byte[] bytes) {
        ClassHeader header = ClassHeader.of(bytes);
        List<String> above = new ArrayList<>();
        String superName = header.superName();
        if (superName != null) {
            above.add(superName.intern());
        }
        for (String face : header.interfaces()) {
            above.add(face.intern());
        }
        return List.copyOf(above);
    }
}
