package test;

import java.lang.instrument.*;
import java.security.ProtectionDomain;
import org.objectweb.asm.*;

/** Observe FlowSched before smoke mixins are prepared. */
public final class QueueAgent implements ClassFileTransformer {
    public static void premain(String options, Instrumentation instrumentation) {
        instrumentation.addTransformer(new QueueAgent());
    }

    @Override public byte[] transform(ClassLoader loader, String name, Class<?> type,
            ProtectionDomain domain, byte[] bytes) {
        if (!"com/ishland/flowsched/executor/ExecutorManager".equals(name)) return null;
        var reader = new ClassReader(bytes);
        var writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override public MethodVisitor visitMethod(int flags, String method, String desc, String sig, String[] ex) {
                var mv = super.visitMethod(flags, method, desc, sig, ex);
                // Priority changes also call reschedule0. Count only initial submits and lock wakeups.
                if (method.equals("callListeners")) return new MethodVisitor(Opcodes.ASM9, mv) {
                    @Override public void visitCode() {
                        super.visitCode();
                        super.visitVarInsn(Opcodes.ALOAD, 1);
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, "test/RouteQueue", "released", "(Ljava/lang/Object;)V", false);
                    }
                    @Override public void visitInsn(int op) {
                        if (op == Opcodes.RETURN) {
                            super.visitVarInsn(Opcodes.ALOAD, 1);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, "test/RouteQueue", "forget", "(Ljava/lang/Object;)V", false);
                        }
                        super.visitInsn(op);
                    }
                    @Override public void visitMethodInsn(int op, String owner, String target, String signature, boolean itf) {
                        if (owner.equals(name) && target.equals("reschedule0")
                                && signature.equals("(Lcom/ishland/flowsched/executor/Task;I)V")) {
                            super.visitInsn(Opcodes.DUP2);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, "test/RouteQueue", "submit", "(Ljava/lang/Object;I)V", false);
                        }
                        super.visitMethodInsn(op, owner, target, signature, itf);
                    }
                };
                boolean queue = method.equals("schedule") && desc.equals("(Lcom/ishland/flowsched/executor/Task;I)V");
                if (!queue && !(method.equals("tryLock") && desc.equals("(Lcom/ishland/flowsched/executor/Task;)Z"))) return mv;
                return new MethodVisitor(Opcodes.ASM9, mv) {
                    // Pinned FlowSched locals in tryLock: listener list 3, token 5, conflicting list 6.
                    @Override public void visitVarInsn(int op, int slot) {
                        super.visitVarInsn(op, slot);
                        if (!queue && op == Opcodes.ASTORE && slot == 3) {
                            super.visitVarInsn(Opcodes.ALOAD, 1);
                            super.visitVarInsn(Opcodes.ALOAD, 3);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, "test/RouteQueue", "register",
                                    "(Ljava/lang/Object;Ljava/lang/Object;)V", false);
                        }
                    }
                    @Override public void visitMethodInsn(int op, String owner, String target, String signature, boolean itf) {
                        if (!queue && owner.equals(name + "$FreeableTaskList") && target.equals("add")) {
                            for (int slot : new int[]{1, 5, 6}) super.visitVarInsn(Opcodes.ALOAD, slot);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, "test/RouteQueue", "conflict",
                                    "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)V", false);
                        }
                        super.visitMethodInsn(op, owner, target, signature, itf);
                    }
                    @Override public void visitInsn(int op) {
                        if (!queue && op == Opcodes.IRETURN) {
                            super.visitInsn(Opcodes.DUP);
                            super.visitVarInsn(Opcodes.ALOAD, 1);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, "test/RouteQueue", "grant", "(ZLjava/lang/Object;)V", false);
                        }
                        super.visitInsn(op);
                    }
                    @Override public void visitCode() {
                        super.visitCode();
                        visitVarInsn(Opcodes.ALOAD, 1);
                        if (queue) visitVarInsn(Opcodes.ILOAD, 2);
                        visitMethodInsn(Opcodes.INVOKESTATIC, "test/RouteQueue", queue ? "submit" : "attempt",
                                queue ? "(Ljava/lang/Object;I)V" : "(Ljava/lang/Object;)V", false);
                    }
                };
            }
        }, 0);
        return writer.toByteArray();
    }
}