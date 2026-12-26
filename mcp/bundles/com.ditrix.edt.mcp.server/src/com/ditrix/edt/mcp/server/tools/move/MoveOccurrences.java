/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.move;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;

import com._1c.g5.v8.dt.bsl.model.BslPackage;
import com._1c.g5.v8.dt.bsl.model.FeatureAccess;
import com._1c.g5.v8.dt.bsl.model.StaticFeatureAccess;
import com.ditrix.edt.mcp.server.tools.move.MoveCalls.Edit;
import com.ditrix.edt.mcp.server.tools.move.MoveCalls.Note;
import com.ditrix.edt.mcp.server.tools.move.MoveCalls.Result;
import com.ditrix.edt.mcp.server.utils.BslDeclarationShape;
import com.ditrix.edt.mcp.server.utils.BslLiteralScanner;
import com.ditrix.edt.mcp.server.utils.BslModuleText.OffsetText;
import com.ditrix.edt.mcp.server.utils.BslSourceLocations;

/** Locations belong to one verified saved snapshot. No source lines or literal contents enter diagnostics. */
final class MoveOccurrences
{
    private final List<Edit> edits = new ArrayList<>();
    private final List<Note> notes = new ArrayList<>();
    private final OffsetText source;
    private boolean complete = true;

    MoveOccurrences(OffsetText source)
    {
        this.source = source;
    }

    void note(int line, String method, String reason, boolean blocking)
    {
        if (!overflow())
        {
            notes.add(new Note(line, method, reason, blocking));
        }
    }

    boolean overflow()
    {
        return edits.size() + notes.size() > MovePlan.MAX_ROWS;
    }

    void gap(int line, String method, String reason)
    {
        note(line, method, reason, true);
        complete = false;
    }

    Result result()
    {
        if (overflow())
        {
            return new Result(List.of(), List.of(new Note(0, "", //$NON-NLS-1$
                "Too many occurrences in one module. Preview fewer methods at a time.", true)), false); //$NON-NLS-1$
        }
        edits.sort(Comparator.comparingInt(Edit::offset));
        notes.sort(Comparator.comparingInt(Note::line));
        return new Result(List.copyOf(edits), List.copyOf(notes), complete);
    }

    /**
     * Change the receiver token or insert a qualifier. Never replace the intervening dot, whitespace
     * or comments. The display pair describes the call without repeating arguments or hidden text.
     */
    void qualify(FeatureAccess method, StaticFeatureAccess receiver, String newName, boolean mandatory)
    {
        FeatureAccess token = receiver == null ? method : receiver;
        List<INode> nodes = NodeModelUtils.findNodesForFeature(token, BslPackage.Literals.FEATURE_ACCESS__NAME);
        INode name = nodes.size() == 1 ? nodes.get(0) : null;
        int offset = name == null ? -1 : source.at(name.getOffset());
        if (offset < 0 || name.getLength() != token.getName().length()
            || !source.text().regionMatches(true, offset, token.getName(), 0, name.getLength()))
        {
            gap(BslSourceLocations.getStartLine(method), method.getName(),
                "Cannot verify the call token against saved text. Refresh the module and preview again."); //$NON-NLS-1$
            return;
        }
        String called = method.getName();
        int end = receiver == null ? offset : offset + name.getLength();
        String replacement = receiver == null ? newName + '.' : newName;
        String oldText = receiver == null ? called : receiver.getName() + '.' + called;
        edits.add(new Edit(offset, end, replacement, called, name.getStartLine(), oldText,
            newName + '.' + called, mandatory));
    }

    /** Report each whole method identifier in a string or comment once, even on a line with a real call. */
    void textOnly(Set<String> names, BooleanSupplier expired)
    {
        String text = source.text();
        var regions = BslLiteralScanner.regions(text);
        int line = 1;
        int i = 0;
        while (i < text.length() && !overflow())
        {
            if ((i & 4095) == 0 && expired.getAsBoolean())
            {
                return;
            }
            int cp = text.codePointAt(i);
            if (cp == '\n' || (cp == '\r' && (i + 1 == text.length() || text.charAt(i + 1) != '\n')))
            {
                line++;
            }
            if (!BslDeclarationShape.isIdentifierCharacter(cp))
            {
                i += Character.charCount(cp);
                continue;
            }
            int start = i;
            do
            {
                i += Character.charCount(text.codePointAt(i));
            }
            while (i < text.length() && BslDeclarationShape.isIdentifierCharacter(text.codePointAt(i)));
            boolean comment = regions.inComment(start);
            if (comment || regions.literalStart(start) >= 0)
            {
                String token = text.substring(start, i);
                if (names.contains(token))
                {
                    note(line, token, comment ? "Comment" : "String literal", false); //$NON-NLS-1$ //$NON-NLS-2$
                }
            }
        }
    }
}
