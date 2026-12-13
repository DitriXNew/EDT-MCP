/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;

/** Validates target names and formats actionable duplicate and addressing errors. */
final class CreationNames
{
    private CreationNames() {}

    static String invalidNameError(String name)
    {
        return ToolResult.error("Invalid name '" + name + "'. A name must start with " //$NON-NLS-1$ //$NON-NLS-2$
            + "a letter or underscore and contain only letters, digits and underscores.").toJson(); //$NON-NLS-1$
    }

    /**
     * The duplicate / stale-intent refusal. One text, one place: a caller that hits a duplicate must
     * read the same sentence no matter which create branch found it, and {@code expectedNotExists}
     * must sharpen it identically everywhere.
     *
     * @param normFqn the address that already resolves
     * @param expectedNotExists whether the caller asserted the node does not exist yet
     * @return the ready-to-return JSON error
     */
    static String duplicateError(String normFqn, boolean expectedNotExists)
    {
        if (expectedNotExists)
        {
            return ToolResult.error("Precondition failed: you set expectedNotExists, but " + normFqn //$NON-NLS-1$
                + " already exists. Your snapshot is stale - re-read with get_metadata_objects, " //$NON-NLS-1$
                + "then update the existing node instead of creating a duplicate.").toJson(); //$NON-NLS-1$
        }
        return ToolResult.error("Node already exists: " + normFqn).toJson(); //$NON-NLS-1$
    }

    /**
     * Normalizes 'ё'->'е' / 'Ё'->'Е' in the LEAF segment of a (normalized) FQN - the trailing
     * segment that becomes the new node's programmatic Name - leaving every preceding segment (the
     * type / kind tokens and the owner Names) untouched. Records the change as the "name" field on the
     * report. For a single-token FQN (malformed, handled downstream) the whole token is the leaf.
     */
    static String normalizeLeafName(String normFqn, MdNameNormalizer.Report normReport)
    {
        if (normFqn == null || normFqn.isEmpty())
        {
            return normFqn;
        }
        int dot = normFqn.lastIndexOf('.');
        String leaf = dot >= 0 ? normFqn.substring(dot + 1) : normFqn;
        String normalizedLeaf = normReport.apply("name", leaf); //$NON-NLS-1$
        if (leaf.equals(normalizedLeaf))
        {
            return normFqn;
        }
        return dot >= 0 ? normFqn.substring(0, dot + 1) + normalizedLeaf : normalizedLeaf;
    }

    /**
     * Checks that a name is a valid 1C identifier: starts with a letter or underscore, then letters,
     * digits and underscores only. Cyrillic letters are valid.
     */
    static boolean isValidIdentifier(String name)
    {
        if (name == null || name.isEmpty())
        {
            return false;
        }
        if (!Character.isLetter(name.charAt(0)) && name.charAt(0) != '_')
        {
            return false;
        }
        for (int i = 1; i < name.length(); i++)
        {
            char c = name.charAt(i);
            if (!Character.isLetterOrDigit(c) && c != '_')
            {
                return false;
            }
        }
        return true;
    }

    // ---- type-specific, create-time-only options (CommonModule flags / XDTO namespace) ----------
}
