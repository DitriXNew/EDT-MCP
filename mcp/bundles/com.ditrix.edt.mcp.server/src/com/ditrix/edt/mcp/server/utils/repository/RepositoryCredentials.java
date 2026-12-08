/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.repository;

import java.util.ArrayList;
import java.util.List;

/**
 * The address, user and password of a configuration repository, held in memory only. They reach Designer through
 * the {@code /@} parameter file alone; {@link #toString()} names none of them, and the accessors are package-private
 * so that no tool can echo them.
 */
public final class RepositoryCredentials
{
    private final String address;
    private final String user;
    private final String password;

    /**
     * @param address the repository address ({@code /ConfigurationRepositoryF}), never empty
     * @param user the repository user ({@code /ConfigurationRepositoryN}), never empty
     * @param password the repository password ({@code /ConfigurationRepositoryP}), {@code null} or empty for none
     */
    public RepositoryCredentials(String address, String user, String password)
    {
        if (address == null || address.isBlank())
        {
            throw new IllegalArgumentException("The configuration repository address is empty."); //$NON-NLS-1$
        }
        if (user == null || user.isBlank())
        {
            throw new IllegalArgumentException("The configuration repository user is empty."); //$NON-NLS-1$
        }
        this.address = address;
        this.user = user;
        this.password = password == null ? "" : password; //$NON-NLS-1$
    }

    String address()
    {
        return address;
    }

    String user()
    {
        return user;
    }

    String password()
    {
        return password;
    }

    /** @return every non-empty value that must never appear in a log, an error or a result */
    List<String> secrets()
    {
        List<String> secrets = new ArrayList<>(3);
        secrets.add(address);
        secrets.add(user);
        if (!password.isEmpty())
        {
            secrets.add(password);
        }
        return secrets;
    }

    @Override
    public String toString()
    {
        return "RepositoryCredentials[address=***, user=***, password=***]"; //$NON-NLS-1$
    }
}
