/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.BranchContexts;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;

/** Explains the evidence that prevented safe removal of a binding. */
final class BranchDetachFailures
{
    private BranchDetachFailures()
    {
    }

    /** The refusal when the project's own binding file cannot be found or read where EDT keeps it. */
    static String ownFileProblem(String applicationId, String label, String reason)
    {
        return "Could not check what else a detach of application '" + applicationId + "' from '" + label //$NON-NLS-1$ //$NON-NLS-2$
            + "' would delete: EDT shows the binding there, but " + reason + ". EDT removes it by deleting " //$NON-NLS-1$ //$NON-NLS-2$
            + "that whole file, and what else the file holds cannot be shown, so the detach is refused. " //$NON-NLS-1$
            + "Nothing was changed."; //$NON-NLS-1$
    }

    /** A detach whose plan no longer holds when it is re-checked right before EDT's write. */
    static String changedRefusal(String label, String what)
    {
        return "The bindings changed while this detach from '" + label + "' was being checked: " + what //$NON-NLS-1$ //$NON-NLS-2$
            + ". EDT or another tool changed them in the meantime. Nothing was changed; check list_git_branches " //$NON-NLS-1$
            + "and detach again."; //$NON-NLS-1$
    }

    /** The refusal for a branch whose binding is a reference to another branch's binding (C5). */
    static String sharesAnotherBranchRefusal(String applicationId, BranchContexts.Target target,
        InfobaseAssociationContext referenced, InfobaseAssociationContext current)
    {
        String referencedName = BranchContexts.displayName(referenced);
        boolean readNow = current != null && referenced.getContext().equals(current.getContext());
        return "Branch '" + target.shortName() + "' has no binding file of its own: EDT keeps its binding as a " //$NON-NLS-1$ //$NON-NLS-2$
            + "reference to branch '" + referencedName + "' (EDT's source-branch infobase option), so detaching " //$NON-NLS-1$ //$NON-NLS-2$
            + "application '" + applicationId + "' here would change the binding of '" + referencedName //$NON-NLS-1$ //$NON-NLS-2$
            + "' and of every branch that shares it. Nothing was changed. Detach it from branch '" //$NON-NLS-1$
            + referencedName + "' instead" //$NON-NLS-1$
            + (readNow ? ", the binding EDT reads now." : "."); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A referencing context's own name, shown like a branch: {@code refs/heads/X} as {@code X}. */
    static String referencingLabel(InfobaseAssociationContext referencing)
    {
        String raw = referencing.getContext().orElse(BranchContexts.DEFAULT_CONTEXT_LABEL);
        return raw.startsWith(BranchContexts.REFS_HEADS) ? raw.substring(BranchContexts.REFS_HEADS.length()) : raw;
    }

    static String readFailure(IProject project, String context, Exception failure)
    {
        Log.error("set_branch_infobase: reading the bindings of project '" + project.getName() //$NON-NLS-1$
            + "' for context '" + context + "' failed", failure); //$NON-NLS-1$ //$NON-NLS-2$
        return "Could not read the infobase bindings that a detach from '" + context + "' would touch: " //$NON-NLS-1$ //$NON-NLS-2$
            + PlatformFailures.describe(failure) + ". Nothing was changed."; //$NON-NLS-1$
    }
}
