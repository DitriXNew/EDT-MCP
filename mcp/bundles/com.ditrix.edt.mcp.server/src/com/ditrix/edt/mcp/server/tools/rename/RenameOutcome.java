/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.FormMemberAddress;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;

/** Describes rename outcomes according to admission and mutation phase. */
final class RenameOutcome
{
    private RenameOutcome()
    {
    }

    /**
     * Builds the error for a rename the deadline caught while it was still QUEUED.
     *
     * <p>OUR cancel kept this work from starting. No inspection or mutation recovery is needed.
     *
     * @param objectFqn the rename target
     * @param newName the requested new Name
     * @param timeoutMs the bound that elapsed, in milliseconds
     * @return the error JSON
     */
    static String notStartedError(String objectFqn, String newName, long timeoutMs)
    {
        long seconds = Math.max(1, Math.round(timeoutMs / 1000.0));
        return ToolResult.error("Renaming '" + objectFqn + "' to '" + newName + "' did not START " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "within " + seconds + (seconds == 1 ? " second" : " seconds") + ": the deadline " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            + "elapsed while the work was still queued, and cancelling it kept it from starting. " //$NON-NLS-1$
            + "NOTHING was renamed and the model is untouched - no check or cleanup is needed. " //$NON-NLS-1$
            + "EDT's job scheduler is saturated - retry when it is less busy, or pass a larger '" //$NON-NLS-1$
            + RenameOptions.KEY_TIMEOUT + "' (seconds).").toJson(); //$NON-NLS-1$
    }

    /**
     * Builds the timeout error: what did not finish, how long we waited, what the model is in, and
     * the lever that raises the bound.
     *
     * @param objectFqn the rename target
     * @param newName the requested new Name
     * @param confirm whether this call was allowed to apply anything
     * @param timeoutMs the bound that elapsed, in milliseconds
     * @param phase the last phase the rename reported entering
     * @return the error JSON
     */
    static String timeoutError(String objectFqn, String newName, boolean confirm,
        long timeoutMs, RenameProgress.Phase phase, boolean admitted)
    {
        long seconds = Math.max(1, Math.round(timeoutMs / 1000.0));
        // At the ceiling there is no larger value to suggest - advising one would be an
        // instruction the tool itself would reject.
        String lever = seconds >= RenameOptions.MAX_RENAME_TIMEOUT_SECONDS
            ? "This is already the largest accepted '" + RenameOptions.KEY_TIMEOUT + "', so mere slowness is an " //$NON-NLS-1$ //$NON-NLS-2$
                + "unlikely explanation - look for a stuck build or an EDT operation holding the " //$NON-NLS-1$
                + "workspace." //$NON-NLS-1$
            : "If this configuration legitimately needs longer, pass a larger '" + RenameOptions.KEY_TIMEOUT //$NON-NLS-1$
                + "' (seconds, up to " + RenameOptions.MAX_RENAME_TIMEOUT_SECONDS + ") or raise the default in " //$NON-NLS-1$ //$NON-NLS-2$
                + "Preferences > MCP Server > Tools > " + RenameOptions.NAME + "."; //$NON-NLS-1$ //$NON-NLS-2$

        String message = "Renaming '" + objectFqn + "' to '" + newName + "' did not finish " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "within " + seconds + (seconds == 1 ? " second" : " seconds") + ". " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            + stateAdvice(confirm, phase, inspectorFor(objectFqn), admitted) + " " + lever; //$NON-NLS-1$
        return markCompletedMutationError(ToolResult.error(message).toJson(), confirm, phase);
    }

    /** An observed completed apply is commit evidence; every other error is classified by admission. */
    static String markCompletedMutationError(String answer, boolean confirm,
        RenameProgress.Phase phase)
    {
        if (!confirm)
        {
            return answer;
        }
        if (phase == RenameProgress.Phase.APPLIED)
        {
            return MutationMarkers.markErrorAfterMutation(answer);
        }
        return answer;
    }

    /**
     * How the caller should check, after a timeout, whether the old or the new name is the one that
     * now exists - phrased for what the FQN actually addresses.
     * <p>
     * It used to say {@code get_metadata_objects} for everything, and that is wrong for most of
     * this tool's targets: that tool enumerates top-level metadata COLLECTIONS, and it has
     * collectors for sixteen of them. A managed-form element is in none (it lives on the form's
     * content model), a MEMBER is not a collection entry either, and even a top object of an
     * unlisted type is invisible to it. At the one moment the caller most needs a straight answer -
     * after a cascade that may have half-applied - being sent to a listing that cannot contain the
     * target either way is what turns into a repeat of a destructive call.
     * <p>
     * {@code get_metadata_details} is the one that answers for every target, which is why both
     * branches name it; only WHERE to point it differs. The FORM/mdclass question is put to
     * {@link FormMemberAddress#parse}, the same parser the service dispatches on, so the advice and
     * the branch that will actually run cannot disagree about what counts as a form address
     * (issue #381).
     *
     * @param objectFqn the rename target as the caller wrote it
     * @return the inspector phrase to embed in the advice
     */
    static String inspectorFor(String objectFqn)
    {
        return FormMemberAddress.parse(MetadataTypeUtils.normalizeFqn(objectFqn)) != null
            ? "get_metadata_details on its form" //$NON-NLS-1$
            : "get_metadata_details on it (on its owner for a member)"; //$NON-NLS-1$
    }

    /** Phase sampling selects recovery advice only; admission decides whether this call could change the model. */
    static String stateAdvice(boolean confirm, RenameProgress.Phase phase, String inspector, boolean admitted)
    {
        if (!confirm)
        {
            return "This was a PREVIEW (confirm was not set): nothing was renamed and this call " //$NON-NLS-1$
                + "cannot rename anything. EDT did not finish computing the change points in " //$NON-NLS-1$
                + "time, so the preview was stopped: its own passes end at their next check, but " //$NON-NLS-1$
                + "EDT's refactoring pass cannot be interrupted and runs to its end in the " //$NON-NLS-1$
                + "background (EDT's UI thread stays free). A new preview of this rename, with any " //$NON-NLS-1$
                + "timeout, is refused until the stopped work has ended. Then retry with a larger " //$NON-NLS-1$
                + "bound, or rename the object in EDT's metadata editor."; //$NON-NLS-1$
        }
        if (!admitted)
        {
            return McpConstants.CHANGED_NOTHING + " The cascade had not started rewriting the model. " //$NON-NLS-1$
                + "Retry with a fresh preview when EDT is responsive; inspect with " + inspector + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        switch (phase)
        {
        case APPLYING:
            return "The rename had passed the consent gate into its apply phase, so the " //$NON-NLS-1$
                + "configuration may be PARTIALLY renamed - do not treat it as unchanged. Inspect " //$NON-NLS-1$
                + "it with " + inspector + " / get_project_errors, and use clean_project to " //$NON-NLS-1$ //$NON-NLS-2$
                + "reload the model from disk (or revert in version control) before renaming again."; //$NON-NLS-1$
        case APPLIED:
            return "The apply phase had finished, so the rename is in the model except for any " //$NON-NLS-1$
                + "change point that failed or was skipped - the report that would have listed " //$NON-NLS-1$
                + "those is what was lost. Confirm with " + inspector + " / get_project_errors " //$NON-NLS-1$ //$NON-NLS-2$
                + "rather than repeating the rename."; //$NON-NLS-1$
        default:
            return "The mutation was admitted; the last reported stage was " + phase //$NON-NLS-1$
                + ". Inspect the target with " + inspector + " / get_project_errors before retrying."; //$NON-NLS-1$ //$NON-NLS-2$
        }
    }
}
