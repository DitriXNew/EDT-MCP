/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.details;

import java.util.ArrayList;
import java.util.List;

import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;
import com.ditrix.edt.mcp.server.utils.AnswerBudget;
import com.ditrix.edt.mcp.server.utils.FormMemberAddress;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * Joins the objects of one call under the answer cap. A large object gives way instead of pushing the
 * next one or the Errors table out, and the answer names whatever it left out.
 */
final class DetailsAnswer
{
    /** Below this a cut object says nothing useful, so it is left out and named instead. */
    static final int SMALLEST_PART = 8_000;

    private static final int MAX = OutputSizeGuard.MAX_CONTENT_CHARS;

    private DetailsAnswer()
    {
    }

    /**
     * One rendered object.
     *
     * @param fqn the address as requested
     * @param text its document, empty for a failed address
     * @param xdtoReadAddress the XDTO member to continue with, or {@code null}
     * @param paged whether the object can be read again in a smaller room, telling how to get the rest
     */
    record Part(String fqn, String text, String xdtoReadAddress, boolean paged)
    {
    }

    /** Reads a paged object again in a smaller room. */
    interface Reader
    {
        Part read(String fqn, int room);
    }

    /** Whether the address is a form's, or a form member's, and so renders by pages. */
    static boolean isPagedAddress(String fqn)
    {
        String normFqn = MetadataTypeUtils.normalizeFqn(fqn);
        return FormMemberAddress.parseFormPath(normFqn) != null || FormMemberAddress.parse(normFqn) != null;
    }

    static String join(String head, List<Part> parts, String allErrors, Reader again)
    {
        int full = head.length() + allErrors.length();
        int names = 0;
        for (Part part : parts)
        {
            full += part.text().length();
            names += part.fqn().length() + 3
                + (part.xdtoReadAddress() == null ? 0 : part.xdtoReadAddress().length());
        }
        if (full <= MAX)
        {
            return head + text(parts) + allErrors;
        }
        String errors = AnswerBudget.fitSections(allErrors, MAX / 2);
        // The notice may name every object, and quotes the read arguments of one XDTO member.
        int room = MAX - head.length() - errors.length() - 1_000 - Math.min(2 * names, MAX / 4);
        List<Part> kept = new ArrayList<>(parts);
        List<String> leftOut = new ArrayList<>();
        int[] shares = shares(kept, room);
        int tooSmall = lastTooSmall(kept, shares);
        while (tooSmall >= 0 && kept.size() > 1)
        {
            leftOut.add(0, kept.remove(tooSmall).fqn());
            shares = shares(kept, room);
            tooSmall = lastTooSmall(kept, shares);
        }
        List<String> cut = new ArrayList<>();
        String xdtoReadAddress = null;
        for (int i = 0; i < kept.size(); i++)
        {
            Part part = kept.get(i);
            if (part.text().length() <= shares[i])
            {
                continue;
            }
            Part smaller = part.paged() ? again.read(part.fqn(), shares[i]) : part;
            if (smaller.text().length() > shares[i])
            {
                cut.add(part.fqn());
                xdtoReadAddress = xdtoReadAddress == null ? part.xdtoReadAddress() : xdtoReadAddress;
                smaller = new Part(part.fqn(), AnswerBudget.fitSections(part.text(), shares[i]), null, false);
            }
            kept.set(i, smaller);
        }
        String answer = head + text(kept) + errors;
        if (!cut.isEmpty() || !leftOut.isEmpty())
        {
            answer += OutputSizeGuard.buildTruncationNotice(full, MAX,
                advice(cut, leftOut, parts.size() > 1, xdtoReadAddress));
        }
        return MetadataDetailsRead.capDetailsResult(answer, xdtoReadAddress);
    }

    private static String text(List<Part> parts)
    {
        StringBuilder sb = new StringBuilder();
        parts.forEach(part -> sb.append(part.text()));
        return sb.toString();
    }

    private static int[] shares(List<Part> parts, int room)
    {
        return AnswerBudget.shares(parts.stream().mapToInt(part -> part.text().length()).toArray(), room);
    }

    private static int lastTooSmall(List<Part> parts, int[] shares)
    {
        for (int i = shares.length - 1; i >= 0; i--)
        {
            if (shares[i] < parts.get(i).text().length() && shares[i] < SMALLEST_PART)
            {
                return i;
            }
        }
        return -1;
    }

    private static String advice(List<String> cut, List<String> leftOut, boolean several, String xdtoReadAddress)
    {
        StringBuilder sb = new StringBuilder();
        if (!leftOut.isEmpty())
        {
            sb.append("NOT SHOWN AT ALL: read them with `").append(arguments(leftOut)).append("`. "); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!cut.isEmpty() && several)
        {
            sb.append("Shown in part (each cut section says so), read each in a call of its own: ") //$NON-NLS-1$
                .append(String.join(", ", cut)).append(". "); //$NON-NLS-1$ //$NON-NLS-2$
        }
        else if (!cut.isEmpty())
        {
            sb.append("each cut section says so. Read a member by its own FQN (assignable:true for its " //$NON-NLS-1$
                + "properties), a role's rights by roleObjectOffset without 'full', a DCS schema with the dcs " //$NON-NLS-1$
                + "tool. "); //$NON-NLS-1$
        }
        return sb.append("Or ").append(MetadataDetailsRead.narrowingAdvice(xdtoReadAddress)).toString(); //$NON-NLS-1$
    }

    private static String arguments(List<String> fqns)
    {
        JsonArray addresses = new JsonArray();
        fqns.forEach(addresses::add);
        JsonObject arguments = new JsonObject();
        arguments.add("objectFqns", addresses); //$NON-NLS-1$
        return arguments.toString();
    }
}
