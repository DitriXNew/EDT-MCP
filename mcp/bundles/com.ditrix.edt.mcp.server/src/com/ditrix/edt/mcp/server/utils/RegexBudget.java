/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * A cooperative matching budget, including all matcher subsequences: one per redaction pass, or one per
 * input ({@link #perInput()}) for a file scan, where reading the files must not count as matching.
 */
public final class RegexBudget
{
    public static final int MAX_PATTERN_LENGTH = 2_000;
    private static final long MATCH_MS = 5_000L;
    /** Restarts the deadline for every input; {@code null} keeps one deadline for the whole pass. */
    private final LongSupplier perInputClock;
    private BoundedJob.Deadline deadline;
    private int reads;

    public RegexBudget()
    {
        this(new BoundedJob.Deadline(MATCH_MS));
    }

    RegexBudget(BoundedJob.Deadline deadline)
    {
        this.deadline = deadline;
        this.perInputClock = null;
    }

    private RegexBudget(LongSupplier perInputClock)
    {
        this.perInputClock = perInputClock;
    }

    /** @return a budget that gives each {@link #matcher} input its own five seconds */
    public static RegexBudget perInput()
    {
        return perInput(System::nanoTime);
    }

    static RegexBudget perInput(LongSupplier nanoTime)
    {
        return new RegexBudget(nanoTime);
    }

    /** Literal scans never interpret caller text as regular expressions. */
    public static Pattern searchPattern(String query, boolean regex, boolean caseSensitive)
    {
        int flags = Pattern.UNICODE_CHARACTER_CLASS;
        if (!caseSensitive)
        {
            flags |= Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
        }
        if (regex && query.length() > MAX_PATTERN_LENGTH)
        {
            throw new PatternSyntaxException("Maximum regex length is " + MAX_PATTERN_LENGTH //$NON-NLS-1$
                + ". Simplify the pattern or use isRegex=false", "", -1); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return Pattern.compile(query, regex ? flags : flags | Pattern.LITERAL);
    }

    /** The editor, downloaded defaults and runtime redaction accept exactly the same regex language. */
    public static Pattern piiPattern(String regex)
    {
        if (regex.length() > MAX_PATTERN_LENGTH)
        {
            throw new PatternSyntaxException("Maximum regex length is " + MAX_PATTERN_LENGTH, "", -1);
        }
        return Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    public Matcher matcher(Pattern pattern, String input)
    {
        if (perInputClock != null)
        {
            deadline = new BoundedJob.Deadline(MATCH_MS, perInputClock);
        }
        check();
        return pattern.matcher(new CheckedText(input, 0, input.length()));
    }

    private void check()
    {
        if (Thread.currentThread().isInterrupted() || deadline.remainingMs() == 0L)
        {
            throw new Stopped();
        }
    }

    /** Prevent a timeout from being mistaken for a skipped file or a non-matching PII rule. */
    public static final class Stopped extends RuntimeException implements Refusals.Marker
    {
        private static final long serialVersionUID = 1L;

        public Stopped()
        {
            super("Regex matching cancelled or budget exceeded. Simplify the pattern."); //$NON-NLS-1$
        }
    }

    private final class CheckedText implements CharSequence
    {
        private final String text;
        private final int start;
        private final int end;

        CheckedText(String text, int start, int end)
        {
            this.text = text;
            this.start = start;
            this.end = end;
        }

        @Override public int length() { return end - start; }

        @Override
        public char charAt(int index)
        {
            java.util.Objects.checkIndex(index, length());
            // Amortize the monotonic clock and monitor over backtracking steps.
            if ((++reads & 1023) == 0)
            {
                check();
            }
            return text.charAt(start + index);
        }

        @Override
        public CharSequence subSequence(int from, int to)
        {
            java.util.Objects.checkFromToIndex(from, to, length());
            check();
            return new CheckedText(text, start + from, start + to);
        }

        @Override public String toString() { return text.substring(start, end); }
    }
}
