package ru.xelgo.edt.contextlinks.ui;

import java.util.Properties;

import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Text;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;

import ru.xelgo.edt.contextlinks.core.InfobaseInitializationModel;
import ru.xelgo.edt.contextlinks.core.SqlInitializationProfile;
import ru.xelgo.edt.contextlinks.core.SqlInitializationSecureStore;

/** One-shot ibcmd connection settings; passwords are saved only in encrypted storage. */
public final class SqlInitializationSettingsControl
{
    private final java.util.function.Supplier<SqlInitializationSecureStore> stores;
    private final Group group;
    private final Text server;
    private final Text database;
    private final Button integrated;
    private final Text user;
    private final Text password;
    private final Text ras;
    private final Text clusterUser;
    private final Text clusterPassword;
    private final Text infobaseUser;
    private final Text infobasePassword;
    private final Button remember;
    private final Button unsafe;
    private final Button recovery;
    private final Label fileNote;
    private final Label handoff;
    private final Label domainNote;
    private boolean fileMode;
    private String filePath = "";
    private String identity;
    private String key;
    private String defaultDatabase = "";
    private boolean storageAvailable = true;

    public SqlInitializationSettingsControl(Composite parent, Button anchor, int columns)
    {
        this(parent, anchor, columns, SqlInitializationSecureStore::new);
    }

    public SqlInitializationSettingsControl(Composite parent, Button anchor, int columns,
        java.util.function.Supplier<SqlInitializationSecureStore> stores)
    {
        this.stores = stores;
        group = new Group(parent, SWT.NONE);
        group.setText("Подключение SQL для первичной инициализации");
        group.setLayout(new GridLayout(2, false));
        GridData layout = new GridData(SWT.FILL, SWT.TOP, true, false);
        layout.horizontalSpan = columns;
        group.setLayoutData(layout);
        group.moveBelow(anchor);
        fileNote = new Label(group, SWT.WRAP);
        fileNote.setLayoutData(span());
        server = field(group, "Сервер SQL:", false);
        database = field(group, "Имя SQL-базы:", false);
        database.setToolTipText("Если поле пустое, используется имя информационной базы 1С (Ref).");
        integrated = new Button(group, SWT.CHECK);
        integrated.setText("Подключаться к SQL Server от текущей учётной записи Windows");
        integrated.setLayoutData(span());
        user = field(group, "Пользователь SQL:", false);
        password = field(group, "Пароль SQL:", true);
        domainNote = new Label(group, SWT.WRAP);
        domainNote.setText("При авторизации Windows ibcmd запускается от пользователя EDT. "
            + "Этой учётной записи нужен доступ к SQL-базе.");
        domainNote.setLayoutData(span());
        unsafe = new Button(group, SWT.CHECK | SWT.WRAP);
        unsafe.setText("Небезопасный режим (возможно повреждение базы): не отсоединять ИБ от кластера");
        unsafe.setToolTipText("Плагин не обращается к агенту кластера, не проверяет сеансы и не запрещает задания. "
            + "Одновременная работа кластера и ibcmd с SQL-базой может привести к её повреждению.");
        unsafe.setSelection(true);
        GridData unsafeData = span(); unsafeData.widthHint = 600;
        unsafe.setLayoutData(unsafeData);
        ras = field(group, "Агент кластера 1С:", false);
        clusterUser = field(group, "Администратор кластера (если задан):", false);
        clusterPassword = field(group, "Пароль администратора кластера:", true);
        infobaseUser = field(group, "Пользователь ИБ 1С (для ibcmd):", false);
        infobasePassword = field(group, "Пароль ИБ 1С (для ibcmd):", true);
        Label infobaseNote = new Label(group, SWT.WRAP);
        infobaseNote.setText("Для ibcmd укажите пользователя ИБ с аутентификацией 1С. "
            + "Если поля пустые, используются имя и пароль из настроек доступа EDT. "
            + "Доменный вход в ИБ через ibcmd не поддерживается. Настройки входа EDT не меняются.");
        GridData infobaseNoteData = span();
        infobaseNoteData.widthHint = 600;
        infobaseNote.setLayoutData(infobaseNoteData);
        remember = new Button(group, SWT.CHECK);
        remember.setText("Сохранить реквизиты на этом компьютере в защищённом хранилище EDT");
        remember.setSelection(true);
        remember.setLayoutData(span());
        recovery = new Button(group, SWT.PUSH);
        recovery.setText("Восстановить регистрацию после прерванной инициализации…");
        recovery.setLayoutData(span());
        recovery.addListener(SWT.Selection, event -> {
            if (identity == null)
                return;
            boolean[] restored = {false};
            try
            {
                new org.eclipse.jface.dialogs.ProgressMonitorDialog(group.getShell()).run(true, false, monitor -> {
                    try
                    {
                        restored[0] = ru.xelgo.edt.contextlinks.core.IbcmdInitializationTransport.recover(identity, monitor);
                    }
                    catch (Exception e)
                    {
                        throw new java.lang.reflect.InvocationTargetException(e);
                    }
                });
                MessageDialog.openInformation(group.getShell(), "Восстановление регистрации ИБ",
                    restored[0] ? "Регистрация ИБ восстановлена." : "Для этой ИБ нет незавершённой инициализации.");
            }
            catch (Exception e)
            {
                Throwable cause = e instanceof java.lang.reflect.InvocationTargetException ? e.getCause() : e;
                MessageDialog.openError(group.getShell(), "Восстановление регистрации ИБ", cause.getMessage());
            }
        });
        handoff = new Label(group, SWT.WRAP);
        handoff.setText("На время загрузки регистрация этой ИБ будет снята с кластера и затем восстановлена. "
            + "SQL-база сохраняется. UUID регистрации в кластере изменится. "
            + "SQL-база должна быть зарегистрирована только для выбранной ИБ.");
        GridData noteData = span();
        noteData.widthHint = 600;
        handoff.setLayoutData(noteData);
        integrated.addListener(SWT.Selection, event -> updateAuthentication(true));
        unsafe.addListener(SWT.Selection, event -> show(group.getVisible()));
        show(false);
    }

    private static GridData span()
    {
        GridData data = new GridData(SWT.FILL, SWT.CENTER, true, false);
        data.horizontalSpan = 2;
        return data;
    }

    private static Text field(Composite parent, String label, boolean secret)
    {
        new Label(parent, SWT.NONE).setText(label);
        Text field = new Text(parent, SWT.BORDER | (secret ? SWT.PASSWORD : SWT.NONE));
        field.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        return field;
    }

    public void show(boolean visible)
    {
        updateVisibility();
        ((GridData)group.getLayoutData()).exclude = !visible;
        group.setVisible(visible);
        group.getParent().layout(true, true);
        if (visible && group.getShell().isVisible())
        {
            var shell = group.getShell();
            var size = shell.computeSize(Math.max(shell.getSize().x, 760), SWT.DEFAULT, true);
            var screen = shell.getMonitor().getClientArea();
            int width = Math.min(size.x, screen.width);
            int height = Math.min(size.y, screen.height);
            var location = shell.getLocation();
            shell.setBounds(Math.max(screen.x, Math.min(location.x, screen.x + screen.width - width)),
                Math.max(screen.y, Math.min(location.y, screen.y + screen.height - height)), width, height);
        }
    }

    private static void visible(org.eclipse.swt.widgets.Control control, boolean show)
    {
        GridData data = control.getLayoutData() instanceof GridData existing ? existing : new GridData();
        data.exclude = !show;
        control.setLayoutData(data);
        control.setVisible(show);
    }

    private void fieldVisible(Text field, boolean show)
    {
        var siblings = group.getChildren();
        for (int i = 1; i < siblings.length; i++)
        {
            if (siblings[i] == field)
                visible(siblings[i - 1], show);
        }
        visible(field, show);
    }

    private void updateVisibility()
    {
        group.setText(fileMode ? "Файловая информационная база" : "Подключение к информационной базе через ibcmd");
        visible(fileNote, fileMode);
        for (Text field : new Text[] {server, database, user, password})
            fieldVisible(field, !fileMode);
        visible(integrated, !fileMode);
        visible(domainNote, !fileMode);
        visible(unsafe, !fileMode);
        for (Text field : new Text[] {ras, clusterUser, clusterPassword})
            fieldVisible(field, !fileMode && !unsafe.getSelection());
        visible(recovery, !fileMode);
        visible(handoff, !fileMode);
        handoff.setText(unsafe.getSelection()
            ? "Небезопасный режим: регистрация остаётся в кластере. Сеансы и задания кластера не проверяются. "
                + "Соответствие SQL-цели регистрации ИБ не проверяется."
            : "На время загрузки регистрация этой ИБ будет снята с кластера и затем восстановлена. "
                + "SQL-база сохраняется. UUID регистрации в кластере изменится. "
                + "SQL-база должна быть зарегистрирована только для выбранной ИБ.");
    }

    public void select(InfobaseReference infobase)
    {
        if (infobase == null)
        {
            identity = null;
            key = null;
            fileMode = false;
            filePath = "";
            unsafe.setSelection(true);
            defaultDatabase = "";
            server.setText(""); database.setText(""); user.setText(""); password.setText("");
            clusterUser.setText(""); clusterPassword.setText(""); ras.setText("");
            infobaseUser.setText(""); infobasePassword.setText("");
            updateVisibility();
            return;
        }
        String selectedIdentity = InfobaseInitializationModel.identity(infobase);
        if (selectedIdentity.equals(identity))
            return;
        identity = selectedIdentity;
        key = SqlInitializationSecureStore.key(identity);
        fileMode = InfobaseInitializationModel.isFile(infobase);
        filePath = InfobaseInitializationModel.filePath(infobase);
        unsafe.setSelection(true);
        infobaseUser.setText("");
        infobasePassword.setText("");
        if (fileMode)
        {
            server.setText(""); database.setText(""); user.setText(""); password.setText("");
            ras.setText(""); clusterUser.setText(""); clusterPassword.setText("");
            fileNote.setText("Каталог ИБ: " + filePath + "\nДля файловой базы реквизиты SQL и кластера не требуются.");
        }
        else
        {
            defaultDatabase = InfobaseInitializationModel.databaseName(infobase);
            server.setText(InfobaseInitializationModel.host(infobase));
            database.setText(defaultDatabase);
            database.setMessage(defaultDatabase);
            integrated.setSelection(true);
            user.setText("");
            password.setText("");
            ras.setText(InfobaseInitializationModel.host(infobase) + ":1540");
            clusterUser.setText("");
            clusterPassword.setText("");
        }
        storageAvailable = true;
        remember.setEnabled(true);
        remember.setSelection(true);
        try
        {
            Properties stored = stores.get().read(key, "profile");
            if (stored != null && identity.equals(stored.getProperty("identity")))
            {
                try (SqlInitializationProfile profile = SqlInitializationProfile.from(stored))
                {
                    if (profile.isFile() == fileMode)
                    {
                        infobaseUser.setText(profile.infobaseUser());
                        infobasePassword.setText(profile.infobasePassword());
                        if (!fileMode)
                        {
                            server.setText(profile.server);
                            database.setText(profile.database);
                            integrated.setSelection(profile.integrated);
                            user.setText(profile.user());
                            char[] savedPassword = profile.password();
                            password.setText(new String(savedPassword));
                            java.util.Arrays.fill(savedPassword, '\0');
                            unsafe.setSelection(profile.unsafe);
                            ras.setText(profile.agentAddress.isBlank()
                                ? InfobaseInitializationModel.host(infobase) + ":1540" : profile.agentAddress);
                            clusterUser.setText(profile.clusterUser);
                            clusterPassword.setText(profile.clusterPassword());
                        }
                    }
                }
            }
        }
        catch (Exception e)
        {
            storageAvailable = false;
            remember.setSelection(false);
            remember.setEnabled(false);
            MessageDialog.openError(group.getShell(), "Реквизиты подключения ibcmd",
                "Не удалось открыть защищённое хранилище. Сохранение реквизитов недоступно. "
                    + "Для режима с отсоединением ИБ восстановите доступ к хранилищу журнала регистрации.");
        }
        updateAuthentication(false);
        updateVisibility();
    }

    private void updateAuthentication(boolean clear)
    {
        boolean sqlAuthentication = !integrated.getSelection();
        if (!sqlAuthentication && clear)
        {
            user.setText("");
            password.setText("");
        }
        user.setEnabled(sqlAuthentication);
        password.setEnabled(sqlAuthentication);
    }

    public SqlInitializationProfile capture()
    {
        if (fileMode)
            return SqlInitializationProfile.file(filePath,
                infobaseUser.getText().toCharArray(), infobasePassword.getText().toCharArray());
        return new SqlInitializationProfile(server.getText(),
            database.getText().isBlank() ? defaultDatabase : database.getText(), "MSSQLServer",
            integrated.getSelection(), user.getText().toCharArray(), password.getText().toCharArray(),
            ras.getText(), clusterUser.getText(), clusterPassword.getText().toCharArray(), unsafe.getSelection(),
            infobaseUser.getText().toCharArray(), infobasePassword.getText().toCharArray());
    }

    public void save(SqlInitializationProfile profile) throws Exception
    {
        if (remember.getSelection())
        {
            if (!storageAvailable)
                throw new IllegalStateException("Защищённое хранилище недоступно.");
            Properties values = profile.properties();
            values.setProperty("identity", identity);
            stores.get().write(key, "profile", values);
        }
        else if (storageAvailable)
            stores.get().remove(key, "profile");
    }

    public String identity()
    {
        return identity;
    }
}
