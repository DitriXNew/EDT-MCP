/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.repository;

/**
 * The Designer batch commands on a configuration repository, and what each accepts as its {@code -Objects} scope.
 * Without {@code -Objects} Designer acts on the whole configuration, so the commands that change locks or versions
 * take an explicit, non-empty object list only.
 */
public enum RepositoryOperation
{
    /** Lock objects; the list must be non-empty. */
    LOCK("/ConfigurationRepositoryLock", Scope.OBJECTS), //$NON-NLS-1$
    /** Release locks; the list must be non-empty. */
    UNLOCK("/ConfigurationRepositoryUnLock", Scope.OBJECTS), //$NON-NLS-1$
    /** Commit locked objects; the list must be non-empty. */
    COMMIT("/ConfigurationRepositoryCommit", Scope.OBJECTS), //$NON-NLS-1$
    /** Update the infobase configuration from the repository: a non-empty list or an explicit whole configuration. */
    UPDATE("/ConfigurationRepositoryUpdateCfg", Scope.OBJECTS_OR_WHOLE), //$NON-NLS-1$
    /** The history report; it takes no object list. */
    REPORT("/ConfigurationRepositoryReport", Scope.NONE); //$NON-NLS-1$

    /** What a command accepts as its object scope. */
    enum Scope
    {
        /** A non-empty object list only. */
        OBJECTS,
        /** A non-empty object list, or the whole configuration when the caller asks for it explicitly. */
        OBJECTS_OR_WHOLE,
        /** No object list. */
        NONE
    }

    private final String designerSwitch;
    private final Scope scope;

    RepositoryOperation(String designerSwitch, Scope scope)
    {
        this.designerSwitch = designerSwitch;
        this.scope = scope;
    }

    /** @return the Designer switch, e.g. {@code /ConfigurationRepositoryLock} */
    public String designerSwitch()
    {
        return designerSwitch;
    }

    Scope scope()
    {
        return scope;
    }
}
