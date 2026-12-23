/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.io.StringReader;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.xtext.parser.IParser;

/**
 * The lines of BSL references, read from the module's text alone. The index stores an element's place in the syntax
 * tree, not its line. EDT's grammar gives the same tree without the resource, whose linking and derived state are
 * most of the cost of loading a module.
 */
final class BslReferenceLines
{
    private BslReferenceLines()
    {
    }

    /**
     * @param text the module's saved text
     * @param sources index URIs of the referring elements, all of this module
     * @return the 1-based line of each source the tree holds; the others are left out
     */
    static Map<URI, Integer> find(IParser parser, String text, Collection<URI> sources)
    {
        EObject module = parser.parse(new StringReader(text)).getRootASTElement();
        Map<URI, Integer> lines = new HashMap<>();
        for (URI source : sources)
        {
            int line = BslSourceLocations.getStartLine(element(module, source.fragment()));
            if (line > 0)
            {
                lines.put(source, line);
            }
        }
        return lines;
    }

    /** Follows {@code /0/@feature.index/...} from the module; {@code null} when the tree has no such place. */
    private static EObject element(EObject module, String fragment)
    {
        String[] segments = fragment == null ? new String[0] : fragment.split("/"); //$NON-NLS-1$
        if (segments.length < 2 || !segments[0].isEmpty() || !"0".equals(segments[1])) //$NON-NLS-1$
        {
            return null;
        }
        EObject element = module;
        try
        {
            for (int i = 2; i < segments.length && element != null; i++)
            {
                element = ((InternalEObject)element).eObjectForURIFragmentSegment(segments[i]);
            }
            return element;
        }
        catch (RuntimeException e)
        {
            // EMF throws for a feature or an index the tree does not have.
            return null;
        }
    }
}
