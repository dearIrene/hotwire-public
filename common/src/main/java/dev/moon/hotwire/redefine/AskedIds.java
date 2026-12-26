package dev.moon.hotwire.redefine;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

final class AskedIds extends MethodVisitor {
    private final Set<String> found;

    private final @Nullable String[] constants = new @Nullable String[LoadedChecks.REACH + 1];

    private int at;

    private boolean staticBefore;
    private boolean staticLast;

    private AskedIds(Set<String> found) {
        super(Opcodes.ASM9);
        this.found = found;
    }

    static Set<String> find(byte[] bytes) {
        Set<String> found = new HashSet<>();
        AskedIds ids = new AskedIds(found);
        try {
            new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc, @Nullable String signature,
                        String @Nullable [] exceptions) {
                    ids.begin();
                    return ids;
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (IndexOutOfBoundsException | NullPointerException | NegativeArraySizeException e) {
            throw new IllegalArgumentException("no class file that can be read", e);
        }
        return found;
    }

    private void begin() {
        this.forget();
        this.staticBefore = false;
        this.staticLast = false;
    }

    private void forget() {
        Arrays.fill(this.constants, null);
    }

    private void pass(@Nullable String constant, boolean readsStatic) {
        this.constants[this.at] = constant;
        this.at = (this.at + 1) % this.constants.length;
        this.staticBefore = this.staticLast;
        this.staticLast = readsStatic;
    }

    @Override
    public void visitLdcInsn(Object value) {
        this.pass(value instanceof String id ? id : null, false);
    }

    @Override
    public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean isInterface) {
        boolean lookup = name.equals("forName") && owner.equals("java/lang/Class");
        if (lookup || LoadedChecks.ASKS.contains(name) || this.isListAsk(name, desc)) {
            for (String id : this.constants) {
                if (id != null) {
                    this.found.add(lookup ? LoadedChecks.CLASS + id : id);
                }
            }

            this.forget();
        } else if (LoadedChecks.isYesOrNo(name, desc)) {
            String id = this.findLast();
            if (id != null && LoadedChecks.MOD_ID.matcher(id).matches()) {
                this.found.add(id);
                this.forget();
            }
        }
        this.pass(null, false);
    }

    private @Nullable String findLast() {
        return this.constants[(this.at + this.constants.length - 1) % this.constants.length];
    }

    private boolean isListAsk(String name, String desc) {
        if (!(name.equals("containsKey") || name.equals("contains")) || !desc.equals("(Ljava/lang/Object;)Z")) {
            return false;
        }
        String id = this.findLast();
        return id != null && this.staticBefore && LoadedChecks.MOD_ID.matcher(id).matches();
    }

    @Override
    public void visitFieldInsn(int opcode, String owner, String name, String desc) {
        this.pass(null, opcode == Opcodes.GETSTATIC);
    }

    @Override
    public void visitInsn(int opcode) {
        this.pass(null, false);
    }

    @Override
    public void visitIntInsn(int opcode, int operand) {
        this.pass(null, false);
    }

    @Override
    public void visitVarInsn(int opcode, int slot) {
        this.pass(null, false);
    }

    @Override
    public void visitTypeInsn(int opcode, String type) {
        this.pass(null, false);
    }

    @Override
    public void visitInvokeDynamicInsn(String name, String desc, Handle bootstrap, Object... arguments) {
        this.pass(null, false);
    }

    @Override
    public void visitJumpInsn(int opcode, Label label) {
        this.pass(null, false);
    }

    @Override
    public void visitIincInsn(int slot, int increment) {
        this.pass(null, false);
    }

    @Override
    public void visitTableSwitchInsn(int min, int max, Label otherwise, Label... labels) {
        this.pass(null, false);
    }

    @Override
    public void visitLookupSwitchInsn(Label otherwise, int[] keys, Label[] labels) {
        this.pass(null, false);
    }

    @Override
    public void visitMultiANewArrayInsn(String desc, int dimensions) {
        this.pass(null, false);
    }
}
