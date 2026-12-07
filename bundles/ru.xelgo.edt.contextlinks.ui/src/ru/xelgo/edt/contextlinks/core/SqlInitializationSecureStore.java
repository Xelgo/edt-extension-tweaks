package ru.xelgo.edt.contextlinks.core;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Properties;

import org.eclipse.equinox.security.storage.ISecurePreferences;
import org.eclipse.equinox.security.storage.SecurePreferencesFactory;
import org.eclipse.equinox.security.storage.StorageException;

/** All values, including registration recovery journals, are encrypted. */
public final class SqlInitializationSecureStore
{
    private final ISecurePreferences root;

    public SqlInitializationSecureStore()
    {
        this(SecurePreferencesFactory.getDefault().node("/ru.xelgo.edt.contextlinks/ibcmd/v1"));
    }

    SqlInitializationSecureStore(ISecurePreferences root)
    {
        this.root = root;
    }

    public static String key(String identity)
    {
        try
        {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(identity.getBytes(StandardCharsets.UTF_8)));
        }
        catch (NoSuchAlgorithmException e)
        {
            throw new IllegalStateException(e);
        }
    }

    public Properties read(String key, String entry) throws StorageException, IOException
    {
        if (!root.nodeExists(key))
            return null;
        ISecurePreferences node = root.node(key);
        if (!java.util.Arrays.asList(node.keys()).contains(entry))
            return null;
        if (!node.isEncrypted(entry))
            throw new IOException("Незашифрованная запись SQL-реквизитов отклонена.");
        String serialized = node.get(entry, null);
        if (serialized == null)
            return null;
        Properties values = new Properties();
        values.load(new StringReader(serialized));
        return values;
    }

    public void write(String key, String entry, Properties values) throws IOException, StorageException
    {
        StringWriter serialized = new StringWriter();
        values.store(serialized, null);
        root.node(key).put(entry, serialized.toString(), true);
        root.flush();
    }

    public void remove(String key, String entry) throws IOException
    {
        if (root.nodeExists(key))
        {
            root.node(key).remove(entry);
            root.flush();
        }
    }
}
