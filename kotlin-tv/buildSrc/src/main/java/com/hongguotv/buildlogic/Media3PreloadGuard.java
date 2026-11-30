// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.buildlogic;

import com.android.build.api.instrumentation.AsmClassVisitorFactory;
import com.android.build.api.instrumentation.ClassContext;
import com.android.build.api.instrumentation.ClassData;
import com.android.build.api.instrumentation.InstrumentationParameters;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** 为 Media3 1.8.0 回补预加载回调保护，保留 Android 5 支持。 */
public abstract class Media3PreloadGuard
        implements AsmClassVisitorFactory<InstrumentationParameters.None> {
    private static final String SOURCE =
            "androidx/media3/exoplayer/source/preload/PreloadMediaSource";
    private static final String CALLBACK = SOURCE + "$PreloadMediaPeriodCallback";
    private static final String PERIOD = "Landroidx/media3/exoplayer/source/MediaPeriod;";
    private static final String GUARD = "$hongguotv$ownsPreloadPeriod";
    private static final String GUARD_DESCRIPTOR = "(" + PERIOD + ")Z";

    @Override
    public boolean isInstrumentable(ClassData classData) {
        String name = classData.getClassName().replace('.', '/');
        return SOURCE.equals(name) || CALLBACK.equals(name);
    }

    @Override
    public ClassVisitor createClassVisitor(ClassContext classContext, ClassVisitor nextClassVisitor) {
        String name = classContext.getCurrentClassData().getClassName().replace('.', '/');
        if (SOURCE.equals(name)) {
            return new ClassVisitor(Opcodes.ASM9, nextClassVisitor) {
                @Override
                public void visitEnd() {
                    // 与媒体源在同一播放线程读取归属，避免反射，也不暴露其私有字段。
                    MethodVisitor method = super.visitMethod(
                            Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC,
                            GUARD, GUARD_DESCRIPTOR, null, null);
                    method.visitCode();
                    method.visitVarInsn(Opcodes.ALOAD, 0);
                    method.visitFieldInsn(Opcodes.GETFIELD, SOURCE,
                            "preloadingMediaPeriodAndKey", "Landroid/util/Pair;");
                    method.visitInsn(Opcodes.DUP);
                    Label present = new Label();
                    method.visitJumpInsn(Opcodes.IFNONNULL, present);
                    method.visitInsn(Opcodes.POP);
                    method.visitInsn(Opcodes.ICONST_0);
                    method.visitInsn(Opcodes.IRETURN);
                    method.visitLabel(present);
                    method.visitFieldInsn(Opcodes.GETFIELD, "android/util/Pair",
                            "first", "Ljava/lang/Object;");
                    method.visitVarInsn(Opcodes.ALOAD, 1);
                    Label owned = new Label();
                    method.visitJumpInsn(Opcodes.IF_ACMPEQ, owned);
                    method.visitInsn(Opcodes.ICONST_0);
                    method.visitInsn(Opcodes.IRETURN);
                    method.visitLabel(owned);
                    method.visitInsn(Opcodes.ICONST_1);
                    method.visitInsn(Opcodes.IRETURN);
                    method.visitMaxs(2, 2);
                    method.visitEnd();
                    super.visitEnd();
                }
            };
        }
        return new ClassVisitor(Opcodes.ASM9, nextClassVisitor) {
            private int guardedCallbacks;

            @Override
            public MethodVisitor visitMethod(int access, String methodName, String descriptor,
                    String signature, String[] exceptions) {
                MethodVisitor method = super.visitMethod(
                        access, methodName, descriptor, signature, exceptions);
                // 必须保护排队后的任务入口；仅在投递任务前检查仍会留下清空与交接的竞态。
                boolean callback = methodName.equals("lambda$onPrepared$0")
                        || methodName.equals("lambda$onContinueLoadingRequested$1");
                if (!callback || !descriptor.equals("(" + PERIOD + ")V")) {
                    return method;
                }
                guardedCallbacks++;
                return new MethodVisitor(Opcodes.ASM9, method) {
                    @Override
                    public void visitCode() {
                        super.visitCode();
                        super.visitVarInsn(Opcodes.ALOAD, 0);
                        super.visitFieldInsn(Opcodes.GETFIELD, CALLBACK, "this$0", "L" + SOURCE + ";");
                        super.visitVarInsn(Opcodes.ALOAD, 1);
                        super.visitMethodInsn(Opcodes.INVOKEVIRTUAL, SOURCE,
                                GUARD, GUARD_DESCRIPTOR, false);
                        Label active = new Label();
                        super.visitJumpInsn(Opcodes.IFNE, active);
                        super.visitInsn(Opcodes.RETURN);
                        super.visitLabel(active);
                    }
                };
            }

            @Override
            public void visitEnd() {
                // 依赖升级若改变回调结构，应明确失败，避免悄悄丢失补丁。
                if (guardedCallbacks != 2) {
                    throw new IllegalStateException("Media3 预加载回调结构已变化，请更新崩溃保护补丁");
                }
                super.visitEnd();
            }
        };
    }
}
