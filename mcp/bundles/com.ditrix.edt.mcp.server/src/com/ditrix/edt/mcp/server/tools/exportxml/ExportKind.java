/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.exportxml;

import java.util.List;

/**
 * What proves an export of this project: {@code Configuration.xml}, or the external-objects project's own roots.
 *
 * @param externalObjects whether the project has the external-objects nature
 * @param externalRoots the expected roots read from the model before handoff, or {@code null} when not read yet
 *     (always {@code null} for a configuration or extension)
 */
record ExportKind(boolean externalObjects, List<String> externalRoots)
{
    static final ExportKind CONFIGURATION = new ExportKind(false, null);
}
