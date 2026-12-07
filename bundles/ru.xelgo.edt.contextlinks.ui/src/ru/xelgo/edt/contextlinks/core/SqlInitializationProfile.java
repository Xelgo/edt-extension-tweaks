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
    private final char[] infobaseUser;
    private final char[] infobasePassword;

    public SqlInitializationProfile(String server, String database, String dbms, boolean integrated,
        char[] user, char[] password, String agentAddress, String clusterUser, char[] clusterPassword)
    {
        this(server, database, dbms, integrated, user, password, agentAddress, clusterUser, clusterPassword, false);
    }

    public SqlInitializationProfile(String server, String database, String dbms, boolean integrated,
        char[] user, char[] password, String agentAddress, String clusterUser, char[] clusterPassword, boolean unsafe)
    {
        this(server, database, dbms, integrated, user, password, agentAddress, clusterUser, clusterPassword, unsafe,
            new char[0], new char[0]);
    }

    public SqlInitializationProfile(String server, String database, String dbms, boolean integrated,
        char[] user, char[] password, String agentAddress, String clusterUser, char[] clusterPassword, boolean unsafe,
        char[] infobaseUser, char[] infobasePassword)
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
        this.infobaseUser = infobaseUser.clone();
        this.infobasePassword = infobasePassword.clone();
    }

    public SqlInitializationProfile copy()
    {
        return new SqlInitializationProfile(server, database, dbms, integrated, user, password,
            agentAddress, clusterUser, clusterPassword, unsafe, infobaseUser, infobasePassword);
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

    public String infobaseUser()
    {
        return new String(infobaseUser);
    }

    public String infobasePassword()
    {
        return new String(infobasePassword);
    }

    public static SqlInitializationProfile file(String path)
    {
        return file(path, new char[0], new char[0]);
    }

    public static SqlInitializationProfile file(String path, char[] infobaseUser, char[] infobasePassword)
    {
        return new SqlInitializationProfile("", path, "File", true, new char[0], new char[0], "", "", new char[0], false,
            infobaseUser, infobasePassword);
    }

    public boolean isFile()
    {
        return "File".equals(dbms);
    }

    public String validate()
    {
        if (infobaseUser.length == 0 && infobasePassword.length > 0)
            return "Укажите пользователя ИБ 1С для заданного пароля.";
        for (char[] value : new char[][] {infobaseUser, infobasePassword})
            for (char character : value)
                if (character == '\n' || character == '\r' || character == '\0')
                    return "Реквизиты ИБ 1С не должны содержать перевод строки или нулевой символ.";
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
        values.setProperty("version", "3");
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
        values.setProperty("infobaseUser", infobaseUser());
        values.setProperty("infobasePassword", infobasePassword());
        return values;
    }

    public static SqlInitializationProfile from(Properties values)
    {
        return new SqlInitializationProfile(values.getProperty("server", ""), values.getProperty("database", ""),
            values.getProperty("dbms", "MSSQLServer"), Boolean.parseBoolean(values.getProperty("integrated", "false")),
            values.getProperty("user", "").toCharArray(), values.getProperty("password", "").toCharArray(),
            values.getProperty("agentAddress", ""), values.getProperty("clusterUser", ""),
            values.getProperty("clusterPassword", "").toCharArray(),
            Boolean.parseBoolean(values.getProperty("unsafe", "true")),
            values.getProperty("infobaseUser", "").toCharArray(), values.getProperty("infobasePassword", "").toCharArray());
    }

    @Override
    public void close()
    {
        Arrays.fill(user, '\0');
        Arrays.fill(password, '\0');
        Arrays.fill(clusterPassword, '\0');
        Arrays.fill(infobaseUser, '\0');
        Arrays.fill(infobasePassword, '\0');
    }

    @Override
    public String toString()
    {
        return "SqlInitializationProfile[redacted]";
    }
}
