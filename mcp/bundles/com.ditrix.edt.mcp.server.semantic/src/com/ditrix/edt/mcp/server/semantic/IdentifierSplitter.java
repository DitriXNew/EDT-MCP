// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.ArrayList;
import java.util.List;
import java.io.IOException;
import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;

final class IdentifierSplitter extends TokenFilter
{
    record Part(String text, int start, int end) { }

    static List<Part> split(String text)
    {
        var parts = new ArrayList<Part>();
        int start = -1;
        int previous = -1;
        for (int i = 0; i < text.length();)
        {
            int current = text.codePointAt(i);
            int nextIndex = i + Character.charCount(current);
            int next = nextIndex < text.length() ? text.codePointAt(nextIndex) : -1;
            if (!Character.isLetterOrDigit(current))
            {
                if (start >= 0) { parts.add(new Part(text.substring(start, i), start, i)); }
                start = -1;
            }
            else if (start < 0) { start = i; }
            else if (boundary(previous, current, next))
            {
                parts.add(new Part(text.substring(start, i), start, i));
                start = i;
            }
            previous = current;
            i = nextIndex;
        }
        if (start >= 0) { parts.add(new Part(text.substring(start), start, text.length())); }
        return parts;
    }

    private static boolean boundary(int a, int b, int next)
    {
        if (Character.isDigit(a) != Character.isDigit(b)) { return true; }
        if (!Character.isDigit(a) && script(a) != script(b)) { return true; }
        // A script change ends the whole acronym, not just its last capital.
        return Character.isLowerCase(a) && Character.isUpperCase(b)
            || Character.isUpperCase(a) && Character.isUpperCase(b)
                && Character.isLowerCase(next) && script(b) == script(next);
    }

    private static int script(int codePoint)
    {
        return switch (Character.UnicodeScript.of(codePoint)) {
            case LATIN -> 1;
            case CYRILLIC -> 2;
            default -> 0;
        };
    }

    static String words(String text)
    {
        return String.join(" ", split(text).stream().map(Part::text).toList());
    }

    private final CharTermAttribute term = addAttribute(CharTermAttribute.class);
    private final OffsetAttribute offsets = addAttribute(OffsetAttribute.class);
    private final PositionIncrementAttribute position = addAttribute(PositionIncrementAttribute.class);
    private List<Part> pending = List.of();
    private int cursor;
    private int startOffset;
    private int skippedPositions;
    private State saved;
    private boolean precise;

    IdentifierSplitter(TokenStream input) { super(input); }

    @Override public boolean incrementToken() throws IOException
    {
        while (cursor >= pending.size())
        {
            if (!input.incrementToken()) { return false; }
            pending = split(term.toString());
            cursor = 0;
            if (pending.isEmpty()) { skippedPositions += position.getPositionIncrement(); continue; }
            startOffset = offsets.startOffset();
            precise = offsets.endOffset() - startOffset == term.length();
            position.setPositionIncrement(position.getPositionIncrement() + skippedPositions);
            skippedPositions = 0;
            saved = captureState();
        }
        restoreState(saved);
        Part part = pending.get(cursor);
        term.setEmpty().append(part.text());
        if (precise) { offsets.setOffset(startOffset + part.start(), startOffset + part.end()); }
        if (cursor++ > 0) { position.setPositionIncrement(1); }
        return true;
    }

    @Override public void reset() throws IOException
    {
        super.reset();
        pending = List.of();
        cursor = skippedPositions = 0;
        saved = null;
    }

    @Override public void end() throws IOException
    {
        super.end();
        position.setPositionIncrement(position.getPositionIncrement() + skippedPositions);
    }
}

