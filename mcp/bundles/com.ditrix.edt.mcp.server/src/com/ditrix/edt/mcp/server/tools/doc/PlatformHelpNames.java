/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.doc;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.dt.platform.doc.PlatformDocTreeNode;

/** Matches exact and qualified names across localized syntax helper pages. */
final class PlatformHelpNames
{
    private final String language;

    PlatformHelpNames(String language)
    {
        this.language = language;
    }

    /**
     * Whether a node is the page of {@code name} filed under a QUALIFIED title - the help names the
     * page of a metadata type set after the set plus the metadata object it is parameterized by
     * ({@code CatalogObject.<Catalog name>} / {@code СправочникОбъект.<Имя справочника>}). The dot is
     * required, so {@code Catalog} never claims {@code CatalogObject}'s page.
     */
    boolean qualifiedNameMatches(PlatformDocTreeNode node, String name)
    {
        for (String candidate : nodeNames(node))
        {
            if (candidate == null)
            {
                continue;
            }
            String trimmed = candidate.trim();
            if (trimmed.length() > name.length() + 1 && trimmed.charAt(name.length()) == '.'
                && trimmed.regionMatches(true, 0, name, 0, name.length()))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The names a node answers to: its localized title plus both element names. Empty when the node
     * cannot be read at all - a failure here degrades to "no documentation", never to an error.
     */
    private List<String> nodeNames(PlatformDocTreeNode node)
    {
        List<String> candidates = new ArrayList<>();
        try
        {
            candidates.add(node.getName(language));
            // Group pages such as Global context have localized titles but no element names.
            candidates.add(node.getName("en")); //$NON-NLS-1$
            candidates.add(node.getName("ru")); //$NON-NLS-1$
            candidates.add(node.getElementName(true));
            candidates.add(node.getElementName(false));
        }
        catch (Exception e) // NOSONAR optional enrichment, see valueOf
        {
            return List.of();
        }
        return candidates;
    }

    /**
     * Whether a node carries the given member/type name. The tree's node names are localized and a
     * method node is often named with its signature ("Sign(...)"), so the comparison accepts the
     * name followed by a bracket as well as an exact match.
     */
    boolean nameMatches(PlatformDocTreeNode node, String name)
    {
        for (String candidate : nodeNames(node))
        {
            if (candidate == null)
            {
                continue;
            }
            String trimmed = candidate.trim();
            if (trimmed.equalsIgnoreCase(name))
            {
                return true;
            }
            int bracket = trimmed.indexOf('(');
            if (bracket > 0 && trimmed.substring(0, bracket).trim().equalsIgnoreCase(name))
            {
                return true;
            }
        }
        return false;
    }
}
