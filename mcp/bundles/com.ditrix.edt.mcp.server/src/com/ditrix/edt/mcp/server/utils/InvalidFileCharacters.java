/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Replaces the characters the 1C standard forbids in a source file with their plain-ASCII
 * equivalents.
 * <p>
 * This is the {@code InvalidCharacterInFile} rule (bsl-language-server): six typographic
 * look-alikes plus one invisible character that a text editor, a word processor or a language
 * model happily produces and that then sit in a {@code .bsl} file as a diagnostic nobody can see
 * - an em dash reads exactly like a minus, and a no-break space exactly like a space. Normalizing
 * them where the text ENTERS the module is the same treatment {@link MdNameNormalizer} gives the
 * letter "yo" in a metadata name, and for the same reason: the file is stored compliant instead
 * of the caller being handed a marker to clean up afterwards.
 * </p>
 * <p>
 * Every code point is written as a Unicode escape, never as a literal: the whole point here is
 * characters that are visually indistinguishable from ASCII, so a literal would be unreviewable
 * in a diff and could not survive a non-UTF-8 build byte-identically.
 * </p>
 */
public final class InvalidFileCharacters
{
    /** EN DASH (U+2013) - the "middle" dash. */
    private static final char EN_DASH = '\u2013';

    /** FIGURE DASH (U+2012) - the "digit" dash. */
    private static final char FIGURE_DASH = '\u2012';

    /** EM DASH (U+2014) - the "long" dash. */
    private static final char EM_DASH = '\u2014';

    /** HORIZONTAL BAR (U+2015) - the "horizontal line". */
    private static final char HORIZONTAL_BAR = '\u2015';

    /** MINUS SIGN (U+2212) - the typographic minus, not the ASCII one. */
    private static final char MINUS_SIGN = '\u2212';

    /** SOFT HYPHEN (U+00AD) - an invisible line-break hint. */
    private static final char SOFT_HYPHEN = '\u00AD';

    /** NO-BREAK SPACE (U+00A0) - looks exactly like a space, is not one. */
    private static final char NO_BREAK_SPACE = '\u00A0';

    /** ASCII HYPHEN-MINUS (U+002D), what every dash-shaped character above becomes. */
    private static final char HYPHEN_MINUS = '\u002D';

    /** ASCII SPACE (U+0020). */
    private static final char SPACE = '\u0020';

    /**
     * Removal marker. A soft hyphen carries no width and no meaning in code, so replacing it with
     * anything printable would ALTER the text; it is dropped instead.
     */
    private static final char REMOVE = '\0';

    /** Each forbidden character mapped to its replacement, or {@link #REMOVE} to drop it. */
    private static final Map<Character, Character> REPLACEMENTS;

    /** Each forbidden character mapped to the name a report shows for it. */
    private static final Map<Character, String> NAMES;

    static
    {
        Map<Character, Character> replacements = new LinkedHashMap<>();
        replacements.put(EN_DASH, HYPHEN_MINUS);
        replacements.put(FIGURE_DASH, HYPHEN_MINUS);
        replacements.put(EM_DASH, HYPHEN_MINUS);
        replacements.put(HORIZONTAL_BAR, HYPHEN_MINUS);
        replacements.put(MINUS_SIGN, HYPHEN_MINUS);
        replacements.put(SOFT_HYPHEN, REMOVE);
        replacements.put(NO_BREAK_SPACE, SPACE);
        REPLACEMENTS = Collections.unmodifiableMap(replacements);

        Map<Character, String> names = new LinkedHashMap<>();
        names.put(EN_DASH, "EN DASH (U+2013)"); //$NON-NLS-1$
        names.put(FIGURE_DASH, "FIGURE DASH (U+2012)"); //$NON-NLS-1$
        names.put(EM_DASH, "EM DASH (U+2014)"); //$NON-NLS-1$
        names.put(HORIZONTAL_BAR, "HORIZONTAL BAR (U+2015)"); //$NON-NLS-1$
        names.put(MINUS_SIGN, "MINUS SIGN (U+2212)"); //$NON-NLS-1$
        names.put(SOFT_HYPHEN, "SOFT HYPHEN (U+00AD)"); //$NON-NLS-1$
        names.put(NO_BREAK_SPACE, "NO-BREAK SPACE (U+00A0)"); //$NON-NLS-1$
        NAMES = Collections.unmodifiableMap(names);
    }

    private InvalidFileCharacters()
    {
        // Utility class
    }

    /**
     * Moves characters normalization removes from between a CR and an LF to before the CR, so the source splits
     * into the lines it has once they are gone; they are still normalized and counted where they land.
     *
     * @param source the text as sent; {@code null} stays {@code null}
     * @return the text with every such line break whole
     */
    public static String keepLineBreaksWhole(String source)
    {
        if (source == null || source.indexOf('\r') < 0)
        {
            return source;
        }
        StringBuilder out = new StringBuilder(source.length());
        int i = 0;
        while (i < source.length())
        {
            char c = source.charAt(i);
            int j = i + 1;
            while (c == '\r' && j < source.length() && REPLACEMENTS.get(source.charAt(j)) != null
                && REPLACEMENTS.get(source.charAt(j)).charValue() == REMOVE)
            {
                j++;
            }
            if (c == '\r' && j > i + 1 && j < source.length() && source.charAt(j) == '\n')
            {
                out.append(source, i + 1, j).append('\r');
                i = j;
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    /**
     * Whether the text carries any character the rule forbids.
     *
     * @param text the text to inspect (may be {@code null})
     * @return {@code true} when at least one forbidden character is present
     */
    public static boolean contains(String text)
    {
        if (text == null)
        {
            return false;
        }
        for (int i = 0; i < text.length(); i++)
        {
            if (REPLACEMENTS.containsKey(text.charAt(i)))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Replaces every forbidden character with its ASCII equivalent (dropping the soft hyphen).
     * <p>
     * When there is nothing to replace the result carries the input instance unchanged and
     * reports {@link Result#changed()} as {@code false}, so a caller pays nothing on the common
     * path and reports nothing. A {@code null} input yields a {@code null} {@link Result#text()}.
     * </p>
     *
     * @param text the text to normalize (may be {@code null})
     * @return what was replaced and the text after replacement, never {@code null}
     */
    public static Result normalize(String text)
    {
        if (!contains(text))
        {
            return new Result(text, Collections.emptyMap());
        }
        StringBuilder out = new StringBuilder(text.length());
        Map<Character, Long> counts = new LinkedHashMap<>();
        for (int i = 0; i < text.length(); i++)
        {
            char c = text.charAt(i);
            Character replacement = REPLACEMENTS.get(c);
            if (replacement == null)
            {
                out.append(c);
                continue;
            }
            counts.merge(c, 1L, Long::sum);
            if (replacement.charValue() != REMOVE)
            {
                out.append(replacement.charValue());
            }
        }
        return new Result(out.toString(), counts);
    }

    /**
     * The result of NOT normalizing: the text as supplied, reported as unchanged. Lets a caller
     * with an opt-out flag keep one result type over both branches instead of a nullable one.
     *
     * @param text the text left untouched (may be {@code null})
     * @return a result carrying {@code text} and no replacements
     */
    public static Result unchanged(String text)
    {
        return new Result(text, Collections.emptyMap());
    }

    /** Normalize a complete supplied syntax unit, starting outside a literal. */
    public static Result normalizeSource(String source, boolean enabled)
    {
        BitSet supplied = new BitSet();
        supplied.set(0, source.length());
        return normalizeSupplied(source, supplied, enabled);
    }

    /**
     * Normalizes only supplied positions in a candidate module, preserving double-quoted string data.
     * The shared scanner protects an ambiguous/unclosed literal's tail. Counts include every supplied
     * occurrence; retained line numbers refer to the resulting module and are capped at twenty.
     *
     * @param text complete candidate module, with the original replacement text inserted
     * @param supplied UTF-16 positions originating in source, never old or copied text
     * @param enabled false keeps every supplied character and reports it
     * @return module text and the normalization/retention report
     */
    public static Result normalizeSupplied(String text, BitSet supplied, boolean enabled)
    {
        boolean hasForbidden = false;
        for (int i = supplied.nextSetBit(0); i >= 0 && i < text.length(); i = supplied.nextSetBit(i + 1))
        {
            if (REPLACEMENTS.containsKey(text.charAt(i)))
            {
                hasForbidden = true;
                break;
            }
        }
        if (!hasForbidden)
        {
            return unchanged(text);
        }
        return normalize(BslLiteralScanner.input(text, supplied), enabled, Integer.MAX_VALUE);
    }

    /** Two passes lex emitted tokens, with allocation bounded by the emitted result limit. */
    static Result normalize(Supplier<BslLiteralScanner.Cursor> input, boolean enabled, int limit)
    {
        long tail = enabled ? BslLiteralScanner.uncertainTail(input, true) : Long.MAX_VALUE;
        Emitted emitted = new Emitted(enabled, limit);
        BslLiteralScanner.walk(input.get(), new BslLiteralScanner.State(), enabled, tail, enabled, emitted);
        return new Result(emitted.length <= limit ? emitted.out.toString() : null, emitted.changed,
            emitted.kept, emitted.lines, enabled, emitted.length);
    }

    private static final class Emitted implements BslLiteralScanner.Visitor
    {
        private final boolean enabled;
        private final int limit;
        private final StringBuilder out = new StringBuilder();
        private final Map<Character, Long> changed = new LinkedHashMap<>();
        private final Map<Character, Long> kept = new LinkedHashMap<>();
        private final List<Integer> lines = new ArrayList<>();
        private long length;
        private int line = 1;
        private char previous;

        Emitted(boolean enabled, int limit)
        {
            this.enabled = enabled;
            this.limit = limit;
        }

        @Override
        public void character(BslLiteralScanner.Cursor input, char value, boolean literal, boolean hidden)
        {
            Character replacement = input.supplied() ? REPLACEMENTS.get(value) : null;
            if (replacement != null && enabled && !literal)
            {
                changed.merge(value, 1L, Long::sum);
                if (replacement.charValue() == REMOVE)
                {
                    return;
                }
                value = replacement.charValue();
            }
            else if (replacement != null)
            {
                kept.merge(value, 1L, Long::sum);
                if (lines.size() < 20 && (lines.isEmpty() || lines.get(lines.size() - 1) != line))
                {
                    lines.add(line);
                }
            }
            // Count only emitted separators: a removed character can join CR and LF across any splice.
            if (value == '\r' || value == '\n' && previous != '\r')
            {
                line++;
            }
            previous = value;
            length++;
            if (length <= limit)
            {
                out.append(value);
            }
        }
    }

    /**
     * What {@link #normalize(String)} did: the resulting text plus, per character, how many
     * occurrences were replaced.
     */
    public static final class Result
    {
        private final String text;
        private final Map<Character, Long> counts;
        private final Map<Character, Long> kept;
        private final List<Integer> keptLines;
        private final boolean enabled;
        private final long length;

        Result(String text, Map<Character, Long> counts)
        {
            this(text, counts, Collections.emptyMap(), Collections.emptyList(), true);
        }

        private Result(String text, Map<Character, Long> counts, Map<Character, Long> kept,
            List<Integer> keptLines, boolean enabled)
        {
            this(text, counts, kept, keptLines, enabled, text == null ? 0 : text.length());
        }

        private Result(String text, Map<Character, Long> counts, Map<Character, Long> kept,
            List<Integer> keptLines, boolean enabled, long length)
        {
            this.text = text;
            this.length = length;
            this.counts = counts;
            this.kept = kept;
            this.keptLines = List.copyOf(keptLines);
            this.enabled = enabled;
        }

        /**
         * @return the normalized text (the original instance when nothing changed)
         */
        public String text()
        {
            return text;
        }

        /** Emitted character count, even when the bounded result is too large to retain. */
        long length()
        {
            return length;
        }

        /**
         * @return {@code true} when at least one character was replaced
         */
        public boolean changed()
        {
            return !counts.isEmpty();
        }

        /**
         * A human-readable summary of what was replaced, e.g.
         * {@code "EM DASH (U+2014) x2, NO-BREAK SPACE (U+00A0) x1"}, or {@code null} when nothing
         * was. Ordered by declaration, not by where the characters happened to occur, so the same
         * multiset of characters always reports the same string.
         *
         * @return the summary, or {@code null} when nothing changed
         */
        public String summary()
        {
            return summary(counts);
        }

        /** @return full counts of supplied forbidden characters left as data, or null */
        public String keptSummary()
        {
            return summary(kept);
        }

        /** @return at most twenty distinct resulting-module line numbers, in ascending order */
        public List<Integer> keptLines()
        {
            return keptLines;
        }

        /** Translate source-relative retained lines after a whole-unit splice into a module. */
        public Result shiftLines(int shift)
        {
            List<Integer> shifted = new ArrayList<>(keptLines.size());
            for (int line : keptLines)
            {
                shifted.add(line + shift);
            }
            return new Result(text, counts, kept, shifted, enabled);
        }

        /** @return one warning about retained data, or null when every forbidden character was replaced */
        public String warning()
        {
            if (kept.isEmpty())
            {
                return null;
            }
            String lines = keptLines.toString();
            return enabled
                ? "Forbidden characters were left in string literals as sent (lines " + lines //$NON-NLS-1$
                    + "): they are data. Replace them yourself if they are not intended " //$NON-NLS-1$
                    + "(Символы.НПП / Chars.NBSp for a no-break space)." //$NON-NLS-1$
                : "Forbidden characters were written as sent (lines " + lines //$NON-NLS-1$
                    + "): normalizeInvalidCharacters=false."; //$NON-NLS-1$
        }

        private static String summary(Map<Character, Long> counts)
        {
            if (counts.isEmpty())
            {
                return null;
            }
            List<String> parts = new ArrayList<>();
            // Iterating the DECLARATION order (not the encounter order) keeps the summary stable
            // for a given multiset of characters, whatever order they appear in the text.
            for (Map.Entry<Character, String> entry : NAMES.entrySet())
            {
                Long n = counts.get(entry.getKey());
                if (n != null)
                {
                    parts.add(entry.getValue() + " x" + n); //$NON-NLS-1$
                }
            }
            return String.join(", ", parts); //$NON-NLS-1$
        }
    }
}
