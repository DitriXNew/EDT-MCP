/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import com._1c.g5.v8.dt.platform.version.Version;

/**
 * The requested write action, the presentation languages and the project's platform version that
 * travel together through the table, chart and parameter settings writers.
 */
record DcsAuthoring(String action, DcsPresentationParser.LanguageContext languages, Version version)
{
}
