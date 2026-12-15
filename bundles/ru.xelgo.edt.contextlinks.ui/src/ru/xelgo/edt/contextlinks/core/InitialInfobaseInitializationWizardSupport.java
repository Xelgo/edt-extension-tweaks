package ru.xelgo.edt.contextlinks.core;

import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.common.notify.impl.AdapterImpl;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.wizard.IWizard;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;

import ru.xelgo.edt.contextlinks.ui.Messages;

/** UI hooks for native creation and full-update wizards. */
public final class InitialInfobaseInitializationWizardSupport
{
    private static final String CONTROL_KEY = "ru.xelgo.edt.contextlinks.initialInfobaseInitialization"; //$NON-NLS-1$

    private InitialInfobaseInitializationWizardSupport()
    {
    }

    public static void attach(Composite parent, Button fullLoad, EObject command, boolean newApplication)
    {
        attach(parent, fullLoad, command, newApplication, SqlInitializationSecureStore::new);
    }

    static void attach(Composite parent, Button fullLoad, EObject command, boolean newApplication,
        java.util.function.Supplier<SqlInitializationSecureStore> stores)
    {
        InitialInfobaseInitializationOptions options = InitialInfobaseInitializationOptions.find(command);
        // A page alone must not expose the mode unless the finish guard was installed, too.
        if (options == null || fullLoad == null || fullLoad.isDisposed()
            || parent.getData(CONTROL_KEY) != null)
            return;

        Button autonomous = new Button(parent, SWT.CHECK | SWT.WRAP);
        autonomous.setText(options.isReadMode()
            ? "Использовать автономный сервер для загрузки (с 8.5.1 + поддерживается threads см. настройки)"
            : newApplication ? Messages.InitialInfobaseInitialization_Label
            : "Использовать автономный сервер для полной загрузки (с 8.5.1 + поддерживается threads см. настройки)");
        autonomous.setToolTipText(options.isReadMode() ? "Разовая выгрузка конфигурации и выбранных расширений из ИБ через ibcmd."
            : newApplication ? Messages.InitialInfobaseInitialization_Tooltip
            : "Доступно при полной загрузке одного отмеченного приложения.");
        GridData data = new GridData(SWT.FILL, SWT.CENTER, true, false);
        if (fullLoad.getLayoutData() instanceof GridData fullLoadData)
            data.horizontalSpan = fullLoadData.horizontalSpan;
        autonomous.setLayoutData(data);
        autonomous.moveBelow(fullLoad);
        parent.setData(CONTROL_KEY, autonomous);
        Button removeSupport = options.isReadMode() ? null : new Button(parent, SWT.CHECK | SWT.WRAP);
        if (removeSupport != null)
        {
            removeSupport.setText("Снять с поддержки при загрузке");
            removeSupport.setToolTipText("Снять поддержку основной конфигурации в целевой ИБ перед загрузкой и после неё. "
                + "При ошибке загрузки поддержка автоматически не восстанавливается. Действует только на текущую загрузку.");
            GridData supportData = new GridData(SWT.FILL, SWT.CENTER, true, false);
            supportData.horizontalSpan = data.horizontalSpan;
            removeSupport.setLayoutData(supportData);
            removeSupport.moveBelow(autonomous);
            removeSupport.addListener(SWT.Selection, event -> options.setRemoveSupport(removeSupport.getSelection()));
        }
        ru.xelgo.edt.contextlinks.ui.SqlInitializationSettingsControl settings =
            new ru.xelgo.edt.contextlinks.ui.SqlInitializationSettingsControl(parent,
                removeSupport == null ? autonomous : removeSupport, data.horizontalSpan, stores);
        options.setSettings(settings);

        java.util.function.Consumer<Boolean> refresh = full -> {
            var target = InfobaseInitializationModel.infobase(command);
            boolean eligible = (options.isReadMode() || full) && (newApplication || InfobaseInitializationModel.isSupported(target));
            if (!eligible)
            {
                options.setSelected(false, false);
                options.clearProfile();
            }
            Runnable update = () -> {
                if (autonomous.isDisposed())
                    return;
                autonomous.setEnabled(eligible);
                autonomous.setSelection(options.isSelected(command));
                if (removeSupport != null)
                {
                    removeSupport.setEnabled(options.isSelected(command));
                    removeSupport.setSelection(options.shouldRemoveSupport(command));
                }
                settings.show(options.isSelected(command));
            };
            if (parent.getDisplay().getThread() == Thread.currentThread())
                update.run();
            else
                parent.getDisplay().asyncExec(update);
        };
        AdapterImpl observer = new AdapterImpl()
        {
            @Override
            public void notifyChanged(Notification notification)
            {
                if (notification.getFeature() instanceof EStructuralFeature feature
                    && "fullLoad".equals(feature.getName())) //$NON-NLS-1$
                    refresh.accept(InitialInfobaseInitializationOptions.isFullLoad(command));
            }
        };
        command.eAdapters().add(observer);
        // This listener also handles the native button before its databinding listener runs.
        org.eclipse.swt.widgets.Listener fullLoadListener = event -> refresh.accept(fullLoad.getSelection());
        fullLoad.addListener(SWT.Selection, fullLoadListener);
        autonomous.addListener(SWT.Selection, event -> {
            options.setSelected(autonomous.getSelection(), InitialInfobaseInitializationOptions.isFullLoad(command));
            if (options.isSelected(command))
            {
                var target = InfobaseInitializationModel.infobase(command);
                if (!newApplication && !InfobaseInitializationModel.isSupported(target))
                {
                    refresh.accept(InitialInfobaseInitializationOptions.isFullLoad(command));
                    return;
                }
                settings.select(target);
            }
            refresh.accept(InitialInfobaseInitializationOptions.isFullLoad(command));
        });
        org.eclipse.emf.ecore.util.EContentAdapter targetObserver = new org.eclipse.emf.ecore.util.EContentAdapter()
        {
            private String selectedTarget = InfobaseInitializationModel.infobase(command) == null ? null
                : InfobaseInitializationModel.identity(InfobaseInitializationModel.infobase(command));

            @Override
            public void notifyChanged(Notification notification)
            {
                super.notifyChanged(notification);
                if (notification.getFeature() instanceof EStructuralFeature)
                {
                    var target = InfobaseInitializationModel.infobase(command);
                    String targetIdentity = target == null ? null : InfobaseInitializationModel.identity(target);
                    if (!java.util.Objects.equals(selectedTarget, targetIdentity))
                        options.setRemoveSupport(false);
                    selectedTarget = targetIdentity;
                    if (target == null || !InfobaseInitializationModel.identity(target).equals(options.identity()))
                        options.clearProfile();
                    if (options.isSelected(command))
                        settings.select(target);
                    refresh.accept(InitialInfobaseInitializationOptions.isFullLoad(command));
                }
            }
        };
        command.eAdapters().add(targetObserver);
        autonomous.addDisposeListener(event -> {
            command.eAdapters().remove(observer);
            command.eAdapters().remove(options);
            command.eAdapters().remove(targetObserver);
            options.clearProfile();
            if (!fullLoad.isDisposed())
                fullLoad.removeListener(SWT.Selection, fullLoadListener);
            if (!parent.isDisposed())
                parent.setData(CONTROL_KEY, null);
        });
        refresh.accept(InitialInfobaseInitializationOptions.isFullLoad(command));
        parent.layout(true, true);
    }

    static boolean hasForegroundHook(Class<?> progress) throws ReflectiveOperationException
    {
        if (progress == null)
            return false;
        var marker = progress.getField(InitialInfobaseInitializationWeavingServiceFactory.PROGRESS_MARKER);
        // EDT's progress operation is a private nested class.
        marker.setAccessible(true);
        return marker.getBoolean(null);
    }

    public static boolean beforeFinish(IWizard wizard, EObject command)
    {
        InitialInfobaseInitializationOptions options = InitialInfobaseInitializationOptions.find(command);
        if (options == null || !options.isSelected(command))
            return true;

        SqlInitializationProfile profile = null;
        try
        {
            var infobase = InfobaseInitializationModel.infobase(command);
            if (!InfobaseInitializationModel.isSupported(infobase))
                throw new IllegalStateException("Для автономной загрузки выберите одну файловую или серверную информационную базу.");
            IbcmdInitializationTransport.requireInstalled();
            if (options.isReadMode())
                IbcmdImportSupport.requireInstalled();
            else
            {
                var ui = org.eclipse.core.runtime.Platform.getBundle(InitialInfobaseInitializationWeavingServiceFactory.BUNDLE);
                Class<?> progress = ui == null ? null
                    : ui.loadClass(InitialInfobaseInitializationWeavingServiceFactory.PROGRESS.replace('/', '.'));
                if (!hasForegroundHook(progress))
                    throw new IllegalStateException("Не подключён обработчик выполнения мастера. Перезапустите EDT.");
            }
            if (options.settings() == null)
                throw new IllegalStateException("Не созданы элементы SQL-настроек.");
            options.settings().select(infobase);
            profile = options.settings().capture();
            String error = profile.validate();
            if (error != null)
                throw new IllegalArgumentException(error);
            options.settings().save(profile);
            options.configure(profile, InfobaseInitializationModel.identity(infobase));
            profile = null;
            if (!InfobaseInitializationModel.isFile(infobase))
                wizard.getContainer().run(true, false, monitor -> {
                try
                {
                    IbcmdInitializationTransport.recover(options.identity(), monitor);
                }
                catch (Exception e)
                {
                    throw new java.lang.reflect.InvocationTargetException(e);
                }
            });
            return true;
        }
        catch (Exception e)
        {
            Throwable cause = e instanceof java.lang.reflect.InvocationTargetException ? e.getCause() : e;
            MessageDialog.openError(wizard.getContainer().getShell(), Messages.InitialInfobaseInitialization_Title,
                cause.getMessage() == null ? "Не удалось подготовить первичную инициализацию." : cause.getMessage());
            return false;
        }
        finally
        {
            if (profile != null)
                profile.close();
        }
    }
}
