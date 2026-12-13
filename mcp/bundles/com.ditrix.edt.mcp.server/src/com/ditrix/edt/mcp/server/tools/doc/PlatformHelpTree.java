/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.doc;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com._1c.g5.v8.dt.platform.doc.PlatformDocTree;
import com._1c.g5.v8.dt.platform.doc.PlatformDocTreeNode;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.host.Log;

/** Indexes syntax helper nodes by localized type and member names. */
final class PlatformHelpTree
{
    private final Version version;
    private final PlatformHelpNames names;

    PlatformHelpTree(Version version, String language)
    {
        this.version = version;
        this.names = new PlatformHelpNames(language);
    }

    /** How deep to look for a TYPE page from the tree root. */
    private static final int MAX_TYPE_SCAN_DEPTH = 8;

    /** How deep to look for a MEMBER page under its type's node. */
    private static final int MAX_MEMBER_SCAN_DEPTH = 4;

    /** Cache of type name (lower-cased) to its doc node, per platform version. */
    private final Map<String, PlatformDocTreeNode> typeNodes = new HashMap<>();

    /** Cache of "type#member" to its doc node: one member is asked for its description AND its
     * return, and a subtree walk per question adds up to hundreds on a wide type. */
    private final Map<String, PlatformDocTreeNode> memberNodes = new HashMap<>();

    /**
     * Whether a node is the page of a TYPE rather than of one of some type's members.
     * <p>
     * Names repeat across the help tree: {@code AccessToken} is both a platform TYPE and a PROPERTY
     * of the internet-mail profile, and the property page is the one a plain name search hits first.
     * A member page always sits under a {@code methods} / {@code properties} / {@code events}
     * segment, so a node whose path carries one is never the type we are looking for.
     */
    private static boolean isTypePage(PlatformDocTreeNode node)
    {
        // A GROUPING CATALOG can carry the very name we are looking for - the help has a catalog
        // named "Query" beside the Query TYPE page - and, having children, it would otherwise win.
        // The member search would then walk the wrong subtree and find nothing, so the type would
        // silently lose every description. A type page is never a catalog.
        if (Boolean.TRUE.equals(node.getIsCatalog()))
        {
            return false;
        }
        String path = node.getPath();
        if (path == null)
        {
            return false;
        }
        String lower = path.toLowerCase(Locale.ROOT);
        return !lower.contains("/methods/") && !lower.contains("/properties/") //$NON-NLS-1$ //$NON-NLS-2$
            && !lower.contains("/events/"); //$NON-NLS-1$
    }

    /**
     * Finds the doc node of a type, caching the result (the tree holds thousands of nodes and a
     * single documentation render asks for the same type many times over).
     */
    PlatformDocTreeNode findTypeNode(String typeName)
    {
        if (typeName == null || typeName.isEmpty() || version == null || PlatformHelpService.docProvider() == null)
        {
            return null;
        }
        String key = typeName.toLowerCase(Locale.ROOT);
        if (typeNodes.containsKey(key))
        {
            return typeNodes.get(key);
        }
        PlatformDocTreeNode found = null;
        try
        {
            PlatformDocTree tree = PlatformHelpService.docProvider().getTree(version);
            if (tree != null && tree.getRootNode() != null)
            {
                found = findTypePage(tree, typeName);
            }
        }
        catch (Exception | LinkageError e) // NOSONAR optional enrichment, see valueOf
        {
            // LinkageError too, not just Exception. Every OTHER path into this walk goes through
            // read(), which absorbs both because the platform.doc package is an OPTIONAL import - on
            // an EDT that ships a binary-incompatible one, the first touch of a helper type raises
            // NoClassDefFoundError. The `documents` probe calls this method DIRECTLY, outside read(),
            // so without widening the catch here an Error would escape and turn a perfectly usable
            // model-only lookup into a failed request.
            Log.info("Platform help tree could not be walked: " + e); //$NON-NLS-1$
        }
        typeNodes.put(key, found);
        return found;
    }

    private PlatformDocTreeNode findTypePage(PlatformDocTree tree, String typeName)
    {
        PlatformDocTreeNode found = searchByName(tree.getRootNode(), typeName, 0, false);
        // Metadata type sets can have qualified names. Prefer an exact page on the first pass.
        return found != null ? found : searchByName(tree.getRootNode(), typeName, 0, true);
    }

    /** Finds a member node under the type's node, matching by the localized node name. */
    PlatformDocTreeNode findMemberNode(String typeName, String memberName)
    {
        PlatformDocTreeNode typeNode = findTypeNode(typeName);
        if (typeNode == null || memberName == null || memberName.isEmpty())
        {
            return null;
        }
        String key = typeName.toLowerCase(Locale.ROOT) + '#' + memberName.toLowerCase(Locale.ROOT);
        if (memberNodes.containsKey(key))
        {
            return memberNodes.get(key);
        }
        PlatformDocTreeNode found = searchMember(typeNode, memberName, 0);
        memberNodes.put(key, found);
        return found;
    }

    /**
     * Bounded recursive search for a member page under a type's node. How deep a member sits varies:
     * AccessToken keeps its methods one level down, Chart groups them further - so the whole subtree
     * is searched rather than the nesting (or the localized name of the grouping catalogs) guessed.
     */
    private PlatformDocTreeNode searchMember(PlatformDocTreeNode node, String memberName, int depth)
    {
        if (depth > MAX_MEMBER_SCAN_DEPTH)
        {
            return null;
        }
        for (PlatformDocTreeNode child : children(node))
        {
            if (names.nameMatches(child, memberName) && !isTypePage(child))
            {
                return child;
            }
            PlatformDocTreeNode deeper = searchMember(child, memberName, depth + 1);
            if (deeper != null)
            {
                return deeper;
            }
        }
        return null;
    }

    /**
     * Depth-limited search for a node whose name matches, preferring a node that HAS children (a
     * type's page has members under it; a same-named leaf elsewhere in the tree does not).
     *
     * @param qualified when {@code true}, also accepts a page whose name is {@code name} followed by
     *            a dot - how the help files a metadata type set ({@code CatalogObject.<Catalog
     *            name>}). Reserved for a second pass, so an exact page always wins.
     */
    private PlatformDocTreeNode searchByName(PlatformDocTreeNode node, String name, int depth,
        boolean qualified)
    {
        if (depth > MAX_TYPE_SCAN_DEPTH)
        {
            return null;
        }
        PlatformDocTreeNode leafMatch = null;
        for (PlatformDocTreeNode child : children(node))
        {
            if ((names.nameMatches(child, name) || (qualified && names.qualifiedNameMatches(child, name)))
                && isTypePage(child))
            {
                if (child.hasChildren())
                {
                    return child;
                }
                leafMatch = child;
            }
            PlatformDocTreeNode deeper = searchByName(child, name, depth + 1, qualified);
            if (deeper != null)
            {
                return deeper;
            }
        }
        return leafMatch;
    }

    /** The node's children, never {@code null}. */
    private static Collection<PlatformDocTreeNode> children(PlatformDocTreeNode node)
    {
        Collection<PlatformDocTreeNode> children = node != null ? node.getChildren() : null;
        return children != null ? children : List.of();
    }
}
