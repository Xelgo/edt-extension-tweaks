package ru.xelgo.edt.contextlinks.core;

import org.eclipse.core.runtime.*;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.*;

/** One-shot read transport; never enables EDT's persistent standalone application mode. */
public final class IbcmdImportSupport
{
    private IbcmdImportSupport() { }

    private static final QualifiedName OPTIONS = new QualifiedName("ru.xelgo.edt.contextlinks.ui", "ibcmdReadOptions");

    public static void schedule(Job job, EObject command, IProgressMonitor monitor) throws CoreException
    {
        var options = InitialInfobaseInitializationOptions.find(command);
        boolean selected = options != null && options.isSelected(command);
        if (selected && options.profile() == null)
            throw new CoreException(new Status(IStatus.ERROR, "ru.xelgo.edt.contextlinks.ui", "Не заданы параметры импорта ibcmd."));
        scheduleRead(job, selected ? options.copyForBackgroundRead() : null);
    }

    static void scheduleRead(Job job, InitialInfobaseInitializationOptions options)
    {
        if (options != null)
        {
            job.setProperty(OPTIONS, options);
            job.addJobChangeListener(new org.eclipse.core.runtime.jobs.JobChangeAdapter() {
                @Override public void done(org.eclipse.core.runtime.jobs.IJobChangeEvent event) { release(job); }
            });
        }
        try { job.schedule(); }
        catch (RuntimeException e) { release(job); throw e; }
    }

    public static IStatus run(Job job, IProgressMonitor monitor)
    {
        var options = (InitialInfobaseInitializationOptions)job.getProperty(OPTIONS);
        try
        {
            if (options != null)
                return IbcmdInitializationTransport.runReadJob(job, options, monitor);
            var nativeRun = job.getClass().getDeclaredMethod("ibcmdRunNative", IProgressMonitor.class);
            nativeRun.setAccessible(true); return (IStatus)nativeRun.invoke(job, monitor);
        }
        catch (OperationCanceledException e) { return Status.CANCEL_STATUS; }
        catch (Exception e) { return new Status(IStatus.ERROR, "ru.xelgo.edt.contextlinks.ui", e.getMessage(), e); }
        finally { release(job); }
    }

    private static void release(Job job)
    {
        var options = (InitialInfobaseInitializationOptions)job.getProperty(OPTIONS);
        job.setProperty(OPTIONS, null);
        if (options != null) options.clearProfile();
    }

    public static boolean beforeFinish(org.eclipse.jface.wizard.IWizard wizard, EObject command)
    {
        hidePersistentStandalone(wizard.getContainer().getShell());
        return InitialInfobaseInitializationWizardSupport.beforeFinish(wizard, command);
    }

    public static void requireInstalled() throws Exception
    {
        for (String name : new String[] {IbcmdImportWeaving.NEW_JOB, IbcmdImportWeaving.CHANGES_JOB, IbcmdImportWeaving.ASSIST})
        {
            String bundleName = (name.equals(IbcmdImportWeaving.NEW_JOB) || name.equals(IbcmdImportWeaving.CHANGES_JOB))
                ? InitialInfobaseInitializationWeavingServiceFactory.BUNDLE : "com._1c.g5.v8.dt.platform.services.core";
            var bundle = Platform.getBundle(bundleName);
            if (bundle == null || !bundle.loadClass(name.replace('/', '.')).getField(IbcmdImportWeaving.MARKER).getBoolean(null))
                throw new IllegalStateException("Не подключён обработчик импорта ibcmd. Перезапустите EDT.");
        }
    }

    public static void hidePersistentStandalone(Composite parent)
    {
        Control[] children = parent.getChildren();
        for (int i = 0; i < children.length; i++)
        {
            Control child = children[i];
            if (child instanceof Composite composite) hidePersistentStandalone(composite);
            if (child instanceof Button button && button.getText().contains("Использовать автономный сервер 1С"))
            {
                if (button.getSelection()) { button.setSelection(false); button.notifyListeners(SWT.Selection, new Event()); }
                hide(button);
                if (i + 1 < children.length && children[i + 1] instanceof Link link && link.getText().contains("Подробнее"))
                    hide(link);
            }
        }
        parent.layout(true, true);
    }

    private static void hide(Control control)
    {
        GridData data = control.getLayoutData() instanceof GridData existing ? existing : new GridData();
        data.exclude = true; control.setLayoutData(data); control.setVisible(false);
    }
}
