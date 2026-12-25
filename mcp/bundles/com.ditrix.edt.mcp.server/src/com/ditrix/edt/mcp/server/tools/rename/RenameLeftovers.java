/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import com.ditrix.edt.mcp.server.tools.rename.RenameReports.RenamedObject;
import com.ditrix.edt.mcp.server.utils.ProjectMarkerDiff;

/** Tells an applied rename apart from a complete one: new errors that name the old name mean references were left. */
final class RenameLeftovers
{
    static final String COMPLETED_HEADING = "# Rename Completed: "; //$NON-NLS-1$

    private static final String INCOMPLETE_HEADING = "# Rename Incomplete: "; //$NON-NLS-1$

    private static final String FRONT_MATTER_END = "\n---\n"; //$NON-NLS-1$

    private RenameLeftovers()
    {
    }

    /**
     * @param answer the executed rename's answer
     * @param renamed the rename it reports on
     * @param report the markers the rename added
     * @return the answer, headed as incomplete when a new error certainly names the old name
     */
    static String flag(String answer, RenamedObject renamed, ProjectMarkerDiff.Report report)
    {
        String oldName = renamed.objectFqn().substring(renamed.objectFqn().lastIndexOf('.') + 1);
        int errors = oldName.equalsIgnoreCase(renamed.newName()) ? 0 : report.newErrorsNaming(oldName);
        int close = answer.indexOf(FRONT_MATTER_END, 3);
        int heading = answer.indexOf(COMPLETED_HEADING);
        if (errors == 0 || close < 0 || heading < close)
        {
            return answer;
        }
        int headingEnd = answer.indexOf('\n', heading);
        return answer.substring(0, close + 1) + "oldNameErrorCount: " + errors + answer.substring(close, heading) //$NON-NLS-1$
            + INCOMPLETE_HEADING + answer.substring(heading + COMPLETED_HEADING.length(), headingEnd)
            + "\n\n**The old name is still in use:** the rename was applied, but " + errors //$NON-NLS-1$
            + " new error(s) name `" + oldName + "`. Correct the places listed under Validation, then check " //$NON-NLS-1$ //$NON-NLS-2$
            + "search_in_code for the old name." + answer.substring(headingEnd); //$NON-NLS-1$
    }
}
