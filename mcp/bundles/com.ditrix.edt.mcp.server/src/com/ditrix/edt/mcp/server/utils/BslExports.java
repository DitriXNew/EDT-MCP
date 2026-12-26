/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.BSL_SPACE;
import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.EXPORT_KEYWORD_ALTERNATION;
import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.METHOD_START_PATTERN;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class BslExports
{
    /** A 0-based line and column in a module. */
    public record Position(int line, int column)
    {
    }

    private BslExports()
    {
    }

    /** The export modifier as the first token of a text, not the prefix of a longer identifier. */
    private static final Pattern LEADING_EXPORT_MODIFIER_PATTERN = Pattern.compile(
        "^" + BSL_SPACE + "*(?:" + EXPORT_KEYWORD_ALTERNATION + ")(?![\\p{L}\\p{N}_])", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /**
     * Whether the declaration on {@code declarationLine} carries the export modifier.
     * <p>
     * The modifier follows the parameter list, so the list is walked to its closing
     * parenthesis - by depth, and across lines, because a wrapped signature is ordinary
     * formatting. The first token after it decides; when the rest of that line is empty the
     * token is read from the next non-blank line, since the newline is hidden trivia
     * ({@code Procedure P()} followed by {@code Export} on its own line is exported). The walk
     * stops at {@code lastLine}, the method's own end, so a body can never lend its words.
     * </p>
     * <p>
     * Reads MASKED lines ({@link BslSyntaxChecker#maskLiteralsAndComments}): a parenthesis or the
     * word inside a default value or a trailing comment is not code. The caller masks once per
     * module, however many declarations it asks about.
     * </p>
     *
     * @param maskedLines the module lines with literals and comments blanked
     * @param declarationLine 0-based line of the Procedure/Function keyword
     * @param lastLine 0-based last line the walk may read (the method's end)
     * @return whether the declaration is exported; {@code false} when the line is no declaration
     *     or its parameter list does not close by {@code lastLine}
     */
    public static boolean isExportDeclaration(List<String> maskedLines, int declarationLine, int lastLine)
    {
        if (maskedLines == null || declarationLine < 0 || declarationLine >= maskedLines.size())
        {
            return false;
        }
        Matcher opener = METHOD_START_PATTERN.matcher(maskedLines.get(declarationLine));
        if (!opener.find())
        {
            return false;
        }
        int last = Math.min(lastLine, maskedLines.size() - 1);
        Position close = closingParenthesis(maskedLines, declarationLine, opener, last);
        return close != null && exportModifierEnd(maskedLines, close.line(), close.column() + 1, last) != null;
    }

    /**
     * Where the declaration on {@code declarationLine} ends: just past its parameter list's closing
     * parenthesis, or past the export modifier when it carries one. Same walk as {@link #isExportDeclaration}.
     *
     * @return the 0-based line and exclusive column, or {@code null} when the line is no
     *     declaration or its parameter list does not close by {@code lastLine}
     */
    public static Position declarationEnd(List<String> maskedLines, int declarationLine, int lastLine)
    {
        if (maskedLines == null || declarationLine < 0 || declarationLine >= maskedLines.size())
        {
            return null;
        }
        Matcher opener = METHOD_START_PATTERN.matcher(maskedLines.get(declarationLine));
        if (!opener.find())
        {
            return null;
        }
        int last = Math.min(lastLine, maskedLines.size() - 1);
        Position close = closingParenthesis(maskedLines, declarationLine, opener, last);
        if (close == null)
        {
            return null;
        }
        Position export = exportModifierEnd(maskedLines, close.line(), close.column() + 1, last);
        return export != null ? export : new Position(close.line(), close.column() + 1);
    }

    private static Position closingParenthesis(List<String> maskedLines, int declarationLine, Matcher opener, int last)
    {
        int depth = 1;
        int from = opener.start(2);
        for (int line = declarationLine; line <= last; line++, from = 0)
        {
            String text = maskedLines.get(line);
            for (int i = from; i < text.length(); i++)
            {
                char ch = text.charAt(i);
                if (ch == '(')
                {
                    depth++;
                }
                else if (ch == ')' && --depth == 0)
                {
                    return new Position(line, i);
                }
            }
        }
        return null;
    }

    /** The exclusive end of the export modifier when it is the first token at or after {@code (line, from)}. */
    private static Position exportModifierEnd(List<String> maskedLines, int line, int from, int last)
    {
        int at = line;
        int offset = from;
        String rest = maskedLines.get(at).substring(from);
        while (BslLiteralScanner.trim(rest).isEmpty() && at < last)
        {
            at++;
            offset = 0;
            rest = maskedLines.get(at);
        }
        Matcher export = LEADING_EXPORT_MODIFIER_PATTERN.matcher(rest);
        return export.find() ? new Position(at, offset + export.end()) : null;
    }
}
