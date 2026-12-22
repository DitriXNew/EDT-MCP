/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteProblems.KEY_SUPPORT_LOCK;
import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteProblems.bmFqnSafe;
import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteProblems.isSupportLock;

import java.util.Collection;
import java.util.Map;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.refactoring.core.CleanReferenceProblem;
import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com._1c.g5.v8.dt.refactoring.core.IRefactoringProblem;
import com._1c.g5.v8.dt.refactoring.core.RefactoringStatus;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteProblems.RefactoringProblems;

/** Classifies EDT refactoring problems and renders the corresponding preview, refusal and consent messages. */
final class DeleteRefactoringReport
{
    private static final String CANNOT_DELETE = "Cannot delete '"; //$NON-NLS-1$


    private DeleteRefactoringReport() {}

    /** The way out of a vendor-support lock, which force=true does not offer. */
    private static final String SUPPORT_LOCK_REMEDY = " Make the change in a configuration extension " //$NON-NLS-1$
        + "instead, or ask the user to allow changes to the locked objects in EDT's support settings " //$NON-NLS-1$
        + "(Configuration > Support > Support settings)."; //$NON-NLS-1$

    static RefactoringProblems collect(IRefactoring refactoring)
    {
        RefactoringProblems result = new RefactoringProblems();

        RefactoringStatus status = refactoring.getStatus();
        if (status == null)
        {
            return result;
        }
        Collection<IRefactoringProblem> problems = status.getProblems();
        if (problems == null)
        {
            return result;
        }

        for (IRefactoringProblem problem : problems)
        {
            Map<String, Object> description = describeProblem(problem);
            if (problem instanceof CleanReferenceProblem)
            {
                result.references.add(description);
            }
            else
            {
                if (isSupportLock(problem))
                {
                    description.put(KEY_SUPPORT_LOCK, Boolean.TRUE);
                    result.supportLocks++;
                }
                result.prohibitions.add(description);
            }
        }
        return result;
    }

    static String previewMessage(RefactoringProblems problems)
    {
        if (!problems.blocksDelete())
        {
            return "Preview of delete refactoring. References listed above will be cleaned up. " //$NON-NLS-1$
                + "Call with confirm=true to apply."; //$NON-NLS-1$
        }
        if (problems.supportLocks > 0)
        {
            return "Preview of delete refactoring. EDT reports " + problems.supportLocks //$NON-NLS-1$
                + " vendor-support lock(s) (platformProhibitions entries with supportLock=true): a " //$NON-NLS-1$
                + "confirm=true delete will be BLOCKED, and force=true does not override vendor " //$NON-NLS-1$
                + "support." + SUPPORT_LOCK_REMEDY; //$NON-NLS-1$
        }
        if (problems.references.isEmpty())
        {
            return "Preview of delete refactoring. EDT reports " + problems.prohibitions.size() //$NON-NLS-1$
                + " platform prohibition(s): a confirm=true delete will be BLOCKED unless force=true " //$NON-NLS-1$
                + "is also passed."; //$NON-NLS-1$
        }
        String message = "Preview of delete refactoring. This node has " + problems.references.size() //$NON-NLS-1$
            + " incoming reference(s) the refactoring CANNOT auto-clean"; //$NON-NLS-1$
        if (!problems.prohibitions.isEmpty())
        {
            message += ", and EDT reports " + problems.prohibitions.size() //$NON-NLS-1$
                + " separate platform prohibition(s)"; //$NON-NLS-1$
        }
        return message + ": a confirm=true delete will be BLOCKED unless force=true is also passed " //$NON-NLS-1$
            + "(force leaves the incoming references dangling)."; //$NON-NLS-1$
    }

    /** Discloses an incoming-BSL-reference scan that may lack callers; empty when it can be relied on. */
    static String bslScanNote(RefactoringProblems problems, boolean executed)
    {
        String skipped = problems.skippedChecks.any() ? ' ' + problems.skippedChecks.referencesNote() : ""; //$NON-NLS-1$
        if (!problems.bslScanIncomplete)
        {
            return skipped;
        }
        return (executed
            ? " The check for callers in BSL code did not complete, so a caller may have been left " //$NON-NLS-1$
                + "dangling: check get_project_errors." //$NON-NLS-1$
            : " The check for callers in BSL code did not complete, so a caller may be missing from " //$NON-NLS-1$
                + "blockingReferences: check find_references on the target before confirming.") + skipped; //$NON-NLS-1$
    }

    static String blockedMessage(String fqn, RefactoringProblems problems)
    {
        if (problems.supportLocks > 0)
        {
            return CANNOT_DELETE + fqn + "': EDT reports " + problems.supportLocks //$NON-NLS-1$
                + " vendor-support lock(s) on objects the delete would change (platformProhibitions " //$NON-NLS-1$
                + "entries with supportLock=true), and force=true does not override vendor support. " //$NON-NLS-1$
                + "Nothing was deleted." + SUPPORT_LOCK_REMEDY; //$NON-NLS-1$
        }
        if (problems.references.isEmpty())
        {
            return CANNOT_DELETE + fqn + "': EDT reports " + problems.prohibitions.size() //$NON-NLS-1$
                + " platform prohibition(s). Resolve the platform restriction, or call again with " //$NON-NLS-1$
                + "force=true to delete anyway."; //$NON-NLS-1$
        }
        String message = CANNOT_DELETE + fqn + "': it has " + problems.references.size() //$NON-NLS-1$
            + " incoming reference(s) that the refactoring cannot auto-clean"; //$NON-NLS-1$
        if (!problems.prohibitions.isEmpty())
        {
            message += " and " + problems.prohibitions.size() + " separate platform prohibition(s)"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        // The ADVICE has to track what is actually present, not just the description above it:
        // telling a caller to "resolve the platform restrictions" when EDT reported none sends them
        // after something they do not have.
        String remedy = problems.prohibitions.isEmpty()
            ? "Remove the incoming references" //$NON-NLS-1$
            : "Remove the incoming references and resolve the platform restrictions"; //$NON-NLS-1$
        return message + ". " + remedy + ", or call again with force=true to delete anyway " //$NON-NLS-1$ //$NON-NLS-2$
            + "(the objects that reference it are left with dangling references)."; //$NON-NLS-1$
    }

    static String forcedConsentSubtitle(String fqn, RefactoringProblems problems)
    {
        if (problems.references.isEmpty())
        {
            return "This deletes '" + fqn + "' despite " + problems.prohibitions.size() //$NON-NLS-1$ //$NON-NLS-2$
                + " platform prohibition(s) reported by EDT."; //$NON-NLS-1$
        }
        String subtitle = "This deletes '" + fqn //$NON-NLS-1$
            + "' and cascades cleanup; " + problems.references.size() //$NON-NLS-1$
            + " incoming reference(s) the refactoring cannot auto-clean will be left dangling"; //$NON-NLS-1$
        if (!problems.prohibitions.isEmpty())
        {
            subtitle += ", and " + problems.prohibitions.size() //$NON-NLS-1$
                + " platform prohibition(s) will be overridden"; //$NON-NLS-1$
        }
        return subtitle + "."; //$NON-NLS-1$
    }

    static String forcedResultMessage(RefactoringProblems problems)
    {
        if (problems.references.isEmpty())
        {
            return "Delete refactoring completed (forced). " + problems.prohibitions.size() //$NON-NLS-1$
                + " platform prohibition(s) were overridden."; //$NON-NLS-1$
        }
        String message = "Delete refactoring completed (forced). " + problems.references.size() //$NON-NLS-1$
            + " incoming reference(s) were left dangling."; //$NON-NLS-1$
        if (!problems.prohibitions.isEmpty())
        {
            message += " " + problems.prohibitions.size() //$NON-NLS-1$
                + " platform prohibition(s) were overridden."; //$NON-NLS-1$
        }
        return message;
    }

    /**
     * Describes a single refactoring {@link IRefactoringProblem} as a JSON-ready map: the problem type
     * plus, best-effort, the referencing object / feature (for a {@link CleanReferenceProblem}) and the
     * target object. Mirrors what the EDT/Configurator UI shows per blocking reference. Never throws on
     * a single odd problem — a description failure is logged and the partial map is still returned.
     */
    private static Map<String, Object> describeProblem(IRefactoringProblem problem)
    {
        Map<String, Object> problemMap = new java.util.LinkedHashMap<>();
        problemMap.put("problemType", problem.getClass().getSimpleName()); //$NON-NLS-1$
        // Best-effort description; never let a single odd problem abort the whole check.
        try
        {
            if (problem instanceof CleanReferenceProblem crp)
            {
                EObject refObj = crp.getReferencingObject();
                if (refObj instanceof IBmObject bmObj)
                {
                    String refFqn = bmFqnSafe(bmObj);
                    if (refFqn != null)
                    {
                        problemMap.put("referencingObject", refFqn); //$NON-NLS-1$
                    }
                }
                EStructuralFeature feat = crp.getReference();
                if (feat != null)
                {
                    problemMap.put("reference", feat.getName()); //$NON-NLS-1$
                }
            }
            EObject obj = problem.getObject();
            if (obj instanceof IBmObject bmObj)
            {
                String tgtFqn = bmFqnSafe(bmObj);
                if (tgtFqn != null)
                {
                    problemMap.put("targetObject", tgtFqn); //$NON-NLS-1$
                }
            }
        }
        catch (Exception e)
        {
            Log.error("Error describing refactoring problem", e); //$NON-NLS-1$
        }
        return problemMap;
    }
}
