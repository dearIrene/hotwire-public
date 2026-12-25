package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassNodes;
import dev.moon.hotwire.classfile.MixinUid;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

final class SetupOnly {
    private static final Pattern MERGED = Pattern.compile("\\$" + MixinUid.PATTERN + "\\$");
    private static final String SETUP = "<clinit>()V";

    private SetupOnly() {
    }

    static boolean isAlike(byte[] running, byte[] target, byte[] sidecar) {
        ClassNode was = ClassNodes.read(running, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        ClassNode now = ClassNodes.read(target, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        Map<String, MethodNode> before = new HashMap<>();
        was.methods.forEach(method -> before.put(method.name + method.desc, method));
        if (before.size() != now.methods.size() || !Objects.equals(was.superName, now.superName)
                || !was.interfaces.equals(now.interfaces) || !listFields(was).equals(listFields(now))) {
            return false;
        }
        Set<String> differing = new HashSet<>();
        for (MethodNode method : now.methods) {
            String key = method.name + method.desc;
            MethodNode old = before.get(key);
            if (old == null || old.access != method.access) {
                return false;
            }
            if (!isSameCode(old, method)) {
                if (!key.equals(SETUP) && ((method.access & Opcodes.ACC_STATIC) == 0
                        || !MERGED.matcher(method.name).find())) {
                    return false;
                }
                differing.add(key);
            }
        }
        return !reaches(was, differing) && !reaches(now, differing) && differing.stream().noneMatch(key ->
                !key.equals(SETUP) && ClassBytes.mentions(sidecar, key.substring(0, key.indexOf('('))));
    }

    private static Set<String> listFields(ClassNode node) {
        Set<String> fields = new HashSet<>();
        node.fields.forEach(field -> fields.add(field.access + " " + field.name + " " + field.desc));
        return fields;
    }

    private static boolean reaches(ClassNode node, Set<String> differing) {
        Set<String> byName = new HashSet<>();
        differing.forEach(key -> byName.add(key.substring(0, key.indexOf('('))));
        for (MethodNode method : node.methods) {
            boolean inSetup = differing.contains(method.name + method.desc);
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof MethodInsnNode call && !inSetup && call.owner.equals(node.name)
                        && differing.contains(call.name + call.desc)) {
                    return true;
                }
                if (insn instanceof InvokeDynamicInsnNode dynamic
                        && ((!inSetup && byName.contains(dynamic.name)) || names(node, dynamic.bsm, differing)
                        || names(node, dynamic.bsmArgs, differing)
                        || Arrays.stream(dynamic.bsmArgs).anyMatch(byName::contains))) {
                    return true;
                }
                if (insn instanceof LdcInsnNode constant && names(node, constant.cst, differing)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean names(ClassNode node, Object constant, Set<String> differing) {
        return switch (constant) {
            case Handle handle -> handle.getOwner().equals(node.name)
                    && differing.contains(handle.getName() + handle.getDesc());
            case ConstantDynamic dynamic -> {
                boolean found = names(node, dynamic.getBootstrapMethod(), differing);
                for (int at = 0; at < dynamic.getBootstrapMethodArgumentCount(); at++) {
                    found |= names(node, dynamic.getBootstrapMethodArgument(at), differing);
                }
                yield found;
            }
            case Object[] all -> Arrays.stream(all).anyMatch(one -> names(node, one, differing));
            default -> false;
        };
    }

    private static boolean isSameCode(MethodNode one, MethodNode other) {
        Code left = new Code(one);
        Code right = new Code(other);
        if (left.count != right.count || one.tryCatchBlocks.size() != other.tryCatchBlocks.size()) {
            return false;
        }
        for (int at = 0; at < one.tryCatchBlocks.size(); at++) {
            TryCatchBlockNode mine = one.tryCatchBlocks.get(at);
            TryCatchBlockNode its = other.tryCatchBlocks.get(at);
            if (!Objects.equals(mine.type, its.type) || left.at(mine.start) != right.at(its.start)
                    || left.at(mine.end) != right.at(its.end) || left.at(mine.handler) != right.at(its.handler)) {
                return false;
            }
        }
        AbstractInsnNode mine = skipToCode(one.instructions.getFirst());
        AbstractInsnNode its = skipToCode(other.instructions.getFirst());
        while (mine != null && its != null) {
            if (mine.getOpcode() != its.getOpcode() || !isSameOperand(mine, its, left, right)) {
                return false;
            }
            mine = skipToCode(mine.getNext());
            its = skipToCode(its.getNext());
        }
        return true;
    }

    private static AbstractInsnNode skipToCode(AbstractInsnNode from) {
        AbstractInsnNode at = from;
        while (at != null && at.getOpcode() < 0) {
            at = at.getNext();
        }
        return at;
    }

    private static boolean isSameOperand(AbstractInsnNode one, AbstractInsnNode other, Code left, Code right) {
        return switch (one) {
            case MethodInsnNode mine -> other instanceof MethodInsnNode its && mine.owner.equals(its.owner)
                    && mine.name.equals(its.name) && mine.desc.equals(its.desc) && mine.itf == its.itf;
            case FieldInsnNode mine -> other instanceof FieldInsnNode its && mine.owner.equals(its.owner)
                    && mine.name.equals(its.name) && mine.desc.equals(its.desc);
            case TypeInsnNode mine -> other instanceof TypeInsnNode its && mine.desc.equals(its.desc);
            case LdcInsnNode mine -> other instanceof LdcInsnNode its && mine.cst.equals(its.cst);
            case VarInsnNode mine -> other instanceof VarInsnNode its && mine.var == its.var;
            case IntInsnNode mine -> other instanceof IntInsnNode its && mine.operand == its.operand;
            case IincInsnNode mine -> other instanceof IincInsnNode its && mine.var == its.var
                    && mine.incr == its.incr;
            case JumpInsnNode mine -> other instanceof JumpInsnNode its && left.at(mine.label) == right.at(its.label);
            case InvokeDynamicInsnNode mine -> other instanceof InvokeDynamicInsnNode its
                    && mine.name.equals(its.name) && mine.desc.equals(its.desc) && mine.bsm.equals(its.bsm)
                    && Arrays.equals(mine.bsmArgs, its.bsmArgs);
            case MultiANewArrayInsnNode mine -> other instanceof MultiANewArrayInsnNode its
                    && mine.desc.equals(its.desc) && mine.dims == its.dims;
            case TableSwitchInsnNode mine -> other instanceof TableSwitchInsnNode its && mine.min == its.min
                    && mine.max == its.max && left.at(mine.dflt) == right.at(its.dflt)
                    && left.at(mine.labels).equals(right.at(its.labels));
            case LookupSwitchInsnNode mine -> other instanceof LookupSwitchInsnNode its && mine.keys.equals(its.keys)
                    && left.at(mine.dflt) == right.at(its.dflt) && left.at(mine.labels).equals(right.at(its.labels));
            default -> true;
        };
    }

    private static final class Code {
        private final IdentityHashMap<LabelNode, Integer> places = new IdentityHashMap<>();
        private final int count;

        Code(MethodNode method) {
            int at = 0;
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof LabelNode label) {
                    this.places.put(label, at);
                } else if (insn.getOpcode() >= 0) {
                    at++;
                }
            }
            this.count = at;
        }

        int at(LabelNode label) {
            return this.places.getOrDefault(label, -1);
        }

        List<Integer> at(List<LabelNode> labels) {
            return labels.stream().map(this::at).toList();
        }
    }
}
