/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.problems;

/**
 * Which page of a {@code get_project_errors} report a call asks for, and how its table is rendered.
 *
 * @param limit maximum number of rows on the page (the total is still counted)
 * @param offset how many matching problems precede the page
 * @param detailed {@code true} to include saved text ranges and {@code Has docs}; {@code false} renders the
 *     compact table. Only the table presentation changes, never the marker collection.
 */
public record ProblemPage(int limit, int offset, boolean detailed)
{
}
