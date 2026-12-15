package ru.xelgo.edt.contextlinks.core;

import org.eclipse.emf.common.notify.impl.AdapterImpl;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

/** Per-wizard options; never shared between infobases or persisted in a project. */
public final class InitialInfobaseInitializationOptions
    extends AdapterImpl
{
    private boolean selected;
    private boolean readMode;
    private boolean removeSupport;
    private SqlInitializationProfile profile;
    private String identity;
    private ru.xelgo.edt.contextlinks.ui.SqlInitializationSettingsControl settings;

    public void setSettings(ru.xelgo.edt.contextlinks.ui.SqlInitializationSettingsControl settings)
    {
        this.settings = settings;
    }

    public ru.xelgo.edt.contextlinks.ui.SqlInitializationSettingsControl settings()
    {
        return settings;
    }

    public void configure(SqlInitializationProfile value, String identity)
    {
        clearProfile();
        this.profile = value;
        this.identity = identity;
    }

    public SqlInitializationProfile profile()
    {
        return profile;
    }

    public String identity()
    {
        return identity;
    }

    public void clearProfile()
    {
        if (profile != null)
            profile.close();
        profile = null;
        identity = null;
    }

    private InitialInfobaseInitializationOptions()
    {
    }

    public static void markGuardInstalled(EObject command)
    {
        if (command != null && find(command) == null)
            command.eAdapters().add(new InitialInfobaseInitializationOptions());
    }

    InitialInfobaseInitializationOptions copyForBackgroundRead()
    {
        return forRead(profile, identity);
    }

    static InitialInfobaseInitializationOptions forRead(SqlInitializationProfile profile, String identity)
    {
        var copy = new InitialInfobaseInitializationOptions();
        copy.selected = true;
        copy.readMode = true;
        copy.configure(profile.copy(), identity);
        return copy;
    }

    public static void markImportGuardInstalled(EObject command)
    {
        markGuardInstalled(command);
        find(command).readMode = true;
    }

    public boolean isReadMode()
    {
        return readMode;
    }

    public static InitialInfobaseInitializationOptions find(EObject command)
    {
        if (command == null)
            return null;
        for (var adapter : command.eAdapters())
        {
            if (adapter instanceof InitialInfobaseInitializationOptions options)
                return options;
        }
        return null;
    }

    public static boolean useForeground(boolean newApplication, EObject command)
    {
        InitialInfobaseInitializationOptions options = find(command);
        return newApplication || options != null && options.isSelected(command);
    }

    public static boolean isFullLoad(EObject command)
    {
        EStructuralFeature feature = command == null ? null : command.eClass().getEStructuralFeature("fullLoad"); //$NON-NLS-1$
        return feature != null && Boolean.TRUE.equals(command.eGet(feature));
    }

    public boolean isSelected(EObject command)
    {
        return selected && (readMode || isFullLoad(command));
    }

    public boolean shouldRemoveSupport(EObject command)
    {
        return !readMode && isSelected(command) && removeSupport;
    }

    public void setRemoveSupport(boolean value)
    {
        removeSupport = !readMode && selected && value;
    }

    public void setSelected(boolean value, boolean fullLoad)
    {
        selected = value && (readMode || fullLoad);
        if (!selected)
            removeSupport = false;
    }
}
