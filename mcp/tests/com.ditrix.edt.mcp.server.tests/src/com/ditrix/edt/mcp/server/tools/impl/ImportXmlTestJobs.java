/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Map;

import com.ditrix.edt.mcp.server.tools.impl.ImportConfigurationFromXmlTool.IImportLifecycle;
import com.ditrix.edt.mcp.server.tools.impl.ImportConfigurationFromXmlTool.IImportRunner;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;

/**
 * Runs {@code import_configuration_from_xml} through its test seam on one isolated job registry,
 * so the tests that drive the whole tool do not touch the production registry. The registry's
 * threads are daemons; it lives for the test JVM.
 */
final class ImportXmlTestJobs
{
    private static BackgroundJobs jobs;

    private ImportXmlTestJobs()
    {
        // Utility class
    }

    /** @return the registry the tests share */
    static synchronized BackgroundJobs shared()
    {
        if (jobs == null)
        {
            jobs = new BackgroundJobs(500, 8);
        }
        return jobs;
    }

    /** The tool with the import, lifecycle and start budget supplied, on the shared test registry. */
    static String run(Map<String, String> params, IImportRunner runner, IImportLifecycle lifecycle,
        long startBudgetMs)
    {
        return ImportConfigurationFromXmlTool.executeWith(params, runner, lifecycle, startBudgetMs, shared());
    }
}
