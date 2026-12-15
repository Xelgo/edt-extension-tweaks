package ru.xelgo.edt.contextlinks.ui;

import static org.junit.Assert.*;

import java.lang.reflect.Proxy;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.junit.Test;

import com._1c.g5.v8.dt.platform.services.model.ModelFactory;

public class ReplaceProjectDialogTest
{
    @Test public void onlyMainProjectRootsMatch()
    {
        assertFalse(ProjectSelection.isMainConfigurationProject(null));
        assertFalse(ProjectSelection.isMainConfigurationProject("src/Configuration/Configuration.mdo"));
        assertFalse(ProjectSelection.isMainConfigurationProject(project(false, "V8ConfigurationNature")));
        assertFalse(ProjectSelection.isMainConfigurationProject(project(true, "V8ExtensionNature")));
        assertTrue(ProjectSelection.isMainConfigurationProject(project(true, "V8ConfigurationNature")));
    }

    private static IProject project(boolean accessible, String nature)
    {
        return (IProject)Proxy.newProxyInstance(IProject.class.getClassLoader(), new Class<?>[] {IProject.class},
            (proxy, method, arguments) -> switch (method.getName())
            {
                case "isAccessible" -> accessible;
                case "hasNature" -> ("com._1c.g5.v8.dt.core." + nature).equals(arguments[0]);
                default -> throw new AssertionError(method);
            });
    }

    @Test public void selectsOnlyOneSourceAndDefaultsToNativeImport()
    {
        Display display = new Display();
        Shell shell = new Shell(display);
        try
        {
            var first = source("one");
            var second = source("two");
            var dialog = new ReplaceProjectDialog(shell, "test", List.of(first, second));
            dialog.create();
            Combo combo = findCombo(dialog.getShell());
            assertNotNull(combo);
            assertEquals(2, combo.getItemCount());
            assertSame(first, dialog.source());
            combo.select(1);
            combo.notifyListeners(SWT.Selection, new Event());
            assertSame(second, dialog.source());
            assertNull(dialog.profile());
            dialog.close();
        }
        finally
        {
            shell.dispose();
            display.dispose();
        }
    }

    private static ReplaceProjectFromApplicationHandler.Source source(String name)
    {
        var ib = ModelFactory.eINSTANCE.createInfobaseReference();
        var connection = ModelFactory.eINSTANCE.createFileConnectionString();
        connection.setFile("C:/" + name);
        ib.setConnectionString(connection);
        return new ReplaceProjectFromApplicationHandler.Source(name, ib);
    }

    private static Combo findCombo(Composite parent)
    {
        for (var child : parent.getChildren())
        {
            if (child instanceof Combo combo)
                return combo;
            if (child instanceof Composite composite)
            {
                var combo = findCombo(composite);
                if (combo != null)
                    return combo;
            }
        }
        return null;
    }
}
