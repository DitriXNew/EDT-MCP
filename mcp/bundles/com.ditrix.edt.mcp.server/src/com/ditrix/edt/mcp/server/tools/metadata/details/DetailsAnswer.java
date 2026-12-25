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
import com.google.gson.JsonPrimitive;

/**
 * Joins the objects of one call under the answer cap. A large object gives way instead of pushing the
 * next one or the Errors table out, and the answer names whatever it left out.
 */
final class DetailsAnswer
{
    /** Below this a cut object says nothing useful, so it is left out and named instead. */
    static final int SMALLEST_PART = 8_000;

    private static final int MAX = OutputSizeGuard.MAX_CONTENT_CHARS;

    /** What the list of the objects left out may take; the ones beyond it are counted. */
    private static final int NAMES_CHARS = MAX / 2 - 2_000;

    private static final String LONE_ADVICE = "each cut section says so. Read a member by its own FQN " //$NON-NLS-1$
        + "(assignable:true for its properties), a role's rights by roleObjectOffset without 'full', a DCS schema " //$NON-NLS-1$
        + "with the dcs tool. "; //$NON-NLS-1$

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

    /**
     * Joins the parts and the failures. Every address is shown or named, as long as the names alone leave
     * room; the ones beyond that are counted.
     */
    static String join(String head, List<Part> parts, List<String[]> failures, Reader again)
    {
        String errors = failures.isEmpty() ? "" : MetadataResolution.formatFailures(failures); //$NON-NLS-1$
        int full = head.length() + errors.length() + parts.stream().mapToInt(part -> part.text().length()).sum();
        if (full <= MAX)
        {
            return head + text(parts) + errors;
        }
        // A failed address has no text of its own; the Errors table names it.
        List<Part> kept = new ArrayList<>(parts);
        kept.removeIf(part -> part.text().isEmpty());
        int room = MAX - head.length() - longestNotice(kept, full);
        errors = FailuresTable.fit(failures, Math.min(MAX / 2, room), room);
        room -= errors.length();
        List<String> leftOut = new ArrayList<>();
        int[] shares = shares(kept, room);
        for (int tooSmall = lastTooSmall(kept, shares); tooSmall >= 0; tooSmall = lastTooSmall(kept, shares))
        {
            leftOut.add(0, kept.remove(tooSmall).fqn());
            shares = shares(kept, room);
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
            if (smaller.text().isEmpty())
            {
                // Gone between the two reads.
                leftOut.add(part.fqn());
            }
            else if (smaller.text().length() > shares[i])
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

    /** The room for a notice that names every object: each stands in one of its two lists. */
    private static int longestNotice(List<Part> parts, int full)
    {
        String longest = null;
        for (Part part : parts)
        {
            String address = part.xdtoReadAddress();
            longest = address != null && (longest == null || address.length() > longest.length()) ? address : longest;
        }
        List<String> names = parts.stream().map(Part::fqn).toList();
        return OutputSizeGuard.buildTruncationNotice(full, MAX, advice(List.of(""), names, true, longest)).length() //$NON-NLS-1$
            + 1_000;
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
            int named = namedWithin(leftOut, NAMES_CHARS);
            sb.append("NOT SHOWN AT ALL: read them with `").append(arguments(leftOut.subList(0, named))).append('`'); //$NON-NLS-1$
            if (named < leftOut.size())
            {
                sb.append(" and ").append(leftOut.size() - named).append(" more, requested after them"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            sb.append(". "); //$NON-NLS-1$
        }
        if (!cut.isEmpty() && several)
        {
            sb.append("Shown in part (each cut section says so), read each in a call of its own: ") //$NON-NLS-1$
                .append(String.join(", ", cut)).append(". "); //$NON-NLS-1$ //$NON-NLS-2$
        }
        else if (!cut.isEmpty())
        {
            sb.append(LONE_ADVICE);
        }
        return sb.append("Or ").append(MetadataDetailsRead.narrowingAdvice(xdtoReadAddress)).toString(); //$NON-NLS-1$
    }

    /** How many of the names fit into {@code chars} as JSON. */
    private static int namedWithin(List<String> fqns, int chars)
    {
        int left = chars;
        int named = 0;
        while (named < fqns.size())
        {
            left -= new JsonPrimitive(fqns.get(named)).toString().length() + 1;
            if (left < 0)
            {
                break;
            }
            named++;
        }
        return named;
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
