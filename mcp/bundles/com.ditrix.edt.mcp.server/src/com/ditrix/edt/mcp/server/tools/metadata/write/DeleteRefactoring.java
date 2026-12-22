/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteProblems.putRefactoringProblems;
import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteRegistration.KEY_REGISTRATION_TARGET;
import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteRegistration.registeringFilePath;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.OperationCanceledException;

import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteProblems.RefactoringProblems;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.RefactoringApply;
import com.ditrix.edt.mcp.server.utils.ToolWaitBudget;
import com.ditrix.edt.mcp.server.utils.WriteScope;

/** Applies an authorized EDT refactoring and records the participating projects and container export. */
final class DeleteRefactoring
{
    private final DeleteMetadataService service;

    DeleteRefactoring(DeleteMetadataService service)
    {
        this.service = service;
    }

    /**
     * Runs the delete refactoring and builds the result. Split out of {@link #performDelete} so the
     * WHOLE mutation is the callback {@link DeleteMetadataService#deleteWithConsent} invokes: this branch used to consult
     * the gate itself and then fall through to the work below it, which left "nothing is written
     * without ALLOW" true only by the order of statements (issue #331).
     *
     * <p>Call only after consent was granted.</p>
     *
     * @param project the project whose model is being changed
     * @param fqn the normalized FQN being deleted
     * @param registrationFqn the address the post-export registration check compares
     * @param containerFqn the FQN of the top object registering the deleted node, captured before
     *     the delete; {@code null} when it could not be named
     * @param refactoring the prepared delete refactoring
     * @param force whether blocking references were overridden
     * @param problems the references and platform prohibitions the caller already collected
     * @return the tool's JSON result
     */
    String performDeleteRefactoring(IProject project, String fqn, String registrationFqn,
        String containerFqn, IRefactoring refactoring, boolean force, RefactoringProblems problems)
    {
        String projectName = project.getName();
        AtomicBoolean admitted = new AtomicBoolean();
        try
        {
            // EDT's refactoring API does not expose rollback/partial-apply state if perform()
            // throws. Record that opacity before entering it; a normal return is upgraded to the
            // known write below, while a throw makes the base finalizer emit outcome-unknown.
            List<IProject> changed = ProjectStateChecker.cascadeParticipants(project);
            changed.add(project);
            String busy = RefactoringApply.run(DeleteMetadataService.TOOL_NAME, changed, () -> {
                // The mutation boundary (I6): a delete refused for a busy workspace was never admitted.
                ToolWaitBudget.beginMutation();
                admitted.set(true);
                WriteScope.recordUndeterminable("delete refactoring may mutate before throwing", //$NON-NLS-1$
                    Collections.singletonList(projectName));
                refactoring.perform();
            });
            if (busy != null)
            {
                return busy;
            }
            // This project was written in, whatever the container export below manages to queue:
            // stating it here rather than leaving it to that submission keeps the wait honest when
            // the container could not be named at all.
            WriteScope.recordWrite(project);
            // The cascade also cleans the references held by dependent extensions - EDT's
            // refactoring writes them, we do not, and it does not report which of them it touched.
            // So they are declared as projects this call MAY have written in: awaited, so a caller
            // that reads the disk next no longer sees the extension half-written, but never able to
            // refuse, because a stalled queue in a project we never submitted to is not evidence
            // about this call. That grading is what makes awaiting them safe at all - the set is
            // "every open extension of the target", i.e. what EDT SCANS, and awaiting a
            // scanned-but-untouched extension under the strict grade would fail a healthy delete.
            for (IProject participant : service.cascadeParticipants.of(project))
            {
                WriteScope.recordCascade(participant);
            }
            // Said out loud in the answer, not only in the log: when this call could not queue the
            // container's export, the barrier behind it is back to reporting only what the
            // refactoring queued on its own - which is exactly the state that let a delete answer
            // over a stale Configuration.mdo. A caller that is about to read the disk has to be
            // able to tell the two apart, and the specialized branches already say so for their
            // own write (see the "in-memory only" clause on the form-object delete).
            // Names the CONTAINER's file, never "its": the file at risk is the one that registers
            // the deleted node (Configuration.mdo for a top object, the owner .mdo for a member),
            // and the deleted object's own file was never this call's to queue.
            String exportLag = new DeleteRegistration(service).submitContainerExport(project, containerFqn)
                ? "" //$NON-NLS-1$
                : exportLagNote(containerFqn);
            ToolResult result = ToolResult.success()
                .put(McpKeys.ACTION, DeleteMetadataService.VAL_EXECUTED)
                .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(fqn)) //$NON-NLS-1$
                .put("forced", force); //$NON-NLS-1$
            if (force || com.ditrix.edt.mcp.server.host.HostKind.current()
                == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS)
            {
                addRegistrationTarget(result, fqn, registrationFqn, containerFqn);
            }
            if (problems.blocksDelete())
            {
                putRefactoringProblems(result, problems)
                    .put(McpKeys.MESSAGE, DeleteRefactoringReport.forcedResultMessage(problems)
                        + DeleteRefactoringReport.bslScanNote(problems, true) + exportLag);
            }
            else
            {
                DeleteProblems.putBslScanState(result, problems).put(McpKeys.MESSAGE, "Delete refactoring completed successfully." //$NON-NLS-1$
                    + DeleteRefactoringReport.bslScanNote(problems, true) + exportLag);
            }
            return result.toJson();
        }
        catch (Exception e)
        {
            if (!admitted.get() && e instanceof OperationCanceledException cancelled)
            {
                throw cancelled; // the caller had stopped waiting, so nothing was deleted
            }
            Log.error("Error performing delete refactoring", e); //$NON-NLS-1$
            return ToolResult.error("Delete failed for '" + fqn + "' in project '" + projectName //$NON-NLS-1$ //$NON-NLS-2$
                + "'. The final state is uncertain. Use get_metadata_details to check whether the " //$NON-NLS-1$
                + "node still exists before retrying delete_metadata.").toJson(); //$NON-NLS-1$
        }
    }

    private static void addRegistrationTarget(ToolResult result, String fqn, String registrationFqn,
        String containerFqn)
    {
        String registeringFile = registeringFilePath(containerFqn);
        if (containerFqn != null && !containerFqn.isEmpty())
        {
            // Carried through the base export wait, then removed on a verified happy path.
            // A partial result retains both fields so it names the exact file and container.
            result.put(DeleteMetadataService.KEY_REGISTERING_CONTAINER, containerFqn);
            if (registeringFile != null)
            {
                result.put(DeleteMetadataService.KEY_REGISTERING_FILE, registeringFile);
            }
            if (registrationFqn != null && !registrationFqn.equals(fqn))
            {
                result.put(KEY_REGISTRATION_TARGET, registrationFqn);
            }
        }
    }

    /** The answer's note that the container's {@code .mdo} export could not be queued by this call. */
    private static String exportLagNote(String containerFqn)
    {
        String container = containerFqn == null || containerFqn.isEmpty()
            ? "the object that registers it" : "'" + containerFqn + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return " The .mdo export of " + container //$NON-NLS-1$
            + " could not be queued by this call, so that file may still list the deleted " //$NON-NLS-1$
            + "node; re-check it before relying on it."; //$NON-NLS-1$
    }
}
