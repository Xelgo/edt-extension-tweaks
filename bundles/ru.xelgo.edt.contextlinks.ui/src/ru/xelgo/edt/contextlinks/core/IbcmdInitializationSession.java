package ru.xelgo.edt.contextlinks.core;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** One private pipe, one platform COM session, and no SQL credentials in process arguments. */
public final class IbcmdInitializationSession implements AutoCloseable
{
    private static final Gson JSON = new Gson();
    private final Process process;
    private final BufferedWriter input;
    private final BlockingQueue<JsonObject> events = new LinkedBlockingQueue<>();
    private final IProgressMonitor monitor;
    private final Map<String, Object> request;
    private final StringBuilder diagnostics = new StringBuilder();
    private boolean cancellationSent;
    private boolean closed;
    private boolean restored = true;

    public IbcmdInitializationSession(Map<String, Object> request, Path workDirectory, IProgressMonitor monitor)
        throws IOException
    {
        this.request = request;
        this.monitor = monitor == null ? new NullProgressMonitor() : monitor;
        for (String resource : List.of("ComConnector.cs", "cluster-initialization.ps1"))
        {
            try (var stream = IbcmdInitializationSession.class.getResourceAsStream("/resources/ibcmd/" + resource))
            {
                if (stream == null)
                    throw new IOException("Не найден компонент администрирования кластера: " + resource);
                if (resource.endsWith(".ps1"))
                    Files.writeString(workDirectory.resolve(resource), "\uFEFF"
                        + new String(stream.readAllBytes(), StandardCharsets.UTF_8), StandardCharsets.UTF_8);
                else
                    Files.copy(stream, workDirectory.resolve(resource));
            }
        }
        String powershell = Path.of(System.getenv("SystemRoot"), "System32", "WindowsPowerShell", "v1.0",
            "powershell.exe").toString();
        process = new ProcessBuilder(powershell, "-NoLogo", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden",
            "-ExecutionPolicy", "Bypass", "-File", workDirectory.resolve("cluster-initialization.ps1").toString())
                .start();
        if (org.osgi.framework.FrameworkUtil.getBundle(IbcmdInitializationSession.class) != null)
            ContextLinks.logInfo("EDT ibcmd: helper PID " + process.pid() + ", mode="
                + (Boolean.TRUE.equals(request.get("fileMode")) ? "file"
                    : Boolean.TRUE.equals(request.get("unsafe")) ? "server-direct" : "server-managed"));
        input = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        Thread stdout = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(),
                StandardCharsets.UTF_8)))
            {
                String line;
                while ((line = reader.readLine()) != null)
                {
                    try
                    {
                        events.add(JsonParser.parseString(line).getAsJsonObject());
                    }
                    catch (RuntimeException e)
                    {
                        appendDiagnostic(line);
                    }
                }
            }
            catch (IOException e)
            {
                appendDiagnostic("Канал администрирования завершён.");
            }
            finally
            {
                JsonObject end = new JsonObject();
                end.addProperty("event", "eof");
                events.add(end);
            }
        }, "EDT ibcmd control channel");
        stdout.setDaemon(true);
        stdout.start();
        Thread stderr = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getErrorStream(),
                StandardCharsets.UTF_8)))
            {
                String line;
                while ((line = reader.readLine()) != null)
                    appendDiagnostic(line);
            }
            catch (IOException e)
            {
                // The bounded, redacted diagnostic buffer is optional.
            }
        }, "EDT ibcmd diagnostics");
        stderr.setDaemon(true);
        stderr.start();
        send(request);
    }

    private synchronized void appendDiagnostic(String line)
    {
        if (diagnostics.length() < 4000)
            diagnostics.append(redact(line)).append('\n');
    }

    private synchronized String diagnosticText()
    {
        return diagnostics.toString();
    }

    private String redact(String value)
    {
        for (String key : List.of("sqlUser", "sqlPassword", "clusterPassword", "infobasePassword"))
        {
            String secret = String.valueOf(request.getOrDefault(key, ""));
            if (!secret.isEmpty())
                value = value.replace(secret, "[скрыто]");
        }
        return value;
    }

    public void command(String action) throws IOException
    {
        if ("detach".equals(action))
            restored = false;
        send(Map.of("action", action));
    }

    private synchronized void send(Object value) throws IOException
    {
        input.write(JSON.toJson(value));
        input.newLine();
        input.flush();
    }

    public JsonObject await(String expected) throws IOException
    {
        String failure = null;
        boolean cancelled = false;
        while (true)
        {
            JsonObject event;
            try
            {
                event = events.poll(250, TimeUnit.MILLISECONDS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                throw new IOException("Ожидание инициализации прервано; проверьте журнал восстановления.", e);
            }
            if (monitor.isCanceled() && !cancellationSent && !closed)
            {
                send(Map.of("action", "cancel"));
                cancellationSent = true;
                monitor.subTask(restored ? "Отмена: ожидание завершения текущей операции ibcmd…"
                    : "Отмена: ожидание завершения текущей операции и восстановления регистрации ИБ…");
            }
            if (event == null)
                continue;
            String kind = event.get("event").getAsString();
            if ("progress".equals(kind))
            {
                String stage = redact(event.get("stage").getAsString());
                if (org.osgi.framework.FrameworkUtil.getBundle(IbcmdInitializationSession.class) != null)
                    ContextLinks.logInfo("EDT ibcmd: " + stage);
                if (!cancellationSent)
                    monitor.subTask(stage);
                continue;
            }
            if ("restored".equals(kind) || "recovered".equals(kind))
                restored = true;
            if ("closed".equals(kind))
            {
                closed = true;
                restored = event.get("registrationRestored").getAsBoolean();
            }
            if ("error".equals(kind))
            {
                failure = redact(event.get("message").getAsString());
                cancelled = event.has("cancelled") && event.get("cancelled").getAsBoolean();
            }
            if ("restoreFailed".equals(kind))
            {
                restored = false;
                failure = "Не удалось восстановить регистрацию ИБ. Журнал восстановления сохранён в EDT.";
            }
            if (kind.equals(expected) && failure == null)
                return event;
            if ("closed".equals(kind) || "eof".equals(kind))
            {
                closed = true;
                if (failure == null)
                    failure = "Компонент инициализации завершился до подтверждения операции. " + diagnosticText();
                if (!restored)
                    throw new IOException("Не подтверждено восстановление регистрации ИБ. "
                        + "Используйте журнал восстановления EDT. " + failure);
                if (cancelled)
                    throw new org.eclipse.core.runtime.OperationCanceledException();
                throw new IOException(failure);
            }
        }
    }

    public long processId()
    {
        return process.pid();
    }

    public String processStarted()
    {
        return process.info().startInstant().map(java.time.Instant::toString).orElse("");
    }

    public boolean registrationRestored()
    {
        return restored;
    }

    @Override
    public void close() throws IOException
    {
        IOException failure = null;
        try
        {
            if (!closed && process.isAlive())
            {
                command("close");
                await("closed");
            }
        }
        catch (IOException e)
        {
            failure = e;
        }
        finally
        {
            try
            {
                input.close();
            }
            catch (IOException e)
            {
                if (failure == null)
                    failure = e;
                else
                    failure.addSuppressed(e);
            }
            // EOF also runs the helper's registration-restoration finally block.
            try
            {
                if (!process.waitFor(30, TimeUnit.SECONDS))
                    throw new IOException(restored
                        ? "Завершение помощника ibcmd продолжается. Не запускайте вторую инициализацию."
                        : "Восстановление регистрации продолжается. Не запускайте вторую инициализацию.");
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
        }
        if (!restored)
            throw new IOException("Регистрация ИБ не восстановлена. Сохранён защищённый журнал восстановления.", failure);
        if (failure != null)
            throw failure;
    }

    public static Path privateDirectory() throws IOException
    {
        if (!System.getProperty("os.name").startsWith("Windows"))
            throw new IOException("Прямая инициализация через административный API доступна в Windows.");
        Path directory = Files.createTempDirectory("edt-ibcmd-initialization-");
        AclFileAttributeView acl = Files.getFileAttributeView(directory, AclFileAttributeView.class);
        if (acl == null)
            throw new IOException("Файловая система не поддерживает защиту временных SQL-настроек.");
        acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(Files.getOwner(directory))
            .setPermissions(EnumSet.allOf(AclEntryPermission.class))
            .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT).build()));
        return directory;
    }
}
