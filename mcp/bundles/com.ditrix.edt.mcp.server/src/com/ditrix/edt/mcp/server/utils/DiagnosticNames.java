/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds a metadata name in the text of an EDT diagnostic. A name can also be an ordinary word of the text
 * ({@code Defined} in "Variable 'X' is not defined"), so only the places where EDT puts an identifier count:
 * between quotes, and after the qualifier of a dotted name. A bare word, in parentheses too, is prose.
 */
public final class DiagnosticNames
{
    private static final int FLAGS =
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS;

    /** The stems of what EDT quotes besides metadata names, in both languages: a method, a property, a keyword. */
    private static final String OTHER_KIND = "(?:method|function|procedure|propert|operator|section|annotation|label" //$NON-NLS-1$
        + "|\u043c\u0435\u0442\u043e\u0434|\u0444\u0443\u043d\u043a\u0446\u0438|\u043f\u0440\u043e\u0446\u0435\u0434\u0443\u0440" //$NON-NLS-1$
        + "|\u0441\u0432\u043e\u0439\u0441\u0442\u0432|\u043e\u043f\u0435\u0440\u0430\u0442\u043e\u0440" //$NON-NLS-1$
        + "|\u0441\u0435\u043a\u0446\u0438|\u0430\u043d\u043d\u043e\u0442\u0430\u0446\u0438|\u043c\u0435\u0442\u043a)\\w*"; //$NON-NLS-1$

    private DiagnosticNames()
    {
        // Utility class
    }

    /**
     * @param message the text of a diagnostic
     * @param name a programmatic metadata name
     * @return whether the text names it, in any letter case; {@code false} when it may be an ordinary word or the
     *         name of something else
     */
    public static boolean names(String message, String name)
    {
        String quoted = Pattern.quote(name);
        // Catalog.Name, Catalog.Name.Attribute.X; quoted, the name may also come first: 'Name.Method'.
        if (Pattern.compile("(?:\\w\\.|['\"](?=\\w+\\.\\w))" + quoted + "(?!\\w)", FLAGS).matcher(message).find()) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return true;
        }
        Matcher alone = Pattern.compile("(?:(\\w+)\\s+)?(['\"])" + quoted + "\\2(?=(?:\\s+(\\w+))?)", FLAGS) //$NON-NLS-1$ //$NON-NLS-2$
            .matcher(message);
        Pattern otherKind = Pattern.compile(OTHER_KIND, FLAGS);
        while (alone.find())
        {
            if (!isKind(otherKind, alone.group(1)) && !isKind(otherKind, alone.group(3)))
            {
                return true;
            }
        }
        return false;
    }

    private static boolean isKind(Pattern kind, String word)
    {
        return word != null && kind.matcher(word).matches();
    }
}
