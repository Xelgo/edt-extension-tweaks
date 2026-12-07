package ru.xelgo.edt.contextlinks.core;

import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.platform.services.model.ServerConnectionString;

public final class InfobaseInitializationModel
{
    private InfobaseInitializationModel()
    {
    }

    public static InfobaseReference infobase(EObject command)
    {
        if (value(command, "description") instanceof EObject description
            && value(description, "infobase") instanceof InfobaseReference target)
            return target;
        Object applications = value(command, "applicationDescriptions");
        if (applications instanceof List<?> selected && !selected.isEmpty())
        {
            if (selected.size() == 1 && selected.get(0) instanceof EObject description
                && value(description, "application") instanceof com.e1c.g5.dt.applications.infobases.IInfobaseApplication app)
                return app.getInfobase();
            return null;
        }
        Object descriptions = value(command, "infobaseDescriptions");
        if (descriptions instanceof List<?> list && list.size() == 1 && list.get(0) instanceof EObject description
            && value(description, "infobase") instanceof InfobaseReference infobase)
            return infobase;
        return null;
    }

    public static Object value(EObject object, String name)
    {
        var feature = object == null ? null : object.eClass().getEStructuralFeature(name);
        return feature == null ? null : object.eGet(feature);
    }

    public static String identity(InfobaseReference infobase)
    {
        return infobase.getUuid() + "|" + infobase.getConnectionString().asConnectionString();
    }

    public static boolean isSupported(InfobaseReference infobase)
    {
        return infobase != null && (infobase.getConnectionString() instanceof ServerConnectionString
            || infobase.getConnectionString() instanceof com._1c.g5.v8.dt.platform.services.model.FileConnectionString);
    }

    public static boolean isFile(InfobaseReference infobase)
    {
        return infobase != null && infobase.getConnectionString()
            instanceof com._1c.g5.v8.dt.platform.services.model.FileConnectionString;
    }

    public static String filePath(InfobaseReference infobase)
    {
        return isFile(infobase)
            ? ((com._1c.g5.v8.dt.platform.services.model.FileConnectionString)infobase.getConnectionString()).getFile() : "";
    }

    public static String databaseName(InfobaseReference infobase)
    {
        return infobase != null && infobase.getConnectionString() instanceof ServerConnectionString server
            ? server.getReference() : "";
    }

    public static String host(InfobaseReference infobase)
    {
        if (infobase != null && infobase.getConnectionString() instanceof ServerConnectionString server)
            return server.getServer().split(":", 2)[0];
        return "localhost";
    }
}
