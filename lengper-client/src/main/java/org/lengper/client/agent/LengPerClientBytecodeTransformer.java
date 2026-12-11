package org.lengper.client.agent;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.Set;

/**
 * LengPer 26.2 纯自研客户端 Pre-Main ASM 9.10.1 字节码织入器（零 Fabric/NeoForge/Mixin 依赖）。
 * <p>
 * 在原版 Minecraft 26.2 客户端类加载前，自动在 5 个关键客户端引擎类中织入轻量化钩子：
 * <ul>
 *   <li>{@code net.minecraft.client.renderer.LevelRenderer#renderLevel} → 多核帧前准备与帧预算提交；</li>
 *   <li>{@code net.minecraft.client.renderer.chunk.SectionRenderDispatcher#<init>} → 解锁多核区块网格调度拓扑；</li>
 *   <li>{@code net.minecraft.client.gui.Gui#render} → 声明式 HUD 覆盖层渲染；</li>
 *   <li>{@code net.minecraft.client.KeyboardHandler#keyPress} → 声明式自定义按键触发；</li>
 *   <li>{@code net.minecraft.client.multiplayer.ClientPacketListener#close/onDisconnect} → 换服自动重置虚拟资产包。</li>
 * </ul>
 */
public final class LengPerClientBytecodeTransformer implements ClassFileTransformer {

    private static final String HOOKS_OWNER = "org/lengper/client/agent/LengPerClientHooks";

    private static final Set<String> TARGET_INTERNAL_NAMES = Set.of(
        "net/minecraft/client/renderer/LevelRenderer",
        "net/minecraft/client/renderer/chunk/SectionRenderDispatcher",
        "net/minecraft/client/gui/Gui",
        "net/minecraft/client/KeyboardHandler",
        "net/minecraft/client/multiplayer/ClientPacketListener"
    );

    @Override
    public byte[] transform(
        final ClassLoader loader,
        final String className,
        final Class<?> classBeingRedefined,
        final ProtectionDomain protectionDomain,
        final byte[] classfileBuffer
    ) {
        if (className == null || !TARGET_INTERNAL_NAMES.contains(className)) {
            return null;
        }
        try {
            final ClassReader cr = new ClassReader(classfileBuffer);
            final ClassWriter cw = new ClassWriter(cr, ClassWriter.COMPUTE_MAXS | ClassWriter.COMPUTE_FRAMES);
            final boolean[] modified = {false};

            final ClassVisitor cv = new ClassVisitor(Opcodes.ASM9, cw) {
                @Override
                public MethodVisitor visitMethod(
                    final int access,
                    final String name,
                    final String descriptor,
                    final String signature,
                    final String[] exceptions
                ) {
                    final MethodVisitor mv = super.visitMethod(access, name, descriptor, signature, exceptions);
                    if (mv == null || (access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                        return mv;
                    }

                    if ("net/minecraft/client/renderer/LevelRenderer".equals(className) && "renderLevel".equals(name)) {
                        modified[0] = true;
                        return new MethodVisitor(Opcodes.ASM9, mv) {
                            @Override
                            public void visitCode() {
                                super.visitCode();
                                super.visitMethodInsn(Opcodes.INVOKESTATIC, HOOKS_OWNER, "onPreRenderFrame", "()V", false);
                            }
                        };
                    }

                    if ("net/minecraft/client/renderer/chunk/SectionRenderDispatcher".equals(className) && "<init>".equals(name)) {
                        modified[0] = true;
                        return new MethodVisitor(Opcodes.ASM9, mv) {
                            @Override
                            public void visitInsn(final int opcode) {
                                if (opcode == Opcodes.RETURN) {
                                    super.visitVarInsn(Opcodes.ALOAD, 0);
                                    super.visitMethodInsn(Opcodes.INVOKESTATIC, HOOKS_OWNER, "onSectionDispatcherInit", "(Ljava/lang/Object;)V", false);
                                }
                                super.visitInsn(opcode);
                            }
                        };
                    }

                    if ("net/minecraft/client/gui/Gui".equals(className) && "render".equals(name)) {
                        modified[0] = true;
                        return new MethodVisitor(Opcodes.ASM9, mv) {
                            @Override
                            public void visitInsn(final int opcode) {
                                if (opcode == Opcodes.RETURN) {
                                    super.visitIntInsn(Opcodes.SIPUSH, 1920);
                                    super.visitIntInsn(Opcodes.SIPUSH, 1080);
                                    super.visitMethodInsn(Opcodes.INVOKESTATIC, HOOKS_OWNER, "onRenderHud", "(II)Ljava/util/List;", false);
                                    super.visitInsn(Opcodes.POP);
                                }
                                super.visitInsn(opcode);
                            }
                        };
                    }

                    if ("net/minecraft/client/KeyboardHandler".equals(className) && "keyPress".equals(name)) {
                        // Look for (JIIII)V (window, key, scancode, action, mods) or (II)V (key, action)
                        final Type[] argTypes = Type.getArgumentTypes(descriptor);
                        final boolean isStatic = (access & Opcodes.ACC_STATIC) != 0;
                        final int baseLocal = isStatic ? 0 : 1;
                        if (argTypes.length >= 4 && argTypes[0] == Type.LONG_TYPE && argTypes[1] == Type.INT_TYPE && argTypes[3] == Type.INT_TYPE) {
                            modified[0] = true;
                            return new MethodVisitor(Opcodes.ASM9, mv) {
                                @Override
                                public void visitCode() {
                                    super.visitCode();
                                    super.visitVarInsn(Opcodes.ILOAD, baseLocal + 2); // key (after long window = 2 slots)
                                    super.visitVarInsn(Opcodes.ILOAD, baseLocal + 4); // action
                                    super.visitMethodInsn(Opcodes.INVOKESTATIC, HOOKS_OWNER, "onKeyPress", "(II)V", false);
                                }
                            };
                        } else if (argTypes.length == 2 && argTypes[0] == Type.INT_TYPE && argTypes[1] == Type.INT_TYPE) {
                            modified[0] = true;
                            return new MethodVisitor(Opcodes.ASM9, mv) {
                                @Override
                                public void visitCode() {
                                    super.visitCode();
                                    super.visitVarInsn(Opcodes.ILOAD, baseLocal);
                                    super.visitVarInsn(Opcodes.ILOAD, baseLocal + 1);
                                    super.visitMethodInsn(Opcodes.INVOKESTATIC, HOOKS_OWNER, "onKeyPress", "(II)V", false);
                                }
                            };
                        }
                    }

                    if ("net/minecraft/client/multiplayer/ClientPacketListener".equals(className)
                        && ("close".equals(name) || "onDisconnect".equals(name))) {
                        modified[0] = true;
                        return new MethodVisitor(Opcodes.ASM9, mv) {
                            @Override
                            public void visitCode() {
                                super.visitCode();
                                super.visitMethodInsn(Opcodes.INVOKESTATIC, HOOKS_OWNER, "onDisconnect", "()V", false);
                            }
                        };
                    }

                    return mv;
                }
            };

            cr.accept(cv, ClassReader.EXPAND_FRAMES);
            if (!modified[0]) {
                return null;
            }
            final String dotName = className.replace('/', '.');
            LengPerClientRuntime.getOrCreate().recordTransformedClass(dotName);
            return cw.toByteArray();
        } catch (Throwable t) {
            System.err.println("[LengPer-Client-Agent] Failed to weave client class " + className + ": " + t);
            return null;
        }
    }
}
