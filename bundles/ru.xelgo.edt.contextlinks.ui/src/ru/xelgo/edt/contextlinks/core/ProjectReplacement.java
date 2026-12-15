package ru.xelgo.edt.contextlinks.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.SubMonitor;
import org.eclipse.core.runtime.jobs.Job;

import com._1c.g5.v8.dt.core.platform.IConfigurationProject;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.core.platform.IWorkspaceOrchestrator;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.platform.version.Version;
import com._1c.g5.wiring.ServiceAccess;

/** Import only the main configuration. Never reassign an application to the transient project. */
public final class ProjectReplacement
{
    private static final Duration PROJECT_TIMEOUT = Duration.ofHours(2);

    private ProjectReplacement() { }

    public static void replace(IProject project, InfobaseReference infobase, SqlInitializationProfile profile,
        IProgressMonitor monitor) throws Exception
    {
        var progress = SubMonitor.convert(monitor, "Замена проекта «" + project.getName() + "»", 100);
        var manager = ServiceAccess.get(IV8ProjectManager.class);
        var orchestrator = ServiceAccess.get(IWorkspaceOrchestrator.class);
        if (orchestrator == null)
            throw new IOException("Служба управления проектами EDT недоступна.");
        if (manager == null || !(manager.getProject(project) instanceof IConfigurationProject configuration))
            throw new IOException("Выберите открытый проект основной конфигурации.");
        Path location = location(project);
        var root = project.getWorkspace().getRoot();
        var temporary = root.getProject("edt_" + UUID.randomUUID().toString().substring(0, 8));
        Path staging = root.getLocation().toFile().toPath().resolve(temporary.getName());
        if (temporary.exists() || !Files.notExists(staging, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Временный каталог проекта занят: " + staging);

        try (var replacement = new SourceTreeReplacement(location))
        {
            progress.subTask("Выгрузка основной конфигурации из ИБ «" + infobase.getName() + "»…");
            Job job = newImportJob(infobase, configuration.getVersion(), temporary.getName());
            try
            {
                runImport(job, infobase, profile, progress.split(75));
                progress.subTask("Проверка выгруженных исходников…");
                if (!temporary.isAccessible() || !staging.equals(location(temporary)))
                    throw new IOException("EDT не создала временный проект в ожидаемом каталоге.");
                closeAndWait(temporary, manager, orchestrator);
                replacement.prepare(staging.resolve("src"), progress);
            }
            finally
            {
                if (temporary.exists() && temporary.getLocation() != null
                    && staging.equals(temporary.getLocation().toFile().toPath()))
                {
                    closeAndWait(temporary, manager, orchestrator);
                    temporary.delete(true, true, null);
                }
            }

            progress.subTask("Замена исходников и обновление проекта…");
            if (!location.equals(location(project)) || !(manager.getProject(project) instanceof IConfigurationProject))
                throw new IOException("Исходный проект изменился во время выгрузки.");
            replacement.install(new SourceTreeReplacement.ProjectLifecycle()
            {
                @Override
                public void close() throws CoreException
                {
                    closeAndWait(project, manager, orchestrator);
                }

                @Override
                public void openAndRefresh() throws CoreException, IOException
                {
                    if (!project.isOpen())
                        project.open(null);
                    project.refreshLocal(IResource.DEPTH_INFINITE, null);
                    orchestrator.waitUntilStarted(project, PROJECT_TIMEOUT);
                    if (!orchestrator.isStarted(project))
                        throw new IOException("EDT не завершила открытие проекта «" + project.getName() + "».");
                }
            }, progress);
        }
    }

    // Closing an Eclipse project schedules the EDT model shutdown on a different job.
    // Never hold the workspace rule while waiting for that job to release its stores.
    private static void closeAndWait(IProject project, IV8ProjectManager manager,
        IWorkspaceOrchestrator orchestrator) throws CoreException
    {
        if (!project.isOpen())
            return;
        var model = manager.getProject(project);
        var dtProject = model == null ? null : model.getDtProject();
        project.close(null);
        if (dtProject != null)
            orchestrator.waitUntilStopped(dtProject, PROJECT_TIMEOUT);
    }

    private static Path location(IProject project) throws IOException
    {
        if (!project.isAccessible() || project.getLocation() == null || project.getFolder("src").isLinked())
            throw new IOException("Нужен открытый локальный проект без связанного каталога src.");
        return project.getLocation().toFile().toPath();
    }

    private static void runImport(Job job, InfobaseReference infobase, SqlInitializationProfile profile,
        IProgressMonitor monitor) throws Exception
    {
        String identity = InfobaseInitializationModel.identity(infobase);
        if (profile != null)
        {
            IbcmdInitializationTransport.requireInstalled();
            IbcmdImportSupport.requireInstalled();
            if (!profile.isFile())
                IbcmdInitializationTransport.recover(identity, monitor);
        }
        if (monitor.isCanceled())
            throw new OperationCanceledException();
        IbcmdImportSupport.scheduleRead(job, profile == null ? null
            : InitialInfobaseInitializationOptions.forRead(profile, identity));
        try
        {
            job.join(0, monitor);
        }
        catch (InterruptedException | OperationCanceledException e)
        {
            job.cancel();
            // The native job must release its project and restore any detached registration first.
            job.join();
            throw e;
        }
        IStatus result = job.getResult();
        if (monitor.isCanceled() || result.matches(IStatus.CANCEL))
            throw new OperationCanceledException();
        if (!result.isOK())
            throw new CoreException(result);
    }

    // EDT exposes this job through its UI injector only. Check the wizard arguments before use.
    private static Job newImportJob(InfobaseReference infobase, Version version, String name) throws Exception
    {
        var ui = Platform.getBundle(InitialInfobaseInitializationWeavingServiceFactory.BUNDLE);
        if (ui == null)
            throw new IOException("Модуль импорта конфигурации EDT недоступен.");
        ui.start(org.osgi.framework.Bundle.START_TRANSIENT);
        Object plugin = ui.loadClass("com._1c.g5.v8.dt.platform.services.ui.PlatformServicesUiPlugin")
            .getMethod("getDefault").invoke(null);
        Object injector = plugin.getClass().getMethod("getInjector").invoke(plugin);
        var getInstance = ui.loadClass("com.google.inject.Injector").getMethod("getInstance", Class.class);
        Class<?>[] prefix = {InfobaseReference.class, Version.class, String.class, Collection.class, boolean.class,
            IProject.class, boolean.class, Runnable.class};
        var jobClass = ui.loadClass(IbcmdImportWeaving.NEW_JOB.replace('/', '.'));
        var constructor = Arrays.stream(jobClass.getConstructors())
            .filter(c -> Arrays.equals(Arrays.copyOf(c.getParameterTypes(), prefix.length), prefix))
            .findFirst().orElseThrow(() -> new IOException("Несовместимая версия мастера импорта EDT."));
        var types = constructor.getParameterTypes();
        Object[] values = Arrays.copyOf(new Object[] {infobase, version, name, List.of(), false, null, false,
            (Runnable)() -> { }}, types.length);
        for (int i = prefix.length; i < types.length; i++)
            values[i] = getInstance.invoke(injector, types[i]);
        return (Job)constructor.newInstance(values);
    }
}
