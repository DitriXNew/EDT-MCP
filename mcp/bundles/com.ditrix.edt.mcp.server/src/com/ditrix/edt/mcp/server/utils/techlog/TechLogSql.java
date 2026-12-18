// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.utils.techlog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class TechLogSql
{
    private TechLogSql() { }

    /**
     * The tokens other than quoted ones. String literals and "quoted"/[bracketed] identifiers are
     * scanned by {@link #quotedEnd}: as a regex, {@code '(?:''|\\.|[^'\\])*'} recurses once per
     * character in java.util.regex and threw StackOverflowError on a literal of about two thousand
     * characters, which a real statement or exception text easily carries.
     * <p>
     * The parts of one ordered alternation: {@link #tokenEnd} tries them in this order, and the first
     * that matches at a position wins, exactly as the alternation's own lookingAt did.
     */
    private static final List<Pattern> SQL_TOKEN = List.of(
        Pattern.compile("--[^\\r\\n]*|/\\*[\\s\\S]*?\\*/", Pattern.CASE_INSENSITIVE),
        Pattern.compile("\\$([a-z_]\\w*|)\\$[\\s\\S]*?\\$\\1\\$", Pattern.CASE_INSENSITIVE),
        Pattern.compile("#t(?:t\\d+|[0-9a-f]{32})(?![\\w])", Pattern.CASE_INSENSITIVE),
        Pattern.compile("(?<![\\w])\\d+:[0-9a-f]{32}(?![\\w])", Pattern.CASE_INSENSITIVE),
        Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", Pattern.CASE_INSENSITIVE),
        Pattern.compile("[@&]\\w+|0x[0-9a-f]+", Pattern.CASE_INSENSITIVE),
        Pattern.compile("(?<![\\w])\\d+(?:\\.\\d+)?(?:e[-+]?\\d+)?(?![\\w])", Pattern.CASE_INSENSITIVE));

    private static final Pattern PARAMETERS = Pattern.compile("(?is)\\n\\s*(?:Parameters|Params)\\s*:.*$");
    /** {@link #quotedEnd}: no quoted form opens at the position. */
    private static final int NOT_QUOTED = -2;

    static String normalizeSql(String sql)
    {
        // SQL parameter dumps follow the statement; retain original in the pointed event.
        var parameters = PARAMETERS.matcher(sql);
        if (parameters.find()) sql = sql.substring(0, parameters.start());
        // lookingAt only where a token can start: find() would try every alternative at every position.
        List<Matcher> matchers = new ArrayList<>(SQL_TOKEN.size());
        for (Pattern token : SQL_TOKEN) matchers.add(token.matcher(sql).useTransparentBounds(true).useAnchoringBounds(false));
        StringBuilder out = new StringBuilder(Math.min(sql.length(), 1 << 16));
        Map<String, String> tables = new LinkedHashMap<>();
        int last = 0;
        int at = 0;
        while (at < sql.length())
        {
            int end = quotedEnd(sql, at);
            if (end == NOT_QUOTED && tokenMayStart(sql, at))
                end = tokenEnd(matchers, at, sql.length());
            // An unclosed quote is not a token, exactly as the regex alternative failed on it.
            if (end < 0) { at++; continue; }
            appendCollapsed(out, sql, last, at);
            out.append(replacement(sql.substring(at, end), tables));
            last = at = end;
        }
        appendCollapsed(out, sql, last, sql.length());
        return collapseOutsideIdentifiers(out.toString());
    }

    /** End of the first {@link #SQL_TOKEN} part that matches at {@code at}, or {@code -1} when none does. */
    private static int tokenEnd(List<Matcher> matchers, int at, int length)
    {
        for (Matcher matcher : matchers)
        {
            if (matcher.region(at, length).lookingAt()) return matcher.end();
        }
        return -1;
    }

    private static String replacement(String token, Map<String, String> tables)
    {
        if (token.startsWith("--") || token.startsWith("/*")) return " ";
        if (token.startsWith("\"") || token.startsWith("[")) return token;
        // MSSQL #ttN and file-infobase #t<32 hex> temp tables; numbering keeps self-joins apart.
        if (token.startsWith("#"))
            return tables.computeIfAbsent(token.toLowerCase(Locale.ROOT), k -> "#temp" + (tables.size() + 1));
        return "?";
    }

    /**
     * End (exclusive) of the quoted token opening at {@code at}: a string literal with an optional
     * N/E/X/B prefix (any case), a "quoted" identifier or a [bracketed] one. No other token can
     * start at these characters, so this replaces the regex alternatives one for one.
     *
     * @return the end, {@code -1} when a quoted form opens here but never closes, or
     *     {@link #NOT_QUOTED}
     */
    static int quotedEnd(String s, int at)
    {
        char c = s.charAt(at);
        if (c == '"') return closingEnd(s, at + 1, '"', false);
        if (c == '[') return closingEnd(s, at + 1, ']', false);
        int open = "nexb".indexOf(c | 0x20) >= 0 && at + 1 < s.length() && s.charAt(at + 1) == '\'' ? at + 1 : at;
        return s.charAt(open) == '\'' ? closingEnd(s, open + 1, '\'', true) : NOT_QUOTED;
    }

    /**
     * The greedy {@code (?:CC|\\.|[^C\\])*C} (the backslash escape only for literals) as a loop:
     * a doubled closer is an escaped one, and a run that never closes backs off to the LAST doubled
     * closer and ends there, as the regex's backtracking did.
     *
     * @return the end (exclusive), or {@code -1} when nothing closes
     */
    private static int closingEnd(String s, int from, char close, boolean backslashEscapes)
    {
        int lastDoubled = -1;
        int i = from;
        int n = s.length();
        while (i < n)
        {
            char c = s.charAt(i);
            if (c == close)
            {
                if (i + 1 >= n || s.charAt(i + 1) != close) { return i + 1; }
                lastDoubled = i;
                i += 2;
            }
            else if (backslashEscapes && c == '\\')
            {
                // '\\.' - the dot does not match a line terminator.
                if (!canEscape(s, i)) { break; }
                i += 2;
            }
            else { i++; }
        }
        return lastDoubled < 0 ? -1 : lastDoubled + 1;
    }

    private static boolean canEscape(String s, int i)
    {
        return i + 1 < s.length() && !isLineTerminator(s.charAt(i + 1));
    }

    private static boolean isLineTerminator(char c)
    { return c == '\n' || c == '\r' || c == '\u0085' || c == '\u2028' || c == '\u2029'; }

    /** Collapses \s runs to one space outside "quoted" and [bracketed] identifiers, which stay verbatim. */
    private static String collapseOutsideIdentifiers(String s)
    {
        StringBuilder out = new StringBuilder(s.length());
        int n = s.length();
        int i = 0;
        while (i < n)
        {
            char c = s.charAt(i);
            int end = switch (c)
            {
                case '"' -> closingEnd(s, i + 1, '"', false);
                case '[' -> closingEnd(s, i + 1, ']', false);
                default -> -1;
            };
            if (end >= 0) { out.append(s, i, end); i = end; }
            else if (isAsciiSpace(c))
            {
                out.append(' ');
                while (i < n && isAsciiSpace(s.charAt(i))) i++;
            }
            else { out.append(c); i++; }
        }
        return out.toString().trim();
    }

    /** The {@code \s} class without UNICODE_CHARACTER_CLASS. */
    private static boolean isAsciiSpace(char c)
    { return c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\f' || c == '\r'; }

    /** A superset of the first characters SQL_TOKEN can match at, honouring its look-behinds. */
    static boolean tokenMayStart(String s, int i)
    {
        char c = s.charAt(i);
        if ("-/'$\"[#@&".indexOf(c) >= 0) return true;
        int n = s.length();
        boolean uuid = i + 8 < n && s.charAt(i + 8) == '-';
        if (c >= '0' && c <= '9')
            return uuid || i == 0 || !isWord(s.charAt(i - 1)) || c == '0' && i + 1 < n && (s.charAt(i + 1) | 0x20) == 'x';
        char lower = (char)(c | 0x20);
        if ("nexb".indexOf(lower) >= 0 && i + 1 < n && s.charAt(i + 1) == '\'') return true;
        return lower >= 'a' && lower <= 'f' && uuid;
    }

    private static boolean isWord(char c)
    { return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_'; }

    /** Lower-cases and collapses \s runs (the ASCII regex class) to one space, without a regex per segment. */
    private static void appendCollapsed(StringBuilder out, String s, int from, int to)
    {
        if (from >= to) return;
        String segment = s.substring(from, to).toLowerCase(Locale.ROOT);
        boolean space = false;
        for (int i = 0; i < segment.length(); i++)
        {
            char c = segment.charAt(i);
            if (isAsciiSpace(c)) { space = true; continue; }
            if (space) { out.append(' '); space = false; }
            out.append(c);
        }
        if (space) out.append(' ');
    }
}
