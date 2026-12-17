/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import com.ditrix.edt.mcp.server.utils.DcsAddress;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.TargetKind;

/** Checks optimistic concurrency for DCS mutations and provides recovery instructions. */
final class DcsHashChecks
{
    private DcsHashChecks() { }

    static String expectedHashError(String expected, String current, DcsAddress address)
    {
        return "expectedHash '" + expected + "' does not match current hash '" + current //$NON-NLS-1$ //$NON-NLS-2$
            + "' for '" + address + "'. Re-run dcs action='get' and pass the new expectedHash."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    static String validateExpectedHash(String expected, String current, DcsAddress address)
    {
        return expected == null || expected.equals(current) ? null
            : expectedHashError(expected, current, address);
    }

    /**
     * The hash rule of every write: a schema that already exists is changed only by a caller that read
     * it, so its hash is required and must still match; a write that creates the schema (the root is
     * absent) needs none, and a hash given for it must match the absent-root hash {@code get} prints.
     *
     * @param expected the caller's {@code expectedHash}, may be {@code null}
     * @param rootExists whether the write's root already holds a schema in the transaction
     * @param current the root's current hash
     * @param action the write action
     * @param address the addressed target
     * @param rootFqn the resolved root FQN
     * @param kind the resolved root kind
     * @return the refusal, or {@code null} when the write may proceed
     */
    static String hashRefusal(String expected, boolean rootExists, String current, String action,
        DcsAddress address, String rootFqn, TargetKind kind)
    {
        if (expected == null && rootExists)
        {
            return readFirstError(current, action, address, rootFqn, kind);
        }
        return validateExpectedHash(expected, current, address);
    }

    /**
     * Refuses a write into an existing schema that carries no {@code expectedHash}: the caller must
     * read what it changes. Names the read call and the current hash.
     */
    static String readFirstError(String current, String action, DcsAddress address, String rootFqn,
        TargetKind kind)
    {
        String readType;
        if (kind == TargetKind.DYNAMIC_LIST)
        {
            readType = "dynamicList"; //$NON-NLS-1$
        }
        else
        {
            readType = kind == TargetKind.FORM ? "conditionalAppearance" : "schema"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return "Read the schema first: '" + rootFqn + "' already holds a DCS schema, so action='" //$NON-NLS-1$ //$NON-NLS-2$
            + action + "' at '" + address + "' requires expectedHash. Run dcs action='get' fqn='" //$NON-NLS-1$ //$NON-NLS-2$
            + rootFqn + "' type='" + readType + "' (current hash '" + current //$NON-NLS-1$ //$NON-NLS-2$
            + "'), check the part you change, and pass its hash as expectedHash; nothing was written."; //$NON-NLS-1$
    }
}
