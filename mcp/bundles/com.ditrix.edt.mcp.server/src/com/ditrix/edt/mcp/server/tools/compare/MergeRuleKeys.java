/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.FIELD_PATH;

import java.util.List;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesDocument;
import com.ditrix.edt.mcp.server.utils.compare.PaddedNames;

/** Checks the spelling and XML representation of individual keys. */
final class MergeRuleKeys
{
    private MergeRuleKeys()
    {
    }

    /**
     * Refuses a key holding a character XML itself cannot carry, naming WHERE it is and WHAT it is
     * by code point.
     * <p>
     * <b>Why this is not caught by any of the checks around it.</b> A control character is not
     * blank ({@code Character.isWhitespace} says no to {@code U+0001}), it is a JSON string, it is
     * not a position key and not an object key, so a segment holding one passes every check on the
     * way and is written into the file as the attribute value it is. Escaping does not save it
     * either: {@code &}, {@code <}, {@code >} and the quote are markup, and tab, newline and
     * carriage return are the only control characters XML has an escape FOR - the rest are not
     * legal characters in an XML 1.0 document at all, in any spelling. What lands on disk is then
     * a file EDT's reader cannot parse, so the caller loses not the one key but the whole rules
     * file, and this tool reported it as written.
     * <p>
     * <b>The set is the XML {@code Char} production, not "whatever prints".</b> XML 1.0 allows
     * tab, newline and carriage return, everything from {@code U+0020} to {@code U+D7FF},
     * {@code U+E000} to {@code U+FFFD}, and every code point above {@code U+FFFF}. A lone
     * surrogate is therefore refused while a well-formed surrogate PAIR is accepted, because the
     * pair is one code point in the last range - an emoji in an object name is legal XML and would
     * be wrong to refuse.
     * <p>
     * <b>Asked of the value as SENT, and the value as sent is what gets written.</b> There is
     * no normalisation anywhere on this path to be asked before: a {@code String.trim} used to
     * stand between this check and the file, and it deleted exactly this - a key that is nothing
     * but U+0001 became the EMPTY key, and one that merely starts with U+0001 was quietly
     * rewritten into a key the caller never sent, both the "reported as written, silently
     * something else" shape this tool refuses everywhere else. What that trim was there to tidy
     * is refused instead, by {@link #paddedKeyRefusal}.
     * <p>
     * <b>The character is named by CODE, never echoed.</b> The refusal travels back through the
     * same JSON the offending byte would have broken, so putting it in the message would carry the
     * problem into the answer about it.
     *
     * @param key the key exactly as the caller sent it
     * @param position the decision's position, for the message
     * @param keyNumber the key's position within the chain, 1-based
     * @return the refusal, or {@code null} when every character can be written
     */
    static String unwritableKeyRefusal(String key, int position, int keyNumber)
    {
        int offset = firstUnwritableCharacter(key);
        if (offset < 0)
        {
            return null;
        }
        return ToolResult.error("Decision #" + position + ": key #" + keyNumber + " in '" //$NON-NLS-1$ //$NON-NLS-2$
            + FIELD_PATH + "' holds " + codePointName(key.charAt(offset)) //$NON-NLS-1$
            + " at character " + (offset + 1) //$NON-NLS-1$
            + ", which XML 1.0 cannot carry in any spelling - not even as an escape. Nothing was " //$NON-NLS-1$
            + "written: a rules file holding it is one EDT's reader rejects outright, so the " //$NON-NLS-1$
            + "whole file would be lost and not just this key. Only tab, newline and carriage " //$NON-NLS-1$
            + "return are legal below U+0020; a character like this usually arrives from a " //$NON-NLS-1$
            + "mis-decoded copy-paste. Re-send the key without it.").toJson(); //$NON-NLS-1$
    }

    /**
     * @param key the key to scan
     * @return the index of the first character XML 1.0 cannot carry, or {@code -1} when there is
     *         none
     */
    private static int firstUnwritableCharacter(String key)
    {
        int i = 0;
        while (i < key.length())
        {
            char current = key.charAt(i);
            if (Character.isHighSurrogate(current) && i + 1 < key.length()
                && Character.isLowSurrogate(key.charAt(i + 1)))
            {
                // A well-formed pair is one code point above U+FFFF, and XML carries all of those.
                i += 2;
                continue;
            }
            if (!isXmlCharacter(current))
            {
                return i;
            }
            i++;
        }
        return -1;
    }

    /**
     * @param character one UTF-16 unit, already known not to be part of a well-formed surrogate
     *            pair
     * @return whether XML 1.0's {@code Char} production allows it
     */
    private static boolean isXmlCharacter(char character)
    {
        // Written as numbers, not as character escapes: a backslash-u escape in a source
        // file is translated by the Java lexer before the code is parsed, so the bounds of a
        // range would stop being readable as bounds.
        return character == '\t' || character == '\n' || character == '\r'
            || (character >= 0x20 && character <= 0xD7FF)
            || (character >= 0xE000 && character <= 0xFFFD);
    }

    /**
     * @param character the character to name
     * @return its code point in the {@code U+XXXX} spelling, so a refusal can point at it without
     *         carrying it - {@link PaddedNames#codePointName(char)}'s spelling, because the same
     *         whitespace character is named for a scope entry by the same words
     */
    private static String codePointName(char character)
    {
        return PaddedNames.codePointName(character);
    }

    /**
     * Refuses a key whose NAME is padded with whitespace, naming the character by code point and
     * saying where it sits.
     * <p>
     * <b>Why a refusal and not a silent clean-up.</b> Normalising is the same defect in a better
     * coat: the caller asked for one address and the file would carry another, and this tool's
     * whole contract is that what it reports recorded is what it wrote. It is also the answer that
     * stays true at the OTHER doors - a key carried in from {@code basedOn} is copied through
     * verbatim, because rewriting another document's keys is not this tool's job, and a write path
     * that stripped its own input would address a different node from the one the caller had just
     * read out of that file, silently adding a decision where they meant to replace one. Refusing
     * leaves exactly one rule for the whole tool: it never invents a key.
     * <p>
     * <b>The position is the UTF-16 offset, the unit {@link #unwritableKeyRefusal} already
     * reports.</b> A name holding a character above {@code U+FFFF} before the padding therefore
     * counts it as two, where a person counting on screen counts one. Reporting a code-point
     * ordinal here would make the same word mean two different things in two refusals about the
     * same key, and the sibling refusal cannot use code points at all: it points at a LONE
     * surrogate, which is not a code point. One unit for both, named rather than assumed.
     * <p>
     * <b>Named by code, not echoed.</b> Every other refusal here quotes the offending key back,
     * and this is the one where the echo would carry the offending character instead of naming
     * it: what is wrong is a whitespace character, and the echo does not say which of them it is.
     * So this refusal states the code point and its offset. A key is not trimmed on its way in,
     * so an ordinary {@code U+0020} against a name's end is refused here exactly as
     * {@code U+2003}, {@code U+00A0} and their kin are.
     * <p>
     * What counts as whitespace, why {@code isBlank} and {@code trim} disagreed about it, and
     * which characters are deliberately NOT covered are all settled by
     * {@link MergeRulesDocument.Keys#firstPaddedNameCharacter(String)}, which owns what a key is made
     * of; this method only phrases the answer.
     *
     * @param key the key exactly as the caller sent it
     * @param position the decision's position, for the message
     * @param keyNumber the key's position within the chain, 1-based
     * @return the refusal, or {@code null} when no name in the key is padded
     */
    static String paddedKeyRefusal(String key, int position, int keyNumber)
    {
        int offset = MergeRulesDocument.Keys.firstPaddedNameCharacter(key);
        if (offset < 0)
        {
            return null;
        }
        return ToolResult.error("Decision #" + position + ": key #" + keyNumber + " in '" //$NON-NLS-1$ //$NON-NLS-2$
            + FIELD_PATH + "' has " + codePointName(key.charAt(offset)) //$NON-NLS-1$
            + ", a whitespace character, at character " + (offset + 1) //$NON-NLS-1$
            + ", where a name begins or ends. Nothing was written: EDT matches node keys by exact " //$NON-NLS-1$
            + "string equality and no key it writes holds whitespace, so a padded name matches no " //$NON-NLS-1$
            + "node in any comparison - the decision would be recorded and never applied. It is " //$NON-NLS-1$
            + "not trimmed for you, because a key this tool rewrote is no longer the key you " //$NON-NLS-1$
            + "asked for. Re-send it without the padding: ['commonModules'] for a collection, " //$NON-NLS-1$
            + "['commonModules','A:A:A'] for one object.").toJson(); //$NON-NLS-1$
    }

    /**
     * Rewrites the collection key into the model FEATURE name the platform keys that node by.
     * <p>
     * The platform writes {@code commonModules} / {@code catalogs} - the EMF feature name - and
     * matches the file by string equality, so a caller who addressed the collection by its
     * metadata TYPE token ({@code Catalog}, {@code Catalogs}, and the Russian forms of both) would
     * otherwise get a decision recorded under a key EDT's reader never matches: reported as
     * written, silently never applied. Every other address in this feature already goes through
     * the shared bilingual resolvers, and this is the same question asked of the same table.
     * <p>
     * A key the table does not recognise is left EXACTLY as sent. The legal keys are the
     * platform's whole feature catalogue - which includes features that are not metadata types at
     * all ({@code version}, {@code defaultLanguage}) - so refusing what this table cannot resolve
     * would reject correct input. Whether such a key exists is a question only a live comparison
     * can answer, and with one it IS answered, by the node lookup.
     *
     * @param path the key chain below the root, modified in place
     */
    static void canonicalizeCollectionKey(List<String> path)
    {
        if (path.isEmpty())
        {
            return;
        }
        String key = path.get(0);
        // The SHAPE, not the well-formedness: a key spelled like a top-object key is one the
        // caller meant as a top-object key, however badly, and running it through the type-token
        // table would rewrite it into something they never sent. Whether its three components name
        // anything is validatePath's question.
        if (MergeRulesDocument.Keys.hasTopObjectKeyShape(key) || MergeRulesDocument.Keys.isPositionKey(key))
        {
            return;
        }
        String featureName = MetadataTypeUtils.getConfigReferenceName(key);
        if (featureName != null)
        {
            path.set(0, featureName);
        }
    }
}
