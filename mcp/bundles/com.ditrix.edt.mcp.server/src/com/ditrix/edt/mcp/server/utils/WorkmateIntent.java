/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.io.IOException;
import java.io.StringReader;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

/** Recognizes textual tool calls and brief announcements of future action. */
final class WorkmateIntent
{
    private WorkmateIntent()
    {
    }

    /**
     * Above this length an answer is taken at face value. An announcement of intent is short by
     * nature ("I will look it up in the documentation"); a real answer that happens to contain
     * one of the markers below is not, and must never be thrown away by a continuation.
     */
    private static final int PLAN_TEXT_MAX_CHARS = 400;

    private static final Pattern CODE_FENCE = Pattern.compile(
        "(`{3,}+|~{3,}+)[^\\r\\n]*+\\R(.*)\\R[ \\t]{0,3}(?=\\1)(?:`++|~++)", Pattern.DOTALL); //$NON-NLS-1$

    enum JsonReply
    {
        NONE, ANSWER, TOOL_CALL
    }

    static JsonReply classifyJson(String text)
    {
        if (text == null)
        {
            return JsonReply.NONE;
        }
        Matcher fence = CODE_FENCE.matcher(text);
        String payload = fence.matches() ? fence.group(2).strip() : text;
        if (!payload.startsWith("{") && !payload.startsWith("[") && !payload.startsWith("\"")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            return JsonReply.NONE;
        }

        try (JsonReader reader = new JsonReader(new StringReader(payload)))
        {
            boolean hasName = false;
            boolean hasArguments = false;
            if (reader.peek() == JsonToken.BEGIN_OBJECT)
            {
                reader.beginObject();
                while (reader.hasNext())
                {
                    String key = reader.nextName();
                    JsonToken value = reader.peek();
                    hasName |= value == JsonToken.STRING && ("tool_name".equals(key) || "name".equals(key)); //$NON-NLS-1$ //$NON-NLS-2$
                    hasArguments |= ("parameters".equals(key) && value == JsonToken.BEGIN_OBJECT) //$NON-NLS-1$
                        || ("arguments".equals(key) && (value == JsonToken.BEGIN_OBJECT || value == JsonToken.STRING)); //$NON-NLS-1$
                    reader.skipValue();
                }
                reader.endObject();
            }
            else
            {
                reader.skipValue();
            }
            if (reader.peek() != JsonToken.END_DOCUMENT)
            {
                return JsonReply.NONE;
            }
            return hasName && hasArguments ? JsonReply.TOOL_CALL : JsonReply.ANSWER;
        }
        catch (IOException e)
        {
            return JsonReply.NONE;
        }
    }

    /** The Russian negation particle that turns any of the verbs below into a refusal. */
    private static final String NEGATION_PARTICLE = "\u043D\u0435"; // не

    /** Words that turn a following "not" into a correlative rather than a denial. */
    private static final String[] CORRELATIVE_AFTER_NOT = {
        "only", //$NON-NLS-1$
        "just" //$NON-NLS-1$
    };

    private static final String[] NEGATING_ADVERBS = {
        "not", //$NON-NLS-1$
        "never" //$NON-NLS-1$
    };

    /**
     * First-person announcements of intent, lowercase. A SHORT answer containing one of these is
     * Workmate saying what it is about to do — the exact shape issue #427 reported ("For a full
     * reference ... I will use the 1C documentation search"), which the platform then never
     * followed up on its own.
     *
     * <p>First person is the discipline of this list, and the reason an inclusive imperative
     * ("let us use an index") is deliberately absent: a FINISHED short recommendation opens with
     * one as readily as a plan does, and a continuation is not free - it can run Workmate's tools
     * again, and its own answer then REPLACES the one already in hand.
     */
    private static final String[] INTENT_MARKERS = {
        "\u0432\u043E\u0441\u043F\u043E\u043B\u044C\u0437\u0443\u044E\u0441\u044C", // воспользуюсь //$NON-NLS-1$
        "\u043F\u043E\u0438\u0449\u0443", // поищу //$NON-NLS-1$
        "\u043D\u0430\u0439\u0434\u0443", // найду //$NON-NLS-1$
        "\u0438\u0437\u0443\u0447\u0443", // изучу //$NON-NLS-1$
        "\u043F\u043E\u0441\u043C\u043E\u0442\u0440\u044E", // посмотрю //$NON-NLS-1$
        "\u043F\u0440\u043E\u0432\u0435\u0440\u044E", // проверю //$NON-NLS-1$
        "\u0441\u043E\u0437\u0434\u0430\u043C", // создам //$NON-NLS-1$
        "\u043D\u0430\u0447\u043D\u0443", // начну //$NON-NLS-1$
        // Analytic future, restricted to an action verb for the same reason "let me" is:
        // the bare auxiliary also opens finished statements ("I will be glad to help").
        "\u0431\u0443\u0434\u0443 \u0438\u0441\u043A\u0430\u0442\u044C", // буду искать //$NON-NLS-1$
        "\u0431\u0443\u0434\u0443 \u043F\u0440\u043E\u0432\u0435\u0440\u044F\u0442\u044C", // буду проверять //$NON-NLS-1$
        "\u0431\u0443\u0434\u0443 \u0441\u043C\u043E\u0442\u0440\u0435\u0442\u044C", // буду смотреть //$NON-NLS-1$
        "\u0431\u0443\u0434\u0443 \u0438\u0437\u0443\u0447\u0430\u0442\u044C", // буду изучать //$NON-NLS-1$
        "\u0431\u0443\u0434\u0443 \u0441\u043E\u0437\u0434\u0430\u0432\u0430\u0442\u044C", // буду создавать //$NON-NLS-1$
        "\u0431\u0443\u0434\u0443 \u0440\u0430\u0437\u0431\u0438\u0440\u0430\u0442\u044C\u0441\u044F", // буду разбираться //$NON-NLS-1$
        "i will", //$NON-NLS-1$
        "i'll", //$NON-NLS-1$
        // "let me" alone is a discourse marker ("let me clarify: ..."), so only the phrases
        // that announce an ACTION are markers of intent.
        "let me search", //$NON-NLS-1$
        "let me check", //$NON-NLS-1$
        "let me look", //$NON-NLS-1$
        "let me find", //$NON-NLS-1$
        "let me run", //$NON-NLS-1$
        // Anchored to the pronoun: bare "going to" is a preposition in ordinary prose ("the
        // value going to the register"), while "I am going to" announces work exactly as
        // "I will" does. Apostrophes are normalized before matching, so one spelling suffices.
        "i'm going to", //$NON-NLS-1$
        "i am going to" //$NON-NLS-1$
    };

    /**
     * Whether Workmate's answer is an announcement of what it is ABOUT to do rather than the
     * result, and the conversation should therefore be pushed to continue.
     *
     * <p>Two shapes, both reported by issue #427 and both produced by the platform completing its
     * ask stream after one assistant turn:
     * <ul>
     *   <li>an EMPTY answer — nothing was said at all, so there is nothing to report;</li>
     *   <li>a SHORT answer that states an intention ("For a full reference \u2026 I will use the 1C
     *       documentation search"). Length is what keeps this from eating real answers: a
     *       finished answer that happens to contain such a word is not {@value
     *       #PLAN_TEXT_MAX_CHARS} characters short.</li>
     * </ul>
     * Over-eagerness here costs one extra round-trip and nothing else — the continuation cannot
     * lose an answer, because the last NON-BLANK text is what the caller receives. Under-eagerness
     * is the bug itself.
     *
     * @param text Workmate's answer for this turn (may be {@code null})
     * @return {@code true} when the conversation should be continued
     */
    static boolean needsContinuation(String text)
    {
        String trimmed = trimToNull(text);
        if (trimmed == null)
        {
            return true;
        }
        if (trimmed.length() > PLAN_TEXT_MAX_CHARS)
        {
            return false;
        }
        // Apostrophes are normalized first: the markers are written with the ASCII one.
        String lower = normalizeApostrophes(trimmed.toLowerCase(Locale.ROOT));
        for (String marker : INTENT_MARKERS)
        {
            if (announcesAction(lower, marker))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether one of {@code words} begins at the first non-space position at or after
     * {@code from}, as a whole word.
     *
     * @param text the lowercased answer
     * @param from where to start looking
     * @param words the candidate words
     * @return {@code true} when one of them is the next word
     */
    private static boolean startsWord(String text, int from, String[] words)
    {
        int start = skipWhitespaceForward(text, from);
        for (String word : words)
        {
            int end = start + word.length();
            if (text.startsWith(word, start)
                && (end >= text.length() || !Character.isLetter(text.charAt(end))))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The first non-whitespace position at or after {@code from}.
     *
     * <p>ALL whitespace, not the space character: a model wraps its lines where it likes, and
     * "I will\nnot edit generated files" must read as the refusal it is rather than as an
     * announcement whose negation happens to sit on the next line.
     *
     * @param text the lowercased answer
     * @param from where to start
     * @return the index of the next non-whitespace character, or the text length
     */
    private static int skipWhitespaceForward(String text, int from)
    {
        int start = from;
        while (start < text.length() && Character.isWhitespace(text.charAt(start)))
        {
            start++;
        }
        return start;
    }

    /**
     * The position just past the last non-whitespace character before {@code at}.
     *
     * @param text the lowercased answer
     * @param at where to start looking back from
     * @return the index just after the preceding word, or {@code 0}
     */
    private static int skipWhitespaceBackward(String text, int at)
    {
        int end = at;
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1)))
        {
            end--;
        }
        return end;
    }

    /**
     * Replaces typographic apostrophes with the ASCII one.
     *
     * <p>Models punctuate contractions with U+2019 ("I\u2019ll"), while the markers are
     * written with the plain apostrophe. Normalizing the TEXT keeps one spelling per marker.
     *
     * @param text the lowercased answer
     * @return the same text with apostrophe variants unified
     */
    private static String normalizeApostrophes(String text)
    {
        return text.replace('\u2019', '\'').replace('\u02BC', '\'');
    }

    /**
     * Whether {@code text} contains {@code marker} as a whole word.
     *
     * <p>A plain {@code contains} with a trailing space in the marker misses every announcement
     * the model punctuates - "I will:", "I'll." or a bullet list opener - which is the very shape
     * this predicate exists to catch. Requiring a NON-LETTER (or the end of the text) after the
     * marker accepts those and still refuses a longer word that merely starts the same way.
     *
     * @param text the lowercased answer
     * @param marker the lowercased marker
     * @return {@code true} when the marker appears as a whole word
     */
    private static boolean announcesAction(String text, String marker)
    {
        int from = 0;
        while (from <= text.length() - marker.length())
        {
            int at = text.indexOf(marker, from);
            if (at < 0)
            {
                return false;
            }
            int after = at + marker.length();
            boolean wholeWord = (at == 0 || !Character.isLetter(text.charAt(at - 1)))
                && (after >= text.length() || !Character.isLetter(text.charAt(after)));
            // Negation is judged per OCCURRENCE, not per text: "I will not edit generated files;
            // I will inspect the source model" refuses one thing and announces another, and the
            // announcement is what decides whether the turn is finished.
            if (wholeWord && !isNegated(text, at, after))
            {
                return true;
            }
            from = at + 1;
        }
        return false;
    }

    /**
     * Whether the marker occurrence at {@code at} is directly negated, as in "\u043D\u0435
     * \u043F\u0440\u043E\u0432\u0435\u0440\u044E" ("I will not check").
     *
     * <p>Russian builds the negated future by putting "\u043D\u0435" in front of the very verb
     * this list matches, so without this the refusal reads as the announcement it denies.
     *
     * @param text the lowercased answer
     * @param at where the marker starts
     * @return {@code true} when a negation particle immediately precedes it
     */
    private static boolean isNegated(String text, int at, int after)
    {
        return negatedBefore(text, at) || negatedAfter(text, after);
    }

    /**
     * Russian negation: the particle sits in front of the verb this list matches
     * ("не проверю").
     *
     * @param text the lowercased answer
     * @param at where the marker starts
     * @return {@code true} when the particle immediately precedes it
     */
    private static boolean negatedBefore(String text, int at)
    {
        int end = skipWhitespaceBackward(text, at);
        return end >= NEGATION_PARTICLE.length()
            && text.startsWith(NEGATION_PARTICLE, end - NEGATION_PARTICLE.length())
            && (end == NEGATION_PARTICLE.length()
                || !Character.isLetter(text.charAt(end - NEGATION_PARTICLE.length() - 1)));
    }

    /**
     * English negation: the adverb follows the auxiliary ("I will NOT edit", "I'll NEVER touch").
     *
     * @param text the lowercased answer
     * @param after the index just past the marker
     * @return {@code true} when a negating adverb follows it
     */
    private static boolean negatedAfter(String text, int after)
    {
        int start = skipWhitespaceForward(text, after);
        for (String adverb : NEGATING_ADVERBS)
        {
            int end = start + adverb.length();
            if (text.startsWith(adverb, start)
                && (end >= text.length() || !Character.isLetter(text.charAt(end))))
            {
                // "I will NOT ONLY inspect the module, I will also fix it" denies nothing - the
                // correlative intensifies the announcement that follows it.
                return !startsWord(text, end, CORRELATIVE_AFTER_NOT);
            }
        }
        return false;
    }

    /** {@code null} for a {@code null}/blank string, the trimmed value otherwise. */
    private static String trimToNull(String value)
    {
        if (value == null)
        {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
