/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.BslDeclarationShape.declarationShapeAt;
import static com.ditrix.edt.mcp.server.utils.BslDeclarationShape.parameterListCloses;
import static com.ditrix.edt.mcp.server.utils.BslDeclarationShape.pragmasOnly;
import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.BSL_SPACE;
import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.METHOD_END_PATTERN;
import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.METHOD_KEYWORD;
import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.METHOD_START_PATTERN;
import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.PRAGMA_ON_DECLARATION_LINE_PATTERN;
import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.UNADDRESSABLE_DECLARATION_PATTERN;
import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.Unaddressable;
import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.isMethodTerminatorLine;
import static com.ditrix.edt.mcp.server.utils.BslTerminators.hasInlineTerminator;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class BslDeclarationChecks
{
    private BslDeclarationChecks()
    {
    }

    /**
     * Whether the ampersand line cannot be owned as a whole line of pragmas.
     * <p>
     * Three ways it cannot: its argument list stays open, its arguments continue on the line
     * below - {@code &Instead} then {@code (} - or it carries something after the pragma that is
     * not one. All three are boundaries a whole-line scanner would have to guess, and both wrong
     * guesses destroy something: the annotation moves to an inserted method, or the code riding
     * on the line is deleted with the target.
     * </p>
     *
     * @param masked all lines with their literals and comments blanked
     * @param index the line to judge
     * @return whether it must be refused
     */
    private static boolean unaddressablePragmaLine(List<String> masked, int index)
    {
        String trimmed = BslLiteralScanner.trim(masked.get(index));
        if (!trimmed.startsWith("&")) //$NON-NLS-1$
        {
            return false;
        }
        if (!pragmasOnly(trimmed))
        {
            // Either an open argument list or something else riding along. A declaration after
            // the pragma has its own refusal and message, so it is left to that one.
            return !PRAGMA_ON_DECLARATION_LINE_PATTERN.matcher(trimmed).find();
        }
        for (int next = index + 1; next < masked.size(); next++)
        {
            String below = BslLiteralScanner.trim(masked.get(next));
            if (below.isEmpty())
            {
                continue;
            }
            // A complete-looking pragma whose arguments were put on the NEXT line.
            return below.startsWith("("); //$NON-NLS-1$
        }
        return false;
    }

    /**
     * A line holding nothing but a declaration keyword, its name having been put on the next
     * line. Hidden whitespace makes that a real method, and no anchored rule here can see it.
     */
    private static final Pattern BARE_DECLARATION_KEYWORD_PATTERN = Pattern.compile(
        "^" + BSL_SPACE + "*" + METHOD_KEYWORD + BSL_SPACE + "*$", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    static Unaddressable declarationIssue(List<String> scan, int i, String line)
    {
        if (UNADDRESSABLE_DECLARATION_PATTERN.matcher(line).find())
        {
            return new Unaddressable(i, "a method declaration split across lines", //$NON-NLS-1$
                "put the declaration and its opening parenthesis on one line"); //$NON-NLS-1$
        }
        // A terminator that does NOT own its line, wherever it stands: on the declaration
        // line or after a body statement. The span scan only recognises a closer that owns
        // its line, so an inline one is invisible to it - the span reads past it, borrows a
        // later closer, and a replaceMethod deletes everything in between while the balance
        // check sees a healed result.
        Matcher opener = METHOD_START_PATTERN.matcher(line);
        if (opener.find())
        {
            if (BslSyntaxChecker.isBlockKeyword(opener.group(1)))
            {
                return new Unaddressable(i, "a method named after a block keyword", //$NON-NLS-1$
                    "give the method a name that is not " + opener.group(1)); //$NON-NLS-1$
            }
            if (!parameterListCloses(scan, i, opener.end(1)))
            {
                return new Unaddressable(i, "a declaration whose parameter list does not close", //$NON-NLS-1$
                    "close the parameter list of this declaration"); //$NON-NLS-1$
            }
        }
        return null;
    }

    static Unaddressable layoutIssue(List<String> scan, int i, String line)
    {
        if (hasInlineTerminator(line) && !isMethodTerminatorLine(line, METHOD_END_PATTERN))
        {
            return new Unaddressable(i, "a method terminator sharing its line with other code", //$NON-NLS-1$
                "keep the terminator on a line of its own"); //$NON-NLS-1$
        }
        // A pragma whose argument list does not close on its own line. A whole-line scanner
        // cannot say where such a pragma ends - four different shapes of it have each been
        // delimited wrongly here - and getting the boundary wrong either rebinds the
        // annotation to an inserted method or deletes the code above it. Refused instead.
        if (unaddressablePragmaLine(scan, i))
        {
            return new Unaddressable(i, "a pragma this scanner cannot delimit", //$NON-NLS-1$
                "put the pragma and its arguments on one line of their own"); //$NON-NLS-1$
        }
        if (PRAGMA_ON_DECLARATION_LINE_PATTERN.matcher(line).find())
        {
            return new Unaddressable(i, "a pragma sharing its line with the declaration", //$NON-NLS-1$
                "put the pragma on the line above the declaration"); //$NON-NLS-1$
        }
        // A declaration the ANCHORED scan cannot see: written after something else on the
        // line - the tail of a split pragma, say - it is invisible to every rule here, so
        // the module holds a method this tool cannot count, address or check for duplicate
        // names. Refusing is the only honest answer a whole-line scanner has.
        if (declarationShapeAt(line, 0) >= 0 && !METHOD_START_PATTERN.matcher(line).find())
        {
            return new Unaddressable(i, "a declaration written after something else on the line", //$NON-NLS-1$
                "start the declaration on a line of its own"); //$NON-NLS-1$
        }
        // The keyword ALONE, with its name on the next line. The dangling-dot case - where
        // "Value = Object." and "Procedure" are one expression rather than a declaration,
        // because a reserved word is a legal member name - is already excluded by the shared
        // guard at the top of this loop.
        if (BARE_DECLARATION_KEYWORD_PATTERN.matcher(line).matches())
        {
            return new Unaddressable(i, "a declaration whose name is on the next line", //$NON-NLS-1$
                "put the declaration and its name on one line"); //$NON-NLS-1$
        }
        return null;
    }
}
