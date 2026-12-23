/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.BslDeclarationShape.mentionsMethodKeyword;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.ditrix.edt.mcp.server.utils.BslMethodRecovery.TextScan;
import com.ditrix.edt.mcp.server.utils.BslModuleUtils.MethodSpan;

/**
 * Names the method that holds a line of a saved module, by the spans of {@link BslMethodRecovery#scan}: the comments
 * and annotations a declaration owns belong to its method. A line whose method the text cannot tell has no place.
 */
final class EnclosingMethods
{
    /**
     * Where a line is: in a method, or in the module body.
     *
     * @param method the method's name as declared, or {@code null} for the module body
     * @param function whether the method is a function
     */
    record Place(String method, boolean function)
    {
        /** @return the method's name, or {@code module body} */
        String name()
        {
            return method == null ? "module body" : method; //$NON-NLS-1$
        }

        /** @return the kind and the name: {@code Function CalcPrice}, or {@code module body} */
        String label()
        {
            if (method == null)
            {
                return name();
            }
            return (function ? "Function " : "Procedure ") + method; //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private static final Place MODULE_BODY = new Place(null, false);

    private EnclosingMethods()
    {
    }

    /**
     * @param lines the module's lines
     * @param wanted 0-based line indexes
     * @return the place of each wanted line, {@code null} where the text cannot tell it
     */
    static List<Place> of(List<String> lines, int[] wanted)
    {
        Place[] places = places(lines);
        List<Place> found = new ArrayList<>(wanted.length);
        for (int line : wanted)
        {
            found.add(places[line]);
        }
        return found;
    }

    private static Place[] places(List<String> lines)
    {
        Place[] places = new Place[lines.size()];
        TextScan text = BslMethodRecovery.scan(lines);
        if (!text.addressable())
        {
            return places;
        }
        Arrays.fill(places, MODULE_BODY);
        for (MethodSpan span : text.spans())
        {
            Arrays.fill(places, span.startLine, span.endLine + 1, new Place(span.name, span.isFunction));
        }
        for (int i = 0; i < places.length; i++)
        {
            // A terminator no declaration claims: the scan missed a declaration, so no line is certain.
            if (places[i] == MODULE_BODY && mentionsMethodKeyword(text.masked().get(i))
                && BslModuleUtils.METHOD_END_PATTERN.matcher(text.masked().get(i)).find())
            {
                return new Place[places.length];
            }
        }
        for (MethodSpan span : text.spans())
        {
            if (!span.complete)
            {
                Arrays.fill(places, span.startLine, span.endLine + 1, null);
            }
        }
        return places;
    }
}
