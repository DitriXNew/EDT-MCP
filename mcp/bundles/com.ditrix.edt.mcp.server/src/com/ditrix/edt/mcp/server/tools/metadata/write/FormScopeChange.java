/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Compares consented and current form-member identities, including repeated names. */
final class FormScopeChange
{

    private FormScopeChange() {}

    /** How many members the "form changed since the preview" refusal names per direction. */
    private static final int MAX_NAMED_SCOPE_CHANGES = 10;

    /** A readable name for a scope identity: the last segment's name, else its feature. */
    private static String labelOf(String identity)
    {
        // A detached object's key is a file path: the last segment starts before its own '['.
        int bracket = identity.lastIndexOf('[');
        String last = identity.substring(identity.lastIndexOf('/', bracket < 0 ? identity.length() : bracket) + 1);
        int colon = last.lastIndexOf(':');
        if (colon > 0)
        {
            last = last.substring(0, colon);
        }
        int open = last.indexOf('[');
        if (open < 0 || !last.endsWith("]")) //$NON-NLS-1$
        {
            return last;
        }
        String key = last.substring(open + 1, last.length() - 1);
        int id = key.lastIndexOf(' ' + FormDeletionScope.DETACHED_ID_PREFIX);
        if (id > 0)
        {
            return key.substring(0, id); // the file, without the BM id
        }
        return key.isEmpty() || key.startsWith("#") || key.startsWith(FormDeletionScope.DETACHED_ID_PREFIX) ? last.substring(0, open) : key; //$NON-NLS-1$
    }

    /**
     * The refusal when the confirmed delete's scope is not the one the consent covered: the form
     * changed in between (another editor bound a table, added a member inside a removed one).
     *
     * @param normFqn the FQN being deleted
     * @param authorized what the consent covered, or {@code null} when it covered no attribute delete
     * @param now what EDT's delete would take now
     * @return the ready error JSON
     */
    static String scopeChangedError(String normFqn, List<String> authorized, List<String> now)
    {
        List<String> covered = authorized == null ? Collections.emptyList() : authorized;
        List<String> added = labelsMissingFrom(now, covered);
        List<String> gone = labelsMissingFrom(covered, now);
        StringBuilder sb = new StringBuilder("The form changed since the preview: EDT's delete of '") //$NON-NLS-1$
            .append(normFqn).append("' would now"); //$NON-NLS-1$
        if (!added.isEmpty())
        {
            sb.append(" also remove ").append(added.size()).append(" member(s) the confirmation did not cover") //$NON-NLS-1$ //$NON-NLS-2$
                .append(labelsOf(added));
        }
        if (!gone.isEmpty())
        {
            sb.append(added.isEmpty() ? "" : " and").append(" no longer remove ").append(gone.size()) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                .append(" member(s) it did cover").append(labelsOf(gone)); //$NON-NLS-1$
        }
        return ToolResult.error(sb.append(". Nothing was changed - call delete_metadata with confirm=false " //$NON-NLS-1$
            + "to see what it removes now, then confirm that.").toString()).toJson(); //$NON-NLS-1$
    }

    /** The labels of {@code from}'s identities left after removing {@code other}'s, counting repeats. */
    private static List<String> labelsMissingFrom(List<String> from, List<String> other)
    {
        List<String> rest = new ArrayList<>(other);
        List<String> labels = new ArrayList<>();
        for (String identity : from)
        {
            if (!rest.remove(identity))
            {
                labels.add(labelOf(identity));
            }
        }
        return labels;
    }

    private static String labelsOf(List<String> labels)
    {
        return " (" + String.join(", ", labels.subList(0, Math.min(labels.size(), MAX_NAMED_SCOPE_CHANGES))) //$NON-NLS-1$ //$NON-NLS-2$
            + (labels.size() > MAX_NAMED_SCOPE_CHANGES ? ", ..." : "") + ")"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }
}
