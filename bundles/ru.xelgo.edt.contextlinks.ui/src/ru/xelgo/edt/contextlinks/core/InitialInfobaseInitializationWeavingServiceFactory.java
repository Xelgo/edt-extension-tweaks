package ru.xelgo.edt.contextlinks.core;

import java.util.Map;

import org.eclipse.equinox.service.weaving.ISupplementerRegistry;
import org.eclipse.equinox.service.weaving.IWeavingService;
import org.eclipse.equinox.service.weaving.IWeavingServiceFactory;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.osgi.framework.Bundle;
import org.osgi.framework.wiring.BundleRevision;

/** Narrow hooks: EDT does not run wizardPageFragments for new application creation. */
final class InitialInfobaseInitializationWeavingServiceFactory
    implements IWeavingServiceFactory
{
    static final String BUNDLE = "com._1c.g5.v8.dt.platform.services.ui"; //$NON-NLS-1$
    static final String WIZARD = "com/_1c/g5/v8/dt/internal/platform/services/ui/infobases/deploy/DeployConfigurationWizard"; //$NON-NLS-1$
    static final String MULTI_PAGE = "com/_1c/g5/v8/dt/internal/platform/services/ui/infobases/deploy/MultiDeployConfigurationWizardPage";
    static final String PROGRESS = WIZARD + "$DeployWithProgressOperation";
    static final String PROGRESS_MARKER = "EDT_IBCMD_FOREGROUND_TRANSPORT_V1";
    static final String PAGE = WIZARD + "Page"; //$NON-NLS-1$
    private static final String COMMAND = "Lcom/_1c/g5/v8/dt/platform/services/ui/model/DeployConfigurationCommand;"; //$NON-NLS-1$
    private static final String SUPPORT = "ru/xelgo/edt/contextlinks/core/InitialInfobaseInitializationWizardSupport"; //$NON-NLS-1$
    private static final String OPTIONS = "ru/xelgo/edt/contextlinks/core/InitialInfobaseInitializationOptions"; //$NON-NLS-1$
    private static final String TRANSPORT = "ru/xelgo/edt/contextlinks/core/IbcmdInitializationTransport";
    private static final String CORE_CONNECTION = IbcmdInitializationTransport.NATIVE_CONNECTION.replace('.', '/');
    private static final String LAUNCHER = "com/_1c/g5/v8/dt/platform/services/core/runtimes/execution/IThickClientLauncher";
    private static final String CREATE = "(Lorg/eclipse/swt/widgets/Composite;)V"; //$NON-NLS-1$

    @Override
    public IWeavingService createWeavingService(ClassLoader loader, Bundle bundle, BundleRevision revision,
        ISupplementerRegistry registry)
    {
        return bundle != null && (BUNDLE.equals(bundle.getSymbolicName())
            || "com._1c.g5.v8.dt.platform.services.core".equals(bundle.getSymbolicName()))
                ? new WizardWeavingService() : null;
    }

    static byte[] patch(String name, byte[] bytes)
    {
        if (IbcmdImportWeaving.handles(name))
            return IbcmdImportWeaving.patch(name, bytes);
        if (CORE_CONNECTION.equals(name))
            return patchTransport(bytes);
        if (PROGRESS.equals(name))
            return patchProgress(bytes);
        if (!WIZARD.equals(name) && !PAGE.equals(name) && !MULTI_PAGE.equals(name))
            return null;
        ClassNode type = new ClassNode();
        new ClassReader(bytes).accept(type, 0);
        if (!type.name.equals(name) || !hasField(type, "deployCommand", COMMAND)) //$NON-NLS-1$
            return null;
        if (WIZARD.equals(name))
        {
            MethodNode create = method(type, "createPageControls", CREATE); //$NON-NLS-1$
            MethodNode finish = method(type, "performFinish", "()Z"); //$NON-NLS-1$ //$NON-NLS-2$
            if (create == null || finish == null || alreadyPatched(create))
                return null;
            int dispatched = 0;
            int applications = 0;
            for (MethodNode target : type.methods)
            {
                for (AbstractInsnNode instruction : target.instructions.toArray())
                {
                    if (instruction instanceof MethodInsnNode update && "update".equals(update.name)
                        && "com/e1c/g5/dt/applications/IApplicationManager".equals(update.owner)
                        && update.desc.equals("(Lcom/e1c/g5/dt/applications/IApplication;"
                            + "Lcom/e1c/g5/dt/applications/ApplicationUpdateType;"
                            + "Lcom/e1c/g5/dt/applications/ExecutionContext;Lorg/eclipse/core/runtime/IProgressMonitor;)"
                            + "Lcom/e1c/g5/dt/applications/ApplicationUpdateState;"))
                    {
                        InsnList argument = new InsnList();
                        loadCommand(argument, WIZARD);
                        target.instructions.insertBefore(update, argument);
                        String descriptor = "(L" + update.owner + ";" + update.desc.substring(1);
                        descriptor = descriptor.substring(0, descriptor.indexOf(')'))
                            + "Lorg/eclipse/emf/ecore/EObject;)Lcom/e1c/g5/dt/applications/ApplicationUpdateState;";
                        target.instructions.set(update, new MethodInsnNode(Opcodes.INVOKESTATIC, TRANSPORT,
                            "updateApplication", descriptor, false));
                        applications++;
                    }
                    if (instruction instanceof MethodInsnNode call && "reloadInfobase".equals(call.name)
                        && call.desc.equals("(Lorg/eclipse/core/resources/IProject;"
                            + "Lcom/_1c/g5/v8/dt/platform/services/model/InfobaseReference;"
                            + "Lcom/_1c/g5/v8/dt/platform/services/core/infobases/sync/IInfobaseUpdateCallback;"
                            + "ZLorg/eclipse/core/runtime/IProgressMonitor;)Lorg/eclipse/core/runtime/IStatus;")
                        && "com/_1c/g5/v8/dt/platform/services/core/infobases/sync/IInfobaseSynchronizationManager"
                            .equals(call.owner))
                    {
                        InsnList argument = new InsnList();
                        loadCommand(argument, WIZARD);
                        target.instructions.insertBefore(call, argument);
                        String descriptor = "(L" + call.owner + ";" + call.desc.substring(1);
                        descriptor = descriptor.substring(0, descriptor.indexOf(')'))
                            + "Lorg/eclipse/emf/ecore/EObject;)Lorg/eclipse/core/runtime/IStatus;";
                        target.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, TRANSPORT,
                            "reloadInfobase", descriptor, false));
                        dispatched++;
                    }
                }
            }
            if (dispatched != 1 || applications != 1)
                return null;
            InsnList mark = new InsnList();
            loadCommand(mark, WIZARD);
            mark.add(new MethodInsnNode(Opcodes.INVOKESTATIC, OPTIONS, "markGuardInstalled", //$NON-NLS-1$
                "(Lorg/eclipse/emf/ecore/EObject;)V", false)); //$NON-NLS-1$
            create.instructions.insert(mark);

            InsnList guard = new InsnList();
            guard.add(new VarInsnNode(Opcodes.ALOAD, 0));
            loadCommand(guard, WIZARD);
            guard.add(new MethodInsnNode(Opcodes.INVOKESTATIC, SUPPORT, "beforeFinish", //$NON-NLS-1$
                "(Lorg/eclipse/jface/wizard/IWizard;Lorg/eclipse/emf/ecore/EObject;)Z", false)); //$NON-NLS-1$
            LabelNode proceed = new LabelNode();
            guard.add(new JumpInsnNode(Opcodes.IFNE, proceed));
            guard.add(new InsnNode(Opcodes.ICONST_0));
            guard.add(new InsnNode(Opcodes.IRETURN));
            guard.add(proceed);
            guard.add(new FrameNode(Opcodes.F_SAME, 0, null, 0, null));
            finish.instructions.insert(guard);
        }
        else if (MULTI_PAGE.equals(name))
        {
            MethodNode create = method(type, "createPageControls",
                "(Lorg/eclipse/swt/widgets/Composite;)Lorg/eclipse/swt/widgets/Composite;");
            if (create == null || alreadyPatched(create)
                || !hasField(type, "deployFull", "Lorg/eclipse/swt/widgets/Button;"))
                return null;
            for (AbstractInsnNode instruction : create.instructions.toArray())
            {
                if (instruction.getOpcode() != Opcodes.ARETURN)
                    continue;
                InsnList attach = new InsnList();
                attach.add(new VarInsnNode(Opcodes.ALOAD, 0));
                attach.add(new FieldInsnNode(Opcodes.GETFIELD, MULTI_PAGE, "deployFull", "Lorg/eclipse/swt/widgets/Button;"));
                attach.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "org/eclipse/swt/widgets/Button", "getParent",
                    "()Lorg/eclipse/swt/widgets/Composite;", false));
                attach.add(new VarInsnNode(Opcodes.ALOAD, 0));
                attach.add(new FieldInsnNode(Opcodes.GETFIELD, MULTI_PAGE, "deployFull", "Lorg/eclipse/swt/widgets/Button;"));
                loadCommand(attach, MULTI_PAGE);
                attach.add(new InsnNode(Opcodes.ICONST_0));
                attach.add(new MethodInsnNode(Opcodes.INVOKESTATIC, SUPPORT, "attach",
                    "(Lorg/eclipse/swt/widgets/Composite;Lorg/eclipse/swt/widgets/Button;Lorg/eclipse/emf/ecore/EObject;Z)V", false));
                create.instructions.insertBefore(instruction, attach);
            }
        }
        else
        {
            MethodNode create = method(type, "createPageControlsAfterInfobaseSelection", CREATE); //$NON-NLS-1$
            if (create == null || alreadyPatched(create)
                || !hasField(type, "deployFull", "Lorg/eclipse/swt/widgets/Button;") //$NON-NLS-1$ //$NON-NLS-2$
                || !hasField(type, "isNewApplicationWizard", "Z")) //$NON-NLS-1$ //$NON-NLS-2$
                return null;
            for (AbstractInsnNode instruction = create.instructions.getFirst(); instruction != null;
                instruction = instruction.getNext())
            {
                if (instruction.getOpcode() != Opcodes.RETURN)
                    continue;
                InsnList attach = new InsnList();
                attach.add(new VarInsnNode(Opcodes.ALOAD, 1));
                attach.add(new VarInsnNode(Opcodes.ALOAD, 0));
                attach.add(new FieldInsnNode(Opcodes.GETFIELD, PAGE, "deployFull", //$NON-NLS-1$
                    "Lorg/eclipse/swt/widgets/Button;")); //$NON-NLS-1$
                loadCommand(attach, PAGE);
                attach.add(new VarInsnNode(Opcodes.ALOAD, 0));
                attach.add(new FieldInsnNode(Opcodes.GETFIELD, PAGE, "isNewApplicationWizard", "Z")); //$NON-NLS-1$ //$NON-NLS-2$
                attach.add(new MethodInsnNode(Opcodes.INVOKESTATIC, SUPPORT, "attach", //$NON-NLS-1$
                    "(Lorg/eclipse/swt/widgets/Composite;Lorg/eclipse/swt/widgets/Button;Lorg/eclipse/emf/ecore/EObject;Z)V", //$NON-NLS-1$
                    false));
                create.instructions.insertBefore(instruction, attach);
            }
        }
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        type.accept(writer);
        return writer.toByteArray();
    }

    private static byte[] patchProgress(byte[] bytes)
    {
        ClassNode type = new ClassNode();
        new ClassReader(bytes).accept(type, 0);
        if (!PROGRESS.equals(type.name) || hasField(type, PROGRESS_MARKER, "Z")
            || !hasField(type, "this$0", "L" + WIZARD + ";"))
            return null;
        int changed = 0;
        for (MethodNode method : type.methods)
        {
            for (AbstractInsnNode instruction : method.instructions.toArray())
            {
                if (instruction instanceof FieldInsnNode field && field.getOpcode() == Opcodes.GETFIELD
                    && WIZARD.equals(field.owner) && "isNewApplicationWizard".equals(field.name)
                    && "Z".equals(field.desc) && (method.access & Opcodes.ACC_STATIC) == 0)
                {
                    InsnList argument = new InsnList();
                    argument.add(new VarInsnNode(Opcodes.ALOAD, 0));
                    argument.add(new FieldInsnNode(Opcodes.GETFIELD, PROGRESS, "this$0", "L" + WIZARD + ";"));
                    argument.add(new FieldInsnNode(Opcodes.GETFIELD, WIZARD, "deployCommand", COMMAND));
                    argument.add(new MethodInsnNode(Opcodes.INVOKESTATIC, OPTIONS, "useForeground",
                        "(ZLorg/eclipse/emf/ecore/EObject;)Z", false));
                    method.instructions.insert(field, argument);
                    changed++;
                }
            }
        }
        if (changed != 1)
            return null;
        type.fields.add(new FieldNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL,
            PROGRESS_MARKER, "Z", null, 1));
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        type.accept(writer);
        return writer.toByteArray();
    }

    private static byte[] patchTransport(byte[] bytes)
    {
        ClassNode type = new ClassNode();
        new ClassReader(bytes).accept(type, 0);
        int changed = 0;
        for (MethodNode method : type.methods)
        {
            for (AbstractInsnNode instruction : method.instructions.toArray())
            {
                if (instruction instanceof MethodInsnNode call && LAUNCHER.equals(call.owner)
                    && "importFullXmlToInfobase".equals(call.name)
                    && (method.access & Opcodes.ACC_STATIC) == 0
                    && call.desc.equals("(Lcom/_1c/g5/v8/dt/platform/services/core/runtimes/execution/ILaunchableRuntimeComponent;"
                        + "Lcom/_1c/g5/v8/dt/platform/services/model/InfobaseReference;"
                        + "Lcom/_1c/g5/v8/dt/platform/services/core/runtimes/execution/ConfigurationFilesFormat;"
                        + "Lcom/_1c/g5/v8/dt/platform/services/core/runtimes/execution/RuntimeExecutionArguments;Ljava/nio/file/Path;)Z"))
                {
                    method.instructions.insertBefore(call, new VarInsnNode(Opcodes.ALOAD, 0));
                    String descriptor = "(L" + LAUNCHER + ";" + call.desc.substring(1);
                    descriptor = descriptor.substring(0, descriptor.indexOf(')'))
                        + "Ljava/lang/Object;)Z";
                    method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, TRANSPORT,
                        "importFullXml", descriptor, false));
                    changed++;
                }
            }
        }
        if (changed != 1)
            return null;
        type.fields.add(new FieldNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL,
            IbcmdInitializationTransport.TRANSPORT_MARKER, "Z", null, 1));
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        type.accept(writer);
        return writer.toByteArray();
    }

    private static void loadCommand(InsnList instructions, String owner)
    {
        instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        instructions.add(new FieldInsnNode(Opcodes.GETFIELD, owner, "deployCommand", COMMAND)); //$NON-NLS-1$
    }

    private static boolean hasField(ClassNode type, String name, String descriptor)
    {
        return type.fields.stream().anyMatch(field -> name.equals(field.name) && descriptor.equals(field.desc));
    }

    private static MethodNode method(ClassNode type, String name, String descriptor)
    {
        return type.methods.stream().filter(value -> name.equals(value.name) && descriptor.equals(value.desc))
            .findFirst().orElse(null);
    }

    private static boolean alreadyPatched(MethodNode method)
    {
        for (AbstractInsnNode instruction : method.instructions)
        {
            if (instruction instanceof MethodInsnNode call && (SUPPORT.equals(call.owner) || OPTIONS.equals(call.owner)))
                return true;
        }
        return false;
    }

    private static final class WizardWeavingService implements IWeavingService
    {
        @Override
        public byte[] preProcess(String name, byte[] bytes, ClassLoader loader)
        {
            return patch(name == null ? null : name.replace('.', '/'), bytes);
        }

        @Override
        public String getKey()
        {
            return "ru.xelgo.edt.contextlinks.initialInfobaseInitialization.v7"; //$NON-NLS-1$
        }

        @Override
        public void flushGeneratedClasses(ClassLoader loader)
        {
        }

        @Override
        public boolean generatedClassesExistFor(ClassLoader loader, String name)
        {
            return false;
        }

        @Override
        public Map<String, byte[]> getGeneratedClassesFor(String name)
        {
            return Map.of();
        }
    }
}
