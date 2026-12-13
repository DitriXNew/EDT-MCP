/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.navigator;

import java.util.Collection;

import org.eclipse.core.resources.IProject;

/** A virtual folder whose contents can be filtered without resolving model objects. */
public interface NavigatorFolder {
    IProject getProject();

    /** Direct members in the same EClass/name notation as NavigatorObjects.extractFqn. */
    Collection<String> getChildFqns();
}
