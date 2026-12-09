/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.repository;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The infobase bound to a configuration repository that Designer opens ({@code /F} or {@code /S}), with its optional
 * infobase login. The login, like the repository credentials, goes to the {@code /@} file only and is scrubbed from
 * every text; {@link #toString()} names the location but never the login.
 */
public final class DesignerInfobase
{
    private final boolean server;
    private final String location;
    private final String user;
    private final String password;

    private DesignerInfobase(boolean server, String location, String user, String password)
    {
        this.server = server;
        this.location = location;
        this.user = user;
        this.password = password;
    }

    /**
     * @param directory the file infobase directory
     * @return a file infobase without a login
     */
    public static DesignerInfobase file(Path directory)
    {
        if (directory == null)
        {
            throw new IllegalArgumentException("The repository infobase directory is not set."); //$NON-NLS-1$
        }
        String location = directory.toAbsolutePath().normalize().toString();
        return new DesignerInfobase(false,
            DesignerCommand.checkedValue(location, "The repository infobase directory"), null, null); //$NON-NLS-1$
    }

    /**
     * @param cluster the 1C:Enterprise server (cluster) address
     * @param reference the infobase name on that server
     * @return a server infobase without a login
     */
    public static DesignerInfobase server(String cluster, String reference)
    {
        if (cluster == null || cluster.isBlank() || reference == null || reference.isBlank())
        {
            throw new IllegalArgumentException("The repository infobase server or infobase name is empty."); //$NON-NLS-1$
        }
        DesignerCommand.checkedValue(cluster, "The repository infobase server"); //$NON-NLS-1$
        if (cluster.indexOf('\\') >= 0)
        {
            throw new IllegalArgumentException("The repository infobase server holds a backslash, which separates " //$NON-NLS-1$
                + "the server from the infobase name; pass the name separately."); //$NON-NLS-1$
        }
        DesignerCommand.checkedValue(reference, "The repository infobase name"); //$NON-NLS-1$
        return new DesignerInfobase(true, cluster.strip() + "\\" + reference.strip(), null, null); //$NON-NLS-1$
    }

    /**
     * @param infobaseUser the infobase user ({@code /N}), {@code null} or empty for none
     * @param infobasePassword the infobase password ({@code /P}), {@code null} or empty for none
     * @return this infobase with that login
     */
    public DesignerInfobase withLogin(String infobaseUser, String infobasePassword)
    {
        String checkedUser = blankToNull(infobaseUser);
        String checkedPassword = blankToNull(infobasePassword);
        if (checkedUser != null)
        {
            DesignerCommand.checkedValue(checkedUser, "The repository infobase user"); //$NON-NLS-1$
        }
        if (checkedPassword != null)
        {
            DesignerCommand.checkedValue(checkedPassword, "The repository infobase password"); //$NON-NLS-1$
        }
        return new DesignerInfobase(server, location, checkedUser, checkedPassword);
    }

    /** @return the parameter-file tokens that open this infobase, login included */
    List<DesignerCommand.Parameter> parameters()
    {
        List<DesignerCommand.Parameter> tokens = new ArrayList<>();
        tokens.add(DesignerCommand.Parameter.key(server ? "/S" : "/F")); //$NON-NLS-1$ //$NON-NLS-2$
        tokens.add(DesignerCommand.Parameter.value(location));
        if (user != null)
        {
            tokens.add(DesignerCommand.Parameter.key("/N")); //$NON-NLS-1$
            tokens.add(DesignerCommand.Parameter.value(user));
        }
        if (password != null)
        {
            tokens.add(DesignerCommand.Parameter.key("/P")); //$NON-NLS-1$
            tokens.add(DesignerCommand.Parameter.value(password));
        }
        return tokens;
    }

    /** @return the infobase login values to scrub */
    List<String> secrets()
    {
        List<String> secrets = new ArrayList<>(2);
        if (user != null)
        {
            secrets.add(user);
        }
        if (password != null)
        {
            secrets.add(password);
        }
        return secrets;
    }

    /**
     * The key of {@link RepositoryOperationLock}: one canonical string per infobase, so that two spellings of the
     * same directory ({@code ..}, a link, the case of a Windows path) share one lock.
     *
     * @return the canonical infobase key
     */
    String lockKey()
    {
        if (server)
        {
            return "server:" + location.toLowerCase(Locale.ROOT); //$NON-NLS-1$
        }
        Path path = Path.of(location);
        String canonical;
        try
        {
            canonical = path.toRealPath().toString();
        }
        catch (IOException | SecurityException e)
        {
            canonical = path.toString();
        }
        return "file:" + (File.separatorChar == '\\' ? canonical.toLowerCase(Locale.ROOT) : canonical); //$NON-NLS-1$
    }

    private static String blankToNull(String value)
    {
        return value == null || value.isEmpty() ? null : value;
    }

    @Override
    public String toString()
    {
        return "DesignerInfobase[" + (server ? "/S " : "/F ") + location //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + (user == null && password == null ? "" : ", login=***") + "]"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }
}
