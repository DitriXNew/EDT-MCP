/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.BitSet;

/** Shared BSL literal/comment walk for block checks and conservative source normalization. */
public final class BslLiteralScanner
{
    /** State carried between physical lines. */
    static class State
    {
        boolean insideString;
        int openedAt;
    }

    private BslLiteralScanner()
    {
    }

    /** The syntax check's historical line mask; comments are truncated, dates and strings blanked. */
    static String maskLine(String line, State state)
    {
        return scanLine(line, state, new BitSet(), 0);
    }

    /**
     * Positions in double-quoted literals. Comments between continuation lines are outside literals.
     * An invalid continuation or unclosed quote protects the uncertain tail from its opening quote.
     *
     * @param text complete candidate module text
     * @return protected UTF-16 positions; never includes date literals
     */
    public static BitSet protectedCharacters(String text)
    {
        BitSet strings = new BitSet(text.length());
        State state = new State();
        int start = 0;
        while (start < text.length())
        {
            int end = start;
            while (end < text.length() && text.charAt(end) != '\n' && text.charAt(end) != '\r')
            {
                end++;
            }
            String line = text.substring(start, end);
            String trimmed = line.trim();
            boolean trivia = trimmed.isEmpty() || trimmed.startsWith("//"); //$NON-NLS-1$
            if (state.insideString && !trivia && !trimmed.startsWith("|")) //$NON-NLS-1$
            {
                strings.set(state.openedAt, text.length());
                return strings;
            }
            if (!(state.insideString && trivia))
            {
                scanLine(line, state, strings, start);
            }
            start = end + 1;
            if (end < text.length() && text.charAt(end) == '\r'
                && start < text.length() && text.charAt(start) == '\n')
            {
                start++;
            }
        }
        if (state.insideString)
        {
            strings.set(state.openedAt, text.length());
        }
        return strings;
    }

    private static String scanLine(String line, State state, BitSet strings, int offset)
    {
        int len = line.length();
        StringBuilder masked = new StringBuilder(len);
        boolean insideString = state.insideString; // double-quote "..." string, CARRIED across lines
        boolean insideDate = false;                 // single-quote '...' date literal, intra-line only

        for (int i = 0; i < len; i++)
        {
            char c = line.charAt(i);
            if (insideString)
            {
                if (c == '"' && i + 1 < len && line.charAt(i + 1) == '"')
                {
                    // Doubled quote: an escaped quote inside the literal, string stays open
                    strings.set(offset + i, offset + i + 2);
                    masked.append(' ').append(' ');
                    i++;
                    continue;
                }
                strings.set(offset + i);
                if (c == '"')
                {
                    insideString = false;
                }
                masked.append(' ');
                continue;
            }
            if (insideDate)
            {
                // A single-quote '...' date literal. A double-quote inside it is CONTENT, not a
                // string toggle - masking it here is what stops a stray '"' inside a date/'...'
                // token from flipping insideString and swallowing the rest of the module.
                if (c == '\'')
                {
                    insideDate = false;
                }
                masked.append(' ');
                continue;
            }
            if (c == '"')
            {
                insideString = true;
                state.openedAt = offset + i;
                strings.set(offset + i);
                masked.append(' ');
                continue;
            }
            if (c == '\'')
            {
                insideDate = true;
                masked.append(' ');
                continue;
            }
            if (c == '/' && i + 1 < len && line.charAt(i + 1) == '/')
            {
                // An inline comment runs to the end of the LINE - and a bare carriage return is
                // a line end too. Source that mixes separators can pack several physical lines
                // into one element, and dropping everything after the slashes would hide the
                // code that follows the CR from this gate.
                int carriageReturn = line.indexOf('\r', i);
                if (carriageReturn < 0)
                {
                    break;
                }
                while (i < carriageReturn)
                {
                    masked.append(' ');
                    i++;
                }
                masked.append('\r');
                continue;
            }
            masked.append(c);
        }

        // A single-quote date literal never spans physical lines, so insideDate is intentionally
        // NOT persisted; only the double-quote string carries (via the '|'-continuation rule the
        // caller applies before the next line - see check()).
        state.insideString = insideString;
        return masked.toString();
    }

}
