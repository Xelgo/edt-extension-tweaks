package ru.xelgo.edt.contextlinks.core;

import static org.junit.Assert.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipFile;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.impl.DynamicEObjectImpl;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.jface.wizard.IWizard;
import org.eclipse.jface.wizard.IWizardContainer;
import org.junit.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;

public class InitialInfobaseInitializationWizardTest
{
    @Test
    public void initializationClassesLinkToThePackagedMethodSignatures() throws Exception
    {
        // JVM verification alone does not resolve method references in unexecuted wizard branches.
        // Read the actual runtime artifact so an incremental build cannot hide stale callers.
        Class<?>[] entryPoints = {InitialInfobaseInitializationWizardSupport.class,
            ru.xelgo.edt.contextlinks.ui.SqlInitializationSettingsControl.class,
            IbcmdInitializationTransport.class, IbcmdImportSupport.class};
        for (Class<?> entryPoint : entryPoints)
        {
            ClassNode caller = new ClassNode();
            try (var bytes = entryPoint.getResourceAsStream("/" + entryPoint.getName().replace('.', '/') + ".class"))
            {
                assertNotNull(bytes);
                new ClassReader(bytes).accept(caller, 0);
            }
            for (var method : caller.methods)
            {
                for (var instruction : method.instructions)
                {
                    if (!(instruction instanceof org.objectweb.asm.tree.MethodInsnNode call)
                        || !call.owner.startsWith("ru/xelgo/edt/contextlinks/") || call.name.equals("<init>"))
                        continue;
                    Class<?> owner = Class.forName(call.owner.replace('/', '.'), false, entryPoint.getClassLoader());
                    assertTrue(caller.name + "." + method.name + " references missing " + call.owner + "."
                        + call.name + call.desc, resolvesMethod(owner, call.name, call.desc));
                }
            }
        }
    }

    private static boolean resolvesMethod(Class<?> owner, String name, String descriptor)
    {
        if (owner == null)
            return false;
        for (var method : owner.getDeclaredMethods())
        {
            if (method.getName().equals(name) && org.objectweb.asm.Type.getMethodDescriptor(method).equals(descriptor))
                return true;
        }
        for (Class<?> implemented : owner.getInterfaces())
        {
            if (resolvesMethod(implemented, name, descriptor))
                return true;
        }
        return resolvesMethod(owner.getSuperclass(), name, descriptor);
    }

    @Test
    public void selectedAutonomousModeRefusesFinishWithoutAValidServerTarget()
    {
        Display display = new Display();
        Shell shell = new Shell(display);
        try
        {
            EObject command = command(true);
            InitialInfobaseInitializationOptions.markGuardInstalled(command);
            InitialInfobaseInitializationOptions.find(command).setSelected(true, true);
            IWizardContainer container = (IWizardContainer)Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {IWizardContainer.class}, (proxy, method, arguments) ->
                    method.getName().equals("getShell") ? shell : null);
            IWizard wizard = (IWizard)Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {IWizard.class}, (proxy, method, arguments) ->
                    method.getName().equals("getContainer") ? container : null);
            display.timerExec(100, () -> {
                for (Shell dialog : display.getShells())
                {
                    if (dialog != shell)
                        dialog.close();
                }
            });
            assertFalse(InitialInfobaseInitializationWizardSupport.beforeFinish(wizard, command));
            assertTrue(InitialInfobaseInitializationOptions.find(command).isSelected(command));
        }
        finally
        {
            shell.dispose();
            display.dispose();
        }
    }

    @Test
    public void fullLoadGatesSelectionAndProgrammaticChangesResetIt()
    {
        Display display = new Display();
        Shell shell = new Shell(display);
        try
        {
            shell.setLayout(new GridLayout(4, false));
            EObject command = command(false);
            InitialInfobaseInitializationOptions.markGuardInstalled(command);
            Button full = new Button(shell, SWT.CHECK);
            GridData layout = new GridData();
            layout.horizontalSpan = 4;
            full.setLayoutData(layout);
            Button restructure = new Button(shell, SWT.CHECK);
            InitialInfobaseInitializationWizardSupport.attach(shell, full, command, true);
            assertEquals(5, shell.getChildren().length);
            Button option = (Button)shell.getChildren()[1];
            assertSame(restructure, shell.getChildren()[4]);
            assertEquals(4, ((GridData)option.getLayoutData()).horizontalSpan);
            Button removeSupport = (Button)shell.getChildren()[2];
            assertEquals("Снять с поддержки при загрузке", removeSupport.getText());
            assertFalse(removeSupport.getEnabled()); assertFalse(removeSupport.getSelection());
            assertFalse(option.getEnabled());
            assertFalse(option.getSelection());

            setFullLoad(command, true);
            full.setSelection(true);
            assertTrue(option.getEnabled());
            option.setSelection(true);
            option.notifyListeners(SWT.Selection, new Event());
            assertTrue(InitialInfobaseInitializationOptions.find(command).isSelected(command));
            assertTrue(removeSupport.getEnabled()); assertFalse(removeSupport.getSelection());
            removeSupport.setSelection(true); removeSupport.notifyListeners(SWT.Selection, new Event());
            assertTrue(InitialInfobaseInitializationOptions.find(command).shouldRemoveSupport(command));

            // Simulate the native event arriving before EMF databinding.
            full.setSelection(false);
            full.notifyListeners(SWT.Selection, new Event());
            assertFalse(option.getEnabled());
            assertFalse(option.getSelection());
            assertFalse(removeSupport.getEnabled()); assertFalse(removeSupport.getSelection());
            assertFalse(InitialInfobaseInitializationOptions.find(command).shouldRemoveSupport(command));
            setFullLoad(command, false);
            setFullLoad(command, true);
            assertTrue(option.getEnabled());
            assertFalse(option.getSelection());
            assertTrue(InitialInfobaseInitializationWizardSupport.beforeFinish(null, command));

            option.setSelection(true);
            option.notifyListeners(SWT.Selection, new Event());
            setFullLoad(command, false);
            setFullLoad(command, true);
            assertFalse(option.getSelection());

            InitialInfobaseInitializationWizardSupport.attach(shell, full, command, true);
            assertEquals(5, shell.getChildren().length);
            option.dispose();
            assertTrue(command.eAdapters().isEmpty());
        }
        finally
        {
            shell.dispose();
            display.dispose();
        }
    }

    @Test
    public void updateWizardRequiresTheFinishGuardAndOneCheckedServerApplication()
    {
        Display display = new Display();
        Shell shell = new Shell(display);
        try
        {
            shell.setLayout(new GridLayout());
            EObject command = applicationCommand(true);
            Button full = new Button(shell, SWT.CHECK);
            InitialInfobaseInitializationWizardSupport.attach(shell, full, command, false);
            assertEquals(1, shell.getChildren().length);
            InitialInfobaseInitializationOptions.markGuardInstalled(command);
            InitialInfobaseInitializationWizardSupport.attach(shell, full, command, false);
            assertEquals(4, shell.getChildren().length);
            Button autonomous = (Button)shell.getChildren()[1];
            assertFalse(autonomous.getEnabled());
            var descriptions = (java.util.List<EObject>)command.eGet(command.eClass().getEStructuralFeature("applicationDescriptions"));
            var first = serverInfobase("First");
            descriptions.add(applicationDescription(command, first));
            assertSame(first, InfobaseInitializationModel.infobase(command));
            assertTrue(autonomous.getEnabled());
            setFullLoad(command, false);
            assertFalse(autonomous.getEnabled());
            setFullLoad(command, true);
            assertTrue(autonomous.getEnabled());
            var options = InitialInfobaseInitializationOptions.find(command);
            options.setSelected(true, true);
            descriptions.add(applicationDescription(command, serverInfobase("Second")));
            assertNull(InfobaseInitializationModel.infobase(command));
            assertFalse(autonomous.getEnabled());
            assertFalse(options.isSelected(command));
            descriptions.remove(1);
            assertTrue(autonomous.getEnabled());
            assertFalse(autonomous.getSelection());
            descriptions.clear();
            assertFalse(autonomous.getEnabled());
            EObject anotherCommand = command(true);
            assertNull(InitialInfobaseInitializationOptions.find(anotherCommand));
        }
        finally
        {
            shell.dispose();
            display.dispose();
        }
    }

    @Test
    public void supportRemovalChoiceResetsOnTargetChangeAndAutonomousModeOff() throws Exception
    {
        Display display = new Display(); Shell shell = new Shell(display);
        try
        {
            shell.setLayout(new GridLayout());
            EObject command = applicationCommand(true);
            var ib = serverInfobase("File");
            var connection = com._1c.g5.v8.dt.platform.services.model.ModelFactory.eINSTANCE.createFileConnectionString();
            connection.setFile("C:/scratch/first"); ib.setConnectionString(connection);
            var descriptions = (java.util.List<EObject>)command.eGet(command.eClass().getEStructuralFeature("applicationDescriptions"));
            descriptions.add(applicationDescription(command, ib));
            InitialInfobaseInitializationOptions.markGuardInstalled(command);
            Button full = new Button(shell, SWT.CHECK);
            InitialInfobaseInitializationWizardSupport.attach(shell, full, command, false, this::memoryStore);
            Button autonomous = (Button)shell.getChildren()[1];
            Button removeSupport = (Button)shell.getChildren()[2];
            var options = InitialInfobaseInitializationOptions.find(command);
            assertFalse(removeSupport.getSelection()); assertFalse(options.shouldRemoveSupport(command));
            autonomous.setSelection(true); autonomous.notifyListeners(SWT.Selection, new Event());
            removeSupport.setSelection(true); removeSupport.notifyListeners(SWT.Selection, new Event());
            assertTrue(options.shouldRemoveSupport(command));
            var second = org.eclipse.emf.ecore.util.EcoreUtil.copy(ib);
            second.setUuid(java.util.UUID.randomUUID());
            ((com._1c.g5.v8.dt.platform.services.model.FileConnectionString)second.getConnectionString()).setFile("C:/scratch/second");
            descriptions.set(0, applicationDescription(command, second));
            assertFalse(removeSupport.getSelection()); assertFalse(options.shouldRemoveSupport(command));
            removeSupport.setSelection(true); removeSupport.notifyListeners(SWT.Selection, new Event());
            assertTrue(options.shouldRemoveSupport(command));
            autonomous.setSelection(false); autonomous.notifyListeners(SWT.Selection, new Event());
            assertFalse(removeSupport.getEnabled()); assertFalse(removeSupport.getSelection());
            autonomous.setSelection(true); autonomous.notifyListeners(SWT.Selection, new Event());
            assertFalse(removeSupport.getSelection()); assertFalse(options.shouldRemoveSupport(command));
        }
        finally { shell.dispose(); display.dispose(); }
    }

    @Test
    public void patchedNativeWizardPageAndTransportPassJvmVerification() throws Exception
    {
        Map<String, byte[]> patched = new HashMap<>();
        Path plugins = Path.of(System.getProperty("edt.plugins"));
        Path jar;
        try (var files = Files.list(plugins))
        {
            jar = files.filter(path -> path.getFileName().toString()
                .startsWith("com._1c.g5.v8.dt.platform.services.ui_")).findFirst().orElseThrow();
        }
        try (ZipFile zip = new ZipFile(jar.toFile()))
        {
            for (String type : new String[] {InitialInfobaseInitializationWeavingServiceFactory.WIZARD,
                InitialInfobaseInitializationWeavingServiceFactory.PAGE,
                InitialInfobaseInitializationWeavingServiceFactory.MULTI_PAGE,
                InitialInfobaseInitializationWeavingServiceFactory.PROGRESS,
                IbcmdImportWeaving.WIZARD, IbcmdImportWeaving.PAGE, IbcmdImportWeaving.NEW_JOB, IbcmdImportWeaving.CHANGES_JOB})
            {
                byte[] original = zip.getInputStream(zip.getEntry(type + ".class")).readAllBytes();
                byte[] result = InitialInfobaseInitializationWeavingServiceFactory.patch(type, original);
                assertNotNull(type, result);
                assertNull(InitialInfobaseInitializationWeavingServiceFactory.patch(type, result));
                patched.put(type.replace('/', '.'), result);
                if (type.equals(InitialInfobaseInitializationWeavingServiceFactory.WIZARD))
                {
                    ClassNode changed = new ClassNode();
                    new ClassReader(original).accept(changed, 0);
                    changed.methods.removeIf(method -> method.name.equals("performFinish"));
                    ClassWriter writer = new ClassWriter(0);
                    changed.accept(writer);
                    assertNull(InitialInfobaseInitializationWeavingServiceFactory.patch(type, writer.toByteArray()));
                }
            }
        }
        Path coreJar;
        try (var files = Files.list(plugins))
        {
            coreJar = files.filter(path -> path.getFileName().toString()
                .startsWith("com._1c.g5.v8.dt.platform.services.core_")).findFirst().orElseThrow();
        }
        String connection = IbcmdInitializationTransport.NATIVE_CONNECTION;
        try (ZipFile zip = new ZipFile(coreJar.toFile()))
        {
            byte[] original = zip.getInputStream(zip.getEntry(connection.replace('.', '/') + ".class")).readAllBytes();
            byte[] result = InitialInfobaseInitializationWeavingServiceFactory.patch(connection.replace('.', '/'), original);
            assertNotNull(result);
            assertNull(InitialInfobaseInitializationWeavingServiceFactory.patch(connection.replace('.', '/'), result));
            patched.put(connection, result);
            for (String name : new String[] {IbcmdImportWeaving.ASSIST, IbcmdImportWeaving.OPERATION})
            {
                byte[] source = zip.getInputStream(zip.getEntry(name + ".class")).readAllBytes();
                byte[] changed = InitialInfobaseInitializationWeavingServiceFactory.patch(name, source);
                assertNotNull(name, changed);
                assertNull(InitialInfobaseInitializationWeavingServiceFactory.patch(name, changed));
                patched.put(name.replace('/', '.'), changed);
            }
        }
        ClassLoader loader = new ClassLoader(getClass().getClassLoader())
        {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException
            {
                synchronized (getClassLoadingLock(name))
                {
                    byte[] bytes = patched.get(name);
                    if (bytes == null)
                        return super.loadClass(name, resolve);
                    Class<?> result = findLoadedClass(name);
                    if (result == null)
                        result = defineClass(name, bytes, 0, bytes.length);
                    if (resolve)
                        resolveClass(result);
                    return result;
                }
            }
        };
        for (String type : patched.keySet())
            assertTrue(Class.forName(type, false, loader).getDeclaredMethods().length > 0);
    }

    private static final java.util.concurrent.atomic.AtomicInteger FOREGROUND_UPDATES =
        new java.util.concurrent.atomic.AtomicInteger();

    public static org.eclipse.jface.resource.ImageDescriptor noNativeImage(String key)
    {
        return null;
    }

    public static org.eclipse.core.runtime.IStatus recordForegroundUpdate()
    {
        FOREGROUND_UPDATES.incrementAndGet();
        return org.eclipse.core.runtime.Status.OK_STATUS;
    }

    @Test
    public void selectedIbcmdUpdateExecutesInsideNativeWizardInsteadOfSchedulingBackgroundJob() throws Exception
    {
        Map<String, byte[]> classes = new HashMap<>();
        Path uiJar;
        try (var files = Files.list(Path.of(System.getProperty("edt.plugins"))))
        {
            uiJar = files.filter(path -> path.getFileName().toString()
                .startsWith("com._1c.g5.v8.dt.platform.services.ui_")).findFirst().orElseThrow();
        }
        String wizardName = InitialInfobaseInitializationWeavingServiceFactory.WIZARD;
        String progressName = InitialInfobaseInitializationWeavingServiceFactory.PROGRESS;
        try (ZipFile zip = new ZipFile(uiJar.toFile()))
        {
            String messages = wizardName.substring(0, wizardName.lastIndexOf('/') + 1) + "Messages";
            classes.put(messages.replace('/', '.'), zip.getInputStream(zip.getEntry(messages + ".class")).readAllBytes());
            for (String name : new String[] {wizardName, progressName})
            {
                byte[] original = zip.getInputStream(zip.getEntry(name + ".class")).readAllBytes();
                if (name.equals(wizardName))
                {
                    // Keep EDT's actual foreground/background decision and replace only the database work.
                    ClassNode fixture = new ClassNode(); new ClassReader(original).accept(fixture, 0);
                    var deploy = fixture.methods.stream().filter(method -> method.name.equals("deployApplications"))
                        .findFirst().orElseThrow();
                    deploy.instructions.clear(); deploy.tryCatchBlocks.clear();
                    if (deploy.localVariables != null) deploy.localVariables.clear();
                    deploy.instructions.add(new org.objectweb.asm.tree.MethodInsnNode(org.objectweb.asm.Opcodes.INVOKESTATIC,
                        getClass().getName().replace('.', '/'), "recordForegroundUpdate",
                        "()Lorg/eclipse/core/runtime/IStatus;", false));
                    deploy.instructions.add(new org.objectweb.asm.tree.InsnNode(org.objectweb.asm.Opcodes.ARETURN));
                    deploy.maxLocals = 3; deploy.maxStack = 1;
                    // Native UI image registries are unavailable outside an OSGi workbench.
                    for (var constructor : fixture.methods)
                    {
                        if (!constructor.name.equals("<init>")) continue;
                        for (var instruction : constructor.instructions.toArray())
                        {
                            if (instruction instanceof org.objectweb.asm.tree.MethodInsnNode image
                                && image.owner.equals("com/_1c/g5/v8/dt/platform/services/ui/PlatformServicesUiPlugin")
                                && image.name.equals("getImageDescriptor"))
                                constructor.instructions.set(image, new org.objectweb.asm.tree.MethodInsnNode(
                                    org.objectweb.asm.Opcodes.INVOKESTATIC, getClass().getName().replace('.', '/'),
                                    "noNativeImage", image.desc, false));
                        }
                    }
                    ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS); fixture.accept(writer);
                    original = writer.toByteArray();
                }
                byte[] patched = InitialInfobaseInitializationWeavingServiceFactory.patch(name, original);
                assertNotNull(patched); classes.put(name.replace('/', '.'), patched);
            }
        }
        ClassLoader loader = new ClassLoader(getClass().getClassLoader())
        {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException
            {
                synchronized (getClassLoadingLock(name))
                {
                    byte[] bytes = classes.get(name);
                    if (bytes == null) return super.loadClass(name, resolve);
                    Class<?> result = findLoadedClass(name);
                    if (result == null) result = defineClass(name, bytes, 0, bytes.length);
                    if (resolve) resolveClass(result);
                    return result;
                }
            }
        };
        Display display = new Display(); Shell shell = new Shell(display);
        try
        {
            Class<?> wizardType = loader.loadClass(wizardName.replace('/', '.'));
            Object wizard = wizardType.getConstructor().newInstance();
            var commandField = wizardType.getDeclaredField("deployCommand"); commandField.setAccessible(true);
            EObject command = com._1c.g5.v8.dt.platform.services.ui.model.ModelFactory.eINSTANCE.createDeployConfigurationCommand();
            commandField.set(wizard, command);
            setFullLoad(command, true);
            InitialInfobaseInitializationOptions.markGuardInstalled(command);
            var options = InitialInfobaseInitializationOptions.find(command); options.setSelected(true, true);
            assertTrue(InitialInfobaseInitializationOptions.useForeground(false, command));
            var multi = wizardType.getDeclaredField("isMultiDeployPage"); multi.setAccessible(true); multi.setBoolean(wizard, true);
            Class<?> progressType = loader.loadClass(progressName.replace('/', '.'));
            assertTrue(InitialInfobaseInitializationWizardSupport.hasForegroundHook(progressType));
            var constructor = progressType.getDeclaredConstructor(wizardType, Shell.class); constructor.setAccessible(true);
            Object operation = constructor.newInstance(wizard, shell);
            var execute = progressType.getDeclaredMethod("lambda$1", Shell.class, java.util.List.class,
                org.eclipse.core.runtime.SubMonitor.class); execute.setAccessible(true);
            FOREGROUND_UPDATES.set(0);
            execute.invoke(operation, shell, java.util.List.of(), org.eclipse.core.runtime.SubMonitor.convert(
                new org.eclipse.core.runtime.NullProgressMonitor(), 20));
            assertEquals(1, FOREGROUND_UPDATES.get());
            options.setSelected(false, true);
            assertFalse(InitialInfobaseInitializationOptions.useForeground(false, command));
            assertTrue(InitialInfobaseInitializationOptions.useForeground(true, command));
        }
        finally { shell.dispose(); display.dispose(); }
    }

    @Test
    public void sqlSettingsRestoreByInfobaseAndWindowsAuthenticationClearsCredentials() throws Exception
    {
        Display display = new Display();
        Shell shell = new Shell(display);
        try
        {
            shell.setLayout(new GridLayout());
            var entries = new HashMap<String, String>();
            var encrypted = new HashMap<String, Boolean>();
            var store = memoryStore(entries, encrypted);
            var infobase = com._1c.g5.v8.dt.platform.services.model.ModelFactory.eINSTANCE.createInfobaseReference();
            infobase.setUuid(java.util.UUID.randomUUID());
            var connection = com._1c.g5.v8.dt.platform.services.model.ModelFactory.eINSTANCE.createServerConnectionString();
            connection.setServer("cluster:1541"); connection.setReference("OneCName");
            infobase.setConnectionString(connection);
            String identity = InfobaseInitializationModel.identity(infobase);
            try (var profile = new SqlInitializationProfile("sqlhost", "SavedSqlName", "MSSQLServer", false,
                "SqlLogin".toCharArray(), "private-password".toCharArray(), "cluster:1540", "", new char[0]))
            {
                var values = profile.properties(); values.setProperty("identity", identity);
                store.write(SqlInitializationSecureStore.key(identity), "profile", values);
            }
            assertTrue(encrypted.get("profile"));
            var anchor = new Button(shell, SWT.CHECK);
            var control = new ru.xelgo.edt.contextlinks.ui.SqlInitializationSettingsControl(shell, anchor, 1, () -> store);
            control.select(infobase);
            try (var restored = control.capture())
            {
                assertEquals("SavedSqlName", restored.database);
                assertEquals("SqlLogin", restored.user());
                assertArrayEquals("private-password".toCharArray(), restored.password());
            }
            var group = (org.eclipse.swt.widgets.Group)shell.getChildren()[1];
            for (var child : group.getChildren())
            {
                if (child instanceof org.eclipse.swt.widgets.Text text && text.getText().equals("SavedSqlName"))
                    text.setText("");
                if (child instanceof Button button && button.getText().startsWith("Подключаться к SQL Server"))
                {
                    button.setSelection(true); button.notifyListeners(SWT.Selection, new Event());
                }
            }
            try (var captured = control.capture())
            {
                assertEquals("OneCName", captured.database);
                assertTrue(captured.integrated);
                assertEquals("", captured.user()); assertEquals(0, captured.password().length);
            }
            var second = org.eclipse.emf.ecore.util.EcoreUtil.copy(infobase);
            second.setUuid(java.util.UUID.randomUUID());
            ((com._1c.g5.v8.dt.platform.services.model.ServerConnectionString)second.getConnectionString()).setReference("SecondRef");
            control.select(second);
            try (var captured = control.capture())
            {
                assertEquals("SecondRef", captured.database);
                assertTrue(captured.integrated);
                assertEquals("", captured.user()); assertEquals(0, captured.password().length);
            }
            encrypted.put("profile", false);
            try
            {
                store.read(SqlInitializationSecureStore.key(identity), "profile");
                fail("Plaintext SQL credentials must never be accepted");
            }
            catch (java.io.IOException expected) { }
        }
        finally { shell.dispose(); display.dispose(); }
    }

    private SqlInitializationSecureStore memoryStore(Map<String, String> entries, Map<String, Boolean> encrypted)
    {
        var node = (org.eclipse.equinox.security.storage.ISecurePreferences)Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[] {org.eclipse.equinox.security.storage.ISecurePreferences.class},
            (proxy, method, args) -> {
                switch (method.getName())
                {
                    case "nodeExists": return true;
                    case "node": return proxy;
                    case "keys": return entries.keySet().toArray(String[]::new);
                    case "isEncrypted": return encrypted.getOrDefault((String)args[0], false);
                    case "get": return entries.get(args[0]);
                    case "put": entries.put((String)args[0], (String)args[1]);
                        encrypted.put((String)args[0], (Boolean)args[2]); return null;
                    case "remove": entries.remove(args[0]); return null;
                    case "flush": return null;
                    default: throw new UnsupportedOperationException(method.getName());
                }
            });
        return new SqlInitializationSecureStore(node);
    }

    private SqlInitializationSecureStore memoryStore()
    {
        return memoryStore(new HashMap<>(), new HashMap<>());
    }

    @Test
    public void readWizardSelectionDoesNotDependOnFullLoadOrApplicationAssociation() throws Exception
    {
        Path directory = Files.createTempDirectory("edt-read-wizard-test-");
        Files.write(directory.resolve("1Cv8.1CD"), new byte[0]);
        Display display = new Display(); Shell shell = new Shell(display);
        try
        {
            shell.setLayout(new GridLayout());
            var command = com._1c.g5.v8.dt.platform.services.ui.model.ModelFactory.eINSTANCE.createImportConfigurationCommand();
            var description = com._1c.g5.v8.dt.platform.services.ui.model.ModelFactory.eINSTANCE.createInfobaseAccessDescription();
            var ib = serverInfobase("ReadProbe");
            var file = com._1c.g5.v8.dt.platform.services.model.ModelFactory.eINSTANCE.createFileConnectionString();
            file.setFile(directory.toString()); ib.setConnectionString(file); description.setInfobase(ib); command.setDescription(description);
            InitialInfobaseInitializationOptions.markImportGuardInstalled(command);
            Button associate = new Button(shell, SWT.CHECK);
            InitialInfobaseInitializationWizardSupport.attach(shell, associate, command, false, this::memoryStore);
            Button option = (Button)shell.getChildren()[1];
            assertTrue(option.getEnabled()); option.setSelection(true); option.notifyListeners(SWT.Selection, new Event());
            var options = InitialInfobaseInitializationOptions.find(command);
            assertTrue(options.isReadMode()); assertTrue(options.isSelected(command));
            options.setRemoveSupport(true); assertFalse(options.shouldRemoveSupport(command));
            for (var child : shell.getChildren())
                if (child instanceof Button button) assertNotEquals("Снять с поддержки при загрузке", button.getText());
            assertFalse(command.isAssociateAfterImport());
            try (var profile = options.settings().capture()) { assertTrue(profile.isFile()); assertNull(profile.validate()); }
        }
        finally { shell.dispose(); display.dispose(); Files.delete(directory.resolve("1Cv8.1CD")); Files.delete(directory); }
    }

    @Test
    public void backgroundReadOwnsItsProfileAfterWizardDisposal() throws Exception
    {
        EObject command = command(false); InitialInfobaseInitializationOptions.markImportGuardInstalled(command);
        var options = InitialInfobaseInitializationOptions.find(command); options.setSelected(true, false);
        options.configure(new SqlInitializationProfile("localhost", "Lab", "MSSQLServer", false,
            "Login".toCharArray(), "Password".toCharArray(), "", "", new char[0], true), "read-identity");
        var background = options.copyForBackgroundRead(); options.clearProfile();
        try
        {
            assertTrue(background.isSelected(command)); assertEquals("read-identity", background.identity());
            assertEquals("Login", background.profile().user());
            assertArrayEquals("Password".toCharArray(), background.profile().password());
            assertNull(background.settings());
        }
        finally { background.clearProfile(); }
    }

    @Test
    public void unselectedReadModeDelegatesToTheNativeExport() throws Exception
    {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var launcher = (com._1c.g5.v8.dt.platform.services.core.runtimes.execution.IThickClientLauncher)Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[] {com._1c.g5.v8.dt.platform.services.core.runtimes.execution.IThickClientLauncher.class},
            (proxy, method, args) -> { calls.incrementAndGet(); return Path.of("native-export"); });
        var ib = serverInfobase("Native");
        var format = com._1c.g5.v8.dt.platform.services.core.runtimes.execution.ConfigurationFilesFormat.HIERARCHICAL;
        var kind = com._1c.g5.v8.dt.platform.services.core.runtimes.execution.ConfigurationFilesKind.PLAIN_FILES;
        assertEquals(Path.of("native-export"), IbcmdInitializationTransport.exportFullXml(launcher, null, ib, format, kind, null, null, null));
        assertEquals(Path.of("native-export"), IbcmdInitializationTransport.exportIncrementalXml(launcher, null, ib, format, kind, null, null, java.util.List.of(), null));
        assertEquals(2, calls.get());
    }

    @Test
    public void fileTargetOnlyDisplaysAndRestoresInfobaseCredentials() throws Exception
    {
        Path directory = Files.createTempDirectory("edt-file-settings-test-");
        Files.write(directory.resolve("1Cv8.1CD"), new byte[0]);
        Display display = new Display();
        Shell shell = new Shell(display);
        try
        {
            shell.setLayout(new GridLayout());
            var infobase = com._1c.g5.v8.dt.platform.services.model.ModelFactory.eINSTANCE.createInfobaseReference();
            infobase.setUuid(java.util.UUID.randomUUID());
            var connection = com._1c.g5.v8.dt.platform.services.model.ModelFactory.eINSTANCE.createFileConnectionString();
            connection.setFile(directory.toString()); infobase.setConnectionString(connection);
            assertTrue(InfobaseInitializationModel.isFile(infobase));
            assertTrue(InfobaseInitializationModel.isSupported(infobase));
            var anchor = new Button(shell, SWT.CHECK);
            var store = memoryStore();
            var control = new ru.xelgo.edt.contextlinks.ui.SqlInitializationSettingsControl(shell, anchor, 1, () -> store);
            control.select(infobase); control.show(true);
            var group = (org.eclipse.swt.widgets.Group)shell.getChildren()[1];
            int fields = 0;
            for (var child : group.getChildren())
            {
                if (child instanceof org.eclipse.swt.widgets.Text text && !((GridData)child.getLayoutData()).exclude)
                    text.setText(++fields == 1 ? "User1C" : "Password1C");
                if (child instanceof Button button && !((GridData)child.getLayoutData()).exclude)
                    assertTrue(button.getText().startsWith("Сохранить реквизиты"));
            }
            assertEquals(2, fields);
            try (var profile = control.capture())
            {
                assertTrue(profile.isFile()); assertFalse(profile.unsafe);
                assertEquals(directory.toString(), profile.database);
                assertNull(profile.validate()); control.save(profile);
            }
            control.select(null);
            control.select(infobase);
            try (var restored = control.capture())
            {
                assertEquals("User1C", restored.infobaseUser());
                assertEquals("Password1C", restored.infobasePassword());
                assertEquals("", restored.user());
                assertEquals("", restored.clusterUser);
            }
        }
        finally
        {
            shell.dispose(); display.dispose();
            Files.delete(directory.resolve("1Cv8.1CD")); Files.delete(directory);
        }
    }

    @Test
    public void unsafeDefaultDoesNotRequireClusterCredentialsAndSavedSafeModeSurvives() throws Exception
    {
        var values = new java.util.Properties();
        values.setProperty("server", "localhost"); values.setProperty("database", "Lab");
        values.setProperty("integrated", "true");
        try (var defaults = SqlInitializationProfile.from(values))
        {
            assertTrue(defaults.unsafe); assertNull(defaults.validate());
            assertEquals("", defaults.agentAddress); assertEquals("", defaults.clusterPassword());
            try (var copy = defaults.copy()) { assertTrue(copy.unsafe); }
        }
        values.setProperty("unsafe", "false");
        try (var safeMissingAgent = SqlInitializationProfile.from(values))
        {
            assertFalse(safeMissingAgent.unsafe); assertNotNull(safeMissingAgent.validate());
        }
        values.setProperty("agentAddress", "localhost:1540");
        try (var safe = SqlInitializationProfile.from(values);
            var restored = SqlInitializationProfile.from(safe.properties()))
        {
            assertFalse(restored.unsafe); assertNull(restored.validate());
            assertEquals("localhost:1540", restored.agentAddress);
        }
    }

    @Test
    public void oldPlatformDoesNotReadThreadSettingsAndModernPlatformUsesConfiguredValue()
    {
        var request = new HashMap<String, Object>();
        IbcmdInitializationTransport.configureImportThreads(request,
            com._1c.g5.v8.dt.platform.version.Version.V8_3_27,
            () -> { throw new AssertionError("Old platform must not read thread settings"); });
        assertFalse(request.containsKey("threads"));
        IbcmdInitializationTransport.configureImportThreads(request,
            com._1c.g5.v8.dt.platform.version.Version.V8_5_1, () -> 3);
        assertEquals(3, request.get("threads"));
    }

    @Test
    public void sqlTargetCannotMatchAnotherCaseSensitiveDatabase() throws Exception
    {
        var snapshot = com.google.gson.JsonParser.parseString(
            "{\"DBMS\":\"MSSQLServer\",\"DBServerName\":\"localhost\",\"DBName\":\"LabDatabase\"}").getAsJsonObject();
        try (var profile = new SqlInitializationProfile("localhost", "labdatabase", "MSSQLServer", true,
            new char[0], new char[0], "localhost:1540", "", new char[0]))
        {
            try
            {
                IbcmdInitializationTransport.validateTarget(profile, snapshot);
                fail("A case-sensitive SQL catalog may contain both names");
            }
            catch (java.io.IOException expected) { }
        }
        try (var profile = new SqlInitializationProfile("127.0.0.1", "LabDatabase", "MSSQLServer", true,
            new char[0], new char[0], "localhost:1540", "", new char[0]))
        {
            IbcmdInitializationTransport.validateTarget(profile, snapshot);
        }
    }

    private static com._1c.g5.v8.dt.platform.services.model.InfobaseReference serverInfobase(String name)
    {
        var ib = com._1c.g5.v8.dt.platform.services.model.ModelFactory.eINSTANCE.createInfobaseReference();
        ib.setUuid(java.util.UUID.randomUUID()); ib.setName(name);
        var connection = com._1c.g5.v8.dt.platform.services.model.ModelFactory.eINSTANCE.createServerConnectionString();
        connection.setServer("localhost:1541"); connection.setReference(name); ib.setConnectionString(connection);
        return ib;
    }

    private static EObject applicationCommand(boolean full)
    {
        EObject command = command(full);
        EClass description = EcoreFactory.eINSTANCE.createEClass();
        command.eClass().getEPackage().getEClassifiers().add(description);
        var app = EcoreFactory.eINSTANCE.createEAttribute(); app.setName("application");
        app.setEType(EcorePackage.Literals.EJAVA_OBJECT); description.getEStructuralFeatures().add(app);
        var applications = EcoreFactory.eINSTANCE.createEReference(); applications.setName("applicationDescriptions");
        applications.setEType(description); applications.setUpperBound(-1); applications.setContainment(true);
        command.eClass().getEStructuralFeatures().add(applications);
        EObject result = new DynamicEObjectImpl(command.eClass());
        setFullLoad(result, full);
        return result;
    }

    private static EObject applicationDescription(EObject command,
        com._1c.g5.v8.dt.platform.services.model.InfobaseReference infobase)
    {
        var applications = (org.eclipse.emf.ecore.EReference)command.eClass().getEStructuralFeature("applicationDescriptions");
        var result = new DynamicEObjectImpl(applications.getEReferenceType());
        var app = Proxy.newProxyInstance(InitialInfobaseInitializationWizardTest.class.getClassLoader(),
            new Class<?>[] {com.e1c.g5.dt.applications.infobases.IInfobaseApplication.class},
            (proxy, method, args) -> method.getName().equals("getInfobase") ? infobase : null);
        result.eSet(result.eClass().getEStructuralFeature("application"), app);
        return result;
    }

    private static EObject command(boolean full)
    {
        EClass type = EcoreFactory.eINSTANCE.createEClass();
        EcoreFactory.eINSTANCE.createEPackage().getEClassifiers().add(type);
        var feature = EcoreFactory.eINSTANCE.createEAttribute();
        feature.setName("fullLoad");
        feature.setEType(EcorePackage.Literals.EBOOLEAN);
        type.getEStructuralFeatures().add(feature);
        EObject command = new DynamicEObjectImpl(type);
        setFullLoad(command, full);
        return command;
    }

    private static void setFullLoad(EObject command, boolean full)
    {
        command.eSet(command.eClass().getEStructuralFeature("fullLoad"), full);
    }
}
