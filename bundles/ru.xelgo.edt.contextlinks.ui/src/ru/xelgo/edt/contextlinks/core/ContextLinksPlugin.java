package ru.xelgo.edt.contextlinks.core;

import org.eclipse.core.runtime.Plugin;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;

import org.eclipse.equinox.service.weaving.IWeavingServiceFactory;

/**
 * Starts the plugin early enough for OSGi-level services.
 */
public final class ContextLinksPlugin
    extends Plugin
{
    private ServiceRegistration<IWeavingServiceFactory> bslUiWeavingRegistration;
    private ServiceRegistration<IWeavingServiceFactory> queryWizardWeavingRegistration;
    private ServiceRegistration<IWeavingServiceFactory> initialInfobaseWizardWeavingRegistration;

    @Override
    public void start(BundleContext context)
        throws Exception
    {
        super.start(context);
        initialInfobaseWizardWeavingRegistration = context.registerService(IWeavingServiceFactory.class,
            new InitialInfobaseInitializationWeavingServiceFactory(), null);
        bslUiWeavingRegistration =
            context.registerService(IWeavingServiceFactory.class, new ContextLinksBslUiWeavingServiceFactory(), null);

        if (ContextLinksPreferences.isQueryWizardEnabled())
        {
            queryWizardWeavingRegistration =
                context.registerService(IWeavingServiceFactory.class, new ContextLinksQueryWizardWeavingServiceFactory(),
                    null);
            ContextLinks.logDebug("EDT Extension Tweaks Query Wizard weaving service registered"); //$NON-NLS-1$
        }
        else
        {
            ContextLinks.logDebug("EDT Extension Tweaks Query Wizard weaving service disabled by preferences"); //$NON-NLS-1$
        }
        ContextLinksV8GlobalScopeProviderRegistrar.ensureRegistered();
        ContextLinksInfobaseSynchronizationManagerRegistrar.ensureRegistered();
    }

    @Override
    public void stop(BundleContext context)
        throws Exception
    {
        ru.xelgo.edt.contextlinks.ui.ContextLinksGitChangedFilterManager.shutdown();
        ru.xelgo.edt.contextlinks.ui.AdoptedFormReloadListener.stop();
        ContextLinksInfobaseSynchronizationManagerRegistrar.unregister();
        if (initialInfobaseWizardWeavingRegistration != null)
        {
            initialInfobaseWizardWeavingRegistration.unregister();
            initialInfobaseWizardWeavingRegistration = null;
        }
        if (queryWizardWeavingRegistration != null)
        {
            queryWizardWeavingRegistration.unregister();
            queryWizardWeavingRegistration = null;
        }
        if (bslUiWeavingRegistration != null)
        {
            bslUiWeavingRegistration.unregister();
            bslUiWeavingRegistration = null;
        }
        super.stop(context);
    }
}
