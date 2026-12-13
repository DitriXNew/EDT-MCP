/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com.ditrix.edt.mcp.server.utils.MetadataSetReferences.Member;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

final class MetadataSetSource
{
    private MetadataSetSource() { }

    record SourceAddress(String top, String setTop, String path)
    {
        String label() { return top + (path == null ? "" : "#" + path); }
    }

    static SourceAddress sourceAddress(EObject target, String sourceNamespace, Map<String, String> tops)
    {
        URI uri = EcoreUtil.getURI(target);
        boolean addressed = uri != null && BmUriUtil.isBmUri(uri)
            && sourceNamespace.equals(BmUriUtil.extractNamespace(uri));
        String top = addressed ? BmUriUtil.extractTopObjectFqn(uri) : null;
        String setTop = top == null ? null : setTopOf(top, tops);
        String path = setTop == null || BmUriUtil.isTopObjectUri(uri) ? null
            : BmUriUtil.extractContainmentPath(uri);
        return new SourceAddress(top, setTop, path);
    }

    /** Old top FQN to new top FQN, in the order of the members; an unchanged name is not an entry. */
    static Map<String, String> tops(List<Member> members)
    {
        Map<String, String> result = new LinkedHashMap<>();
        for (Member member : members)
        {
            result.put(member.sourceTop(), member.cloneTop());
        }
        return result;
    }

    /** The set member whose address is {@code top} or the address of one of its separate models. */
    private static String setTopOf(String top, Map<String, String> tops)
    {
        for (String setTop : tops.keySet())
        {
            if (top.equals(setTop) || top.startsWith(setTop + "."))
            {
                return setTop;
            }
        }
        return null;
    }

    /** {@code .Form.Name.Form}: the names inside a separate model's address follow the prefix swap. */
    static String renamedTail(String tail, PrefixRename rename)
    {
        if (tail.isEmpty())
        {
            return tail;
        }
        String[] parts = tail.split("\\.", -1);
        for (int i = 2; i < parts.length; i += 2)
        {
            parts[i] = rename.name(parts[i]);
        }
        return String.join(".", parts);
    }

    static URI address(String namespace, String top, String path)
    {
        return path == null ? BmUriUtil.createTopBmObjectUri(namespace, top)
            : BmUriUtil.createContainedBmObjectUri(namespace, top, path);
    }


    /** A clone reference to something outside the set must not be an original node or an address in the source. */
    static boolean staleOutsideSet(MetadataSetLinks links, EObject node)
    {
        if (links.originalNodes.containsKey(node))
        {
            return true;
        }
        URI uri = EcoreUtil.getURI(node);
        return uri != null && BmUriUtil.isBmUri(uri) && links.sourceNamespace.equals(BmUriUtil.extractNamespace(uri));
    }
}
