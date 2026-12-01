// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.buildlogic;

import com.android.build.api.instrumentation.AsmClassVisitorFactory;
import com.android.build.api.instrumentation.ClassContext;
import com.android.build.api.instrumentation.ClassData;
import com.android.build.api.instrumentation.InstrumentationParameters;
import java.util.ArrayList;
import java.util.List;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/** 跳过 Media3 1.8.0 内置控制器的创建，使 R8 可裁剪控制器相关代码和资源。 */
public abstract class Media3UnusedController
        implements AsmClassVisitorFactory<InstrumentationParameters.None> {
    private static final String PLAYER_VIEW = "androidx/media3/ui/PlayerView";
    private static final String VIEW_IDS = "androidx/media3/ui/R$id";
    private static final String CONSTRUCTOR = "(Landroid/content/Context;Landroid/util/AttributeSet;I)V";

    @Override
    public boolean isInstrumentable(ClassData classData) {
        return PLAYER_VIEW.equals(classData.getClassName().replace('.', '/'));
    }

    @Override
    public ClassVisitor createClassVisitor(ClassContext classContext, ClassVisitor nextClassVisitor) {
        return new ClassVisitor(Opcodes.ASM9, nextClassVisitor) {
            private boolean constructorPatched;

            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor,
                    String signature, String[] exceptions) {
                MethodVisitor method = super.visitMethod(access, name, descriptor, signature, exceptions);
                if (!"<init>".equals(name) || !CONSTRUCTOR.equals(descriptor)) {
                    return method;
                }
                return new MethodNode(Opcodes.ASM9, access, name, descriptor, signature, exceptions) {
                    @Override
                    public void visitEnd() {
                        skipControllerLookups(this);
                        constructorPatched = true;
                        accept(method);
                    }
                };
            }

            @Override
            public void visitEnd() {
                if (!constructorPatched) {
                    throw new IllegalStateException("Media3 PlayerView 构造函数已变化，请更新标准版控制器裁剪");
                }
                super.visitEnd();
            }
        };
    }

    private static void skipControllerLookups(MethodNode constructor) {
        List<FieldInsnNode> ids = new ArrayList<>(2);
        for (AbstractInsnNode instruction : constructor.instructions) {
            if (instruction instanceof FieldInsnNode id && id.getOpcode() == Opcodes.GETSTATIC
                    && VIEW_IDS.equals(id.owner) && "I".equals(id.desc)
                    && ("exo_controller".equals(id.name) || "exo_controller_placeholder".equals(id.name))
                    && id.getNext() instanceof MethodInsnNode lookup
                    && lookup.getOpcode() == Opcodes.INVOKEVIRTUAL && PLAYER_VIEW.equals(lookup.owner)
                    && "findViewById".equals(lookup.name) && "(I)Landroid/view/View;".equals(lookup.desc)) {
                ids.add(id);
            }
        }
        // 两次查询都必须命中预期指令，避免 Media3 升级后只修改其中一个分支。
        if (ids.size() != 2 || ids.get(0).name.equals(ids.get(1).name)) {
            throw new IllegalStateException("Media3 内置控制器查找逻辑已变化，请更新标准版控制器裁剪");
        }
        for (FieldInsnNode id : ids) {
            // 弹出原查询的接收对象并压入 null，走 PlayerView 本身没有控制器的分支。
            AbstractInsnNode lookup = id.getNext();
            constructor.instructions.set(id, new InsnNode(Opcodes.POP));
            constructor.instructions.set(lookup, new InsnNode(Opcodes.ACONST_NULL));
        }
    }
}
