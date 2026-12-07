package ru.xelgo.edt.contextlinks.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.Status;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseSynchronizationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseUpdateCallback;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.ConfigurationFilesFormat;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.IDesignerSessionThickClientLauncher;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.ILaunchableRuntimeComponent;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.IThickClientLauncher;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.RuntimeExecutionArguments;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.RuntimeExecutionException;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.platform.services.model.ServerConnectionString;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Replaces transport only. Export, synchronization flow and application association remain native EDT operations. */
public final class IbcmdInitializationTransport
{
    static final String NATIVE_CONNECTION =
        "com._1c.g5.v8.dt.internal.platform.services.core.infobases.sync.connections.AbstractInfobaseConnection";
    private static final ThreadLocal<Invocation> CURRENT = new ThreadLocal<>();
    private static final ThreadLocal<Invocation> READ_CURRENT = new ThreadLocal<>();
    private static final java.util.concurrent.ConcurrentMap<String, Invocation> ACTIVE =
        new java.util.concurrent.ConcurrentHashMap<>();
    static final String TRANSPORT_MARKER = "EDT_IBCMD_INITIALIZATION_TRANSPORT_V2";

    private IbcmdInitializationTransport()
    {
    }

    public static void requireInstalled() throws Exception
    {
        var bundle = Platform.getBundle("com._1c.g5.v8.dt.platform.services.core");
        if (bundle != null)
        {
            Class<?> connection = bundle.loadClass(NATIVE_CONNECTION);
            try
            {
                if (connection.getField(TRANSPORT_MARKER).getBoolean(null))
                    return;
            }
            catch (NoSuchFieldException e)
            {
                // Check the class actually loaded by Equinox, including its persistent weaving cache.
            }
        }
        throw new IOException("Не подключён обработчик загрузки ibcmd. Установите сборку плагина и перезапустите EDT.");
    }

    public static boolean recover(String identity, IProgressMonitor monitor) throws Exception
    {
        SqlInitializationSecureStore store = new SqlInitializationSecureStore();
        String key = SqlInitializationSecureStore.key(identity);
        Properties journal = store.read(key, "recovery");
        if (journal == null)
            return false;
        if (ACTIVE.containsKey(identity))
            throw new IOException("Инициализация этой ИБ ещё выполняется. Дождитесь её завершения.");
        String originalPid = journal.getProperty("helperPid", "");
        if (!originalPid.isBlank())
        {
            var original = ProcessHandle.of(Long.parseLong(originalPid));
            if (original.isPresent() && original.get().isAlive())
            {
                String started = original.get().info().startInstant().map(java.time.Instant::toString).orElse("");
                if (started.isBlank() || started.equals(journal.getProperty("helperStarted", "")))
                    throw new IOException("Предыдущий процесс инициализации ещё работает. Восстановление пока запрещено.");
            }
        }
        if (!identity.equals(journal.getProperty("identity")))
            throw new IOException("Журнал восстановления относится к другой ИБ.");
        Map<String, Object> request = new com.google.gson.Gson().fromJson(journal.getProperty("request"),
            new com.google.gson.reflect.TypeToken<Map<String, Object>>() { }.getType());
        request.put("recoverySnapshot", JsonParser.parseString(journal.getProperty("snapshot")));
        Path work = IbcmdInitializationSession.privateDirectory();
        try (IbcmdInitializationSession control = new IbcmdInitializationSession(request, work, monitor))
        {
            control.await("recovered");
            control.await("closed");
            store.remove(key, "recovery");
            return true;
        }
        finally
        {
            delete(work);
        }
    }

    public static IStatus reloadInfobase(IInfobaseSynchronizationManager manager, IProject project,
        InfobaseReference infobase, IInfobaseUpdateCallback callback, boolean keepConnected, IProgressMonitor monitor,
        EObject command)
    {
        var options = InitialInfobaseInitializationOptions.find(command);
        try
        {
            if (options == null || !options.isSelected(command))
                return invokeReload(manager, project, infobase, callback, keepConnected, monitor);
            requireInstalled();
            if (options.profile() == null || !InfobaseInitializationModel.identity(infobase).equals(options.identity()))
                throw new IOException("Выбранная ИБ изменилась после ввода SQL-реквизитов. Повторите настройку.");
            if (CURRENT.get() != null)
                throw new IOException("Вложенная первичная инициализация не поддерживается.");
            Invocation invocation = new Invocation(options.profile(), options.identity(), options.shouldRemoveSupport(command));
            if (ACTIVE.putIfAbsent(invocation.identity, invocation) != null)
            {
                invocation.profile.close();
                throw new IOException("Для этой ИБ уже выполняется первичная инициализация.");
            }
            CURRENT.set(invocation);
            try
            {
                IStatus result = invokeReload(manager, project, infobase, callback, keepConnected, monitor);
                if (result.isOK() && invocation.loaded == 0)
                    throw new IOException("EDT не выполнила загрузку через ibcmd. Инициализация не подтверждена.");
                return result;
            }
            finally
            {
                CURRENT.remove();
                ACTIVE.remove(invocation.identity, invocation);
                invocation.profile.close();
            }
        }
        catch (OperationCanceledException e)
        {
            return Status.CANCEL_STATUS;
        }
        catch (Exception e)
        {
            return new Status(IStatus.ERROR, "ru.xelgo.edt.contextlinks.ui", e.getMessage(), e);
        }
    }

    public static com.e1c.g5.dt.applications.ApplicationUpdateState updateApplication(
        com.e1c.g5.dt.applications.IApplicationManager manager, com.e1c.g5.dt.applications.IApplication application,
        com.e1c.g5.dt.applications.ApplicationUpdateType updateType, com.e1c.g5.dt.applications.ExecutionContext context,
        IProgressMonitor monitor, EObject command) throws com.e1c.g5.dt.applications.ApplicationException
    {
        var options = InitialInfobaseInitializationOptions.find(command);
        if (options == null || !options.isSelected(command))
            return manager.update(application, updateType, context, monitor);
        try
        {
            requireInstalled();
            if (updateType != com.e1c.g5.dt.applications.ApplicationUpdateType.FULL
                || !(application instanceof com.e1c.g5.dt.applications.infobases.IInfobaseApplication target))
                throw new IOException("Автономный сервер доступен только для полной загрузки файлового или серверного приложения.");
            String identity = InfobaseInitializationModel.identity(target.getInfobase());
            if (options.profile() == null || !identity.equals(options.identity()))
                throw new IOException("Выбранное приложение изменилось после ввода SQL-реквизитов. Повторите настройку.");
            if (CURRENT.get() != null)
                throw new IOException("Вложенная автономная загрузка не поддерживается.");
            Invocation invocation = new Invocation(options.profile(), identity, options.shouldRemoveSupport(command));
            if (ACTIVE.putIfAbsent(identity, invocation) != null)
            {
                invocation.profile.close();
                throw new IOException("Для этой ИБ уже выполняется автономная загрузка.");
            }
            CURRENT.set(invocation);
            try
            {
                var result = manager.update(application, updateType, context, monitor);
                if (invocation.loaded == 0)
                    throw new IOException("EDT не выполнила загрузку приложения через ibcmd. Синхронизация не подтверждена.");
                return result;
            }
            finally
            {
                CURRENT.remove();
                ACTIVE.remove(identity, invocation);
                invocation.profile.close();
            }
        }
        catch (com.e1c.g5.dt.applications.ApplicationException | OperationCanceledException e)
        {
            throw e;
        }
        catch (Exception e)
        {
            throw new com.e1c.g5.dt.applications.ApplicationException(
                new Status(IStatus.ERROR, "ru.xelgo.edt.contextlinks.ui", e.getMessage(), e));
        }
    }

    public static boolean importFullXml(IThickClientLauncher launcher, ILaunchableRuntimeComponent component,
        InfobaseReference infobase, ConfigurationFilesFormat format, RuntimeExecutionArguments arguments,
        Path xml, Object connection) throws RuntimeExecutionException
    {
        Invocation invocation = CURRENT.get();
        if (invocation == null)
        {
            if (ACTIVE.containsKey(InfobaseInitializationModel.identity(infobase)))
                throw new RuntimeExecutionException("Параллельная загрузка этой ИБ остановлена на время первичной инициализации.");
            return launcher.importFullXmlToInfobase(component, infobase, format, arguments, xml);
        }
        if (!InfobaseInitializationModel.identity(infobase).equals(invocation.identity))
            throw new RuntimeExecutionException("SQL-реквизиты не относятся к текущей ИБ. Загрузка остановлена.");
        if (!(launcher instanceof IDesignerSessionThickClientLauncher sessionLauncher))
            throw new RuntimeExecutionException("Для возврата управления требуется агент конфигуратора EDT.");

        IProgressMonitor monitor = arguments.getMonitor() == null ? new NullProgressMonitor() : arguments.getMonitor();
        boolean updateInAgent = arguments.isShouldUpdateDatabase() && arguments.isPromptConfirmationOnRestructure();
        String generation = transfer(invocation, launcher, component, infobase, arguments, xml, connection, false, java.util.List.of());
        boolean result = true;
        if (updateInAgent)
            result = launcher.updateDatabaseConfiguration(component, infobase, arguments.getConfirm(), arguments);
        String actual = sessionLauncher.retrieveGenerationId(component, infobase, arguments)
            .orElseThrow(() -> new RuntimeExecutionException("Агент конфигуратора не вернул поколение конфигурации."));
        if (!actual.equalsIgnoreCase(generation))
            throw new RuntimeExecutionException("Состояние агента конфигуратора отличается от результата ibcmd. "
                + "Индекс синхронизации не будет подтверждён.");
        invocation.loaded++;
        return result;
    }

    private static String transfer(Invocation invocation, IThickClientLauncher launcher,
        ILaunchableRuntimeComponent component, InfobaseReference infobase, RuntimeExecutionArguments arguments,
        Path xml, Object connection, boolean exporting, java.util.Collection<String> objects) throws RuntimeExecutionException
    {
        SqlInitializationProfile profile = invocation.profile;
        boolean manageCluster = !profile.isFile() && !profile.unsafe;
        IProgressMonitor monitor = arguments.getMonitor() == null ? new NullProgressMonitor() : arguments.getMonitor();
        Path work = null;
        IbcmdInitializationSession control = null;
        Object project = null;
        Object settings = null;
        Object installation = null;
        boolean reopenSession = false;
        try
        {
            if (connection != null)
            {
                project = invoke(connection, "getProject");
                settings = invoke(connection, "getAccessSettings");
                installation = invoke(connection, "getInstallation");
            }
            else if (launcher instanceof IDesignerSessionThickClientLauncher sessions)
                reopenSession = sessions.getDesignerSessionDirectory(component, infobase, arguments) != null;
        }
        catch (Exception e)
        {
            throw new RuntimeExecutionException("Не удалось получить подключение агента конфигуратора.", e);
        }
        String storeKey = SqlInitializationSecureStore.key(invocation.identity);
        SqlInitializationSecureStore store = manageCluster ? new SqlInitializationSecureStore() : null;
        boolean disconnected = false;
        boolean journal = false;
        Throwable failure = null;
        String generation = null;
        boolean updateInAgent = arguments.isShouldUpdateDatabase() && arguments.isPromptConfirmationOnRestructure();
        try
        {
            work = IbcmdInitializationSession.privateDirectory();
            boolean directorySource = exporting || Files.isDirectory(xml);
            Path source = work.resolve(directorySource ? "source" : "source.zip");
            if (!exporting)
                copy(xml, source);
            Path destination = xml.toAbsolutePath().normalize();
            Path dumpInfo = (exporting ? destination : work).resolve("ConfigDumpInfo.xml");
            Path bin = component.getFile().toPath().toAbsolutePath().getParent();
            if (!Files.isRegularFile(bin.resolve("ibcmd.exe"))
                || manageCluster && !Files.isRegularFile(bin.resolve("comcntr.dll")))
                throw new IOException("В выбранной платформе требуются ibcmd и COM-соединение.");
            Map<String, Object> request = request(profile, infobase, bin, arguments);
            if (!exporting)
                configureImportThreads(request, component.getInstallation().getVersion(), ContextLinksPreferences::getIbcmdThreads);
            request.put("source", source.toString());
            request.put("operation", exporting ? "export" : "import");
            request.put("destination", destination.toString());
            request.put("objects", objects);
            request.put("dumpInfo", dumpInfo.toString());
            request.put("removeSupport", !exporting && invocation.removeSupport);
            request.put("applyDatabase", !exporting && arguments.isShouldUpdateDatabase() && !updateInAgent);
            request.put("configFile", writeConfig(work, profile, infobase).toString());

            monitor.subTask("Завершение сеанса агента конфигуратора…");
            if (connection != null)
                invoke(connection, "disconnect");
            else if (reopenSession)
                ((IDesignerSessionThickClientLauncher)launcher).closeDesignerSession(component, infobase, arguments);
            disconnected = true;
            control = new IbcmdInitializationSession(request, work, monitor);
            JsonObject snapshot = control.await("inspected").getAsJsonObject("snapshot");
            if (manageCluster)
                validateTarget(profile, snapshot);
            if (monitor.isCanceled())
                throw new OperationCanceledException();
            if (manageCluster)
            {
                Properties recovery = new Properties();
                recovery.setProperty("identity", invocation.identity);
                recovery.setProperty("helperPid", Long.toString(control.processId()));
                recovery.setProperty("helperStarted", control.processStarted());
                recovery.setProperty("snapshot", snapshot.toString());
                recovery.setProperty("request", new com.google.gson.Gson().toJson(request));
                store.write(storeKey, "recovery", recovery);
                journal = true;
                control.command("detach");
                control.await("detached");
            }
            control.command(exporting ? "export" : "load");
            generation = control.await("loaded").get("generation").getAsString();
            if (!Files.isRegularFile(dumpInfo) || Files.size(dumpInfo) == 0)
                throw new IOException("ibcmd не вернул ConfigDumpInfo.xml. Синхронизация не подтверждена.");
            if (!exporting)
            {
                Path nativeDirectory = directorySource ? xml : xml.getParent();
                Files.createDirectories(nativeDirectory);
                Files.copy(dumpInfo, nativeDirectory.resolve("ConfigDumpInfo.xml"), StandardCopyOption.REPLACE_EXISTING);
            }
            if (manageCluster)
            {
                control.command("restore");
                control.await("restored");
            }
        }
        catch (Throwable e)
        {
            failure = e;
        }
        finally
        {
            boolean restored = control == null;
            if (control != null)
            {
                try
                {
                    control.close();
                }
                catch (Throwable e)
                {
                    failure = combine(failure, e);
                }
                restored = control.registrationRestored();
            }
            if (restored && journal)
            {
                try
                {
                    store.remove(storeKey, "recovery");
                }
                catch (Exception e)
                {
                    failure = combine(failure, e);
                }
            }
            if (restored && disconnected)
            {
                try
                {
                    if (connection != null)
                        invoke(connection, "connect", project, infobase, settings, installation);
                    else if (reopenSession)
                        ((IDesignerSessionThickClientLauncher)launcher).openDesignerSession(component, infobase, null, arguments);
                }
                catch (Throwable e)
                {
                    failure = combine(failure, e);
                }
            }
            if (work != null && restored)
            {
                try
                {
                    delete(work);
                }
                catch (IOException e)
                {
                    // No passwords are stored in these files; cleanup is retried by the OS/user.
                    ContextLinks.logDebug("EDT ibcmd temporary directory cleanup was deferred");
                }
            }
        }
        if (failure instanceof OperationCanceledException cancelled && failure.getSuppressed().length == 0)
            throw cancelled;
        if (failure != null)
            throw new RuntimeExecutionException("Первичная инициализация ibcmd: " + failure.getMessage(), failure);
        if (monitor.isCanceled())
            throw new OperationCanceledException();
        return generation;
    }

    static IStatus runReadJob(org.eclipse.core.runtime.jobs.Job job, InitialInfobaseInitializationOptions options,
        IProgressMonitor monitor) throws Exception
    {
        if (READ_CURRENT.get() != null)
            throw new IOException("Вложенный импорт из информационной базы не поддерживается.");
        Invocation invocation = new Invocation(options.profile(), options.identity(), false);
        invocation.reading = true;
        if (ACTIVE.putIfAbsent(invocation.identity, invocation) != null)
        {
            invocation.profile.close();
            throw new IOException("Для этой ИБ уже выполняется операция ibcmd.");
        }
        READ_CURRENT.set(invocation);
        try
        {
            var run = job.getClass().getDeclaredMethod("ibcmdRunNative", IProgressMonitor.class);
            run.setAccessible(true);
            try { return (IStatus)run.invoke(job, monitor); }
            catch (java.lang.reflect.InvocationTargetException e)
            {
                if (e.getCause() instanceof Exception cause) throw cause;
                throw e;
            }
        }
        finally
        {
            READ_CURRENT.remove(); ACTIVE.remove(invocation.identity, invocation); invocation.profile.close();
        }
    }

    private static Invocation readInvocation(InfobaseReference infobase)
    {
        Invocation local = READ_CURRENT.get();
        if (local != null) return local;
        Invocation active = ACTIVE.get(InfobaseInitializationModel.identity(infobase));
        return active != null && active.reading ? active : null;
    }

    public static Path exportFullXml(IThickClientLauncher launcher, ILaunchableRuntimeComponent component,
        InfobaseReference infobase, ConfigurationFilesFormat format,
        com._1c.g5.v8.dt.platform.services.core.runtimes.execution.ConfigurationFilesKind kind,
        RuntimeExecutionArguments arguments, Path xml, Object connection) throws RuntimeExecutionException
    {
        if (readInvocation(infobase) == null)
            return launcher.exportFullXmlFromInfobase(component, infobase, format, kind, arguments, xml);
        return exportXml(launcher, component, infobase, format, kind, arguments, xml, connection, java.util.List.of());
    }

    public static Path exportIncrementalXml(IThickClientLauncher launcher, ILaunchableRuntimeComponent component,
        InfobaseReference infobase, ConfigurationFilesFormat format,
        com._1c.g5.v8.dt.platform.services.core.runtimes.execution.ConfigurationFilesKind kind,
        RuntimeExecutionArguments arguments, Path xml, java.util.Collection<String> objects, Object connection)
        throws RuntimeExecutionException
    {
        if (readInvocation(infobase) == null)
            return launcher.exportIncrementalXmlFromInfobase(component, infobase, format, kind, arguments, xml, objects);
        return exportXml(launcher, component, infobase, format, kind, arguments, xml, connection, objects);
    }

    public static java.util.Optional<String> retrieveReadGeneration(IDesignerSessionThickClientLauncher launcher,
        ILaunchableRuntimeComponent component, InfobaseReference infobase, RuntimeExecutionArguments arguments)
        throws RuntimeExecutionException
    {
        java.util.Optional<String> actual = launcher.retrieveGenerationId(component, infobase, arguments);
        Invocation invocation = readInvocation(infobase);
        String exported = invocation == null ? null
            : invocation.generations.get(arguments.getExtensionName() == null ? "" : arguments.getExtensionName());
        if (exported != null && actual.isPresent() && !exported.equalsIgnoreCase(actual.get()))
            throw new RuntimeExecutionException("Поколение ИБ изменилось после выгрузки ibcmd. Импорт не подтверждён.");
        return actual.isPresent() || exported == null ? actual : java.util.Optional.of(exported);
    }

    private static Path exportXml(IThickClientLauncher launcher, ILaunchableRuntimeComponent component,
        InfobaseReference infobase, ConfigurationFilesFormat format,
        com._1c.g5.v8.dt.platform.services.core.runtimes.execution.ConfigurationFilesKind kind,
        RuntimeExecutionArguments arguments, Path xml, Object connection, java.util.Collection<String> objects)
        throws RuntimeExecutionException
    {
        Invocation invocation = readInvocation(infobase);
        if (invocation == null || !InfobaseInitializationModel.identity(infobase).equals(invocation.identity))
            throw new RuntimeExecutionException("Параметры ibcmd относятся к другой информационной базе.");
        if (format != ConfigurationFilesFormat.HIERARCHICAL)
            throw new RuntimeExecutionException("Для выгрузки через ibcmd требуется иерархический формат XML.");
        String generation = transfer(invocation, launcher, component, infobase, arguments, xml, connection, true, objects);
        if (launcher instanceof IDesignerSessionThickClientLauncher sessions)
        {
            String actual = sessions.retrieveGenerationId(component, infobase, arguments).orElse(null);
            if (actual != null && !generation.equalsIgnoreCase(actual))
                throw new RuntimeExecutionException("После выгрузки ibcmd поколение ИБ не совпало с агентом. ibcmd: "
                    + generation + "; агент: " + actual + ". Импорт не подтверждён.");
        }
        invocation.generations.put(arguments.getExtensionName() == null ? "" : arguments.getExtensionName(), generation);
        invocation.loaded++;
        if (kind != com._1c.g5.v8.dt.platform.services.core.runtimes.execution.ConfigurationFilesKind.ARCHIVE_FILE)
            return xml;
        Path archive = xml.resolve("ibcmd-export.zip");
        try (var zip = new java.util.zip.ZipOutputStream(Files.newOutputStream(archive)); var files = Files.walk(xml))
        {
            for (Path file : files.filter(Files::isRegularFile).filter(path -> !path.equals(archive)).toList())
            {
                zip.putNextEntry(new java.util.zip.ZipEntry(xml.relativize(file).toString().replace('\\', '/')));
                Files.copy(file, zip); zip.closeEntry();
            }
            return archive;
        }
        catch (IOException e) { throw new RuntimeExecutionException("Не удалось упаковать XML-выгрузку ibcmd.", e); }
    }

    static void configureImportThreads(Map<String, Object> request,
        com._1c.g5.v8.dt.platform.version.Version platformVersion, java.util.function.IntSupplier threads)
    {
        if (platformVersion.isGreaterThanOrEquals(com._1c.g5.v8.dt.platform.version.Version.V8_5_1))
            request.put("threads", threads.getAsInt());
    }

    static Map<String, Object> request(SqlInitializationProfile profile, InfobaseReference infobase, Path bin,
        RuntimeExecutionArguments arguments) throws IOException
    {
        if (!InfobaseInitializationModel.isSupported(infobase))
            throw new IOException("Выберите файловую или серверную информационную базу.");
        boolean file = InfobaseInitializationModel.isFile(infobase);
        if (file != profile.isFile())
            throw new IOException("Тип выбранной ИБ изменился после ввода параметров.");
        if (file && !Path.of(InfobaseInitializationModel.filePath(infobase)).toAbsolutePath().normalize()
            .equals(Path.of(profile.database).toAbsolutePath().normalize()))
            throw new IOException("Путь файловой ИБ изменился после выбора.");
        Map<String, Object> values = new HashMap<>();
        values.put("fileMode", file);
        values.put("filePath", file ? profile.database : "");
        values.put("unsafe", profile.unsafe);
        if (!file)
        {
            ServerConnectionString server = (ServerConnectionString)infobase.getConnectionString();
            String[] endpoint = server.getServer().split(":", 2);
            values.put("clusterPort", endpoint.length == 2 ? Integer.parseInt(endpoint[1]) : 1541);
            values.put("infobaseName", server.getReference());
        }
        else
            values.put("infobaseName", infobase.getName() == null ? "" : infobase.getName());
        values.put("platformBin", bin.toString());
        values.put("agentAddress", profile.agentAddress);
        values.put("clusterUser", profile.clusterUser);
        values.put("clusterPassword", profile.clusterPassword());
        // The one-shot ibcmd account must not change EDT's access settings or the agent's domain authentication.
        boolean separateInfobaseUser = !profile.infobaseUser().isEmpty();
        values.put("infobaseUser", separateInfobaseUser ? profile.infobaseUser()
            : arguments.getUsername() == null ? "" : arguments.getUsername());
        values.put("infobasePassword", separateInfobaseUser ? profile.infobasePassword()
            : arguments.getPassword() == null ? "" : arguments.getPassword());
        values.put("integrated", profile.integrated);
        values.put("sqlUser", profile.user());
        values.put("sqlServer", profile.server);
        values.put("sqlDatabase", profile.database);
        char[] password = profile.password();
        values.put("sqlPassword", new String(password));
        java.util.Arrays.fill(password, '\0');
        values.put("extensionName", arguments.getExtensionName() == null ? "" : arguments.getExtensionName());
        values.put("maintenanceCode", java.util.UUID.randomUUID().toString());
        return values;
    }

    static void validateTarget(SqlInitializationProfile profile, JsonObject snapshot) throws IOException
    {
        if (!profile.dbms.equalsIgnoreCase(snapshot.get("DBMS").getAsString())
            || !profile.database.equals(snapshot.get("DBName").getAsString())
            || !sameServer(profile.server, snapshot.get("DBServerName").getAsString()))
            throw new IOException("SQL-цель не совпадает со свойствами ИБ в кластере. "
                + "Укажите SQL-сервер и SQL-базу, зарегистрированные для выбранной ИБ.");
    }

    private static boolean sameServer(String left, String right)
    {
        return normalizeServer(left).equals(normalizeServer(right));
    }

    private static String normalizeServer(String value)
    {
        value = value.strip().toLowerCase(java.util.Locale.ROOT);
        String computer = String.valueOf(System.getenv("COMPUTERNAME")).toLowerCase(java.util.Locale.ROOT);
        for (String local : new String[] {"localhost", "127.0.0.1", ".", "(local)", computer})
        {
            if (value.equals(local))
                return "localhost";
        }
        return value;
    }

    private static Path writeConfig(Path directory, SqlInitializationProfile profile, InfobaseReference infobase)
        throws IOException
    {
        String yaml = "database:\n  dbms: " + quote(profile.dbms) + "\n  server: " + quote(profile.server)
            + "\n  name: " + quote(profile.database) + "\n";
        if (profile.isFile())
            yaml = "database:\n  path: " + quote(profile.database) + "\n";
        else if (!profile.integrated)
            yaml += "  user: " + quote(profile.user()) + "\n";
        yaml += "infobase:\n  name: " + quote(InfobaseInitializationModel.databaseName(infobase))
            + "\n  schedule-jobs: deny\n";
        Path target = directory.resolve("connection.yml");
        Files.writeString(target, yaml, StandardCharsets.UTF_8);
        return target;
    }

    private static String quote(String value)
    {
        return "'" + value.replace("'", "''") + "'";
    }

    private static Throwable combine(Throwable original, Throwable next)
    {
        if (original == null)
            return next;
        original.addSuppressed(next);
        return original;
    }

    private static Object invoke(Object receiver, String name, Object... arguments) throws Exception
    {
        for (var method : receiver.getClass().getMethods())
        {
            if (method.getName().equals(name) && method.getParameterCount() == arguments.length)
            {
                try
                {
                    return method.invoke(receiver, arguments);
                }
                catch (java.lang.reflect.InvocationTargetException e)
                {
                    if (e.getCause() instanceof Exception cause)
                        throw cause;
                    throw e;
                }
            }
        }
        throw new NoSuchMethodException(name);
    }

    private static IStatus invokeReload(IInfobaseSynchronizationManager manager, IProject project,
        InfobaseReference infobase, IInfobaseUpdateCallback callback, boolean keepConnected, IProgressMonitor monitor)
        throws Exception
    {
        Object result = invoke(manager, "reloadInfobase", project, infobase, callback, keepConnected, monitor);
        if (result instanceof IStatus status)
            return status;
        if (Boolean.TRUE.equals(result))
            return Status.OK_STATUS;
        return monitor.isCanceled() ? Status.CANCEL_STATUS
            : new Status(IStatus.ERROR, "ru.xelgo.edt.contextlinks.ui", "EDT не подтвердила полную загрузку ИБ.");
    }

    private static void copy(Path source, Path destination) throws IOException
    {
        if (!Files.isDirectory(source))
        {
            Files.copy(source, destination);
            return;
        }
        Files.walkFileTree(source, new SimpleFileVisitor<>()
        {
            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) throws IOException
            {
                Files.createDirectories(destination.resolve(source.relativize(directory)));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException
            {
                Files.copy(file, destination.resolve(source.relativize(file)));
                return FileVisitResult.CONTINUE;
            }
        });
    }

    static void delete(Path directory) throws IOException
    {
        Files.walkFileTree(directory, new SimpleFileVisitor<>()
        {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException
            {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path child, IOException error) throws IOException
            {
                if (error != null)
                    throw error;
                Files.delete(child);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static final class Invocation
    {
        final SqlInitializationProfile profile;
        final String identity;
        final boolean removeSupport;
        int loaded;
        boolean reading;
        final java.util.concurrent.ConcurrentMap<String, String> generations = new java.util.concurrent.ConcurrentHashMap<>();

        Invocation(SqlInitializationProfile profile, String identity, boolean removeSupport)
        {
            this.profile = profile.copy();
            this.identity = identity;
            this.removeSupport = removeSupport;
        }
    }
}
