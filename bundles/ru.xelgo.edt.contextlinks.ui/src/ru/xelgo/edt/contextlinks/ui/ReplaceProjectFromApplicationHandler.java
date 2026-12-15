package ru.xelgo.edt.contextlinks.ui;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.dialogs.ProgressMonitorDialog;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;
import org.eclipse.ui.ide.IDE;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.platform.services.model.ServerConnectionString;
import com._1c.g5.wiring.ServiceAccess;
import com.e1c.g5.dt.applications.IApplicationManager;

import ru.xelgo.edt.contextlinks.core.InfobaseInitializationModel;
import ru.xelgo.edt.contextlinks.core.ProjectReplacement;

public final class ReplaceProjectFromApplicationHandler extends AbstractHandler
{
    static final String TITLE = "Заменить на проект из приложения";

    record Source(String name, InfobaseReference infobase)
    {
        String label()
        {
            String target = infobase.getConnectionString() instanceof ServerConnectionString server
                ? server.getServer() + "/" + server.getReference() : InfobaseInitializationModel.filePath(infobase);
            return name + "  —  " + target;
        }
    }

    @Override
    public Object execute(ExecutionEvent event)
    {
        if (!(HandlerUtil.getCurrentSelection(event) instanceof IStructuredSelection selection)
            || selection.size() != 1 || !(selection.getFirstElement() instanceof IProject project)
            || !ProjectSelection.isMainConfigurationProject(project))
            return null;

        Shell shell = HandlerUtil.getActiveShell(event);
        try
        {
            List<Source> sources = sources(project);
            if (sources.isEmpty())
            {
                MessageDialog.openInformation(shell, TITLE, "К проекту «" + project.getName()
                    + "» не привязано ни одного приложения с файловой или серверной ИБ.");
                return null;
            }
            var dialog = new ReplaceProjectDialog(shell, project.getName(), sources);
            if (dialog.open() != Window.OK)
                return null;

            try (var profile = dialog.profile())
            {
                if (!IDE.saveAllEditors(new IProject[] {project}, true))
                    return null;
                new ProgressMonitorDialog(shell).run(true, true, monitor -> {
                    try
                    {
                        ProjectReplacement.replace(project, dialog.source().infobase(), profile, monitor);
                    }
                    catch (OperationCanceledException e)
                    {
                        throw new InterruptedException();
                    }
                    catch (Exception e)
                    {
                        throw new InvocationTargetException(e);
                    }
                });
            }
            MessageDialog.openInformation(shell, TITLE, "Исходники проекта «" + project.getName()
                + "» заменены из приложения «" + dialog.source().name() + "».");
        }
        catch (InterruptedException | OperationCanceledException e)
        {
            // The user cancelled before the swap.
        }
        catch (Exception e)
        {
            Throwable error = e;
            while (error instanceof InvocationTargetException && error.getCause() != null)
                error = error.getCause();
            MessageDialog.openError(shell, TITLE, error.getMessage() == null ? error.toString() : error.getMessage());
        }
        return null;
    }

    private static List<Source> sources(IProject project) throws Exception
    {
        var manager = ServiceAccess.get(IApplicationManager.class);
        if (manager == null)
            throw new IllegalStateException("Служба приложений EDT недоступна.");
        List<Source> result = new ArrayList<>();
        for (var app : manager.getApplications(project))
        {
            if (!project.equals(app.getProject()))
                continue;
            var ib = ConfigureApplicationUpdateProjectsHandler.getInfobase(app);
            if (InfobaseInitializationModel.isSupported(ib))
                result.add(new Source(app.getName(), ib));
        }
        return result;
    }
}
