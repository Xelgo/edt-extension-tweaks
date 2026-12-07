package ru.xelgo.edt.contextlinks.core;

import java.util.Arrays;
import java.util.Properties;

/** An immutable target with explicitly owned secret buffers. Never log this object. */
public final class SqlInitializationProfile implements AutoCloseable
{
    public final String server;
    public final String database;
    public final String dbms;
    public final boolean integrated;
    public final String agentAddress;
    public final String clusterUser;
    public final boolean unsafe;
    private final char[] user;
    private final char[] password;
    private final char[] clusterPassword;

    public SqlInitializationProfile(String server, String database, String dbms, boolean integrated,
        char[] user, char[] password, String agentAddress, String clusterUser, char[] clusterPassword)
    {
        this(server, database, dbms, integrated, user, password, agentAddress, clusterUser, clusterPassword, false);
    }

    public SqlInitializationProfile(String server, String database, String dbms, boolean integrated,
        char[] user, char[] password, String agentAddress, String clusterUser, char[] clusterPassword, boolean unsafe)
    {
        this.unsafe = unsafe;
        this.server = server.strip();
        this.database = database.strip();
        this.dbms = dbms;
        this.integrated = integrated;
        this.user = integrated ? new char[0] : user.clone();
        this.password = integrated ? new char[0] : password.clone();
        this.agentAddress = unsafe ? "" : agentAddress.strip();
        this.clusterUser = unsafe ? "" : clusterUser.strip();
        this.clusterPassword = unsafe ? new char[0] : clusterPassword.clone();
    }

    public SqlInitializationProfile copy()
    {
        return new SqlInitializationProfile(server, database, dbms, integrated, user, password,
            agentAddress, clusterUser, clusterPassword, unsafe);
    }

    public String user()
    {
        return new String(user);
    }

    public char[] password()
    {
        return password.clone();
    }

    public String clusterPassword()
    {
        return new String(clusterPassword);
    }

    public static SqlInitializationProfile file(String path)
    {
        return new SqlInitializationProfile("", path, "File", true, new char[0], new char[0], "", "", new char[0], false);
    }

    public boolean isFile()
    {
        return "File".equals(dbms);
    }

    public String validate()
    {
        if (isFile())
        {
            try
            {
                if (!java.nio.file.Files.isRegularFile(java.nio.file.Path.of(database).resolve("1Cv8.1CD")))
                    return "В каталоге выбранной файловой ИБ не найден файл 1Cv8.1CD.";
            }
            catch (java.nio.file.InvalidPathException e)
            {
                return "Некорректный путь файловой информационной базы.";
            }
            return null;
        }
        if (server.isBlank())
            return "Укажите сервер SQL.";
        if (database.isBlank())
            return "Укажите имя SQL-базы или выберите информационную базу 1С.";
        if (!integrated && user.length == 0)
            return "Укажите пользователя SQL или включите авторизацию Windows.";
        if (!integrated && password.length == 0)
            return "Укажите пароль SQL.";
        if (!unsafe && agentAddress.isBlank())
            return "Укажите адрес агента кластера 1С.";
        for (String value : new String[] {server, database, dbms, user(), new String(password), agentAddress, clusterUser})
        {
            if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0 || value.indexOf('\0') >= 0)
                return "Реквизиты не должны содержать перевод строки или нулевой символ.";
        }
        return null;
    }

    public Properties properties()
    {
        Properties values = new Properties();
        values.setProperty("version", "2");
        values.setProperty("unsafe", Boolean.toString(unsafe));
        values.setProperty("server", server);
        values.setProperty("database", database);
        values.setProperty("dbms", dbms);
        values.setProperty("integrated", Boolean.toString(integrated));
        values.setProperty("user", user());
        values.setProperty("password", new String(password));
        values.setProperty("agentAddress", agentAddress);
        values.setProperty("clusterUser", clusterUser);
        values.setProperty("clusterPassword", clusterPassword());
        return values;
    }

    public static SqlInitializationProfile from(Properties values)
    {
        return new SqlInitializationProfile(values.getProperty("server", ""), values.getProperty("database", ""),
            values.getProperty("dbms", "MSSQLServer"), Boolean.parseBoolean(values.getProperty("integrated", "false")),
            values.getProperty("user", "").toCharArray(), values.getProperty("password", "").toCharArray(),
            values.getProperty("agentAddress", ""), values.getProperty("clusterUser", ""),
            values.getProperty("clusterPassword", "").toCharArray(),
            Boolean.parseBoolean(values.getProperty("unsafe", "true")));
    }

    @Override
    public void close()
    {
        Arrays.fill(user, '\0');
        Arrays.fill(password, '\0');
        Arrays.fill(clusterPassword, '\0');
    }

    @Override
    public String toString()
    {
        return "SqlInitializationProfile[redacted]";
    }
}
