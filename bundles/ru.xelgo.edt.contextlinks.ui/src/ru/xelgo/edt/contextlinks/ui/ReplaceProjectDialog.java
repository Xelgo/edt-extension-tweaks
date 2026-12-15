package ru.xelgo.edt.contextlinks.ui;

import java.util.List;

import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.ScrolledComposite;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;

import ru.xelgo.edt.contextlinks.core.SqlInitializationProfile;
import ru.xelgo.edt.contextlinks.ui.ReplaceProjectFromApplicationHandler.Source;

final class ReplaceProjectDialog extends Dialog
{
    private final String projectName;
    private final List<Source> sources;
    private Source source;
    private Button standalone;
    private SqlInitializationSettingsControl settings;
    private SqlInitializationProfile profile;

    ReplaceProjectDialog(Shell parent, String projectName, List<Source> sources)
    {
        super(parent);
        setShellStyle(getShellStyle() | SWT.RESIZE);
        this.projectName = projectName;
        this.sources = sources;
        source = sources.get(0);
    }

    @Override
    protected void configureShell(Shell shell)
    {
        super.configureShell(shell);
        shell.setText(ReplaceProjectFromApplicationHandler.TITLE);
    }

    @Override
    protected Control createDialogArea(Composite parent)
    {
        Composite area = (Composite)super.createDialogArea(parent);
        var scroll = new ScrolledComposite(area, SWT.V_SCROLL);
        var layout = new GridData(SWT.FILL, SWT.FILL, true, true);
        layout.widthHint = 740;
        scroll.setLayoutData(layout);
        scroll.setExpandHorizontal(true);
        scroll.setExpandVertical(true);
        scroll.setShowFocusedControl(true);
        var body = new Composite(scroll, SWT.NONE);
        body.setLayout(new GridLayout());
        scroll.setContent(body);
        new Label(body, SWT.NONE).setText("Приложение проекта «" + projectName + "»");
        var combo = new Combo(body, SWT.READ_ONLY);
        combo.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        for (Source item : sources)
            combo.add(item.label());
        combo.select(0);
        standalone = new Button(body, SWT.CHECK);
        standalone.setText("Использовать автономный сервер 1С (ibcmd) для выгрузки из ИБ");
        settings = new SqlInitializationSettingsControl(body, standalone, 1);
        Runnable resize = () -> {
            int width = scroll.getClientArea().width;
            int height = body.computeSize(width > 0 ? width : layout.widthHint, SWT.DEFAULT, true).y;
            scroll.setMinHeight(height);
            layout.heightHint = Math.min(height, getShell().getMonitor().getClientArea().height * 2 / 3);
        };
        Runnable update = () -> {
            source = sources.get(combo.getSelectionIndex());
            combo.setToolTipText(source.label());
            if (standalone.getSelection())
                settings.select(source.infobase());
            settings.show(standalone.getSelection());
            resize.run();
            if (getShell().isVisible())
                getShell().pack();
        };
        scroll.addListener(SWT.Resize, event -> resize.run());
        for (Control child : body.getChildren())
            if (child instanceof org.eclipse.swt.widgets.Group)
                child.addListener(SWT.Resize, event -> resize.run());
        combo.addListener(SWT.Selection, event -> update.run());
        standalone.addListener(SWT.Selection, event -> update.run());
        update.run();
        return area;
    }

    @Override
    protected void createButtonsForButtonBar(Composite parent)
    {
        createButton(parent, IDialogConstants.OK_ID, "Заменить…", true);
        createButton(parent, IDialogConstants.CANCEL_ID, IDialogConstants.CANCEL_LABEL, false);
    }

    @Override
    protected void okPressed()
    {
        SqlInitializationProfile captured = null;
        try
        {
            if (standalone.getSelection())
            {
                captured = settings.capture();
                String error = captured.validate();
                if (error != null)
                    throw new IllegalArgumentException(error);
            }
            var confirm = new MessageDialog(getShell(), "Заменить исходники проекта?", null,
                "Проект «" + projectName + "»\nПриложение: " + source.label()
                    + "\n\nВсё содержимое src будет заменено без сравнения. Локальные изменения и файлы, "
                    + "которых нет в ИБ, будут удалены. История Git и привязки приложений сохранятся.",
                MessageDialog.WARNING, new String[] {"Заменить", IDialogConstants.CANCEL_LABEL}, 1);
            if (confirm.open() != 0)
                return;
            if (captured != null)
                settings.save(captured);
            profile = captured;
            captured = null;
            super.okPressed();
        }
        catch (Exception e)
        {
            MessageDialog.openError(getShell(), ReplaceProjectFromApplicationHandler.TITLE, e.getMessage());
        }
        finally
        {
            if (captured != null)
                captured.close();
        }
    }

    Source source() { return source; }

    SqlInitializationProfile profile() { return profile; }
}
