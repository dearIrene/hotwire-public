package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassNodes;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.MethodRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

public final class LambdaNames {
    private static final Pattern NUMBER = Pattern.compile("\\$(\\d+)");

    private static final String ADDED = "$added$";

    private static final double ALIKE = 0.5;
    private static final AtomicInteger COUNT = new AtomicInteger();

    private record Lambda(String name, String desc, String body, Set<String> uses) {
        String signature() {
            return this.name + this.desc;
        }
    }

    private LambdaNames() {
    }

    public static Map<String, byte[]> keepAll(Map<String, byte[]> incoming, Function<String, byte @Nullable []> running) {
        Map<String, byte[]> kept = new LinkedHashMap<>();
        incoming.forEach((name, bytes) -> {
            byte[] was = running.apply(name);
            kept.put(name, was == null ? bytes : keep(was, bytes));
        });
        return kept;
    }

    static byte[] keep(byte[] running, byte[] incoming) {
        Map<String, List<Lambda>> was = readLambdas(running);
        if (was.isEmpty()) {
            return incoming;
        }
        Set<String> had = new HashSet<>();
        was.values().forEach(group -> group.forEach(lambda -> had.add(lambda.signature())));
        Map<String, String> renames = new HashMap<>();
        readLambdas(incoming).forEach((key, now) -> {
            List<Lambda> before = was.getOrDefault(key, List.of());
            int[] pairs = pair(before, now);
            int paired = 0;
            for (int at : pairs) {
                paired += at < 0 ? 0 : 1;
            }
            for (int i = 0; i < pairs.length; i++) {
                Lambda lambda = now.get(i);
                if (pairs[i] >= 0) {
                    renames.put(lambda.signature(), before.get(pairs[i]).name());
                } else if (paired < before.size() || had.contains(lambda.signature())) {
                    renames.put(lambda.signature(), NUMBER.matcher(lambda.name()).replaceAll("") + ADDED
                            + COUNT.incrementAndGet());
                }
            }
        });
        renames.entrySet().removeIf(rename -> rename.getKey().startsWith(rename.getValue() + "("));
        if (renames.isEmpty()) {
            return incoming;
        }
        ClassReader reader = new ClassReader(incoming);
        String owner = reader.getClassName();
        ClassWriter writer = new ClassWriter(0);
        reader.accept(new ClassRemapper(writer, new Remapper() {
            @Override
            public String mapMethodName(String on, String name, String descriptor) {
                return on.equals(owner) ? renames.getOrDefault(name + descriptor, name) : name;
            }
        }), 0);
        return writer.toByteArray();
    }

    private static Map<String, List<Lambda>> readLambdas(byte[] bytes) {
        Map<String, List<Lambda>> groups = new LinkedHashMap<>();
        ClassNode node = ClassNodes.read(bytes, ClassReader.SKIP_DEBUG);
        for (MethodNode method : node.methods) {
            if ((method.access & Opcodes.ACC_SYNTHETIC) != 0 && isLambda(method.name)) {
                groups.computeIfAbsent(mask(method.name) + method.desc + (method.access & Opcodes.ACC_STATIC),
                        any -> new ArrayList<>()).add(new Lambda(method.name, method.desc, writeAlone(method),
                                findUses(method)));
            }
        }
        groups.values().forEach(group -> group.sort((one, other) -> compareNumbers(one.name(), other.name())));
        return groups;
    }

    private static boolean isLambda(String name) {
        return name.contains("lambda$") && NUMBER.matcher(name).find();
    }

    private static String mask(String name) {
        return isLambda(name) ? NUMBER.matcher(name.replace(ADDED, "$")).replaceAll("\\$#") : name;
    }

    private static int compareNumbers(String one, String other) {
        Matcher first = NUMBER.matcher(one);
        Matcher second = NUMBER.matcher(other);
        while (first.find() && second.find()) {
            int order = Long.compare(Long.parseLong(first.group(1)), Long.parseLong(second.group(1)));
            if (order != 0) {
                return order;
            }
        }
        return one.compareTo(other);
    }

    private static String writeAlone(MethodNode method) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, 0, "Alone", null, "java/lang/Object", null);
        method.accept(new MethodRemapper(writer.visitMethod(method.access, "alone", method.desc, null, null),
                new Remapper() {
                    @Override
                    public String mapMethodName(String on, String name, String descriptor) {
                        return mask(name);
                    }
                }));
        return new String(writer.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static Set<String> findUses(MethodNode method) {
        Set<String> uses = new HashSet<>();
        for (AbstractInsnNode insn : method.instructions) {
            switch (insn) {
                case MethodInsnNode call -> uses.add(call.owner + "." + mask(call.name) + call.desc);
                case FieldInsnNode field -> uses.add(field.owner + "." + field.name);
                case TypeInsnNode type -> uses.add(type.desc);
                case LdcInsnNode constant -> uses.add(String.valueOf(constant.cst));
                case InvokeDynamicInsnNode made -> {
                    uses.add(made.name + made.desc);
                    for (Object argument : made.bsmArgs) {
                        uses.add(argument instanceof Handle handle
                                ? handle.getOwner() + "." + mask(handle.getName()) + handle.getDesc()
                                : String.valueOf(argument));
                    }
                }
                default -> {
                }
            }
        }
        return uses;
    }

    private static int[] pair(List<Lambda> was, List<Lambda> now) {
        int[] pairs = new int[now.size()];
        Arrays.fill(pairs, -1);
        int from = 0;
        while (from < was.size() && from < now.size() && was.get(from).body().equals(now.get(from).body())) {
            pairs[from] = from;
            from++;
        }
        int rows = was.size() - from;
        int columns = now.size() - from;
        double[][] best = new double[rows + 1][columns + 1];
        double[][] alike = new double[rows][columns];
        for (int i = rows - 1; i >= 0; i--) {
            for (int j = columns - 1; j >= 0; j--) {
                alike[i][j] = compare(was.get(from + i), now.get(from + j));
                best[i][j] = Math.max(Math.max(best[i + 1][j], best[i][j + 1]), alike[i][j] < ALIKE ? 0
                        : alike[i][j] + best[i + 1][j + 1]);
            }
        }
        int i = 0;
        int j = 0;
        while (i < rows && j < columns) {
            if (alike[i][j] >= ALIKE && best[i][j] == alike[i][j] + best[i + 1][j + 1]) {
                pairs[from + j++] = from + i++;
            } else if (best[i][j] == best[i + 1][j]) {
                i++;
            } else {
                j++;
            }
        }
        pairEvenGaps(pairs, was.size());
        return pairs;
    }

    private static void pairEvenGaps(int[] pairs, int had) {
        int before = -1;
        for (int at = 0; at <= pairs.length; at++) {
            int next = at == pairs.length ? had : pairs[at];
            if (next < 0) {
                continue;
            }
            int left = at - before - 1;
            int first = before < 0 ? 0 : pairs[before] + 1;
            if (left > 0 && next - first == left) {
                for (int k = 0; k < left; k++) {
                    pairs[before + 1 + k] = first + k;
                }
            }
            before = at;
        }
    }

    private static double compare(Lambda one, Lambda other) {
        if (one.body().equals(other.body())) {
            return 1;
        }
        Set<String> shared = new HashSet<>(one.uses());
        shared.retainAll(other.uses());
        int all = one.uses().size() + other.uses().size() - shared.size();

        return all == 0 ? 0 : 0.9 * shared.size() / all;
    }
}
