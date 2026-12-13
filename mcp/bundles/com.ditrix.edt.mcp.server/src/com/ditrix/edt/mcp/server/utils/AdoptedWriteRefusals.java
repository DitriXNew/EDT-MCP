/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.BaseRead;

/** Explains which base, platform or adoption condition prevented the change. */
final class AdoptedWriteRefusals
{
    private AdoptedWriteRefusals()
    {
    }

    static final String NOTHING_CHANGED = " Nothing was changed."; //$NON-NLS-1$
    static final String LIST_PROJECTS_READY = "retry once list_projects reports it ready"; //$NON-NLS-1$

    static String named(String base)
    {
        return base == null || base.isEmpty() ? "" : " '" + base + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** An adopted object and the base configuration it comes from, as a refusal names them. */
    static String adopted(String fqn, String base)
    {
        return "adopted " + fqn + (base == null || base.isEmpty() ? "" : " (base configuration '" + base + "')"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    static String unknownVersionRefusal(String property, String fqn, String base)
    {
        return "'" + property + "' of " + fqn + " was not written: " + fqn + " is adopted from the base " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            + "configuration" + named(base) + ", and the extension project's platform version, which decides what an " //$NON-NLS-1$ //$NON-NLS-2$
            + "extension may change, is not known yet; " + LIST_PROJECTS_READY + "." + NOTHING_CHANGED; //$NON-NLS-1$ //$NON-NLS-2$
    }

    static String noBlockRefusal(String property, String fqn, String base)
    {
        return "'" + property + "' of " + fqn + " was not written: " + fqn + " is adopted from the base " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            + "configuration" + named(base) + " but has no extension block of its kind, which EDT creates when it " //$NON-NLS-1$ //$NON-NLS-2$
            + "adopts an object and in which an extension keeps the '" + property + "' it changes; adopt the " //$NON-NLS-1$ //$NON-NLS-2$
            + "object again in EDT." + NOTHING_CHANGED; //$NON-NLS-1$
    }

    /**
     * The refusal of a write whose object is no longer what the routing judged: an edit in EDT while the call
     * waited (the consent gate), thrown inside the write transaction so it rolls back.
     */
    static String changedRefusal(String property, String fqn, String what)
    {
        return "'" + property + "' of " + fqn + " was not written: " + what + " changed while the call waited; " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            + "retry the call." + NOTHING_CHANGED; //$NON-NLS-1$
    }

    static String serviceRefusal(String property, String fqn, String service, String base)
    {
        return "'" + property + "' of " + fqn + " was not written: " + fqn + " is adopted from the base " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            + "configuration" + named(base) + ", and EDT's " + service + " service, which decides how an extension " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "changes it, is not available; " + LIST_PROJECTS_READY + "." + NOTHING_CHANGED; //$NON-NLS-1$ //$NON-NLS-2$
    }

    static String baseRefusal(BaseRead read, String property, String fqn, String base)
    {
        String head = "'" + property + "' of " + fqn + " was not written: "; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        switch (read.status)
        {
            case FOUND:
                return null;
            case BASE_NOT_READY:
                return head + "the base configuration" + named(base) + " is not ready yet, and the base value decides " //$NON-NLS-1$ //$NON-NLS-2$
                    + "what the extension adds; retry once list_projects reports both projects ready." + NOTHING_CHANGED; //$NON-NLS-1$
            case NOT_FOUND:
                return head + "EDT does not find the object of adopted " + fqn + " in the base configuration" //$NON-NLS-1$ //$NON-NLS-2$
                    + named(base) + "; check the adoption with get_project_errors on the extension." + NOTHING_CHANGED; //$NON-NLS-1$
            case UNAVAILABLE:
            default:
                return head + "the base value could not be read from the base configuration" + named(base) + " (" //$NON-NLS-1$ //$NON-NLS-2$
                    + read.detail + "); " + LIST_PROJECTS_READY + "." + NOTHING_CHANGED; //$NON-NLS-1$ //$NON-NLS-2$
        }
    }
}
