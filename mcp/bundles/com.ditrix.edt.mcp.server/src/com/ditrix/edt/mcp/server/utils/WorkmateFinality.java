/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Locale;

/** Recognizes and strips explicit final-answer markers. */
final class WorkmateFinality
{
    private WorkmateFinality()
    {
    }

    /**
     * The sentinel Workmate is asked to put at the end of a FINAL answer.
     *
     * <p>This is the signal the platform does not give us: {@code SendMessageResult} carries text,
     * a session and counters, nothing that says "I am done". Asking for an explicit marker turns
     * the question from guessing at phrasing - which is language- and idiom-bound, and never
     * complete - into reading a declaration. The phrase list below stays as the fallback for a
     * turn that did not declare anything.
     */
    static final String FINAL_MARKER = "<!end>"; //$NON-NLS-1$

    /**
     * Appended by THIS adapter to every request, so the caller's question stays their own and the
     * protocol travels with the conversation rather than with the question.
     */
    static final String FINALITY_INSTRUCTION =
        "\n\n\u041A\u043E\u0433\u0434\u0430 \u043E\u0442\u0432\u0435\u0442 \u043E\u043A\u043E\u043D\u0447\u0430\u0442\u0435\u043B\u044C\u043D\u044B\u0439 \u0438 \u0440\u0430\u0431\u043E\u0442\u0430 " //$NON-NLS-1$
        + "\u0437\u0430\u0432\u0435\u0440\u0448\u0435\u043D\u0430, \u0437\u0430\u0432\u0435\u0440\u0448\u0438 \u0435\u0433\u043E \u043E\u0442\u0434\u0435\u043B\u044C\u043D\u043E\u0439 \u043F\u043E\u0441\u043B\u0435\u0434\u043D\u0435\u0439 " //$NON-NLS-1$
        + "\u0441\u0442\u0440\u043E\u043A\u043E\u0439 <!end>. \u041F\u043E\u043A\u0430 \u0440\u0430\u0431\u043E\u0442\u0430 \u043D\u0435 \u0437\u0430\u043A\u043E\u043D\u0447\u0435\u043D\u0430, " //$NON-NLS-1$
        + "\u044D\u0442\u043E\u0442 \u043C\u0430\u0440\u043A\u0435\u0440 \u043D\u0435 \u043F\u0438\u0448\u0438."; //$NON-NLS-1$

    /**
     * Whether {@link #FINAL_MARKER} sits at {@code at}, compared case-insensitively and without
     * copying or re-casing the text.
     *
     * @param text the text being cleaned
     * @param at the candidate offset
     * @return {@code true} when the marker starts there
     */
    private static boolean regionMatchesIgnoreCase(CharSequence text, int at)
    {
        for (int i = 0; i < FINAL_MARKER.length(); i++)
        {
            if (Character.toLowerCase(text.charAt(at + i)) != FINAL_MARKER.charAt(i))
            {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether the turn declared itself final by carrying {@link #FINAL_MARKER}.
     *
     * @param text the turn's text (may be {@code null})
     * @return {@code true} when the marker is present
     */
    static boolean declaresFinal(String text)
    {
        // ENDS with, not contains: the instruction asks for the marker as the last line, and a
        // turn that merely mentions it - explaining the protocol, quoting an earlier answer -
        // has not declared anything.
        return text != null && text.trim().toLowerCase(Locale.ROOT).endsWith(FINAL_MARKER);
    }

    /**
     * The answer without the protocol marker: it is this adapter's bookkeeping, not something the
     * caller asked for.
     *
     * @param text the turn's text (may be {@code null})
     * @return the text with every occurrence of the marker removed and trimmed
     */
    static String stripFinalMarker(String text)
    {
        if (text == null)
        {
            return null;
        }
        // Only the TRAILING marker is protocol. One written inside the text is the model's own
        // words - explaining the protocol, quoting an earlier answer - and cutting it would edit
        // the answer this adapter is supposed to pass through.
        //
        // Case-insensitive matching WITHOUT lowercasing the text: a character whose lowercase
        // mapping is longer (U+0130, say) shifts every later index, and deleting by an index taken
        // from the lowercased copy would then cut the answer instead of the marker.
        StringBuilder cleaned = new StringBuilder(text);
        trimEnd(cleaned);
        while (cleaned.length() >= FINAL_MARKER.length()
            && regionMatchesIgnoreCase(cleaned, cleaned.length() - FINAL_MARKER.length()))
        {
            cleaned.setLength(cleaned.length() - FINAL_MARKER.length());
            trimEnd(cleaned);
        }
        String result = cleaned.toString().trim();
        return result.isEmpty() ? null : result;
    }

    /**
     * Drops trailing whitespace from {@code text} in place.
     *
     * @param text the buffer being cleaned
     */
    private static void trimEnd(StringBuilder text)
    {
        int end = text.length();
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1)))
        {
            end--;
        }
        text.setLength(end);
    }
}
