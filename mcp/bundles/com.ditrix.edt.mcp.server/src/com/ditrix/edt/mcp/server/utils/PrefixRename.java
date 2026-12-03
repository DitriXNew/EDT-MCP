/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The prefix swap of a metadata set clone: every lexeme that starts with {@code from} (case-insensitively) gets
 * {@code to} instead of that start. A lexeme is a maximal run of letters, digits and underscores, so a prefix inside a
 * word is not touched and everything between lexemes (line breaks, quotes, comments, a BOM) is kept as it is. The
 * same function names top objects, members and the words of code, queries and model strings. No regex is used:
 * Cyrillic prefixes are compared by {@link String#regionMatches(boolean, int, String, int, int)}.
 *
 * @param from the prefix of the source names, empty for {@link #NONE}
 * @param to the prefix of the clone names
 */
public record PrefixRename(String from, String to)
{
    /** No renaming: every function returns its argument. */
    public static final PrefixRename NONE = new PrefixRename("", "");

    private static final byte[] BOM = {(byte)0xEF, (byte)0xBB, (byte)0xBF};

    /** A lexeme of a text that {@link #text(String)} replaces. */
    public record Occurrence(String token, String newToken, int line)
    {
    }

    public PrefixRename
    {
        from = from == null ? "" : from;
        to = to == null ? "" : to;
    }

    public boolean active()
    {
        return !from.isEmpty();
    }

    /** The new name for an object or member name, the same name when it does not start with the prefix. */
    public String name(String name)
    {
        return name != null && startsWithPrefix(name, 0) ? to + name.substring(from.length()) : name;
    }

    /** Every prefixed lexeme of the text replaced. */
    public String text(String text)
    {
        if (!active() || text == null || text.isEmpty())
        {
            return text;
        }
        StringBuilder result = new StringBuilder(text.length());
        int length = text.length();
        int i = 0;
        while (i < length)
        {
            if (!isWordChar(text.charAt(i)))
            {
                result.append(text.charAt(i++));
                continue;
            }
            int end = tokenEnd(text, i);
            if (startsWithPrefix(text, i) && end - i >= from.length())
            {
                result.append(to).append(text, i + from.length(), end);
            }
            else
            {
                result.append(text, i, end);
            }
            i = end;
        }
        return result.toString();
    }

    /** The lexemes {@link #text(String)} would replace, with 1-based line numbers, in text order. */
    public List<Occurrence> scan(String text)
    {
        List<Occurrence> result = new ArrayList<>();
        if (!active() || text == null)
        {
            return result;
        }
        int line = 1;
        int length = text.length();
        int i = 0;
        while (i < length)
        {
            char c = text.charAt(i);
            if (!isWordChar(c))
            {
                if (c == '\n')
                {
                    line++;
                }
                i++;
                continue;
            }
            int end = tokenEnd(text, i);
            if (startsWithPrefix(text, i) && end - i >= from.length())
            {
                String token = text.substring(i, end);
                result.add(new Occurrence(token, to + token.substring(from.length()), line));
            }
            i = end;
        }
        return result;
    }

    /**
     * The UTF-8 bytes of a text file with {@link #text(String)} applied. A BOM is kept; bytes that are not valid
     * UTF-8 are refused, since a lossy rewrite would corrupt the file.
     *
     * @throws IllegalArgumentException when the bytes are not UTF-8
     */
    public byte[] rewriteUtf8(byte[] bytes)
    {
        if (!active())
        {
            return bytes;
        }
        boolean bom = bytes.length >= BOM.length && bytes[0] == BOM[0] && bytes[1] == BOM[1] && bytes[2] == BOM[2];
        int offset = bom ? BOM.length : 0;
        String decoded;
        try
        {
            decoded = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset)).toString();
        }
        catch (CharacterCodingException e)
        {
            throw new IllegalArgumentException("The file is not valid UTF-8 and cannot be rewritten safely.", e);
        }
        byte[] body = text(decoded).getBytes(StandardCharsets.UTF_8);
        if (!bom)
        {
            return body;
        }
        byte[] result = new byte[BOM.length + body.length];
        System.arraycopy(BOM, 0, result, 0, BOM.length);
        System.arraycopy(body, 0, result, BOM.length, body.length);
        return result;
    }

    private boolean startsWithPrefix(String text, int offset)
    {
        return active() && text.regionMatches(true, offset, from, 0, from.length());
    }

    private static boolean isWordChar(char c)
    {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static int tokenEnd(String text, int start)
    {
        int end = start;
        while (end < text.length() && isWordChar(text.charAt(end)))
        {
            end++;
        }
        return end;
    }
}
