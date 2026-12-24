package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.RecordCounts;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.instrument.UnmodifiableClassException;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SequencedSet;
import java.util.concurrent.atomic.AtomicIntegerArray;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class RetransformReader {
    private static final Logger LOGGER = LoggerFactory.getLogger(RetransformReader.class);

    private static final Ends ENDS = new Ends();

    private RetransformReader() {
    }

    static boolean capture(Instrumentation instrumentation, Map<String, Class<?>> byName, Map<String, byte[]> current,
            Map<String, String> refused) throws RebuildException {
        Thread reader = Thread.currentThread();
        List<String> handed = new ArrayList<>();
        ReadEnd ending = new ReadEnd(ENDS.acquire(instrumentation));
        ClassFileTransformer capture = new ClassFileTransformer() {
            @Override
            public byte @Nullable [] transform(@Nullable ClassLoader loader, @Nullable String name,
                    @Nullable Class<?> redefining, @Nullable ProtectionDomain domain, byte[] bytes) {
                if (redefining == null || !Thread.currentThread().equals(reader)) {
                    return null;
                }
                if (redefining.equals(ending.end)) {
                    ending.reached = true;
                    return new byte[4];
                }
                byte[] repaired = redefining.isRecord() ? RecordCounts.repair(bytes) : null;
                if (name != null && byName.get(name) == redefining) {
                    current.put(name, repaired != null ? repaired : bytes.clone());
                    handed.add(name);
                }
                return repaired;
            }
        };
        instrumentation.addTransformer(capture, true);
        try {
            SequencedSet<String> left = new LinkedHashSet<>(byName.keySet());
            int batches = 0;
            for (Throwable refusal = findRefusal(instrumentation, left, byName, handed, ending); refusal != null;
                    refusal = findRefusal(instrumentation, left, byName, handed, ending)) {
                batches++;
                if (handed.isEmpty() && left.size() > 1) {
                    int before = left.size();
                    batches += findRefusedAlone(instrumentation, List.copyOf(left), byName, handed, current, refused,
                            ending);
                    left.removeIf(name -> current.containsKey(name) || refused.containsKey(name));
                    handed.clear();
                    if (left.size() < before) {
                        continue;
                    }
                }
                String last = handed.isEmpty() ? left.getFirst() : handed.getLast();
                handed.forEach(left::remove);
                left.remove(last);
                Throwable alone = handed.isEmpty() ? refusal
                        : findRefusal(instrumentation, List.of(last), byName, handed, ending);
                if (alone != null) {
                    RebuildEvidence.dumpReadBack(last, current.remove(last));
                    refused.put(last, alone + "; modifiable: " + instrumentation.isModifiableClass(byName.get(last)));
                }
            }
            if (batches > 0) {
                LOGGER.info("[Hotwire] the JVM read {} classes back in {} batches, refusing {}", byName.size(),
                        batches + 1, refused.size());
            }
        } catch (UnmodifiableClassException | UnsupportedOperationException e) {
            throw new RebuildException("could not read the loaded bytes of " + byName.keySet() + ": " + e, e);
        } finally {
            instrumentation.removeTransformer(capture);
            ENDS.release(ending.end);
        }
        return ending.stopped;
    }

    private static int findRefusedAlone(Instrumentation instrumentation, List<String> names,
            Map<String, Class<?>> byName, List<String> handed, Map<String, byte[]> current,
            Map<String, String> refused, ReadEnd ending) throws UnmodifiableClassException {
        int asked = 0;
        int half = names.size() / 2;
        for (List<String> part : List.of(names.subList(0, half), names.subList(half, names.size()))) {
            asked++;
            Throwable refusal = findRefusal(instrumentation, part, byName, handed, ending);
            if (refusal == null) {
                continue;
            }
            if (part.size() == 1) {
                current.remove(part.getFirst());
                refused.put(part.getFirst(), refusal + "; modifiable: "
                        + instrumentation.isModifiableClass(byName.get(part.getFirst())));
            } else if (handed.isEmpty()) {
                asked += findRefusedAlone(instrumentation, part, byName, handed, current, refused, ending);
            } else {
                handed.forEach(current::remove);
            }
        }
        return asked;
    }

    private static @Nullable Throwable findRefusal(Instrumentation instrumentation, Collection<String> names,
            Map<String, Class<?>> byName, List<String> handed, ReadEnd ending) throws UnmodifiableClassException {
        handed.clear();
        if (names.isEmpty()) {
            return null;
        }
        ending.reached = false;
        try {
            Class<?>[] types = new Class<?>[names.size() + (ending.end == null ? 0 : 1)];
            int at = 0;
            for (String name : names) {
                types[at++] = Objects.requireNonNull(byName.get(name));
            }
            if (ending.end != null) {
                types[at] = ending.end;
            }
            instrumentation.retransformClasses(types);

            ending.stopped = true;
            return null;
        } catch (InternalError | LinkageError e) {
            return ending.reached && handed.size() == names.size() ? null : e;
        }
    }

    private static final class ReadEnd {
        private final @Nullable Class<?> end;

        private boolean reached;
        private boolean stopped;

        private ReadEnd(@Nullable Class<?> end) {
            this.end = end;
        }
    }

    static final class Ends {
        private final List<Class<?>> classes = List.of(End0.class, End1.class, End2.class);
        private final AtomicIntegerArray busy = new AtomicIntegerArray(this.classes.size());

        @Nullable Class<?> acquire(Instrumentation instrumentation) {
            for (int at = 0; at < this.classes.size(); at++) {
                if (this.busy.compareAndSet(at, 0, 1)) {
                    Class<?> end = this.classes.get(at);
                    if (instrumentation.isModifiableClass(end)) {
                        return end;
                    }
                    this.busy.set(at, 0);
                    return null;
                }
            }
            return null;
        }

        void release(@Nullable Class<?> end) {
            int at = end == null ? -1 : this.classes.indexOf(end);
            if (at >= 0) {
                this.busy.set(at, 0);
            }
        }
    }

    private static final class End0 {
    }

    private static final class End1 {
    }

    private static final class End2 {
    }
}
