/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.BSL_SPACE;
import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.METHOD_END_PATTERN;
import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.METHOD_START_PATTERN;
import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.isMethodTerminatorLine;
import static com.ditrix.edt.mcp.server.utils.BslTerminators.precededByMemberDot;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class BslDeclarationShape
{
    private BslDeclarationShape()
    {
    }

    /**
     * Whether the line holds a method keyword or a word containing one, terminators included. A cheap test that
     * spares a line without one the declaration and terminator patterns; it folds case as those patterns do.
     */
    static boolean mentionsMethodKeyword(String line)
    {
        for (int i = 0; i < line.length(); i++)
        {
            String keyword = keywordStartingWith(line.charAt(i));
            if (keyword != null && line.regionMatches(true, i, keyword, 0, keyword.length()))
            {
                return true;
            }
        }
        return false;
    }

    /** The part of the keyword its declaration and its terminator share, by first letter; {@code null} for none. */
    private static String keywordStartingWith(char first)
    {
        switch (first)
        {
            case 'P':
            case 'p':
                return "procedure"; //$NON-NLS-1$
            case 'F':
            case 'f':
                return "function"; //$NON-NLS-1$
            case '\u041F':
            case '\u043F':
                return "\u043F\u0440\u043E\u0446\u0435\u0434\u0443\u0440"; //$NON-NLS-1$
            case '\u0424':
            case '\u0444':
                return "\u0444\u0443\u043D\u043A\u0446\u0438"; //$NON-NLS-1$
            default:
                return null;
        }
    }

    /**
     * Where a real method DECLARATION begins at or after {@code from}, or -1.
     * <p>
     * The regex answers the shape; this answers whether the keyword is a keyword at all, by the
     * same lexical rule the terminator uses. Whitespace after a dot is hidden, so
     * {@code X = Object. Function + (1);} is a member expression and not a declaration - a
     * fixed-width lookbehind sees the space and takes the "+" for a method name.
     * </p>
     *
     * @param maskedLine the line with its literals and comments blanked
     * @param from where to start looking
     * @return the index of the keyword, or -1
     */
    static int declarationShapeAt(String maskedLine, int from)
    {
        Matcher shape = ANY_DECLARATION_KEYWORD_PATTERN.matcher(maskedLine);
        int at = from;
        while (shape.find(at))
        {
            if (!precededByMemberDot(maskedLine, shape.start()))
            {
                return shape.start();
            }
            at = shape.start() + 1;
        }
        return -1;
    }

    /**
     * Whether the parameter list opened at or after {@code from} ever closes.
     * <p>
     * A declaration whose list never closes - {@code Procedure Added(} with a terminator and
     * nothing else - was emitted as a complete span, and the balance check only counts block
     * keywords, so invalid BSL went to disk under the exactly-one-method contract.
     * </p>
     * <p>
     * Followed ACROSS lines, because wrapping a long signature is ordinary formatting and not a
     * broken declaration: the newline inside the list is hidden trivia. Judged on the first line
     * alone, this refused every method-targeted edit in 2 140 of 1C:ERP 2.5.16.41's 22 786
     * modules - 8 517 declarations wrap their parameters - which is not a shape a scanner may
     * decline to address.
     * </p>
     *
     * @param scan the module lines with their literals and comments blanked
     * @param lineIndex the declaration line
     * @param from where the name ended
     * @return whether the list closes, here or on a continuation line
     */
    static boolean parameterListCloses(List<String> scan, int lineIndex, int from)
    {
        int depth = 0;
        for (int line = lineIndex; line < scan.size(); line++)
        {
            String text = scan.get(line);
            // BOUNDED by the method it belongs to. A list that only closes after the terminator
            // has not closed inside this method: the span still ends at that terminator, so
            // replaceMethod left the stray ")" behind - and the balance check counts block
            // keywords, not parentheses, so it called the result healthy.
            if (line > lineIndex && (isMethodTerminatorLine(text, METHOD_END_PATTERN)
                || METHOD_START_PATTERN.matcher(text).find()))
            {
                return false;
            }
            int start = line == lineIndex ? from : 0;
            ParameterScan end = scanParameters(text, start, depth);
            if (end.closed())
            {
                return true;
            }
            depth = end.depth();
        }
        return false;
    }

    private record ParameterScan(int depth, boolean closed) { }

    private static ParameterScan scanParameters(String text, int from, int depth)
    {
        for (int i = from; i < text.length(); i++)
        {
            char ch = text.charAt(i);
            depth += ch == '(' ? 1 : 0;
            depth -= ch == ')' ? 1 : 0;
            if (depth == 0 && ch == ')')
            {
                return new ParameterScan(depth, true);
            }
        }
        return new ParameterScan(depth, false);
    }

    /**
     * Whether the line is nothing but complete pragmas: an ampersand name, optionally followed by
     * a closed argument list, repeated.
     * <p>
     * Walked rather than matched. The regex that did this repeated a group containing two runs of
     * optional whitespace, which CodeQL flagged as exponential backtracking on a line of many
     * "&x" - and it was right: nothing decides which run a space belongs to. A walk has one
     * answer per character and no backtracking at all.
     * </p>
     *
     * @param trimmed the trimmed, masked line
     * @return whether it holds only complete pragmas
     */
    static boolean pragmasOnly(String trimmed)
    {
        int i = 0;
        while (i < trimmed.length())
        {
            if (trimmed.charAt(i) != '&')
            {
                return false;
            }
            i++;
            int nameStart = i;
            i = identifierEnd(trimmed, i);
            if (i == nameStart)
            {
                return false;
            }
            i = skipWhitespace(trimmed, i);
            if (i < trimmed.length() && trimmed.charAt(i) == '(')
            {
                // Scanned rather than indexOf(")"): a nested opener has to be REJECTED, the way
                // the [^()]* this walk replaced rejected it. Taking the first close for the
                // matching one accepts "&Instead((...)", which is not a pragma this scanner can
                // delimit either.
                int close = firstParenthesis(trimmed, i + 1);
                if (close >= trimmed.length() || trimmed.charAt(close) != ')')
                {
                    return false;
                }
                i = close + 1;
            }
            i = skipWhitespace(trimmed, i);
        }
        return true;
    }

    /**
     * Whether the code point may stand in an identifier or a pragma name - the same class as the
     * {@code [\p{L}\p{N}_]} this walk replaced.
     * <p>
     * Two ways the obvious test is narrower than that class, and both were wrong here:
     * {@code Character.isLetterOrDigit} covers only Nd while {@code \p{N}} is Nd, Nl and No, so a
     * name ending in a superscript two (U+00B2) was rejected; and reading CHARS rather than code
     * points cuts a supplementary letter into two halves that are neither.
     * </p>
     *
     * Public: {@link BslWholeWordReplace} draws its word boundary with the same class (#996), and the
     * call hierarchy's receiver hint checks a dotted name with it.
     *
     * @param codePoint the code point to test
     * @return whether it belongs in a pragma name
     */
    public static boolean isIdentifierCharacter(int codePoint)
    {
        if (codePoint == '_')
        {
            return true;
        }
        int type = Character.getType(codePoint);
        return Character.isLetter(codePoint)
            || type == Character.DECIMAL_DIGIT_NUMBER
            || type == Character.LETTER_NUMBER
            || type == Character.OTHER_NUMBER;
    }

    static boolean isBslSpace(char ch)
    {
        // The characters of BslModuleUtils.BSL_SPACE, and deliberately NOT
        // Character.isWhitespace: that one accepts the C0 separators (U+001C..U+001F), so a
        // pragma line glued together with a FILE SEPARATOR would pass a walk written to replace
        // a \s pattern that rejected it.
        return ch == ' ' || ch == '\t' || ch == '\n'
            || ch == 0x0B || ch == '\f' || ch == '\r' || ch == '\u00A0';
    }

    /**
     * @param text the text to walk
     * @param from where to start
     * @return the first index at or after {@code from} that is not BSL whitespace
     */
    private static int skipWhitespace(String text, int from)
    {
        int i = from;
        while (i < text.length() && isBslSpace(text.charAt(i)))
        {
            i++;
        }
        return i;
    }

    /**
     * A method DECLARATION anywhere on a line, used only to look PAST the opener of a
     * declaration line.
     * <p>
     * The shape matters, not the keyword: BSL hides line breaks, so a body may begin on the
     * declaration line, and a reserved word is a legal member name after a dot (grammar rule
     * {@code ExtName}) - {@code Procedure Target() X = Object.Function();} is one ordinary
     * method. So the keyword must not be preceded by a dot or by word characters, and must be
     * followed by a name and an opening parenthesis, the way a declaration is written.
     * </p>
     */
    private static final Pattern ANY_DECLARATION_KEYWORD_PATTERN = Pattern.compile(
        "(?<![\\p{L}\\p{N}_])(?:\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u0430|\u0424\u0443\u043D\u043A\u0446\u0438\u044F|Procedure|Function)" + BSL_SPACE //$NON-NLS-1$
            + "+[\\p{L}_][\\p{L}\\p{N}_]*" + BSL_SPACE + "*(?:\\(|$)", //$NON-NLS-1$ //$NON-NLS-2$
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private static int identifierEnd(String trimmed, int i)
    {
        while (i < trimmed.length())
        {
            int codePoint = trimmed.codePointAt(i);
            if (!isIdentifierCharacter(codePoint))
            {
                break;
            }
            i += Character.charCount(codePoint);
        }
        return i;
    }

    private static int firstParenthesis(String trimmed, int close)
    {
        while (close < trimmed.length() && trimmed.charAt(close) != ')'
            && trimmed.charAt(close) != '(')
        {
            close++;
        }
        return close;
    }
}
