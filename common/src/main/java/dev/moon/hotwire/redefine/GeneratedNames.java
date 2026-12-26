package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassNodes;
import dev.moon.hotwire.classfile.MixinUid;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;

final class GeneratedNames {
    private static final Pattern SESSION = Pattern.compile(
            "\\$(?<=_\\$(?:md|fd)\\$)[0-9a-f]{6}(?=\\$)|\\$(?<!_\\$(?:md|fd)\\$)" + MixinUid.PATTERN + "\\$"
            + "|^(?:md|fd)[0-9a-f]{6}(?=\\$)|\\$(?<=mixinextras\\$(?:bridge|wrapped)\\$)\\d+");

    private static final String AFTER_COUNT = "(?:\\$site\\$\\w+)?$";

    private static final Pattern COUNT = Pattern.compile("(?:^(?:md|fd)|_\\$(?:md|fd)\\$)[0-9a-f]{6}(?:\\$.*)?"
            + "(\\$[0-9a-f]+)" + AFTER_COUNT);
    private static final String BRIDGE = "mixinextras$bridge$";
    private static final Pattern NUMBER = Pattern.compile("\\$\\d+");
    private static final Pattern LAST_NUMBER = Pattern.compile("\\$([0-9a-f]{1,8})" + AFTER_COUNT);

    private static final Map<String, Boolean> GENERATED = new ConcurrentHashMap<>();
    private static final int MOST_NAMES = 100_000;
    private static final String MIXIN_MERGED = "Lorg/spongepowered/asm/mixin/transformer/meta/MixinMerged;";

    private static final String MERGED_ASIDE = "Ldev/moon/hotwire/redefine/MergedOnceFrom;";

    private GeneratedNames() {
    }

    static byte[] matchRunning(byte[] running, byte[] mixed) {
        return matchRunning(running, null, mixed);
    }

    static byte[] matchRunning(byte[] running, byte @Nullable [] previousMixed, byte[] mixed) {
        return matchRunning(running, previousMixed, mixed, Set.of());
    }

    static byte[] matchRunning(byte[] running, byte @Nullable [] previousMixed, byte[] mixed, Set<Member> called) {
        ClassNode was = read(running);
        ClassNode now = read(mixed);
        List<Member> runningMethods = listMembers(was.methods);
        List<Member> runningFields = listFields(was.fields);
        if (previousMixed != null) {
            ClassNode last = read(previousMixed);
            addMissing(runningMethods, listMembers(last.methods));
            addMissing(runningFields, listFields(last.fields));
        }
        addMissing(runningMethods, called);
        Map<String, String> methods = pairUp(runningMethods, listMembers(now.methods));
        Map<String, String> fields = pairUp(runningFields, listFields(now.fields));
        if (methods.isEmpty() && fields.isEmpty()) {
            return mixed;
        }
        String owner = now.name;
        ClassWriter writer = new ClassWriter(0);
        new ClassReader(mixed).accept(new ClassRemapper(writer, new Remapper() {
            @Override
            public String mapMethodName(String on, String name, String descriptor) {
                return on.equals(owner) ? methods.getOrDefault(name + descriptor, name) : name;
            }

            @Override
            public String mapFieldName(String on, String name, String descriptor) {
                return on.equals(owner) ? fields.getOrDefault(name + descriptor, name) : name;
            }
        }), 0);
        return writer.toByteArray();
    }

    static byte[] matchReferences(byte[] mixed, Function<String, byte @Nullable []> runningOf,
            Function<String, Set<String>> movedOf) {
        ClassNode now = read(mixed);
        String self = now.name;
        Set<String> declared = new HashSet<>();
        now.methods.forEach(method -> declared.add(method.name + method.desc));
        now.fields.forEach(field -> declared.add(field.name + field.desc));
        if (!namesNumbered(mixed, self, declared)) {
            return mixed;
        }
        Map<String, RunningMembers> owners = new HashMap<>();
        Function<String, RunningMembers> membersOf = owner -> owners.computeIfAbsent(owner,
                on -> RunningMembers.of(runningOf.apply(on), movedOf.apply(on)));
        ClassWriter writer = new ClassWriter(0);
        new ClassReader(mixed).accept(new ClassRemapper(writer, new Remapper() {
            @Override
            public String mapMethodName(String on, String name, String descriptor) {
                return findRunningName(on, name, descriptor, self, declared, now.superName, membersOf);
            }

            @Override
            public String mapFieldName(String on, String name, String descriptor) {
                return findRunningName(on, name, descriptor, self, declared, now.superName, membersOf);
            }
        }), 0);
        return writer.toByteArray();
    }

    private static boolean namesNumbered(byte[] bytes, String self, Set<String> declared) {
        boolean[] found = new boolean[1];
        visitUses(bytes, (owner, name, descriptor, isStatic) ->
                found[0] |= isNumbered(self, owner, name, descriptor, declared));
        return found[0];
    }

    private interface MemberUse {
        void visit(String owner, String name, String descriptor, boolean isStatic);
    }

    private static void visitUses(byte[] bytes, MemberUse use) {
        MethodVisitor code = new MethodVisitor(Opcodes.ASM9) {
            @Override
            public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean face) {
                use.visit(owner, name, descriptor, opcode == Opcodes.INVOKESTATIC);
            }

            @Override
            public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
                use.visit(owner, name, descriptor, opcode == Opcodes.GETSTATIC || opcode == Opcodes.PUTSTATIC);
            }

            @Override
            public void visitInvokeDynamicInsn(String name, String descriptor, Handle bootstrap, Object... arguments) {
                for (Object argument : arguments) {
                    this.visitLdcInsn(argument);
                }
            }

            @Override
            public void visitLdcInsn(Object value) {
                if (value instanceof Handle handle) {
                    use.visit(handle.getOwner(), handle.getName(), handle.getDesc(),
                            handle.getTag() == Opcodes.H_INVOKESTATIC);
                }
            }
        };
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, @Nullable String signature,
                    String @Nullable [] exceptions) {
                return code;
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
    }

    static Map<String, Set<Member>> findCalled(String self, byte[] mixed) {
        Map<String, Set<Member>> called = new HashMap<>();
        visitUses(mixed, (owner, name, descriptor, isStatic) -> {
            if (!owner.equals(self) && descriptor.startsWith("(") && isGenerated(name)) {
                called.computeIfAbsent(owner, key -> new HashSet<>())
                        .add(new Member(name, descriptor, isStatic, null));
            }
        });
        return called;
    }

    private static boolean isNumbered(String self, String owner, String name, String descriptor, Set<String> declared) {
        return isGenerated(name) && !(owner.equals(self) && declared.contains(name + descriptor));
    }

    private static String findRunningName(String owner, String name, String descriptor, String self,
            Set<String> declared, @Nullable String selfSuper, Function<String, RunningMembers> membersOf) {
        if (!isGenerated(name) || (owner.equals(self) && declared.contains(name + descriptor))) {
            return name;
        }
        String key = mask(name) + descriptor;
        String at = owner.equals(self) ? selfSuper : owner;

        for (int depth = 0; at != null && !at.startsWith("java/") && depth < 64; depth++) {
            RunningMembers members = membersOf.apply(at);
            List<String> matches = members.byKey().get(key);
            if (matches != null) {
                Set<String> names = new HashSet<>(matches);
                return names.size() == 1 ? matches.getFirst() : name;
            }
            at = members.superName();
        }
        return name;
    }

    private record RunningMembers(Map<String, List<String>> byKey, @Nullable String superName) {
        static RunningMembers of(byte @Nullable [] running, Set<String> moved) {
            if (running == null && moved.isEmpty()) {
                return new RunningMembers(Map.of(), null);
            }
            Map<String, List<String>> members = running == null ? new HashMap<>() : findMaskedMembers(running);
            for (String member : moved) {
                int descriptor = member.indexOf('(');
                if (descriptor < 0 || !isGenerated(member.substring(0, descriptor))) {
                    continue;
                }
                String name = member.substring(0, descriptor);
                members.computeIfAbsent(mask(name) + member.substring(descriptor), key -> new ArrayList<>()).add(name);
            }
            return new RunningMembers(members, running == null ? null : read(running).superName);
        }
    }

    private static void addMissing(List<Member> into, Collection<Member> more) {
        Map<String, List<Member>> had = new HashMap<>();
        into.forEach(member -> had.computeIfAbsent(member.key(), key -> new ArrayList<>()).add(member));
        for (Member member : more) {
            List<Member> alike = had.computeIfAbsent(member.key(), key -> new ArrayList<>());
            if (alike.stream().noneMatch(member::isSameMixin)) {
                alike.add(member);
                into.add(member);
            }
        }
    }

    static boolean isGenerated(String name) {
        if (name.indexOf('$') < 0) {
            return false;
        }
        Boolean known = GENERATED.get(name);
        if (known == null) {
            known = NUMBER.matcher(name).find() || SESSION.matcher(name).find();
            if (GENERATED.size() > MOST_NAMES) {
                GENERATED.clear();
            }
            GENERATED.put(name, known);
        }
        return known;
    }

    static String mask(String name) {
        if (!isGenerated(name)) {
            return name;
        }

        int last = name.lastIndexOf('$');
        if (name.startsWith(BRIDGE) && last > BRIDGE.length()) {
            return BRIDGE + mask(name.substring(BRIDGE.length(), last).replace("$hotwire$", "$")) + "$#";
        }
        Matcher count = COUNT.matcher(name);
        return SESSION.matcher(count.find()
                ? name.substring(0, count.start(1)) + "$#" + name.substring(count.end(1)) : name).replaceAll("\\$#");
    }

    private static Map<String, List<String>> findMaskedMembers(byte[] running) {
        Map<String, List<String>> members = new HashMap<>();
        ClassNode node = read(running);
        for (MethodNode method : node.methods) {
            if (isGenerated(method.name)) {
                members.computeIfAbsent(mask(method.name) + method.desc,
                        key -> new ArrayList<>()).add(method.name);
            }
        }
        for (FieldNode field : node.fields) {
            if (isGenerated(field.name)) {
                members.computeIfAbsent(mask(field.name) + field.desc,
                        key -> new ArrayList<>()).add(field.name);
            }
        }
        return members;
    }

    record Member(String name, String desc, boolean isStatic, @Nullable String mixin) {
        String key() {
            return mask(this.name) + this.desc + this.isStatic;
        }

        String looseKey() {
            return NUMBER.matcher(mask(this.name)).replaceAll("\\$#") + this.desc + this.isStatic;
        }

        String signature() {
            return this.name + this.desc;
        }

        boolean isSameMixin(Member other) {
            return this.mixin == null || other.mixin == null || this.mixin.equals(other.mixin);
        }
    }

    private static Map<String, String> pairUp(List<Member> running, List<Member> mixed) {
        Set<String> was = listSignatures(running);
        Set<String> now = listSignatures(mixed);
        if (was.containsAll(now) || now.containsAll(was)) {
            return Map.of();
        }
        Map<Member, Member> pairs = new HashMap<>();
        pairBy(Member::key, running, mixed, pairs);
        Set<Member> taken = new HashSet<>(pairs.values());
        List<Member> gone = running.stream()
                .filter(member -> !taken.contains(member) && !now.contains(member.signature())).toList();
        List<Member> added = mixed.stream()
                .filter(member -> !pairs.containsKey(member) && !was.contains(member.signature())).toList();
        pairBy(Member::looseKey, gone, added, pairs);
        pairs.entrySet().removeIf(pair -> pair.getKey().name().equals(pair.getValue().name()));

        boolean clashes = true;
        while (clashes) {
            Set<String> kept = new HashSet<>(now);
            pairs.keySet().forEach(member -> kept.remove(member.signature()));
            clashes = pairs.values().removeIf(same -> kept.contains(same.signature()));
        }
        Map<String, String> renames = new HashMap<>();
        pairs.forEach((member, same) -> renames.put(member.signature(), same.name()));
        return renames;
    }

    private static Set<String> listSignatures(List<Member> members) {
        Set<String> signatures = new HashSet<>();
        members.forEach(member -> signatures.add(member.signature()));
        return signatures;
    }

    private static void pairBy(Function<Member, String> keyOf, List<Member> running, List<Member> mixed,
            Map<Member, Member> pairs) {
        Map<String, List<Member>> old = groupBy(keyOf, running);
        groupBy(keyOf, mixed).forEach((key, members) -> {
            List<Member> unpaired = new ArrayList<>(old.getOrDefault(key, List.of()));
            List<Member> twins = new ArrayList<>(members);
            for (Member member : members) {
                Member same = findOnlySame(member, old.getOrDefault(key, List.of()));
                if (same != null && member.equals(findOnlySame(same, members))) {
                    pairs.put(member, same);
                    unpaired.remove(same);
                    twins.remove(member);
                }
            }
            pairInOrder(twins, unpaired, pairs);
        });
    }

    private static void pairInOrder(List<Member> mixed, List<Member> running, Map<Member, Member> pairs) {
        List<Member> now = sortByLastNumber(mixed);
        List<Member> was = sortByLastNumber(running);
        if (now == null || was == null || now.size() != was.size()) {
            return;
        }
        for (int at = 0; at < now.size(); at++) {
            if (!now.get(at).isSameMixin(was.get(at))) {
                return;
            }
        }
        for (int at = 0; at < now.size(); at++) {
            pairs.put(now.get(at), was.get(at));
        }
    }

    private static @Nullable List<Member> sortByLastNumber(List<Member> members) {
        Map<Long, Member> byNumber = new TreeMap<>();
        for (Member member : members) {
            Matcher last = LAST_NUMBER.matcher(member.name());
            if (!last.find() || byNumber.put(Long.parseLong(last.group(1), 16), member) != null) {
                return null;
            }
        }
        return new ArrayList<>(byNumber.values());
    }

    private static @Nullable Member findOnlySame(Member member, List<Member> among) {
        Member found = null;
        for (Member other : among) {
            if (member.isSameMixin(other)) {
                if (found != null) {
                    return null;
                }
                found = other;
            }
        }
        return found;
    }

    private static Map<String, List<Member>> groupBy(Function<Member, String> keyOf, List<Member> members) {
        Map<String, List<Member>> grouped = new HashMap<>();
        for (Member member : members) {
            if (isGenerated(member.name())) {
                grouped.computeIfAbsent(keyOf.apply(member), key -> new ArrayList<>()).add(member);
            }
        }
        return grouped;
    }

    private static List<Member> listMembers(List<MethodNode> methods) {
        List<Member> out = new ArrayList<>();
        for (MethodNode method : methods) {
            out.add(new Member(method.name, method.desc, (method.access & Opcodes.ACC_STATIC) != 0,
                    findMixinOf(method.visibleAnnotations)));
        }
        return out;
    }

    private static List<Member> listFields(List<FieldNode> fields) {
        List<Member> out = new ArrayList<>();
        for (FieldNode field : fields) {
            out.add(new Member(field.name, field.desc, (field.access & Opcodes.ACC_STATIC) != 0,
                    findMixinOf(field.visibleAnnotations)));
        }
        return out;
    }

    static @Nullable List<AnnotationNode> renameMergedMarks(@Nullable List<AnnotationNode> annotations) {
        if (annotations == null) {
            return null;
        }
        List<AnnotationNode> out = new ArrayList<>();
        for (AnnotationNode annotation : annotations) {
            if (annotation.desc.equals(MIXIN_MERGED)) {
                AnnotationNode aside = new AnnotationNode(MERGED_ASIDE);
                aside.values = annotation.values;
                out.add(aside);
            } else {
                out.add(annotation);
            }
        }
        return out;
    }

    static @Nullable String findMergedFrom(@Nullable List<AnnotationNode> annotations) {
        return findMixinIn(annotations, MIXIN_MERGED);
    }

    static @Nullable String findMixinOf(@Nullable List<AnnotationNode> annotations) {
        String merged = findMixinIn(annotations, MIXIN_MERGED);
        return merged != null ? merged : findMixinIn(annotations, MERGED_ASIDE);
    }

    private static @Nullable String findMixinIn(@Nullable List<AnnotationNode> annotations, String desc) {
        if (annotations == null) {
            return null;
        }
        for (AnnotationNode annotation : annotations) {
            if (annotation.desc.equals(desc) && annotation.values != null) {
                for (int i = 0; i + 1 < annotation.values.size(); i += 2) {
                    if (Objects.equals(annotation.values.get(i), "mixin")
                            && annotation.values.get(i + 1) instanceof String name) {
                        return name;
                    }
                }
            }
        }
        return null;
    }

    private static ClassNode read(byte[] bytes) {
        return ClassNodes.read(bytes, ClassReader.SKIP_CODE);
    }
}
