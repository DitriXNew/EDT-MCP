/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.BitSet;
import java.util.TreeSet;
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

    /** {@link String#trim()} that takes a no-break space for whitespace too, as BSL does. */
    static String trim(String line)
    {
        int start = 0;
        int end = line.length();
        while (start < end && isTrimmed(line.charAt(start)))
        {
            start++;
        }
        while (end > start && isTrimmed(line.charAt(end - 1)))
        {
            end--;
        }
        return line.substring(start, end);
    }

    private static boolean isTrimmed(char value)
    {
        return value <= ' ' || isHorizontalWhitespace(value);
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
        return regions(text).literals;
    }

    /** Where a text holds string data and comments; an unclosed literal's uncertain tail is string data. */
    public static final class TextRegions
    {
        private final BitSet literals;
        private final BitSet comments;
        /** The opening quote of every literal. */
        private final TreeSet<Integer> quotes = new TreeSet<>();

        private TextRegions(int length)
        {
            literals = new BitSet(length);
            comments = new BitSet(length);
        }

        public boolean inComment(int offset)
        {
            return comments.get(offset);
        }

        /** The offset of the opening quote of the literal that holds {@code offset}, or -1 outside literals. */
        public int literalStart(int offset)
        {
            Integer quote = literals.get(offset) ? quotes.floor(offset) : null;
            return quote == null ? -1 : quote;
        }
    }

    /** Finds the string data and the comments of a module's text. */
    public static TextRegions regions(String text)
    {
        TextRegions regions = new TextRegions(text.length());
        Supplier<Cursor> input = input(text, null);
        long tail = uncertainTail(input);
        State state = new State();
        walk(input.get(), state, true, tail, (cursor, value, literal, hidden) ->
        {
            int position = (int) cursor.position;
            if (literal)
            {
                regions.literals.set(position);
                regions.quotes.add(position >= tail ? (int) tail : (int) state.openedAt);
            }
            // Hidden outside a literal: a comment, a date or a continuation pipe. The first character tells.
            else if (hidden && (value == '/' || position > 0 && regions.comments.get(position - 1)))
            {
                regions.comments.set(position);
            }
        });
        return regions;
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
        LiteralWalk walk = new LiteralWalk(input, state, conservative, tail, normalize, visitor);
        while (input.peek() >= 0)
        {
            if (!walk.step())
            {
                return state.openedAt;
            }
        }
        return conservative && state.insideString ? state.openedAt : Long.MAX_VALUE;
    }

    /** The per-line lexical state of one {@link #walk}; each step consumes at least one character. */
    private static final class LiteralWalk
    {
        private final Cursor input;
        private final State state;
        private final boolean conservative;
        private final long tail;
        private final boolean normalize;
        private final Visitor visitor;
        private boolean prefix = true;
        private boolean comment;
        private boolean date;

        LiteralWalk(Cursor input, State state, boolean conservative, long tail, boolean normalize, Visitor visitor)
        {
            this.input = input;
            this.state = state;
            this.conservative = conservative;
            this.tail = tail;
            this.normalize = normalize;
            this.visitor = visitor;
        }

        /** Visits the next character; {@code false} when the walk ends at the open literal. */
        boolean step()
        {
            char value = (char) input.peek();
            if (input.position >= tail)
            {
                visitor.character(input, value, true, true);
            }
            else if (skipsRemovable())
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
            else if (startsSlashRun(value))
            {
                return slashRun(value);
            }
            else if (prefix && state.insideString && value == '|')
            {
                prefix = false;
                visitor.character(input, value, false, true);
            }
            else if (!token(value))
            {
                return false;
            }
            input.advance();
            return true;
        }

        private boolean skipsRemovable()
        {
            return normalize && removable(input) && (prefix || !state.insideString || comment || date);
        }

        private boolean startsSlashRun(char value)
        {
            return normalize && value == '/' && !comment && !date && (prefix || !state.insideString);
        }

        /** Consumes this token before inspecting its emitted neighbour, without buffering a long run. */
        private boolean slashRun(char value)
        {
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
                return false;
            }
            prefix = false;
            return true;
        }

        /** A character of code, a comment, a string or a date; {@code false} when the walk ends. */
        private boolean token(char value)
        {
            if (prefix && state.insideString && !leaveStringLine(value))
            {
                return false;
            }
            prefix = false;
            if (comment)
            {
                visitor.character(input, value, false, true);
            }
            else if (state.insideString)
            {
                stringCharacter(value);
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
                codeCharacter(value);
            }
            return true;
        }

        /** A line inside a string that does not continue it with a pipe; {@code false} when the walk ends. */
        private boolean leaveStringLine(char value)
        {
            if (value == '/' && input.peekNext() == '/')
            {
                comment = true;
            }
            else if (conservative)
            {
                return false;
            }
            else
            {
                state.insideString = false;
            }
            return true;
        }

        private void stringCharacter(char value)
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

        private void codeCharacter(char value)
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

        private static boolean removable(Cursor input)
        {
            return input.peek() == '\u00ad' && input.supplied();
        }
    }
}
