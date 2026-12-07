package ru.xelgo.edt.contextlinks.core;

import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;

/** Hooks only the native import wizard and its XML export call sites. */
final class IbcmdImportWeaving
{
    static final String WIZARD = "com/_1c/g5/v8/dt/internal/platform/services/ui/infobases/_import/ImportConfigurationWizard";
    static final String PAGE = WIZARD + "Page";
    static final String NEW_JOB = "com/_1c/g5/v8/dt/internal/platform/services/ui/infobases/_import/ImportNewProjectsJob";
    static final String CHANGES_JOB = "com/_1c/g5/v8/dt/internal/platform/services/ui/infobases/_import/ImportConfigurationChangesJob";
    static final String ASSIST = "com/_1c/g5/v8/dt/internal/platform/services/core/infobases/sync/connections/InfobaseConnectionConflictResolveAssist";
    static final String OPERATION = "com/_1c/g5/v8/dt/internal/platform/services/core/operations/InfobaseExportOperation";
    static final String MARKER = "EDT_IBCMD_PROJECT_EXPORT_V1";
    private static final String COMMAND = "Lcom/_1c/g5/v8/dt/platform/services/ui/model/ImportConfigurationCommand;";
    private static final String OPTIONS = "ru/xelgo/edt/contextlinks/core/InitialInfobaseInitializationOptions";
    private static final String SUPPORT = "ru/xelgo/edt/contextlinks/core/InitialInfobaseInitializationWizardSupport";
    private static final String IMPORT = "ru/xelgo/edt/contextlinks/core/IbcmdImportSupport";
    private static final String TRANSPORT = "ru/xelgo/edt/contextlinks/core/IbcmdInitializationTransport";
    private static final String LAUNCHER = "com/_1c/g5/v8/dt/platform/services/core/runtimes/execution/IThickClientLauncher";

    static boolean handles(String name)
    {
        return WIZARD.equals(name) || PAGE.equals(name) || NEW_JOB.equals(name) || CHANGES_JOB.equals(name) || ASSIST.equals(name) || OPERATION.equals(name);
    }

    static byte[] patch(String name, byte[] bytes)
    {
        ClassNode type = new ClassNode(); new ClassReader(bytes).accept(type, 0);
        if (!name.equals(type.name) || type.fields.stream().anyMatch(f -> f.name.equals(MARKER))) return null;
        if (NEW_JOB.equals(name) || CHANGES_JOB.equals(name) || ASSIST.equals(name) || OPERATION.equals(name))
        {
            int full = 0, incremental = 0, generations = 0;
            for (MethodNode method : type.methods)
            {
                for (AbstractInsnNode instruction : method.instructions.toArray())
                {
                    if (!(instruction instanceof MethodInsnNode call)) continue;
                    if (NEW_JOB.equals(name) && call.name.equals("retrieveGenerationId")
                        && call.owner.equals("com/_1c/g5/v8/dt/platform/services/core/runtimes/execution/IDesignerSessionThickClientLauncher")
                        && call.desc.equals("(Lcom/_1c/g5/v8/dt/platform/services/core/runtimes/execution/ILaunchableRuntimeComponent;"
                            + "Lcom/_1c/g5/v8/dt/platform/services/model/InfobaseReference;"
                            + "Lcom/_1c/g5/v8/dt/platform/services/core/runtimes/execution/RuntimeExecutionArguments;)Ljava/util/Optional;"))
                    {
                        method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, TRANSPORT,
                            "retrieveReadGeneration", "(L" + call.owner + ";" + call.desc.substring(1), false));
                        generations++;
                        continue;
                    }
                    if (!LAUNCHER.equals(call.owner)) continue;
                    boolean isFull = call.name.equals("exportFullXmlFromInfobase");
                    boolean isIncremental = call.name.equals("exportIncrementalXmlFromInfobase");
                    String prefix = "(Lcom/_1c/g5/v8/dt/platform/services/core/runtimes/execution/ILaunchableRuntimeComponent;"
                        + "Lcom/_1c/g5/v8/dt/platform/services/model/InfobaseReference;"
                        + "Lcom/_1c/g5/v8/dt/platform/services/core/runtimes/execution/ConfigurationFilesFormat;"
                        + "Lcom/_1c/g5/v8/dt/platform/services/core/runtimes/execution/ConfigurationFilesKind;"
                        + "Lcom/_1c/g5/v8/dt/platform/services/core/runtimes/execution/RuntimeExecutionArguments;Ljava/nio/file/Path;";
                    if ((!isFull && !isIncremental) || !call.desc.equals(prefix
                        + (isIncremental ? "Ljava/util/Collection;" : "") + ")Ljava/nio/file/Path;")) continue;
                    InsnList extra = new InsnList();
                    if (ASSIST.equals(name))
                    {
                        extra.add(new VarInsnNode(Opcodes.ALOAD, 0));
                        extra.add(new FieldInsnNode(Opcodes.GETFIELD, name, "connection",
                            "L" + IbcmdInitializationTransport.NATIVE_CONNECTION.replace('.', '/') + ";"));
                    }
                    else extra.add(new InsnNode(Opcodes.ACONST_NULL));
                    method.instructions.insertBefore(call, extra);
                    String desc = "(L" + LAUNCHER + ";" + call.desc.substring(1);
                    desc = desc.substring(0, desc.indexOf(')')) + "Ljava/lang/Object;)Ljava/nio/file/Path;";
                    method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, TRANSPORT,
                        isFull ? "exportFullXml" : "exportIncrementalXml", desc, false));
                    if (isFull) full++; else incremental++;
                }
            }
            if (full != (CHANGES_JOB.equals(name) ? 0 : 1) || incremental != (ASSIST.equals(name) ? 1 : 0)
                || generations != (NEW_JOB.equals(name) ? 1 : 0)) return null;
            if (NEW_JOB.equals(name) || CHANGES_JOB.equals(name))
            {
                MethodNode run = find(type, "run", "(Lorg/eclipse/core/runtime/IProgressMonitor;)Lorg/eclipse/core/runtime/IStatus;");
                if (run == null) return null;
                run.name = "ibcmdRunNative";
                MethodNode wrapper = new MethodNode(Opcodes.ACC_PROTECTED, "run", run.desc, null, null);
                wrapper.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
                wrapper.instructions.add(new VarInsnNode(Opcodes.ALOAD, 1));
                wrapper.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, IMPORT, "run",
                    "(Lorg/eclipse/core/runtime/jobs/Job;Lorg/eclipse/core/runtime/IProgressMonitor;)Lorg/eclipse/core/runtime/IStatus;", false));
                wrapper.instructions.add(new InsnNode(Opcodes.ARETURN)); type.methods.add(wrapper);
            }
        }
        else if (WIZARD.equals(name))
        {
            MethodNode create = find(type, "createPageControls", "(Lorg/eclipse/swt/widgets/Composite;)V");
            MethodNode finish = find(type, "performFinish", "()Z");
            if (create == null || finish == null) return null;
            int scheduled = 0;
            for (MethodNode method : type.methods)
            {
                for (AbstractInsnNode instruction : method.instructions.toArray())
                {
                    if (instruction instanceof MethodInsnNode call && call.name.equals("schedule") && call.desc.equals("()V")
                        && (NEW_JOB.equals(call.owner) || CHANGES_JOB.equals(call.owner)))
                    {
                        if (!method.desc.equals("(Ljava/util/List;Lorg/eclipse/core/runtime/SubMonitor;)V")) return null;
                        InsnList extra = command(); extra.add(new VarInsnNode(Opcodes.ALOAD, 2));
                        method.instructions.insertBefore(call, extra);
                        method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, IMPORT, "schedule",
                            "(Lorg/eclipse/core/runtime/jobs/Job;Lorg/eclipse/emf/ecore/EObject;Lorg/eclipse/core/runtime/IProgressMonitor;)V", false));
                        scheduled++;
                    }
                }
            }
            if (scheduled != 2) return null;
            InsnList mark = command(); mark.add(new MethodInsnNode(Opcodes.INVOKESTATIC, OPTIONS,
                "markImportGuardInstalled", "(Lorg/eclipse/emf/ecore/EObject;)V", false)); create.instructions.insert(mark);
            for (AbstractInsnNode instruction : create.instructions.toArray())
            {
                if (instruction.getOpcode() != Opcodes.RETURN) continue;
                InsnList hide = new InsnList(); hide.add(new VarInsnNode(Opcodes.ALOAD, 1));
                hide.add(new MethodInsnNode(Opcodes.INVOKESTATIC, IMPORT, "hidePersistentStandalone", "(Lorg/eclipse/swt/widgets/Composite;)V", false));
                create.instructions.insertBefore(instruction, hide);
            }
            InsnList guard = new InsnList(); guard.add(new VarInsnNode(Opcodes.ALOAD, 0)); guard.add(command());
            guard.add(new MethodInsnNode(Opcodes.INVOKESTATIC, IMPORT, "beforeFinish",
                "(Lorg/eclipse/jface/wizard/IWizard;Lorg/eclipse/emf/ecore/EObject;)Z", false));
            LabelNode proceed = new LabelNode(); guard.add(new JumpInsnNode(Opcodes.IFNE, proceed));
            guard.add(new InsnNode(Opcodes.ICONST_0)); guard.add(new InsnNode(Opcodes.IRETURN)); guard.add(proceed);
            guard.add(new FrameNode(Opcodes.F_SAME, 0, null, 0, null)); finish.instructions.insert(guard);
        }
        else if (PAGE.equals(name))
        {
            MethodNode create = find(type, "createPageControlsAfterInfobaseSelection", "(Lorg/eclipse/swt/widgets/Composite;)V");
            if (create == null) return null;
            for (AbstractInsnNode instruction : create.instructions.toArray())
            {
                if (instruction.getOpcode() != Opcodes.RETURN) continue;
                InsnList attach = new InsnList(); attach.add(new VarInsnNode(Opcodes.ALOAD, 1));
                attach.add(new VarInsnNode(Opcodes.ALOAD, 0));
                attach.add(new FieldInsnNode(Opcodes.GETFIELD, PAGE, "associateAfterDeploy", "Lorg/eclipse/swt/widgets/Button;"));
                attach.add(new VarInsnNode(Opcodes.ALOAD, 0)); attach.add(new FieldInsnNode(Opcodes.GETFIELD, PAGE, "importCommand", COMMAND));
                attach.add(new InsnNode(Opcodes.ICONST_0));
                attach.add(new MethodInsnNode(Opcodes.INVOKESTATIC, SUPPORT, "attach",
                    "(Lorg/eclipse/swt/widgets/Composite;Lorg/eclipse/swt/widgets/Button;Lorg/eclipse/emf/ecore/EObject;Z)V", false));
                create.instructions.insertBefore(instruction, attach);
            }
        }
        type.fields.add(new FieldNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, MARKER, "Z", null, 1));
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS); type.accept(writer); return writer.toByteArray();
    }

    private static InsnList command()
    {
        InsnList result = new InsnList(); result.add(new VarInsnNode(Opcodes.ALOAD, 0));
        result.add(new FieldInsnNode(Opcodes.GETFIELD, WIZARD, "importCommand", COMMAND)); return result;
    }

    private static MethodNode find(ClassNode type, String name, String desc)
    {
        return type.methods.stream().filter(m -> m.name.equals(name) && m.desc.equals(desc)).findFirst().orElse(null);
    }
}
