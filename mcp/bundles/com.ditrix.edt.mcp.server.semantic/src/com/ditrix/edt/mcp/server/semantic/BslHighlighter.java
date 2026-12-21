// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** A small BSL lexer for the preview: the 1C editor's colour classes, no parsing. */
final class BslHighlighter {
    enum Kind { KEYWORD, IDENTIFIER, COMMENT, STRING, NUMBER, OPERATOR, PREPROCESSOR }
    record Token(int start, int length, Kind kind) {}

    // English and Russian BSL keywords, lower case.
    private static final Set<String> KEYWORDS = Set.of("if", "then", "elsif", "else", "endif", "for", "each", "in", "to", "do", "while", "enddo", "procedure", "endprocedure", "function", "endfunction", "var", "return", "continue", "break", "and", "or", "not", "try", "except", "raise", "endtry", "new", "execute", "export", "goto", "true", "false", "undefined", "null", "val", "addhandler", "removehandler", "async", "await", "\u0435\u0441\u043b\u0438", "\u0442\u043e\u0433\u0434\u0430", "\u0438\u043d\u0430\u0447\u0435\u0435\u0441\u043b\u0438", "\u0438\u043d\u0430\u0447\u0435", "\u043a\u043e\u043d\u0435\u0446\u0435\u0441\u043b\u0438", "\u0434\u043b\u044f", "\u043a\u0430\u0436\u0434\u043e\u0433\u043e", "\u0438\u0437", "\u043f\u043e", "\u0446\u0438\u043a\u043b", "\u043f\u043e\u043a\u0430", "\u043a\u043e\u043d\u0435\u0446\u0446\u0438\u043a\u043b\u0430", "\u043f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u0430", "\u043a\u043e\u043d\u0435\u0446\u043f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u044b", "\u0444\u0443\u043d\u043a\u0446\u0438\u044f", "\u043a\u043e\u043d\u0435\u0446\u0444\u0443\u043d\u043a\u0446\u0438\u0438", "\u043f\u0435\u0440\u0435\u043c", "\u0432\u043e\u0437\u0432\u0440\u0430\u0442", "\u043f\u0440\u043e\u0434\u043e\u043b\u0436\u0438\u0442\u044c", "\u043f\u0440\u0435\u0440\u0432\u0430\u0442\u044c", "\u0438", "\u0438\u043b\u0438", "\u043d\u0435", "\u043f\u043e\u043f\u044b\u0442\u043a\u0430", "\u0438\u0441\u043a\u043b\u044e\u0447\u0435\u043d\u0438\u0435", "\u0432\u044b\u0437\u0432\u0430\u0442\u044c\u0438\u0441\u043a\u043b\u044e\u0447\u0435\u043d\u0438\u0435", "\u043a\u043e\u043d\u0435\u0446\u043f\u043e\u043f\u044b\u0442\u043a\u0438", "\u043d\u043e\u0432\u044b\u0439", "\u0432\u044b\u043f\u043e\u043b\u043d\u0438\u0442\u044c", "\u044d\u043a\u0441\u043f\u043e\u0440\u0442", "\u043f\u0435\u0440\u0435\u0439\u0442\u0438", "\u0438\u0441\u0442\u0438\u043d\u0430", "\u043b\u043e\u0436\u044c", "\u043d\u0435\u043e\u043f\u0440\u0435\u0434\u0435\u043b\u0435\u043d\u043e", "\u0437\u043d\u0430\u0447", "\u0434\u043e\u0431\u0430\u0432\u0438\u0442\u044c\u043e\u0431\u0440\u0430\u0431\u043e\u0442\u0447\u0438\u043a", "\u0443\u0434\u0430\u043b\u0438\u0442\u044c\u043e\u0431\u0440\u0430\u0431\u043e\u0442\u0447\u0438\u043a", "\u0430\u0441\u0438\u043d\u0445", "\u0436\u0434\u0430\u0442\u044c");
    private static final String OPERATORS = "();,=+-*/<>[]?%.";

    private BslHighlighter() {}

    static List<Token> tokens(String text) {
        var tokens = new ArrayList<Token>();
        int n = text.length();
        int i = 0;
        boolean lineStart = true;
        while (i < n) {
            char c = text.charAt(i);
            int start = i;
            if (Character.isWhitespace(c)) {
                if (c == '\n') { lineStart = true; }
                i++;
                continue;
            }
            Kind kind = kindAt(text, i, lineStart);
            i = tokenEnd(text, i, kind);
            if (kind != null) { tokens.add(new Token(start, i - start, kind == Kind.IDENTIFIER ? wordKind(text, start, i) : kind)); }
            lineStart = false;
        }
        return tokens;
    }

    /** The kind of the token that starts at {@code i}; null for a character the preview does not colour. */
    private static Kind kindAt(String text, int i, boolean lineStart) {
        char c = text.charAt(i);
        if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '/') { return Kind.COMMENT; }
        if ((c == '#' || c == '&') && lineStart) { return Kind.PREPROCESSOR; }
        if (c == '"' || c == '\'') { return Kind.STRING; }
        if (Character.isLetter(c) || c == '_') { return Kind.IDENTIFIER; }
        if (Character.isDigit(c)) { return Kind.NUMBER; }
        return OPERATORS.indexOf(c) >= 0 ? Kind.OPERATOR : null;
    }

    /** The index after the token of the given kind that starts at {@code start}. */
    private static int tokenEnd(String text, int start, Kind kind) {
        if (kind == null) { return start + 1; }
        return switch (kind) {
            case COMMENT, PREPROCESSOR -> lineEnd(text, start);
            case STRING -> text.charAt(start) == '"' ? stringEnd(text, start + 1) : quoteEnd(text, start);
            case IDENTIFIER -> wordEnd(text, start);
            case NUMBER -> numberEnd(text, start);
            default -> start + 1;
        };
    }

    private static int wordEnd(String text, int start) {
        int n = text.length();
        int i = start;
        while (i < n && (Character.isLetterOrDigit(text.charAt(i)) || text.charAt(i) == '_')) { i++; }
        return i;
    }

    private static int numberEnd(String text, int start) {
        int n = text.length();
        int i = start;
        while (i < n && (Character.isDigit(text.charAt(i)) || text.charAt(i) == '.')) { i++; }
        return i;
    }

    private static Kind wordKind(String text, int start, int end) {
        String word = text.substring(start, end).toLowerCase(Locale.ROOT);
        return KEYWORDS.contains(word) ? Kind.KEYWORD : Kind.IDENTIFIER;
    }

    private static int quoteEnd(String text, int start) {
        int close = text.indexOf('\'', start + 1);
        return close < 0 ? text.length() : close + 1;
    }

    private static int stringEnd(String text, int from) {
        int n = text.length();
        int i = from;
        while (i < n) {
            if (text.charAt(i) != '"') {
                i++;
            } else if (i + 1 < n && text.charAt(i + 1) == '"') {
                i += 2;
            } else {
                return i + 1;
            }
        }
        return n;
    }

    private static int lineEnd(String text, int from) {
        int end = text.indexOf('\n', from);
        return end < 0 ? text.length() : end;
    }
}
