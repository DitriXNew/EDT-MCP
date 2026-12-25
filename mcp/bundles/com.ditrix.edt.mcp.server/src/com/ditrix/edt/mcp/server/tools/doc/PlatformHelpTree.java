/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.doc;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com._1c.g5.v8.dt.platform.doc.PlatformDocProvider;
import com._1c.g5.v8.dt.platform.doc.PlatformDocTree;
import com._1c.g5.v8.dt.platform.doc.PlatformDocTreeNode;
import com._1c.g5.v8.dt.platform.version.Version;

/** Indexes syntax helper nodes by localized type and member names. */
final class PlatformHelpTree
{
    /** The kinds of member pages, told apart by the folder the help files them in. */
    enum MemberKind
    {
        METHOD("/methods/"), //$NON-NLS-1$
        PROPERTY("/properties/"), //$NON-NLS-1$
        EVENT("/events/"), //$NON-NLS-1$
        CONSTRUCTOR("/ctors/"); //$NON-NLS-1$

        private final String folder;

        MemberKind(String folder)
        {
            this.folder = folder;
        }

        /** Whether the node is a page of this kind; a catalog only groups pages. */
        private boolean owns(PlatformDocTreeNode node)
        {
            return !Boolean.TRUE.equals(node.getIsCatalog()) && node.getPath() != null
                && node.getPath().toLowerCase(Locale.ROOT).contains(folder);
        }
    }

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

    /** The member pages of each type node, read once: a wide type asks for hundreds of members. */
    private final Map<PlatformDocTreeNode, List<PlatformDocTreeNode>> memberNodes = new HashMap<>();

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
     *
     * @throws IOException when the tree of this platform version cannot be read
     */
    PlatformDocTreeNode findTypeNode(String typeName) throws IOException
    {
        if (typeName == null || typeName.isEmpty())
        {
            return null;
        }
        String key = typeName.toLowerCase(Locale.ROOT);
        if (typeNodes.containsKey(key))
        {
            return typeNodes.get(key);
        }
        PlatformDocProvider provider = PlatformHelpService.docProvider();
        PlatformDocTree tree = provider == null || version == null ? null : provider.getTree(version);
        // The platform answers a tree it failed to load with an empty one.
        if (tree == null || children(tree.getRootNode()).isEmpty())
        {
            throw new IOException("The platform help tree is not available"); //$NON-NLS-1$
        }
        PlatformDocTreeNode found = findTypePage(tree, typeName);
        typeNodes.put(key, found);
        return found;
    }

    private PlatformDocTreeNode findTypePage(PlatformDocTree tree, String typeName)
    {
        PlatformDocTreeNode found = searchByName(tree.getRootNode(), typeName, 0, false);
        // Metadata type sets can have qualified names. Prefer an exact page on the first pass.
        return found != null ? found : searchByName(tree.getRootNode(), typeName, 0, true);
    }

    /**
     * Finds the page of one member under its type's page. A type may have a method and a property of one name, so the
     * kind has to agree; the platform's code tells apart two pages of one name. Constructors go by the code alone:
     * their pages carry a title instead of a name.
     *
     * @param typeName the owning type
     * @param kind the kind of the member
     * @param name the English name, unused for a constructor
     * @param nameRu the Russian name, unused for a constructor
     * @param code the platform's code of the member
     * @return the node, or {@code null} when the help has no page for the member
     */
    PlatformDocTreeNode findMemberNode(String typeName, MemberKind kind, String name, String nameRu, int code)
        throws IOException
    {
        PlatformDocTreeNode typeNode = findTypeNode(typeName);
        if (typeNode == null)
        {
            return null;
        }
        PlatformDocTreeNode named = null;
        for (PlatformDocTreeNode node : memberNodes.computeIfAbsent(typeNode, PlatformHelpTree::memberPages))
        {
            if (!kind.owns(node))
            {
                continue;
            }
            boolean sameCode = node.getId() != null && node.getId().getSubObjectCode() == code;
            if (kind == MemberKind.CONSTRUCTOR)
            {
                if (sameCode)
                {
                    return node;
                }
            }
            else if (names.nameMatches(node, name) || names.nameMatches(node, nameRu))
            {
                if (sameCode)
                {
                    return node;
                }
                named = named == null ? node : named;
            }
        }
        return named;
    }

    private static List<PlatformDocTreeNode> memberPages(PlatformDocTreeNode typeNode)
    {
        List<PlatformDocTreeNode> pages = new ArrayList<>();
        collectMembers(typeNode, 0, pages);
        return pages;
    }

    /**
     * Bounded walk of the type's subtree. How deep a member sits varies: AccessToken keeps its methods one level
     * down, Chart groups them further - so the nesting is not guessed.
     */
    private static void collectMembers(PlatformDocTreeNode node, int depth, List<PlatformDocTreeNode> pages)
    {
        if (depth > MAX_MEMBER_SCAN_DEPTH)
        {
            return;
        }
        for (PlatformDocTreeNode child : children(node))
        {
            pages.add(child);
            collectMembers(child, depth + 1, pages);
        }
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
