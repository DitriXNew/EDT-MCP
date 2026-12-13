/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsPointerSegments.parseIndex;
import static com.ditrix.edt.mcp.server.utils.DcsPointerSegments.isStrictIndexPosition;
import static com.ditrix.edt.mcp.server.utils.DcsPointerSegments.isFlexibleIndexPosition;
import static com.ditrix.edt.mcp.server.utils.DcsPointerSegments.isNaturalKeyPosition;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.OptionalInt;

import com.ditrix.edt.mcp.server.utils.DcsAddress.ParseResult;
import com.ditrix.edt.mcp.server.utils.DcsAddress.FailureCode;
import com.ditrix.edt.mcp.server.utils.DcsAddress.ParseFailure;
import com.ditrix.edt.mcp.server.utils.DcsAddress.SegmentKind;

/** Validates the root and pointer before constructing a classified address. */
final class DcsAddressParser
{
    private DcsAddressParser() { }

    static ParseResult parse(String raw)
    {
        if (raw == null || raw.isEmpty())
        {
            return failure(FailureCode.MISSING_ADDRESS, raw,
                "DCS address is missing. Pass an existing root FQN such as 'Report.Sales'."); //$NON-NLS-1$
        }

        int hash = raw.indexOf('#');
        String root = hash < 0 ? raw : raw.substring(0, hash);
        if (root.isEmpty())
        {
            return failure(FailureCode.MISSING_ROOT, root,
                "DCS address '" + raw + "' has an empty root FQN. Put the existing metadata FQN " //$NON-NLS-1$ //$NON-NLS-2$
                    + "before '#'."); //$NON-NLS-1$
        }
        if (!root.equals(root.trim()))
        {
            return failure(FailureCode.ROOT_WHITESPACE, root,
                "Root FQN '" + root + "' contains leading or trailing whitespace. Remove the " //$NON-NLS-1$ //$NON-NLS-2$
                    + "whitespace and pass the exact metadata FQN."); //$NON-NLS-1$
        }
        if (hash < 0)
        {
            return ParseResult.success(new DcsAddress(root, Collections.<String> emptyList(),
                Collections.<SegmentKind> emptyList()));
        }

        return pointer(raw, root, raw.substring(hash + 1));
    }

    private static ParseResult pointer(String raw, String root, String pointer)
    {
        if (!pointer.startsWith("/")) //$NON-NLS-1$
        {
            return failure(FailureCode.INVALID_POINTER, pointer,
                "Pointer '" + pointer + "' in DCS address '" + raw + "' must start with '/'. " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "Use '#/...' for a node, or omit '#' for the root."); //$NON-NLS-1$
        }

        String[] encoded = pointer.substring(1).split("/", -1); //$NON-NLS-1$
        List<String> decoded = new ArrayList<>(encoded.length);
        for (int i = 0; i < encoded.length; i++)
        {
            if (encoded[i].isEmpty())
            {
                return failure(FailureCode.EMPTY_SEGMENT, encoded[i],
                    "Pointer '" + pointer + "' contains an empty segment at position " + i //$NON-NLS-1$ //$NON-NLS-2$
                        + ". Remove the doubled '/', and do not end a pointer with '/'."); //$NON-NLS-1$
            }
            String badEscape = invalidEscape(encoded[i]);
            if (badEscape != null)
            {
                return failure(FailureCode.INVALID_ESCAPE, encoded[i],
                    "Pointer segment '" + encoded[i] + "' contains invalid escape '" + badEscape //$NON-NLS-1$ //$NON-NLS-2$
                        + "'. Escape '~' as '~0' and '/' as '~1'."); //$NON-NLS-1$
            }
            // RFC 6901 requires this order: an encoded "~01" denotes the literal segment "~1".
            decoded.add(encoded[i].replace("~1", "/").replace("~0", "~")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        }

        return classify(raw, root, decoded);
    }

    private static ParseResult classify(String raw, String root, List<String> decoded)
    {
        List<SegmentKind> kinds = new ArrayList<>(decoded.size());
        for (int i = 0; i < decoded.size(); i++)
        {
            boolean strictIndex = isStrictIndexPosition(decoded, i);
            OptionalInt index = parseIndex(decoded.get(i));
            if (strictIndex && !index.isPresent())
            {
                return invalidIndex(raw, decoded, i);
            }
            if (strictIndex || isFlexibleIndexPosition(decoded, i) && index.isPresent())
            {
                kinds.add(SegmentKind.INDEX);
            }
            else if (isNaturalKeyPosition(decoded, i))
            {
                kinds.add(SegmentKind.NATURAL_KEY);
            }
            else
            {
                kinds.add(SegmentKind.STRUCTURAL);
            }
        }
        return ParseResult.success(new DcsAddress(root, decoded, kinds));
    }

    private static ParseResult invalidIndex(String raw, List<String> segments, int position)
    {
        String value = segments.get(position);
        String collection = position == 0 ? "ordered collection" : "'" + segments.get(position - 1) + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return failure(FailureCode.INVALID_INDEX, value,
            "Pointer segment '" + value + "' in DCS address '" + raw + "' must be a zero-based " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "index after " + collection + ". Use a non-negative integer from 0 to " //$NON-NLS-1$ //$NON-NLS-2$
                + Integer.MAX_VALUE + "."); //$NON-NLS-1$
    }

    private static ParseResult failure(FailureCode code, String badValue, String message)
    {
        return ParseResult.failure(new ParseFailure(code, badValue, message));
    }

    private static String invalidEscape(String encoded)
    {
        for (int i = 0; i < encoded.length(); i++)
        {
            if (encoded.charAt(i) == '~'
                && (i + 1 >= encoded.length()
                    || encoded.charAt(i + 1) != '0' && encoded.charAt(i + 1) != '1'))
            {
                return i + 1 < encoded.length() ? encoded.substring(i, i + 2) : "~"; //$NON-NLS-1$
            }
        }
        return null;
    }
}
