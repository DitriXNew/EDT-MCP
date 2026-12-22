/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.asSettings;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.child;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.featureValue;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.TargetKind;

/** Fits whole items or Unicode-safe text ranges into the serialized output budget. */
final class DcsReadPages
{
    private DcsReadPages() {}

    private static final int HASH_HEADER_CHARS = 34;
    private static final int DEFAULT_CHARACTER_LIMIT = DcsXmlCodec.DEFAULT_CHUNK_CHARS;

    // The protocol caps the decoded content text, not its JSON-RPC escaping. Reserve the fixed
    // DcsTool hash header and the largest bounded Markdown signal that can be appended afterwards,
    // so every candidate measured here is also guaranteed to fit what the client receives.
    static final int MAX_PAGE_CHARS = OutputSizeGuard.MAX_CONTENT_CHARS
        - HASH_HEADER_CHARS - McpConstants.MAX_MARKDOWN_USER_SIGNAL_AUGMENTATION_CHARS;

    static final PageBoundaries ITEM_BOUNDARIES = new PageBoundaries()
    {
        @Override
        public int atOrBefore(int start, int candidate)
        {
            return candidate;
        }

        @Override
        public int next(int start)
        {
            return start + 1;
        }
    };

    static int itemPageLimit(Integer requested)
    {
        int raw = requested == null ? Pagination.DEFAULT_LIMIT : requested.intValue();
        return Pagination.clampLimit(raw, Pagination.MAX_LIMIT);
    }

    static int characterPageLimit(Integer requested, int maxPageChars)
    {
        int raw = requested == null ? DEFAULT_CHARACTER_LIMIT : requested.intValue();
        return Math.min(Math.max(1, raw), maxPageChars);
    }

    static String renderScalarPage(String address, String type, String value, int limit,
        int offset, int maxPageChars)
    {
        return renderTextPage(address, type, value, limit, offset, true, maxPageChars);
    }

    static String renderSettingsPage(String rootFqn, TargetKind kind, EObject root,
        String type, String language, DcsReadNode.PageWindow page)
    {
        int limit = characterPageLimit(page.limit(), page.maxPageChars());
        String feature = kind == TargetKind.DYNAMIC_LIST ? "listSettings" : "defaultSettings"; //$NON-NLS-1$ //$NON-NLS-2$
        String address = child(rootFqn, feature);
        DataCompositionSettings settings = asSettings(featureValue(root, feature));
        return renderTextPage(address, type, DcsReadProjection.renderSettingsOutline(address, settings, language),
            limit, page.offset(), false, page.maxPageChars());
    }

    static String renderTextPage(String address, String type, String value, int limit,
        int offset, boolean fenced, int maxPageChars)
    {
        int total = value.length();
        int from = DcsXmlPages.safeStart(value, Math.min(offset, total));
        long requestedEnd = (long)from + Math.max(1, limit);
        int boundedEnd = DcsXmlCodec.safeEndAtOrBefore(value, from,
            (int)Math.min(total, requestedEnd));
        if (boundedEnd == from && from < total)
        {
            boundedEnd = DcsXmlPages.nextBoundary(value, from);
        }
        PageBoundaries boundaries = new PageBoundaries()
        {
            @Override
            public int atOrBefore(int start, int candidate)
            {
                return DcsXmlCodec.safeEndAtOrBefore(value, start, candidate);
            }

            @Override
            public int next(int start)
            {
                return DcsXmlPages.nextBoundary(value, start);
            }
        };
        return fitBoundedPage(from, boundedEnd, total, maxPageChars, boundaries,
            (end, stoppedBy) -> renderTextCandidate(address, type, value, from, end,
                fenced, stoppedBy));
    }

    private static String renderTextCandidate(String address, String type, String value,
        int from, int to, boolean fenced, PageStop stoppedBy)
    {
        int total = value.length();
        String page = value.substring(from, to);
        StringBuilder result = new StringBuilder("# DCS value: ").append(type).append("\n\n") //$NON-NLS-1$ //$NON-NLS-2$
            .append("**Address:** `").append(address).append("`\n\n") //$NON-NLS-1$ //$NON-NLS-2$
            .append("**Characters:** ").append(total)
            .append(Pagination.truncationNotice(page.length(), total)).append("\n\n") //$NON-NLS-1$
            .append("**Page characters:** ").append(page.length()).append("\n\n") //$NON-NLS-1$
            .append("**Offset:** ").append(from).append("\n\n") //$NON-NLS-1$ //$NON-NLS-2$
            .append("**Next offset:** ").append(to < total ? Integer.toString(to) : "none") //$NON-NLS-1$ //$NON-NLS-2$
            .append("\n\n**Stopped by:** ").append(stoppedBy.label) //$NON-NLS-1$
            .append("\n\n## Value\n\n"); //$NON-NLS-1$
        if (fenced)
        {
            DcsNodeDetails.appendFenced(result, page);
        }
        else
        {
            result.append(page);
            if (!page.endsWith("\n")) //$NON-NLS-1$
            {
                result.append('\n');
            }
        }
        return result.toString();
    }

    static String fitBoundedPage(int from, int requestedEnd, int total,
        int maxPageChars, PageBoundaries boundaries, PageCandidate renderer)
    {
        PageStop requestedStop = requestedEnd >= total ? PageStop.COMPLETE : PageStop.LIMIT;
        String requested = renderer.render(requestedEnd, requestedStop);
        if (requested.length() <= maxPageChars)
        {
            return requested;
        }
        if (from >= total)
        {
            throw new IllegalStateException("The fixed DCS page envelope exceeds the output budget"); //$NON-NLS-1$
        }

        return fitBudgetPage(from, requestedEnd, maxPageChars, boundaries, renderer);
    }

    private static String fitBudgetPage(int from, int requestedEnd, int maxPageChars,
        PageBoundaries boundaries, PageCandidate renderer)
    {
        int minimumEnd = boundaries.next(from);
        String minimum = renderer.render(minimumEnd, PageStop.BUDGET);
        if (minimum.length() > maxPageChars)
        {
            throw new IllegalStateException(
                "One DCS page item cannot fit the serialized-character output budget"); //$NON-NLS-1$
        }

        int bestEnd = minimumEnd;
        String best = minimum;
        int low = minimumEnd + 1;
        int high = requestedEnd - 1;
        while (low <= high)
        {
            int midpoint = low + (high - low) / 2;
            int candidateEnd = boundaries.atOrBefore(from, midpoint);
            if (candidateEnd < minimumEnd)
            {
                low = midpoint + 1;
                continue;
            }
            String candidate = renderer.render(candidateEnd, PageStop.BUDGET);
            if (candidate.length() <= maxPageChars)
            {
                bestEnd = candidateEnd;
                best = candidate;
                low = midpoint + 1;
            }
            else
            {
                high = midpoint - 1;
            }
        }
        String fitted = renderer.render(bestEnd, PageStop.BUDGET);
        if (fitted.length() > maxPageChars)
        {
            throw new IllegalStateException("Measured DCS page exceeds the output budget"); //$NON-NLS-1$
        }
        return fitted.equals(best) ? best : fitted;
    }

    @FunctionalInterface
    interface PageCandidate
    {
        String render(int end, PageStop stoppedBy);
    }

    interface PageBoundaries
    {
        int atOrBefore(int start, int candidate);

        int next(int start);
    }

    enum PageStop
    {
        COMPLETE("end of content"), //$NON-NLS-1$
        LIMIT("requested limit"), //$NON-NLS-1$
        BUDGET("serialized character budget"); //$NON-NLS-1$

        final String label;

        PageStop(String label)
        {
            this.label = label;
        }
    }
}
