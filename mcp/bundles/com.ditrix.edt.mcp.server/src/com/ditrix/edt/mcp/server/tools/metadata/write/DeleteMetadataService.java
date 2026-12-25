/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool;
import com.ditrix.edt.mcp.server.tools.metadata.write.FormFolderRemoval.FolderRemoval;
import com.ditrix.edt.mcp.server.tools.metadata.write.FormFolderRemoval.ResourceCleanup;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.BslIndexBuild;
import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.ditrix.edt.mcp.server.utils.ConsentOperationBudget;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.FormAttributeDeletion;
import com.ditrix.edt.mcp.server.utils.MetadataCascadeBudget;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.SharedRelease;
import com.ditrix.edt.mcp.server.utils.ToolWaitBudget;
import com.ditrix.edt.mcp.server.utils.WriteExportBarrier;
import com.ditrix.edt.mcp.server.utils.WriteScope;

/**
 * Deletes a metadata node (a top-level object or a subordinate member) addressed by a 1C full-name
 * FQN. A TOP-LEVEL object, and an mdclass MEMBER of one, goes through EDT's md-refactoring
 * service, which cascades the cleanup of every reference it CAN clean (forms, other
 * metadata); one it cannot blocks the delete instead. A member living inside another object's own
 * content (an owned form object, a form member, an XDTO package member) is removed from that
 * container directly, with no CROSS-object cascade - only the owner's own pointers (a default-form
 * setting naming the deleted form) are cleaned.
 * Two-phase: a bare call previews the affected references; {@code confirm=true}
 * performs the delete. Replaces the former {@code delete_metadata_object}.
 */
public abstract class DeleteMetadataService extends AbstractMetadataWriteTool
{

    /** Bounded cascade settle seam; production delegates to {@link ProjectStateChecker}. */
    @FunctionalInterface
    public interface CascadeSettler
    {
        String settle(String projectName, long timeoutMs);
    }

    /**
     * Queues one top object's {@code .mdo} export. A test seam: production delegates to
     * {@link BmTransactions#forceExportToDisk(IProject, String)}, while a unit test substitutes a
     * recorder to observe that the generic delete SUBMITS its export, and submits it AFTER the
     * refactoring performed - the ordering the export barrier depends on and cannot create by
     * itself.
     */
    @FunctionalInterface
    public interface ExportSubmitter
    {
        /**
         * @param project the project owning the object
         * @param topObjectFqn the FQN of the top object whose {@code .mdo} to queue
         * @return whether the platform accepted a save task
         */
        boolean submit(IProject project, String topObjectFqn);
    }

    /**
     * Asks the destructive-consent gate. A test seam: the production default delegates to
     * {@link DestructiveConsentGate#getInstance()}, which stays a private static final singleton, while
     * a unit test substitutes a requester answering REJECT / TIMEOUT to prove the write never runs
     * (issue #331 / #295 review).
     */
    @FunctionalInterface
    public interface ConsentRequester
    {
        /**
         * @param toolName the gated tool's name
         * @param preview what the user is being asked to authorize
         * @return the verdict
         */
        DestructiveConsentGate.ConsentDecision request(String toolName, ConsentPreview preview);
    }

    /**
     * Reads which projects take part in a cascade rooted at the target. A test seam: the
     * production default is {@link ProjectStateChecker#cascadeParticipants(IProject)}, which needs a
     * live workspace, while a unit test substitutes a fixed set so what a confirmed delete DECLARES
     * can be observed headlessly.
     */
    @FunctionalInterface
    public interface CascadeParticipants
    {
        /**
         * @param base the project the cascade mutates
         * @return the other projects taking part; never {@code null}
         */
        List<IProject> of(IProject base);
    }

    /** Result of checking the registering {@code .mdo} after the export barrier. */
    public enum RegistrationState
    {
        /** The registering file no longer contains the deleted node. */
        ABSENT,
        /** The registering file still contains the deleted node. */
        PRESENT,
        /** The registering file could not be read or its registration shape could not be resolved. */
        UNVERIFIABLE
    }

    /** Reads the registering {@code .mdo}; a test seam keeps the post-barrier result testable. */
    @FunctionalInterface
    public interface RegistrationVerifier
    {
        RegistrationState verify(String projectName, String registeringFile,
            String registeringContainer, String targetFqn);
    }

    /**
     * Predicts and runs the delete of a form attribute or attribute column the way the form designer
     * does. A test seam: production is {@link FormAttributeDeletion} (EDT's own service and
     * collector); a unit test substitutes a fake.
     */
    public interface FormAttributeDeleter
    {
        /**
         * @param formModel the tx-bound content form
         * @param attribute the tx-bound attribute or column
         * @return what the delete will remove and clear, read without mutating
         */
        FormAttributeDeletion.Plan plan(EObject formModel, EObject attribute);

        /**
         * @param tx the open BM write transaction
         * @param attribute the tx-bound attribute or column to delete (an {@code AbstractFormAttribute})
         */
        void delete(IBmTransaction tx, EObject attribute);

        /**
         * @param topObject an attached extInfo object EDT is about to detach
         * @return the workspace file it is stored in, or {@code null} when that cannot be resolved
         */
        default IFile fileOf(EObject topObject)
        {
            return FormAttributeDeletion.fileOf(topObject);
        }
    }

    private final ConsentRequester consentRequester;
    final CascadeSettler cascadeSettler;
    final ExportSubmitter exportSubmitter;
    final CascadeParticipants cascadeParticipants;
    final RegistrationVerifier registrationVerifier;

    /** Resolves the attribute deleter; answers {@code null} when the platform service is unavailable. */
    Supplier<FormAttributeDeleter> formAttributeDeleters = AttributeDelete::platformFormAttributeDeleter;

    /** Removes a deleted form's resource folder off the UI thread; see {@link FormFolderCleanup}. */
    FormFolderCleanup formFolderCleanup = new FormFolderJob();

    /** Direct file observations used after the export barrier. */
    protected DeleteFiles deleteFiles = new DeleteFiles();

    /** Production instance: consent goes to the real gate. */
    public DeleteMetadataService()
    {
        this((tool, preview) -> DestructiveConsentGate.getInstance().requireConsent(tool, preview),
            DeleteMetadataService::settleIndexAndData,
            BmTransactions::forceExportToDisk, ProjectStateChecker::cascadeParticipants,
            DeleteRegistration::verifyRegistrationOnDisk);
    }

    /**
     * Test seam constructor.
     *
     * @param consentRequester the consent source to use instead of the singleton gate
     */
    protected DeleteMetadataService(ConsentRequester consentRequester)
    {
        this(consentRequester,
            DeleteMetadataService::settleIndexAndData,
            BmTransactions::forceExportToDisk, ProjectStateChecker::cascadeParticipants,
            DeleteRegistration::verifyRegistrationOnDisk);
    }

    /** The delete reads the BSL callers from the index, as a rename does. */
    static String settleIndexAndData(String projectName, long timeoutMs)
    {
        String nothingDeleted = "Nothing was deleted."; //$NON-NLS-1$
        return BslIndexBuild.beforeCascade(timeoutMs, BslIndexBuild::bringUpToDate,
            left -> ProjectStateChecker.settleBeforeCascadeOrError(projectName, left, TOOL_NAME, nothingDeleted),
            "the check for BSL callers", nothingDeleted); //$NON-NLS-1$
    }

    /** Test seam for the caller-thread cascade settle. */
    protected DeleteMetadataService(ConsentRequester consentRequester, CascadeSettler cascadeSettler)
    {
        this(consentRequester, cascadeSettler, BmTransactions::forceExportToDisk,
            ProjectStateChecker::cascadeParticipants, DeleteRegistration::verifyRegistrationOnDisk);
    }

    /** Test seam for the cascade settle AND the post-refactoring export submission. */
    protected DeleteMetadataService(ConsentRequester consentRequester, CascadeSettler cascadeSettler,
        ExportSubmitter exportSubmitter)
    {
        this(consentRequester, cascadeSettler, exportSubmitter, ProjectStateChecker::cascadeParticipants,
            DeleteRegistration::verifyRegistrationOnDisk);
    }

    /** Test seam for everything above PLUS the cascade participant set the write scope declares. */
    protected DeleteMetadataService(ConsentRequester consentRequester, CascadeSettler cascadeSettler,
        ExportSubmitter exportSubmitter, CascadeParticipants cascadeParticipants)
    {
        this(consentRequester, cascadeSettler, exportSubmitter, cascadeParticipants,
            DeleteRegistration::verifyRegistrationOnDisk);
    }

    /** Test seam for the post-export on-disk registration check. */
    protected DeleteMetadataService(ConsentRequester consentRequester, CascadeSettler cascadeSettler,
        ExportSubmitter exportSubmitter, CascadeParticipants cascadeParticipants,
        RegistrationVerifier registrationVerifier)
    {
        this.consentRequester = consentRequester;
        this.cascadeSettler = cascadeSettler;
        this.exportSubmitter = exportSubmitter;
        this.cascadeParticipants = cascadeParticipants;
        this.registrationVerifier = registrationVerifier;
    }

    /**
     * Test seam: replaces the platform form-attribute delete.
     *
     * @param deleters answers the deleter, or {@code null} to simulate an unavailable service
     * @return this tool
     */
    public DeleteMetadataService withFormAttributeDeleters(Supplier<FormAttributeDeleter> deleters)
    {
        this.formAttributeDeleters = deleters;
        return this;
    }

    /**
     * Test seam: replaces the workspace removal of a deleted form's resource folder.
     *
     * @param cleanup schedules the removal and reports its outcome
     * @return this tool
     */
    public DeleteMetadataService withFormFolderCleanup(FormFolderCleanup cleanup)
    {
        this.formFolderCleanup = cleanup;
        return this;
    }

    /**
     * The mutation one delete branch performs once the gate has answered ALLOW. A dedicated type
     * rather than a bare {@code Supplier<String>} because it is load-bearing for the enforcement:
     * it is the ONE thing {@link #deleteWithConsent} invokes, and {@code
     * DeleteMetadataConsentSinglePointRatchetTest} reads the compiled classes - this one and every
     * class compiled inside it - to prove that nothing else reaches it, by call OR by method handle,
     * and that a callback nobody hands to the gate is not exempt from its walk. That turns "nothing is
     * written without ALLOW" into something checkable instead of something a reviewer has to re-read
     * every time a branch is added.
     */
    @FunctionalInterface
    public interface DeleteWrite
    {
        /**
         * Performs the branch's mutation.
         *
         * @return the branch's JSON result
         */
        String perform();
    }

    /**
     * Marks a {@link DeleteWrite} that admits the mutation itself, because it can still be refused after the consent:
     * a refactoring waits for the workspace first.
     */
    interface AdmitsItself
    {
    }

    /**
     * The tool's SINGLE authorization point: EVERY branch that can mutate - the generic mdclass
     * object / member, an owned form object, a form member, a predefined item and an XDTO package
     * member - asks here, and its write runs ONLY on ALLOW. "Did we ask before mutating?" is one
     * question for the whole tool instead of one per branch, which is what issue #331 asked for after
     * two branches were found writing with no gate at all; the branches that had their own
     * {@link DestructiveConsentGate#getInstance()} call were routed through here for the same reason
     * - a per-branch copy is a per-branch chance to forget.
     *
     * <p>Every branch resolves and validates its target BEFORE calling this, so a typo answers "not
     * found" without ever raising a destructive prompt, and the prompt names what is really removed.
     * The gate is the LAST check before the write and runs outside any transaction, because it may
     * block on a UI dialog.</p>
     *
     * @param preview what the user is being asked to authorize
     * @param write the mutation, invoked only when consent is granted
     * @return the mutation's result, or the refusal error
     */
    public String deleteWithConsent(ConsentPreview preview, DeleteWrite write)
    {
        DestructiveConsentGate.ConsentDecision decision;
        try (ConsentOperationBudget.Consent phase = ConsentOperationBudget.beginConsent())
        {
            decision = consentRequester.request(TOOL_NAME, preview);
        }
        if (decision != DestructiveConsentGate.ConsentDecision.ALLOW)
        {
            return ToolResult.error(DestructiveConsentGate.consentDeniedMessage(decision, TOOL_NAME)).toJson();
        }
        // The mutation boundary (I6): admitted atomically with the operation deadline, so a caller already told
        // that the delete timed out before this point is never followed by a delete that starts afterwards.
        if (!(write instanceof AdmitsItself))
        {
            ToolWaitBudget.beginMutation();
        }
        return write.perform();
    }

    public static final String TOOL_NAME = "delete_metadata"; //$NON-NLS-1$

    /** Input key: caller-side bound on the UI-thread delete work, in seconds. */
    public static final String KEY_TIMEOUT = "timeout"; //$NON-NLS-1$

    /** Input key: optional bounded wait for the project to become ready (#582); {@link WriteReadinessWait#KEY}. */
    public static final String KEY_WAIT_FOR_READY = "waitForReadySeconds"; //$NON-NLS-1$

    /** Input key: how long a waitForReadySeconds call waits for its job (#582); {@link WriteReadinessWait#KEY_WAIT_SECONDS}. */
    public static final String KEY_WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$

    /**
     * Default bound on UI-thread delete work. Clear the measured 301s legitimate refactoring,
     * while reserving preflight and both possible post-delete export waits. Work already started
     * in EDT cannot be preempted: a timeout must still report an uncertain mutation outcome.
     */
    public static final int DEFAULT_DELETE_TIMEOUT_SECONDS = MetadataCascadeBudget.DEFAULT_DELETE_TIMEOUT_SECONDS;

    /** Smallest accepted UI-thread delete bound, in seconds. */
    protected static final int MIN_DELETE_TIMEOUT_SECONDS = 60;

    /** Largest accepted UI-thread delete bound, in seconds, including post-work in its budget. */
    protected static final int MAX_DELETE_TIMEOUT_SECONDS = MetadataCascadeBudget.MAX_DELETE_TIMEOUT_SECONDS;

    /** Shared bound for derived-data drain and BM-model registration before an mdclass cascade. */
    static final long SETTLE_TIMEOUT_MS = MetadataCascadeBudget.PREFLIGHT_TIMEOUT_MS;

    /** Output key: title of the delete refactoring (preview). */
    protected static final String KEY_REFACTORING_TITLE = "refactoringTitle"; //$NON-NLS-1$

    /** Output key: metadata items the deletion would remove (preview). */
    protected static final String KEY_ITEMS = "items"; //$NON-NLS-1$

    /** Output key: whether the listed blocking references block the delete. */
    protected static final String KEY_BLOCKING = "blocking"; //$NON-NLS-1$

    /** Output value of 'action' for a preview-only response. */
    static final String VAL_PREVIEW = "preview"; //$NON-NLS-1$

    /** Output value of 'action' for an executed (performed) deletion. */
    static final String VAL_EXECUTED = "executed"; //$NON-NLS-1$

    /** FQN kind token / label for a form event handler. */
    static final String KEY_HANDLER = "handler"; //$NON-NLS-1$

    /** Label for a form member (non-handler). */
    static final String KEY_MEMBER = "member"; //$NON-NLS-1$

    /** Output key: refactoring problems that prohibit the delete but are not incoming references. */
    protected static final String KEY_PLATFORM_PROHIBITIONS = "platformProhibitions"; //$NON-NLS-1$

    /** Output key: count of platform prohibition problems. */
    protected static final String KEY_PLATFORM_PROHIBITIONS_COUNT = "platformProhibitionsCount"; //$NON-NLS-1$

    /** Optional partial-result key: whether the registering file reflects the forced delete. */
    protected static final String KEY_PERSISTED = "persisted"; //$NON-NLS-1$

    /** Optional partial-result key: project-relative path of the registering {@code .mdo}. */
    protected static final String KEY_REGISTERING_FILE = "registeringFile"; //$NON-NLS-1$

    /** Internal-to-post-barrier carrier, retained in output only for a partial result. */
    protected static final String KEY_REGISTERING_CONTAINER = "registeringContainer"; //$NON-NLS-1$

    protected BuildUtils.DiskExportState waitForRegistrationRetry(IProject project)
    {
        ToolWaitBudget.checkActive();
        return BuildUtils.waitForDiskExport(project, ToolWaitBudget.innerWaitMs(WriteExportBarrier.DEADLINE_MS));
    }

    /** A detached extInfo object's file as observed after the export barrier; EDT's save deletes it. */
    public enum DetachedFileState
    {
        /** Not on disk after the export. */
        REMOVED,
        /** Still on disk after the export: the result is partial. */
        STILL_PRESENT,
        /** The file could not be resolved or checked: the result is partial. */
        UNVERIFIED
    }

    /**
     * Removes a deleted form's resource folder off the UI thread (#763), in two halves that run on two
     * different threads: {@link #start} on the UI thread, inside the delete, only SCHEDULES a workspace
     * job, so nothing on that thread touches the workspace tree; {@link #await} in the bounded
     * post-delete worker waits for that job and reports what the disk shows, outside SWT/BM work.
     * <p>
     * The job is the one that removes the folder, not {@link #await}: a call that timed out never
     * reaches {@link #awaitDiskExport}, while its UI work still goes on to commit the model delete.
     */
    public interface FormFolderCleanup
    {
        /**
         * Schedules the removal of a deleted form's resource folder.
         *
         * @param project the owning project
         * @param folderRel the project-relative folder path
         * @param ownerFqn the deleted form's owner FQN, {@code null} when it could not be named
         * @param formName the deleted form's name, as the folder path spells it
         * @return the scheduled removal, or {@code null} when there is no such folder to remove
         */
        FolderRemoval start(IProject project, String folderRel, String ownerFqn, String formName);

        /**
         * Waits for a removal and answers what the disk shows.
         *
         * @param projectName the owning project
         * @param folderRel the project-relative folder path
         * @param removal what {@link #start} scheduled, or {@code null} when it scheduled nothing
         * @param mayJoin whether the original caller holds no scheduling rule that could block the job
         * @return the cleanup outcome
         */
        ResourceCleanup await(String projectName, String folderRel, FolderRemoval removal, boolean mayJoin);
    }

    /**
     * Reports a deleted form's folder removal before the export barrier, in the bounded post-delete worker.
     * <p>
     * Before the barrier rather than in {@link #refreshAfterExportAwait}, because a barrier that refuses
     * on a still-pending export returns without that step, and the internal members would then reach
     * the caller.
     * The original caller's scheduling-rule state travels to the worker: joining while that caller
     * holds a rule could block the removal job until the caller returns (#763).
     */
    @Override
    protected String awaitDiskExport(Map<String, String> params, String result, WriteScope scope)
    {
        boolean mayJoin = Job.getJobManager().currentRule() == null;
        String completed = ToolWaitBudget.call(TOOL_NAME + " post-delete", //$NON-NLS-1$
            MetadataCascadeBudget.deletePostMs(com.ditrix.edt.mcp.server.host.HostKind.current()),
            () -> {
                String removal = FormFolderRemoval.reportFormFolderRemoval(
                    JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME), result, formFolderCleanup, mayJoin);
                ToolWaitBudget.checkActive();
                return super.awaitDiskExport(params, removal, scope);
            }, scope.hasRecordedWriteOrExport());
        return DeleteExportReport.preserveBatchOutcome(params, result, scope.markErrorAfterRecordedWrite(completed));
    }

    @Override
    protected SharedRelease cascadeCall(Map<String, String> params)
    {
        return DeleteRequest.requiresCascade(params) ? BslIndexBuild.cascadeCall() : null;
    }

    @Override
    protected String beforeUiThreadOrError(Map<String, String> params)
    {
        return new DeleteRequest(this).beforeUiThreadOrError(params);
    }

    DeleteProject resolveDeleteProject(String projectName, String fqn)
    {
        ProjectContext context = resolveProjectAndScope(projectName, fqn);
        return new DeleteProject(context.project, context.scope, context.error, () -> preparationScope(context));
    }

    @Override
    protected String executeOnUiThread(Map<String, String> params)
    {
        return new DeleteRequest(this).executeOnUiThread(params);
    }

    @Override
    protected String refreshAfterExportAwait(Map<String, String> params, String result,
        boolean drainEstablished)
    {
        return new DeleteRegistration(this).refreshAfterExportAwait(params, result, drainEstablished);
    }

    /** Use the same cause selection as the other metadata writers. */
    static String failureMessage(Exception failure)
    {
        return unwrapCauseMessage(failure);
    }

}
