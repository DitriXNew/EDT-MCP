/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.base;

import java.util.Map;

import com.ditrix.edt.mcp.server.utils.ConsentOperationBudget;

/**
 * Admission and scheduling decisions derived from the raw metadata write request.
 * The ordinary writer starts immediately, mutates and has no UI or consent deadline.
 */
public interface MetadataWritePolicy
{
    MetadataWritePolicy DEFAULT = new MetadataWritePolicy() {};

    default boolean requiresFullDerivedData()
    {
        return false;
    }

    default String validateRequest(Map<String, String> params)
    {
        return null;
    }

    default long waitForReadyMs(Map<String, String> params)
    {
        return 0L;
    }

    default boolean mutatingCall(Map<String, String> params)
    {
        return true;
    }

    default String jobTarget(Map<String, String> params)
    {
        return null;
    }

    default long uiThreadBoundMs(Map<String, String> params)
    {
        return 0L;
    }

    default ConsentOperationBudget consentOperationBudget(Map<String, String> params)
    {
        return null;
    }
}
