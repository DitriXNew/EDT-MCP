/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.BitSet;
import java.util.function.Supplier;

/** Shared BSL literal/comment walk for block checks and conservative source normalization. */
public final class BslLiteralScanner
{
    /** State carried between physical lines. */
    static class State
    {
        boolean insideString;
        long openedAt;
    }

    /** A replayable character stream needs only two units of lookahead, even for a huge raw expansion. */
    static abstract class Cursor
    {
        static final int SUPPLIED_BIT = 1 << 16;
        private int current = -2;
        private int next;
        private long position;

        /** @return the next UTF-16 unit, ORed with SUPPLIED_BIT for incoming source, or -1 at EOF */
        protected abstract int read();

        int peek()
        {
            if (current == -2)
            {
                current = read();
                next = read();
            }
            return current < 0 ? -1 : current & 0xffff;
        }

        int peekNext()
        {
            peek();
            return next < 0 ? -1 : next & 0xffff;
        }

        boolean supplied()
        {
            peek();
            return current >= 0 && (current & SUPPLIED_BIT) != 0;
        }

        void advance()
        {
            peek();
            current = next;
            next = read();
            position++;
        }
    }

    @FunctionalInterface
    interface Visitor
    {
        void character(Cursor input, char value, boolean literal, boolean hidden);
    }

    private BslLiteralScanner()
    {
    }

    /** The EDT 2026.2 lexer WS set without the physical line separators CR and LF. */
    static boolean isHorizontalWhitespace(char value)
    {
        return value == ' ' || value == '\t' || value == '\u00a0';
    }

    /** First non-whitespace character of a physical line, shared by both syntax-check paths. */
    static String withoutIndent(String line)
    {
        int start = 0;
        while (start < line.length() && isHorizontalWhitespace(line.charAt(start)))
        {
            start++;
        }
        return line.substring(start);
    }

    static Supplier<Cursor> input(String text, BitSet supplied)
    {
        return () -> new Cursor()
        {
            private int index;

            @Override
            protected int read()
            {
                if (index == text.length())
                {
                    return -1;
                }
                int value = text.charAt(index);
                if (supplied != null && supplied.get(index))
                {
                    value |= SUPPLIED_BIT;
                }
                index++;
                return value;
            }
        };
    }

    /** The syntax check masks strings, dates and comments, preserving columns. */
    static String maskLine(String line, State state)
    {
        StringBuilder masked = new StringBuilder(line.length());
        walk(input(line, null).get(), state, false, Long.MAX_VALUE,
            (cursor, value, literal, hidden) -> masked.append(hidden ? ' ' : value));
        return masked.toString();
    }

    /** Positions in string data, including an ambiguous/unclosed literal's uncertain tail. */
    public static BitSet protectedCharacters(String text)
    {
        BitSet strings = new BitSet(text.length());
        Supplier<Cursor> input = input(text, null);
        long tail = uncertainTail(input);
        walk(input.get(), new State(), true, tail, (cursor, value, literal, hidden) ->
        {
            if (literal)
            {
                strings.set((int) cursor.position);
            }
        });
        return strings;
    }

    static long uncertainTail(Supplier<Cursor> input)
    {
        return uncertainTail(input, false);
    }

    static long uncertainTail(Supplier<Cursor> input, boolean normalize)
    {
        return walk(input.get(), new State(), true, Long.MAX_VALUE, normalize,
            (cursor, value, literal, hidden) -> { });
    }

    /**
     * One lexical walk for masking, context detection and streaming normalization. A first conservative
     * pass locates an uncertain tail; replay then preserves it without buffering it. Indentation, pipes
     * and interposed comments are outside string data. The visitor runs before the cursor advances.
     */
    static long walk(Cursor input, State state, boolean conservative, long tail, Visitor visitor)
    {
        return walk(input, state, conservative, tail, false, visitor);
    }

    /**
     * Normalization lexes the emitted tokens: a removed supplied soft hyphen can join slashes or reveal
     * a continuation pipe. Only that removal changes lexing; NBSP is already lexer whitespace and dashes
     * remain code. Report removals in raw order, retaining raw offsets for the conservative tail replay.
     */
    static long walk(Cursor input, State state, boolean conservative, long tail, boolean normalize, Visitor visitor)
    {
        boolean prefix = true;
        boolean comment = false;
        boolean date = false;
        while (input.peek() >= 0)
        {
            char value = (char) input.peek();
            if (input.position >= tail)
            {
                visitor.character(input, value, true, true);
            }
            else if (normalize && removable(input) && (prefix || !state.insideString || comment || date))
            {
                visitor.character(input, value, false, comment || date);
            }
            else if (value == '\r' || value == '\n')
            {
                visitor.character(input, value, false, false);
                prefix = true;
                comment = false;
                date = false;
            }
            else if (prefix && isHorizontalWhitespace(value))
            {
                visitor.character(input, value, false, false);
            }
            else if (normalize && value == '/' && !comment && !date && (prefix || !state.insideString))
            {
                // Consume this token before inspecting its emitted neighbour, without buffering a long run.
                visitor.character(input, value, false, false);
                input.advance();
                while (removable(input))
                {
                    visitor.character(input, (char) input.peek(), false, false);
                    input.advance();
                }
                if (input.peek() == '/')
                {
                    comment = true;
                }
                else if (prefix && state.insideString)
                {
                    return state.openedAt;
                }
                prefix = false;
                continue;
            }
            else
            {
                if (prefix && state.insideString)
                {
                    if (value == '/' && input.peekNext() == '/')
                    {
                        comment = true;
                    }
                    else if (value == '|')
                    {
                        prefix = false;
                        visitor.character(input, value, false, true);
                        input.advance();
                        continue;
                    }
                    else if (conservative)
                    {
                        return state.openedAt;
                    }
                    else
                    {
                        state.insideString = false;
                    }
                }
                prefix = false;
                if (comment)
                {
                    visitor.character(input, value, false, true);
                }
                else if (state.insideString)
                {
                    visitor.character(input, value, true, true);
                    if (value == '"' && input.peekNext() == '"')
                    {
                        input.advance();
                        visitor.character(input, '"', true, true);
                    }
                    else if (value == '"')
                    {
                        state.insideString = false;
                    }
                }
                else if (date)
                {
                    visitor.character(input, value, false, true);
                    if (value == '\'')
                    {
                        date = false;
                    }
                }
                else
                {
                    comment = value == '/' && input.peekNext() == '/';
                    date = value == '\'';
                    if (value == '"')
                    {
                        state.insideString = true;
                        state.openedAt = input.position;
                    }
                    visitor.character(input, value, state.insideString, comment || date || state.insideString);
                }
            }
            input.advance();
        }
        return conservative && state.insideString ? state.openedAt : Long.MAX_VALUE;
    }

    private static boolean removable(Cursor input)
    {
        return input.peek() == '\u00ad' && input.supplied();
    }
}
