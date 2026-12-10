/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.io.ByteArrayInputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;


import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.WorkspaceJob;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import static com.ditrix.edt.mcp.server.utils.MetadataRegistration.directChildren;
import static com.ditrix.edt.mcp.server.utils.MetadataRegistration.directChildText;
import static com.ditrix.edt.mcp.server.utils.MetadataRegistration.simpleText;
import static com.ditrix.edt.mcp.server.utils.MetadataRegistration.elementName;
import com.ditrix.edt.mcp.server.utils.MetadataRegistration;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.form.model.AbstractDataPath;
import com._1c.g5.v8.dt.form.model.AbstractFormAttribute;
import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormAttributeAdditionalColumns;
import com._1c.g5.v8.dt.form.model.FormChoiceParameterLink;
import com._1c.g5.v8.dt.form.model.FormField;
import com._1c.g5.v8.dt.md.refactoring.core.IMdRefactoringService;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.PredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com._1c.g5.v8.dt.metadata.mdclass.XDTOPackage;
import com._1c.g5.v8.dt.platform.version.Version;
import com._1c.g5.v8.dt.refactoring.core.CleanReferenceProblem;
import com._1c.g5.v8.dt.refactoring.core.DeletionForbiddenProblem;
import com._1c.g5.v8.dt.refactoring.core.EditingForbiddenProblem;
import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com._1c.g5.v8.dt.refactoring.core.IRefactoringItem;
import com._1c.g5.v8.dt.refactoring.core.IRefactoringProblem;
import com._1c.g5.v8.dt.refactoring.core.RefactoringStatus;
import com._1c.g5.v8.dt.xdto.model.ObjectType;
import com._1c.g5.v8.dt.xdto.model.Package;
import com._1c.g5.v8.dt.xdto.model.Property;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.preferences.ToolParameterSettings;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool;
import com.ditrix.edt.mcp.server.tools.base.WriteScope;
import com.ditrix.edt.mcp.server.tools.base.WriteExportBarrier;
import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.ditrix.edt.mcp.server.tools.reference.MetadataReferenceService;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmObjectAddress;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.ConsentOperationBudget;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.FormAttributeDeletion;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormModelValidator;
import com.ditrix.edt.mcp.server.utils.FormStructureReader;
import com.ditrix.edt.mcp.server.utils.FormValidationException;
import com.ditrix.edt.mcp.server.utils.McpJobs;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataDeleteBatch;
import com.ditrix.edt.mcp.server.utils.MetadataPathResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataCascadeBudget;
import com.ditrix.edt.mcp.server.utils.WriteReadinessWait;
import com.ditrix.edt.mcp.server.utils.ToolWaitBudget;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.ReferencedTopObjects;
import com.ditrix.edt.mcp.server.utils.PersistedContents;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.SecureXml;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;
import com.ditrix.edt.mcp.server.utils.XdtoWriteException;
import com.ditrix.edt.mcp.server.utils.XdtoWriter;
import com.ditrix.edt.mcp.server.utils.WrittenObjectMarkers;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Deletes a metadata node (a top-level object or a subordinate member) addressed by a 1C full-name
 * FQN. A TOP-LEVEL object, and an mdclass MEMBER of one, goes through EDT's md-refactoring
 * service, which cascades the cleanup of every reference it CAN clean (BSL code, forms, other
 * metadata); one it cannot blocks the delete instead. A member living inside another object's own
 * content (an owned form object, a form member, an XDTO package member) is removed from that
 * container directly, with no CROSS-object cascade - only the owner's own pointers (a default-form
 * setting naming the deleted form) are cleaned.
 * Two-phase: a bare call previews the affected references; {@code confirm=true}
 * performs the delete. Replaces the former {@code delete_metadata_object}.
 */
public class DeleteMetadataTool extends AbstractMetadataWriteTool
{
    /**
     * A non-forced delete answers "is anything still referencing this?" from the Xtext index, and a
     * predefined-item delete does so even when the strict cascade settle is skipped. That index is
     * built in the NORMAL bucket, which EDT's "important" segment set excludes - so the model gate
     * could admit a delete whose reference check then runs against an index that is still being
     * built and reports a clean bill of health. This tool keeps the strict gate.
     */
    @Override
    protected boolean requiresFullDerivedData()
    {
        return true;
    }

    /** Bounded cascade settle seam; production delegates to {@link ProjectStateChecker}. */
    @FunctionalInterface
    interface CascadeSettler
    {
        String settle(String projectName, long timeoutMs);
    }

    /**
     * Queues one top object's {@code .mdo} export. A package-private SEAM: production delegates to
     * {@link BmTransactions#forceExportToDisk(IProject, String)}, while a unit test substitutes a
     * recorder to observe that the generic delete SUBMITS its export, and submits it AFTER the
     * refactoring performed - the ordering the export barrier depends on and cannot create by
     * itself.
     */
    @FunctionalInterface
    interface ExportSubmitter
    {
        /**
         * @param project the project owning the object
         * @param topObjectFqn the FQN of the top object whose {@code .mdo} to queue
         * @return whether the platform accepted a save task
         */
        boolean submit(IProject project, String topObjectFqn);
    }

    /**
     * Asks the destructive-consent gate. A package-private SEAM: the production default delegates to
     * {@link DestructiveConsentGate#getInstance()}, which stays a private static final singleton, while
     * a unit test substitutes a requester answering REJECT / TIMEOUT to prove the write never runs
     * (issue #331 / #295 review).
     */
    @FunctionalInterface
    interface ConsentRequester
    {
        /**
         * @param toolName the gated tool's name
         * @param preview what the user is being asked to authorize
         * @return the verdict
         */
        DestructiveConsentGate.ConsentDecision request(String toolName, ConsentPreview preview);
    }

    /**
     * Reads which projects take part in a cascade rooted at the target. A package-private SEAM: the
     * production default is {@link ProjectStateChecker#cascadeParticipants(IProject)}, which needs a
     * live workspace, while a unit test substitutes a fixed set so what a confirmed delete DECLARES
     * can be observed headlessly.
     */
    @FunctionalInterface
    interface CascadeParticipants
    {
        /**
         * @param base the project the cascade mutates
         * @return the other projects taking part; never {@code null}
         */
        List<IProject> of(IProject base);
    }

    /** Result of checking the registering {@code .mdo} after the export barrier. */
    enum RegistrationState
    {
        /** The registering file no longer contains the deleted node. */
        ABSENT,
        /** The registering file still contains the deleted node. */
        PRESENT,
        /** The registering file could not be read or its registration shape could not be resolved. */
        UNVERIFIABLE
    }

    /** Reads the registering {@code .mdo}; a package-private seam keeps the post-barrier result testable. */
    @FunctionalInterface
    interface RegistrationVerifier
    {
        RegistrationState verify(String projectName, String registeringFile,
            String registeringContainer, String targetFqn);
    }

    /**
     * Predicts and runs the delete of a form attribute or attribute column the way the form designer
     * does. A package-private SEAM: production is {@link FormAttributeDeletion} (EDT's own service and
     * collector); a unit test substitutes a fake.
     */
    interface FormAttributeDeleter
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
    private final CascadeSettler cascadeSettler;
    private final ExportSubmitter exportSubmitter;
    private final CascadeParticipants cascadeParticipants;
    private final RegistrationVerifier registrationVerifier;

    /** Resolves the attribute deleter; answers {@code null} when the platform service is unavailable. */
    private Supplier<FormAttributeDeleter> formAttributeDeleters = DeleteMetadataTool::platformFormAttributeDeleter;

    /** Removes a deleted form's resource folder off the UI thread; see {@link FormFolderCleanup}. */
    private FormFolderCleanup formFolderCleanup = new WorkspaceFormFolderCleanup();

    /** Production instance: consent goes to the real gate. */
    public DeleteMetadataTool()
    {
        this((tool, preview) -> DestructiveConsentGate.getInstance().requireConsent(tool, preview),
            (projectName, timeoutMs) -> ProjectStateChecker.settleBeforeCascadeOrError(projectName,
                timeoutMs, NAME, "Nothing was deleted."), //$NON-NLS-1$
            BmTransactions::forceExportToDisk, ProjectStateChecker::cascadeParticipants,
            DeleteMetadataTool::verifyRegistrationOnDisk);
    }

    /**
     * Test seam constructor.
     *
     * @param consentRequester the consent source to use instead of the singleton gate
     */
    DeleteMetadataTool(ConsentRequester consentRequester)
    {
        this(consentRequester,
            (projectName, timeoutMs) -> ProjectStateChecker.settleBeforeCascadeOrError(projectName,
                timeoutMs, NAME, "Nothing was deleted."), //$NON-NLS-1$
            BmTransactions::forceExportToDisk, ProjectStateChecker::cascadeParticipants,
            DeleteMetadataTool::verifyRegistrationOnDisk);
    }

    /** Test seam for the caller-thread cascade settle. */
    DeleteMetadataTool(ConsentRequester consentRequester, CascadeSettler cascadeSettler)
    {
        this(consentRequester, cascadeSettler, BmTransactions::forceExportToDisk,
            ProjectStateChecker::cascadeParticipants, DeleteMetadataTool::verifyRegistrationOnDisk);
    }

    /** Test seam for the cascade settle AND the post-refactoring export submission. */
    DeleteMetadataTool(ConsentRequester consentRequester, CascadeSettler cascadeSettler,
        ExportSubmitter exportSubmitter)
    {
        this(consentRequester, cascadeSettler, exportSubmitter, ProjectStateChecker::cascadeParticipants,
            DeleteMetadataTool::verifyRegistrationOnDisk);
    }

    /** Test seam for everything above PLUS the cascade participant set the write scope declares. */
    DeleteMetadataTool(ConsentRequester consentRequester, CascadeSettler cascadeSettler,
        ExportSubmitter exportSubmitter, CascadeParticipants cascadeParticipants)
    {
        this(consentRequester, cascadeSettler, exportSubmitter, cascadeParticipants,
            DeleteMetadataTool::verifyRegistrationOnDisk);
    }

    /** Test seam for the post-export on-disk registration check. */
    DeleteMetadataTool(ConsentRequester consentRequester, CascadeSettler cascadeSettler,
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
    DeleteMetadataTool withFormAttributeDeleters(Supplier<FormAttributeDeleter> deleters)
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
    DeleteMetadataTool withFormFolderCleanup(FormFolderCleanup cleanup)
    {
        this.formFolderCleanup = cleanup;
        return this;
    }

    /** The production deleter: EDT's designer delete, items bound to the attribute included. */
    private static FormAttributeDeleter platformFormAttributeDeleter()
    {
        Activator activator = Activator.getDefault();
        FormAttributeDeletion deletion = activator == null ? null : activator.getFormAttributeDeletion();
        if (deletion == null)
        {
            return null;
        }
        return new FormAttributeDeleter()
        {
            @Override
            public FormAttributeDeletion.Plan plan(EObject formModel, EObject attribute)
            {
                return deletion.plan(formModel, attribute);
            }

            @Override
            public void delete(IBmTransaction tx, EObject attribute)
            {
                deletion.delete(tx, attribute);
            }
        };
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
    interface DeleteWrite
    {
        /**
         * Performs the branch's mutation.
         *
         * @return the branch's JSON result
         */
        String perform();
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
    String deleteWithConsent(ConsentPreview preview, DeleteWrite write)
    {
        DestructiveConsentGate.ConsentDecision decision;
        try (ConsentOperationBudget.Consent phase = ConsentOperationBudget.beginConsent())
        {
            decision = consentRequester.request(NAME, preview);
        }
        if (decision != DestructiveConsentGate.ConsentDecision.ALLOW)
        {
            return ToolResult.error(DestructiveConsentGate.consentDeniedMessage(decision, NAME)).toJson();
        }
        // The mutation boundary (I6): admitted atomically with the operation deadline, so a caller already told
        // that the delete timed out before this point is never followed by a delete that starts afterwards.
        ToolWaitBudget.beginMutation();
        return write.perform();
    }

    public static final String NAME = "delete_metadata"; //$NON-NLS-1$

    /** Input key: caller-side bound on the UI-thread delete work, in seconds. */
    static final String KEY_TIMEOUT = "timeout"; //$NON-NLS-1$

    /** Input key: optional bounded wait for the project to become ready (#582); {@link WriteReadinessWait#KEY}. */
    static final String KEY_WAIT_FOR_READY = "waitForReadySeconds"; //$NON-NLS-1$

    /** Input key: how long a waitForReadySeconds call waits for its job (#582); {@link WriteReadinessWait#KEY_WAIT_SECONDS}. */
    static final String KEY_WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$

    /**
     * Default bound on UI-thread delete work. Clear the measured 301s legitimate refactoring,
     * while reserving preflight and both possible post-delete export waits. Work already started
     * in EDT cannot be preempted: a timeout must still report an uncertain mutation outcome.
     */
    static final int DEFAULT_DELETE_TIMEOUT_SECONDS = MetadataCascadeBudget.DEFAULT_DELETE_TIMEOUT_SECONDS;

    /** Smallest accepted UI-thread delete bound, in seconds. */
    private static final int MIN_DELETE_TIMEOUT_SECONDS = 60;

    /** Largest accepted UI-thread delete bound, in seconds, including post-work in its budget. */
    private static final int MAX_DELETE_TIMEOUT_SECONDS = MetadataCascadeBudget.MAX_DELETE_TIMEOUT_SECONDS;

    /** Shared bound for derived-data drain and BM-model registration before an mdclass cascade. */
    private static final long SETTLE_TIMEOUT_MS = MetadataCascadeBudget.PREFLIGHT_TIMEOUT_MS;

    /** Output key: title of the delete refactoring (preview). */
    private static final String KEY_REFACTORING_TITLE = "refactoringTitle"; //$NON-NLS-1$

    /** Output key: metadata items the deletion would remove (preview). */
    private static final String KEY_ITEMS = "items"; //$NON-NLS-1$

    /** Output key: whether the listed blocking references block the delete. */
    private static final String KEY_BLOCKING = "blocking"; //$NON-NLS-1$

    /** Output value of 'action' for a preview-only response. */
    private static final String VAL_PREVIEW = "preview"; //$NON-NLS-1$

    /** Output value of 'action' for an executed (performed) deletion. */
    private static final String VAL_EXECUTED = "executed"; //$NON-NLS-1$

    /** FQN kind token / label for a form event handler. */
    private static final String KEY_HANDLER = "handler"; //$NON-NLS-1$

    /** Label for a form member (non-handler). */
    private static final String KEY_MEMBER = "member"; //$NON-NLS-1$

    /** Output key: refactoring problems that prohibit the delete but are not incoming references. */
    private static final String KEY_PLATFORM_PROHIBITIONS = "platformProhibitions"; //$NON-NLS-1$

    /** Output key: count of platform prohibition problems. */
    private static final String KEY_PLATFORM_PROHIBITIONS_COUNT = "platformProhibitionsCount"; //$NON-NLS-1$

    /** Optional partial-result key: whether the registering file reflects the forced delete. */
    private static final String KEY_PERSISTED = "persisted"; //$NON-NLS-1$

    /** Optional partial-result key: project-relative path of the registering {@code .mdo}. */
    private static final String KEY_REGISTERING_FILE = "registeringFile"; //$NON-NLS-1$

    /** Internal-to-post-barrier carrier, retained in output only for a partial result. */
    private static final String KEY_REGISTERING_CONTAINER = "registeringContainer"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Delete a metadata object or member (FQN-addressed). DESTRUCTIVE and CASCADING: on the " //$NON-NLS-1$
            + "md-refactoring path EDT cleans the REFERENCES to the deleted object across BSL, forms " //$NON-NLS-1$
            + "and metadata - the referring objects themselves are NOT deleted. Two-phase: call once " //$NON-NLS-1$
            + "WITHOUT confirm to preview what will be removed, then again with confirm=true to apply. A " //$NON-NLS-1$
            + "reference EDT cannot auto-clean leaves the delete BLOCKED and lists the referring " //$NON-NLS-1$
            + "objects; an EDT platform prohibition is listed separately and also blocks. force=true " //$NON-NLS-1$
            + "overrides either block and leaves only genuine incoming references dangling, but never " //$NON-NLS-1$
            + "vendor support: a delete touching an object whose support rule forbids changes is " //$NON-NLS-1$
            + "refused. EXCEPTION - an owned FORM object, a FORM " //$NON-NLS-1$
            + "member or an XDTO package member is removed straight from its container: nothing else " //$NON-NLS-1$
            + "blocks it (force is ignored) and no cross-object cascade runs, so references from elsewhere (a " //$NON-NLS-1$
            + "button's command, an XDTO type) are left broken - re-check with " //$NON-NLS-1$
            + "get_metadata_details (find_references takes TOP-level FQNs only, not these members). " //$NON-NLS-1$
            + "Pass exactly one of fqn or operations: operations deletes members of one form atomically; " //$NON-NLS-1$
            + "preview the complete batch before confirming. With waitForReadySeconds the call may return a " //$NON-NLS-1$
            + "jobId: poll get_job_status and do not repeat the delete while it runs. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('delete_metadata')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        String schema = JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project name (required).", true) //$NON-NLS-1$
            .stringProperty("fqn", //$NON-NLS-1$
                "Full-name FQN of the node to delete (pass exactly one of fqn or operations), e.g. 'Catalog.Products' or " //$NON-NLS-1$
                + "'Document.SalesOrder.Attribute.Amount' (type / kind tokens may be English or " //$NON-NLS-1$
                + "Russian; the Name parts are the programmatic Name, not the synonym).") //$NON-NLS-1$
            .objectArrayProperty(MetadataDeleteBatch.OPERATIONS,
                "Atomic batch of {action:'delete', fqn:'...'} operations on ONE form's items, commands, "
                + "parameters or handlers. Call without confirm to preview, then confirm=true. "
                + "Attributes/columns, force=true and timeout are unsupported; unknown fields are refused.")
            .booleanProperty(MetadataDeleteBatch.ATOMIC, "Batch only: must be true (default). Model all-or-nothing; disk export is separate.")
            .booleanProperty("confirm", //$NON-NLS-1$
                "true = execute the deletion; default false = preview only.") //$NON-NLS-1$
            .stringProperty("expectedHash", //$NON-NLS-1$
                "Optional form-attribute/column scope guard: pass the preview's contentHash on confirm=true; " //$NON-NLS-1$
                + "a changed scope refuses without writing. Omit to use the current scope. Ignored for other targets.") //$NON-NLS-1$
            .booleanProperty("force", //$NON-NLS-1$
                "true = delete despite incoming references the refactoring cannot auto-clean or " //$NON-NLS-1$
                + "platform prohibitions (only the incoming references are left dangling); never " //$NON-NLS-1$
                + "overrides a vendor-support lock. Default " //$NON-NLS-1$
                + "false = on confirm=true either condition BLOCKS deletion and is listed under its " //$NON-NLS-1$
                + "own output fields (independent of 'confirm', which is the preview gate).") //$NON-NLS-1$
            .integerProperty(KEY_WAIT_FOR_READY,
                "Optional: wait up to this many seconds (0.." + MetadataCascadeBudget.MAX_READY_WAIT_SECONDS //$NON-NLS-1$
                + ") for the project to stop restarting/building before the delete, instead of refusing at once. " //$NON-NLS-1$
                + "Positive runs the call as a background job (see waitSeconds); still not ready then: refused, " //$NON-NLS-1$
                + "nothing changed. Default 0 = synchronous.") //$NON-NLS-1$
            .integerProperty(KEY_WAIT_SECONDS,
                "Only with waitForReadySeconds > 0: how long this call waits for the job (0.." //$NON-NLS-1$
                + WriteReadinessWait.MAX_WAIT_SECONDS + ", default " + WriteReadinessWait.DEFAULT_WAIT_SECONDS //$NON-NLS-1$
                + "). Finished in time: the final answer; otherwise jobId to poll with get_job_status.") //$NON-NLS-1$
            .integerProperty(KEY_TIMEOUT,
                "How long to wait for the UI-thread delete work, in seconds (default " //$NON-NLS-1$
                + DEFAULT_DELETE_TIMEOUT_SECONDS + ", clamped to " + MIN_DELETE_TIMEOUT_SECONDS //$NON-NLS-1$
                + ".." + MAX_DELETE_TIMEOUT_SECONDS + "). On expiry the call fails, but EDT may " //$NON-NLS-1$ //$NON-NLS-2$
                + "still finish a confirm=true delete, so verify the model before retrying. Does " //$NON-NLS-1$
                + "not cover the pre-flight cascade settle (a separate 60s bound) or consent " //$NON-NLS-1$
                + "(up to 55s for the prompt, plus its probe).") //$NON-NLS-1$
            .build();
        JsonObject object = JsonParser.parseString(schema).getAsJsonObject();
        JsonObject operations = object.getAsJsonObject("properties").getAsJsonObject(MetadataDeleteBatch.OPERATIONS);
        operations.addProperty("minItems", 1);
        operations.addProperty("maxItems", MetadataDeleteBatch.MAX_OPERATIONS);
        JsonObject item = JsonParser.parseString(JsonSchemaBuilder.object()
            .enumProperty("action", "Operation to perform", true, "delete")
            .stringProperty("fqn", "Form member address", true).build()).getAsJsonObject();
        item.addProperty("additionalProperties", false);
        operations.add("items", item);
        return GsonProvider.toJson(object);
    }

    @Override
    protected String validateRequest(Map<String, String> params)
    {
        if (params.containsKey(MetadataDeleteBatch.OPERATIONS))
        {
            MetadataDeleteBatch batch = MetadataDeleteBatch.parse(params);
            return batch.errors.isEmpty() ? null : batch.refusal();
        }
        String waitError = WriteReadinessWait.invalidMessage(params, MetadataCascadeBudget.MAX_READY_WAIT_SECONDS);
        if (waitError == null && params.containsKey(KEY_WAIT_SECONDS))
        {
            waitError = WriteReadinessWait.waitSecondsInvalidMessage(params, MetadataCascadeBudget.MAX_READY_WAIT_SECONDS);
        }
        if (waitError != null)
        {
            return ToolResult.error(waitError).toJson();
        }
        String fqn = JsonUtils.extractStringArgument(params, "fqn"); //$NON-NLS-1$
        if (fqn == null || fqn.isBlank())
        {
            return ToolResult.error("fqn or operations is required: pass exactly one of them (fqn for one node, " //$NON-NLS-1$
                + "operations for an atomic batch of one form's members). " //$NON-NLS-1$
                + "Use get_metadata_objects to find an object's FQN.").toJson(); //$NON-NLS-1$
        }
        return params.containsKey("atomic")
            ? ToolResult.error("atomic is only supported with operations. Omit atomic for a single fqn.").toJson() : null;
    }

    @Override
    protected boolean reportsWrittenObjectMarkers(Map<String, String> params)
    {
        return params.containsKey(MetadataDeleteBatch.OPERATIONS);
    }

    @Override
    protected long waitForReadyMs(Map<String, String> params)
    {
        return readyWaitSeconds(params) * 1000L;
    }

    /** A preview never writes: its job never commits and stays abandonable throughout. */
    @Override
    protected boolean mutatingCall(Map<String, String> params)
    {
        return JsonUtils.extractBooleanArgument(params, "confirm", false); //$NON-NLS-1$
    }

    /** The delete's target for a job's accepted message: the fqn, or the batch size. */
    @Override
    protected String jobTarget(Map<String, String> params)
    {
        String what = params.containsKey(MetadataDeleteBatch.OPERATIONS) ? "an operations batch" //$NON-NLS-1$
            : params.get("fqn"); //$NON-NLS-1$
        return what == null ? null
            : what + (JsonUtils.extractBooleanArgument(params, "confirm", false) ? ", confirm" : ", preview"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** The readiness deadline plus every phase a synchronous delete with this bound may take (#582). */
    @Override
    protected long jobBudgetMs(Map<String, String> params)
    {
        return MetadataCascadeBudget.jobBudgetMs(readyWaitSeconds(params),
            (int)(resolveDeleteTimeoutMs(params) / 1000L));
    }

    /** The validated {@code waitForReadySeconds}, {@code 0} when omitted (or invalid, which validation refused). */
    static int readyWaitSeconds(Map<String, String> params)
    {
        if (JsonUtils.extractStringArgument(params, KEY_WAIT_FOR_READY) == null)
        {
            return 0;
        }
        Integer seconds = WriteReadinessWait.requestedSeconds(params, MetadataCascadeBudget.MAX_READY_WAIT_SECONDS);
        return seconds == null ? 0 : seconds.intValue();
    }

    @Override
    protected long uiThreadBoundMs(Map<String, String> params)
    {
        return resolveDeleteTimeoutMs(params);
    }

    @Override
    protected ConsentOperationBudget consentOperationBudget(Map<String, String> params)
    {
        return JsonUtils.extractBooleanArgument(params, "confirm", false) //$NON-NLS-1$
                ? new ConsentOperationBudget(resolveDeleteTimeoutMs(params),
                    com.ditrix.edt.mcp.server.HostKind.current()) : null;
    }

    /**
     * The answer to an operation phase that did not complete, as the base gives it ({@link #boundedOutcomeError}):
     * package-visible so the admission matrix drives the real classification of this tool.
     */
    String operationOutcomeError(Map<String, String> params, long timeoutMs, BoundedJob.Outcome outcome,
        WriteScope scope, BoundedJob.CallEvidence call, ConsentOperationBudget budget)
    {
        return boundedOutcomeError(params, timeoutMs, outcome, scope, call, budget);
    }

    /** A preview cannot mutate, even when its non-preemptible UI work remains in flight. */
    @Override
    protected boolean uiThreadBoundOutcomeMayHaveMutated(Map<String, String> params,
        BoundedJob.Outcome outcome)
    {
        boolean confirm = JsonUtils.extractBooleanArgument(params, "confirm", false); //$NON-NLS-1$
        return confirm && super.uiThreadBoundOutcomeMayHaveMutated(params, outcome);
    }

    @Override
    protected String uiThreadBoundError(Map<String, String> params, long timeoutMs,
        BoundedJob.Outcome outcome)
    {
        boolean confirm = JsonUtils.extractBooleanArgument(params, "confirm", false); //$NON-NLS-1$
        if (params.containsKey(MetadataDeleteBatch.OPERATIONS))
        {
            return batchBoundedOutcomeError(confirm, timeoutMs, outcome);
        }
        String fqn = JsonUtils.extractStringArgument(params, "fqn"); //$NON-NLS-1$
        return boundedOutcomeError(fqn, confirm, timeoutMs, outcome);
    }

    /**
     * Every answer of an {@code operations} batch passes here last (#582): the failure facts
     * {@code failedOperation} and {@code retry} are computed once, from the final answer's mutation evidence.
     */
    @Override
    protected String finishAnswer(Map<String, String> params, String answer)
    {
        return params.containsKey(MetadataDeleteBatch.OPERATIONS) ? MetadataDeleteBatch.finishFailure(answer) : answer;
    }

    /**
     * Resolves the UI-thread delete bound for this call: the explicit {@code timeout} argument when
     * given, otherwise the configured per-tool default, clamped to the accepted range.
     *
     * @param params the raw tool arguments
     * @return the bound in milliseconds
     */
    static long resolveDeleteTimeoutMs(Map<String, String> params)
    {
        int configuredDefault = ToolParameterSettings.getInstance()
            .getParameterValue(NAME, KEY_TIMEOUT, DEFAULT_DELETE_TIMEOUT_SECONDS);
        int seconds = JsonUtils.extractIntArgument(params, KEY_TIMEOUT, configuredDefault);
        return clampTimeoutSeconds(seconds) * 1000L;
    }

    /**
     * Clamps a delete bound to the range chosen for a non-preemptible cascade.
     *
     * @param seconds the requested bound in seconds
     * @return the accepted bound in seconds
     */
    static int clampTimeoutSeconds(int seconds)
    {
        if (seconds < MIN_DELETE_TIMEOUT_SECONDS)
        {
            return MIN_DELETE_TIMEOUT_SECONDS;
        }
        return Math.min(seconds, MAX_DELETE_TIMEOUT_SECONDS);
    }

    /**
     * Translates every non-completed bounded outcome without requiring a live workbench.
     * <p>
     * Package-visible so the unit test can pin the safety-critical distinction between a queued
     * delete our cancellation kept from starting and UI work that may still finish after the caller
     * stopped waiting.
     *
     * @param fqn the requested delete target
     * @param confirm whether this call could mutate the model
     * @param timeoutMs the configured caller-side bound
     * @param outcome the bounded-job outcome
     * @return the actionable error JSON
     */
    static String boundedOutcomeError(String fqn, boolean confirm, long timeoutMs,
        BoundedJob.Outcome outcome)
    {
        String target = fqn == null || fqn.isEmpty() ? "<missing fqn>" : fqn; //$NON-NLS-1$
        return boundedOutcomeError("'" + target + "'", "call get_metadata_details on '" + target //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "'; for a top-level target, also call get_metadata_objects for its metadata type.", //$NON-NLS-1$
            confirm, timeoutMs, outcome);
    }

    /** {@link #boundedOutcomeError(String, boolean, long, BoundedJob.Outcome)} of an {@code operations} batch. */
    static String batchBoundedOutcomeError(boolean confirm, long timeoutMs, BoundedJob.Outcome outcome)
    {
        return boundedOutcomeError("the operations batch", "read back every target of the batch with " //$NON-NLS-1$ //$NON-NLS-2$
            + "get_metadata_details and inspect Form.form.", confirm, timeoutMs, outcome); //$NON-NLS-1$
    }

    private static String boundedOutcomeError(String subject, String inspect, boolean confirm, long timeoutMs,
        BoundedJob.Outcome outcome)
    {
        long seconds = Math.max(1L, Math.round(timeoutMs / 1000.0));
        switch (outcome)
        {
        case TIMED_OUT:
            return inFlightBoundError("Deleting " + subject + " did not finish within " + seconds //$NON-NLS-1$ //$NON-NLS-2$
                + secondsSuffix(seconds) + ".", inspect, confirm, seconds); //$NON-NLS-1$
        case TIMED_OUT_BEFORE_START:
            return ToolResult.error("Deleting " + subject + " did not START within " + seconds //$NON-NLS-1$ //$NON-NLS-2$
                + secondsSuffix(seconds) + ": the deadline elapsed while its UI-thread work was " //$NON-NLS-1$
                + "still queued, and cancelling it kept it from starting. NOTHING was deleted and " //$NON-NLS-1$
                + "the model is untouched - no check or cleanup is needed. Retry when EDT's job " //$NON-NLS-1$
                + "scheduler is less busy, or " + largerTimeoutAdvice(seconds)).toJson(); //$NON-NLS-1$
        case INTERRUPTED:
            return inFlightBoundError("Waiting for the deletion of " + subject //$NON-NLS-1$
                + " was interrupted after " + seconds + secondsSuffix(seconds) + ".", //$NON-NLS-1$ //$NON-NLS-2$
                inspect, confirm, seconds);
        case NOT_RUN:
            return ToolResult.error("The delete request for " + subject + " was cancelled before " //$NON-NLS-1$ //$NON-NLS-2$
                + "its UI-thread work started, so NOTHING was deleted and the model is untouched - " //$NON-NLS-1$
                + "no check or cleanup is needed. Retry; if it keeps happening, EDT is shutting " //$NON-NLS-1$
                + "down or another operation is cancelling background jobs.").toJson(); //$NON-NLS-1$
        case COMPLETED:
        default:
            return ToolResult.error("The deletion of " + subject + " ended in an unrecognised " //$NON-NLS-1$ //$NON-NLS-2$
                + "bounded state (" + outcome + "). Before retrying, " + inspect).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /** A running preview is harmless; a running confirmed delete must be treated as possibly applied. */
    private static String inFlightBoundError(String prefix, String inspect, boolean confirm, long seconds)
    {
        if (!confirm)
        {
            return ToolResult.error(prefix + " This was a PREVIEW (confirm=false), which never " //$NON-NLS-1$
                + "writes: nothing was deleted and the model is unchanged. EDT may still finish " //$NON-NLS-1$
                + "computing the preview, but it cannot apply the deletion. Retry later, or " //$NON-NLS-1$
                + largerTimeoutAdvice(seconds)).toJson();
        }
        // The caller adds uncertainty only from its admission record; this formatter supplies recovery advice.
        return ToolResult.error(prefix + " Before retrying, " + inspect + " " //$NON-NLS-1$ //$NON-NLS-2$
            + largerTimeoutAdvice(seconds)).toJson();
    }

    /** Grammar helper for error messages that name the configured bound. */
    private static String secondsSuffix(long seconds)
    {
        return seconds == 1L ? " second" : " seconds"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The actionable lever, without recommending a value above the accepted maximum. */
    private static String largerTimeoutAdvice(long seconds)
    {
        if (seconds >= MAX_DELETE_TIMEOUT_SECONDS)
        {
            return "this is already the largest accepted '" + KEY_TIMEOUT + "', so check for a " //$NON-NLS-1$ //$NON-NLS-2$
                + "stuck build or another EDT operation holding the workspace."; //$NON-NLS-1$
        }
        return "pass a larger '" + KEY_TIMEOUT + "' (seconds, up to " //$NON-NLS-1$ //$NON-NLS-2$
            + MAX_DELETE_TIMEOUT_SECONDS + ") or raise the default in Preferences > MCP Server > " //$NON-NLS-1$ //$NON-NLS-2$
            + "Tools > " + NAME + "."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Override
    public String getOutputSchema()
    {
        return WrittenObjectMarkers.declareOutput(JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the request succeeded", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("jobId", "Background job of a waitForReadySeconds call; poll get_job_status") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("status", "Job status when the call returned before the job ended ('running'): " //$NON-NLS-1$ //$NON-NLS-2$
                + "accepted, nothing reported changed yet") //$NON-NLS-1$
            .stringProperty("blockingJobId", "A refused waitForReadySeconds call: the other job that holds the " //$NON-NLS-1$ //$NON-NLS-2$
                + "project (not this call's job; repeat this call after it ends)") //$NON-NLS-1$
            .stringProperty(McpKeys.ACTION, "Either 'preview', 'executed' or 'blocked'") //$NON-NLS-1$
            .stringProperty("fqn", "FQN of the node targeted for deletion") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("contentHash", "Form-attribute/column preview token; pass as expectedHash on confirm") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(KEY_REFACTORING_TITLE, "Title of the delete refactoring (preview)") //$NON-NLS-1$
            .objectArrayProperty(KEY_ITEMS, "Metadata items the deletion would remove (preview)") //$NON-NLS-1$
            .booleanProperty(KEY_BLOCKING, "Whether blockingReferences or platformProhibitions BLOCK " //$NON-NLS-1$
                + "the delete; a confirm=true delete is refused unless force=true, and always when a " //$NON-NLS-1$
                + "prohibition is a vendor-support lock") //$NON-NLS-1$
            .objectArrayProperty("blockingReferences", "Genuine incoming references, represented only " //$NON-NLS-1$ //$NON-NLS-2$
                + "by EDT CleanReferenceProblem entries, that the refactoring cannot auto-clean: listed " //$NON-NLS-1$
                + "in the preview, the reason a delete is refused (action='blocked'), or left dangling " //$NON-NLS-1$
                + "when force=true (action='executed')") //$NON-NLS-1$
            .integerProperty("blockingReferencesCount", "Count of blocking references") //$NON-NLS-1$ //$NON-NLS-2$
            .objectArrayProperty("affectedReferences", "Deprecated alias of blockingReferences (the " //$NON-NLS-1$ //$NON-NLS-2$
                + "same list), kept for one release for wire compatibility") //$NON-NLS-1$
            .integerProperty("affectedReferencesCount", "Deprecated alias of blockingReferencesCount " //$NON-NLS-1$ //$NON-NLS-2$
                + "(the same count), kept for one release for wire compatibility") //$NON-NLS-1$
            .objectArrayProperty(KEY_PLATFORM_PROHIBITIONS, "EDT refactoring problems other than " //$NON-NLS-1$
                + "CleanReferenceProblem: platform prohibitions, not incoming references; an entry " //$NON-NLS-1$
                + "with supportLock=true is a vendor-support lock, which force does not override") //$NON-NLS-1$
            .integerProperty(KEY_PLATFORM_PROHIBITIONS_COUNT, "Count of platform prohibitions") //$NON-NLS-1$
            .booleanProperty("forced", "Whether the delete was forced past a reference or platform block") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty(KEY_PERSISTED, "Present and false only for a partial result: the model deletion " //$NON-NLS-1$
                + "completed, but a forced delete's registering .mdo is still stale or unverified after the " //$NON-NLS-1$
                + "export wait, a form member's export could not be queued, or a detached form-attribute " //$NON-NLS-1$
                + "file is still on disk or unverified after it") //$NON-NLS-1$
            .stringProperty(KEY_REGISTERING_FILE, "Project-relative .mdo path that still registers the " //$NON-NLS-1$
                + "deleted node or could not be verified (partial forced-delete result only)") //$NON-NLS-1$
            .stringProperty(KEY_REGISTERING_CONTAINER, "FQN of the object serialized in registeringFile " //$NON-NLS-1$
                + "(partial forced-delete result only)") //$NON-NLS-1$
            .stringProperty(McpKeys.MESSAGE, "Human-readable description of the result") //$NON-NLS-1$
            .stringArrayProperty(WriteScope.RESULT_MEMBER, WriteScope.OUTPUT_SCHEMA_DESCRIPTION)
            .booleanProperty("atomic", "Batch model transaction is all-or-nothing; disk export is separate")
            .integerArrayProperty("applied", "Zero-based committed operation indexes; empty for a preview/refusal/rollback")
            .integerArrayProperty("possibleApplied", "Indexes with an unknown outcome; inspect before retrying")
            .objectArrayProperty("errors", "All independent preflight errors with operationIndex, reason and error")
            .integerProperty("failedOperationIndex", "First failed operation, zero-based")
            .objectProperty("failedOperation", "Batch failure: {index (zero-based, -1 = not one operation), "
                + "action, fqn, reason, message}")
            .objectProperty("retry", "Batch failure: {safe, instruction}; safe only when nothing may be applied")
            .booleanProperty("committed", "Whether the complete batch committed to the model")
            .booleanProperty("rollbackPerformed", "Whether a failing task rolled back the batch")
            .stringProperty("rollbackState", "unknown for an opaque transaction failure; notPerformed for a known commit")
            .booleanProperty("exportSubmitted", "Whether the form export was queued; not proof of correct bytes")
            .stringProperty("persistenceState", "Batch export state, separate from model commit")
            .stringProperty("remainingState", "What the batch left in the project")
            .stringProperty("safeRetry", "Instructions for a safe retry"))
            .build();
    }

    @Override
    protected String beforeUiThreadOrError(Map<String, String> params)
    {
        if (params.containsKey(MetadataDeleteBatch.OPERATIONS))
        {
            return null;
        }
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String fqn = JsonUtils.extractStringArgument(params, "fqn"); //$NON-NLS-1$
        if (projectName == null || projectName.isEmpty() || fqn == null || fqn.isEmpty())
        {
            return null;
        }

        String normFqn = MetadataTypeUtils.normalizeFqn(fqn);
        try
        {
            if (FormElementWriter.parse(normFqn) != null
                || FormElementWriter.parseOwnedFormObject(normFqn) != null
                || XdtoWriter.parseMemberRef(normFqn) != null
                || PredefinedWriter.parseRef(normFqn) != null)
            {
                return null;
            }
        }
        catch (RuntimeException e)
        {
            // Preserve the existing UI-thread validation/error path for a malformed specialized FQN.
            return null;
        }
        return ToolWaitBudget.call(NAME + " preflight", SETTLE_TIMEOUT_MS, //$NON-NLS-1$
            () -> cascadeSettler.settle(projectName, ToolWaitBudget.innerWaitMs(MetadataCascadeBudget.SETTLE_WAIT_MS)),
            false);
    }

    /** Vendor support is checked when the context is resolved (issue #642). */
    @Override
    protected VendorSupportGuard.Intent writeIntent()
    {
        return VendorSupportGuard.Intent.DELETE;
    }

    @Override
    protected String executeOnUiThread(Map<String, String> params)
    {
        if (params.containsKey("operations"))
        {
            return deleteFormBatch(params);
        }
        String err = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, "fqn"); //$NON-NLS-1$
        if (err != null)
        {
            return err;
        }
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String fqn = JsonUtils.extractStringArgument(params, "fqn"); //$NON-NLS-1$
        boolean confirm = JsonUtils.extractBooleanArgument(params, "confirm", false); //$NON-NLS-1$
        if (!confirm)
        {
            // A preview writes nothing, on every branch - the flag IS the gate. Said once, here,
            // and safe against being wrong: an actual write record always beats it.
            WriteScope.recordNothingQueued();
        }
        boolean force = JsonUtils.extractBooleanArgument(params, "force", false); //$NON-NLS-1$
        String expectedHash = JsonUtils.extractStringArgument(params, "expectedHash"); //$NON-NLS-1$

        // Normalized BEFORE the context is resolved, because the FQN goes IN: the specialized
        // deletes below (predefined item, XDTO member) return before the generic path that
        // appends the addressing hint, so a type this project kind cannot hold was reported as a
        // missing local owner - sending the caller to look for something that can never be here
        // (issue #309).
        String normFqn = MetadataTypeUtils.normalizeFqn(fqn);
        // Validate subsystem chain requests before context resolution can run the tolerant support
        // lookup - by the one rule modify_metadata applies too, whether or not the address parses as a
        // chain (Subsystem.A..Subsystem.B, Subsystem.A.Catalog.B; issue #897).
        String malformed = SubsystemUtils.malformedChainError(normFqn);
        if (malformed != null)
        {
            return ToolResult.error(malformed + " Nothing was deleted.").toJson(); //$NON-NLS-1$
        }
        ProjectContext ctx = resolveProjectAndScope(projectName, normFqn);
        if (ctx.hasError())
        {
            return ctx.error;
        }

        // A FQN addressing a FORM member (item / attribute / command / handler) is handled by a
        // dedicated branch: form members live on the editable Form content model (a cross-model hop),
        // not the mdclass tree, and are removed directly (the md-refactoring service is mdclass-only).
        FormElementWriter.FormMemberRef formRef = FormElementWriter.parse(normFqn);
        if (formRef != null)
        {
            String columnErr = FormElementWriter.columnAddressingError(formRef);
            if (columnErr != null)
            {
                return ToolResult.error(columnErr).toJson();
            }
            return deleteFormMember(ctx, normFqn, formRef, confirm, expectedHash);
        }

        // A 4-part form FQN (Type.Object.Form.FormName) addresses the FORM OBJECT itself. create_metadata
        // accepts this FQN to CREATE an owned form; to stay symmetric, delete it the same way: an
        // owned BasicForm is removed by cascade through its owner's 'forms' collection, not by the
        // md-refactoring service (it is not a top object, so resolveExisting / the delete refactoring see
        // nothing here). A CommonForm (2 parts) is NOT matched - it is a real top object handled below.
        FormElementWriter.FormObjectRef formObjectRef = FormElementWriter.parseOwnedFormObject(normFqn);
        if (formObjectRef != null)
        {
            return deleteFormObject(ctx, normFqn, formObjectRef, confirm);
        }

        // A FQN addressing an XDTO PACKAGE MEMBER (an ObjectType or a Property - issue #183 stream 1)
        // is handled by a dedicated branch too: it lives on the package's lazily materialized
        // xdto.model content (a cross-model hop), not the mdclass tree, so the md-refactoring service
        // (mdclass-only) cannot see it - removed directly instead, mirroring the form-member delete's
        // two-phase preview/confirm shape.
        XdtoWriter.MemberRef xdtoRef = XdtoWriter.parseMemberRef(normFqn);
        if (xdtoRef != null)
        {
            return deleteXdtoMember(ctx, normFqn, xdtoRef, confirm);
        }

        // A FQN addressing a PREDEFINED item (Catalog/ChartOfCharacteristicTypes.Name.Predefined.Item)
        // is handled by a dedicated branch too: the predefined content is a plain EMF containment on
        // the owner, not a top object the md-refactoring service can see (issue #293).
        PredefinedWriter.PredefinedRef predefinedRef = PredefinedWriter.parseRef(normFqn);
        if (predefinedRef != null)
        {
            return deletePredefinedItem(ctx, normFqn, predefinedRef, confirm, force);
        }

        // The md-refactoring service is needed ONLY by the generic mdclass path below - the
        // form-member / form-object / XDTO-member / predefined-item branches above delete directly
        // through their own content models, so its unavailability (e.g. during startup) must not block
        // them.
        IMdRefactoringService refactoringService = Activator.getDefault().getMdRefactoringService();
        if (refactoringService == null)
        {
            return ToolResult.error("IMdRefactoringService not available").toJson(); //$NON-NLS-1$
        }

        final String requested = normFqn;
        return prepareWrite(ctx.project, () -> {
            ProjectContext current = com.ditrix.edt.mcp.server.HostKind.current()
                == com.ditrix.edt.mcp.server.HostKind.HEADLESS
                ? resolveProjectAndScope(projectName, requested) : ctx;
            if (current.hasError()) return () -> current.error;
            return planGenericDelete(current, fqn, requested, confirm, force, refactoringService);
        });
    }

    private java.util.function.Supplier<String> planGenericDelete(ProjectContext ctx, String fqn,
        String normFqn, boolean confirm, boolean force, IMdRefactoringService refactoringService)
    {
        // A nested subsystem is a separate top object referenced by its parent, so the generic
        // containment grammar cannot resolve it. Keep a one-level subsystem on the existing path.
        String[] subsystemChain = SubsystemUtils.parseSubsystemPath(normFqn);
        if (subsystemChain != null && subsystemChain.length > 1)
        {
            BmModelResolver.Resolution modelResolution = BmModelResolver.resolveForRefactoring(ctx.project);
            if (!modelResolution.isAvailable())
            {
                return () -> unavailableModelError(modelResolution, "Nothing was deleted."); //$NON-NLS-1$
            }
            final String chainFqn = normFqn;
            ChainTarget target = resolveNestedSubsystemTarget(ctx.scope, chainFqn);
            if (target.error != null)
            {
                return () -> ToolResult.error(target.error).toJson();
            }
            return planMdClassDelete(ctx.project, target.fqn, target.fqn, target.object, target.containerFqn,
                confirm, force, refactoringService, modelResolution);
        }

        // Exact-first resolve with the yo-addressing fallback: create_metadata normalizes
        // 'yo'->'ye' in names by default, so a caller re-typing the original yo spelling
        // would miss the stored name — the resolver retries the normalized FQN.
        final String requestedFqn = normFqn;
        MetadataNodeResolver.ResolvedNode resolved = MetadataNodeResolver.resolveExistingWithYoFallback(ctx.scope, requestedFqn);
        MetadataNodeResolver.MetadataNode node = resolved.node;
        if (node == null)
        {
            return () -> ToolResult.error(nodeNotFound(fqn)
                + MetadataNodeResolver.yoNotFoundHint(requestedFqn)
                + ctx.scope.addressingHint(requestedFqn)).toJson();
        }
        if (resolved.yoFallback)
        {
            Activator.logInfo("delete_metadata: '" + normFqn //$NON-NLS-1$
                + "' did not resolve exactly; proceeding with its yo-normalized form '" //$NON-NLS-1$
                + resolved.fqn + "'"); //$NON-NLS-1$
            normFqn = resolved.fqn;
        }

        BmModelResolver.Resolution modelResolution = BmModelResolver.resolveForRefactoring(ctx.project);
        // Read WHILE THE NODE IS STILL THERE: after the refactoring the node is detached, and the
        // container is what has to be re-exported (see performDeleteRefactoring).
        String containerFqn = containerExportFqn(node.owner);
        return planMdClassDelete(ctx.project, normFqn, deleteTargetFqn(node, normFqn), node.object,
            containerFqn, confirm, force, refactoringService, modelResolution);
    }

    /**
     * A resolved generic delete. The response, the preview and the error texts keep the caller's
     * normalized address; only the post-export registration check gets EDT's canonical address, because
     * the registering file spells it with English kind tokens even for a Russian request.
     * Package-visible for tests.
     */
    String prepareResolvedDelete(IProject project, MetadataNodeResolver.MetadataNode node, String normFqn,
        String containerFqn, boolean confirm, boolean force, IMdRefactoringService refactoringService,
        BmModelResolver.Resolution modelResolution)
    {
        return prepareMdClassDelete(project, normFqn, readPreparation(project, () -> deleteTargetFqn(node, normFqn)), node.object,
            containerFqn, confirm, force, refactoringService, modelResolution);
    }

    /** The verifier must compare EDT's canonical registration text, even for Russian requests. */
    static String deleteTargetFqn(MetadataNodeResolver.MetadataNode node, String requested)
    {
        String canonical = MetadataNodeResolver.resolvableAddressOf(node.object);
        return canonical == null ? requested : canonical;
    }

    /** A resolved nested-subsystem delete, or a refusal with no target. Package-visible for tests. */
    static final class ChainTarget
    {
        final Subsystem object;
        final String fqn;
        final String containerFqn;
        final String error;

        private ChainTarget(Subsystem object, String fqn, String containerFqn, String error)
        {
            this.object = object;
            this.fqn = fqn;
            this.containerFqn = containerFqn;
            this.error = error;
        }
    }

    /**
     * Resolves a nested chain through the shared subsystem resolver, with no yo retry. The stored
     * parent links must spell the same address before any object can become a deletion target.
     * Call inside a BM read boundary for attached model objects; null keeps the generic path.
     */
    static ChainTarget resolveNestedSubsystemTarget(MetadataScope scope, String normFqn)
    {
        String[] chain = SubsystemUtils.parseSubsystemPath(normFqn);
        if (chain == null || chain.length <= 1)
        {
            return null;
        }
        // The early check is the entry gate; this check is a backstop for other callers.
        // The same gate as create_metadata's nested branch, and FIRST: the parsed chain is built from
        // trimmed segments and drops a trailing empty one, so 'Subsystem.A.Subsystem.B.' or a padded
        // name would otherwise delete B and its descendants as if the address were well formed.
        String malformed = SubsystemUtils.malformedSegmentError(normFqn);
        if (malformed != null)
        {
            return new ChainTarget(null, null, null, malformed + " Nothing was deleted."); //$NON-NLS-1$
        }
        Subsystem leaf = SubsystemUtils.resolveInScope(scope, chain);
        if (leaf == null)
        {
            return new ChainTarget(null, null, null, SubsystemUtils.notFoundMessage(normFqn)
                + (scope == null ? "" : scope.addressingHint(normFqn))); //$NON-NLS-1$
        }
        SubsystemUtils.Lineage lineage = SubsystemUtils.lineage(leaf);
        if (!lineage.spells(chain))
        {
            return new ChainTarget(null, null, null, "Cannot delete '" + normFqn //$NON-NLS-1$
                + "': the stored lineage of this subsystem does not spell the address. " //$NON-NLS-1$
                + "Nothing was deleted. Check the parent links in EDT and use list_subsystems " //$NON-NLS-1$
                + "to verify the whole chain before retrying delete_metadata."); //$NON-NLS-1$
        }
        return new ChainTarget(leaf, lineage.chainFqn(), containerExportFqn(leaf.getParentSubsystem()), null);
    }

    /** Actionable not-found text shared by the generic path and its headless contract tests. */
    static String nodeNotFound(String fqn)
    {
        int dot = fqn == null ? -1 : fqn.indexOf('.');
        if (dot > 0 && SubsystemUtils.isSubsystemTypeToken(fqn.substring(0, dot)))
        {
            return SubsystemUtils.notFoundMessage(fqn);
        }
        return "Node not found: " + fqn + ". " //$NON-NLS-1$ //$NON-NLS-2$
            + "Check the FQN: 'Type.Name' for a top object (e.g. 'Catalog.Products'), " //$NON-NLS-1$
            + "'Type.Name.Kind.Name' for a member (e.g. 'Document.Order.Attribute.Amount'). " //$NON-NLS-1$
            + "A nested subsystem uses 'Subsystem.<Parent>.Subsystem.<Child>' (repeatable to any depth). " //$NON-NLS-1$
            + "External data source members use 'ExternalDataSource.<X>.Table.<T>(.Field.<F>)' " //$NON-NLS-1$
            + "or 'ExternalDataSource.<X>.Function.<F>'. See get_tool_guide('create_metadata') for the kinds. " //$NON-NLS-1$
            + "Use get_metadata_objects to find an object's FQN."; //$NON-NLS-1$
    }

    /**
     * EDT cascades a subsystem delete, but its removal items may name only the parent. Collect the
     * descendants for the tool preview and human consent inside a BM read boundary, using the lineage's
     * spelling. A proxy has no usable name; identity tracking bounds a broken child-list cycle.
     */
    private static List<String> nestedSubsystems(Subsystem parent, String fqn)
    {
        List<String> descendants = new ArrayList<>();
        String canonical = SubsystemUtils.lineage(parent).chainFqn();
        List<Map.Entry<Subsystem, String>> pending = new ArrayList<>();
        pending.add(Map.entry(parent, canonical == null ? fqn : canonical));
        Set<Subsystem> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        seen.add(parent);
        for (int index = 0; index < pending.size(); index++)
        {
            Map.Entry<Subsystem, String> entry = pending.get(index);
            for (Subsystem child : entry.getKey().getSubsystems())
            {
                if (child == null || child.eIsProxy())
                {
                    continue;
                }
                String name = child.getName();
                if (name == null || name.isEmpty() || !seen.add(child))
                {
                    continue;
                }
                String childFqn = entry.getValue() + "." //$NON-NLS-1$
                    + SubsystemUtils.chainFqn(new String[] {name}, 1);
                descendants.add(childFqn);
                pending.add(Map.entry(child, childFqn));
            }
        }
        return descendants;
    }

    /**
     * The FQN of the top object whose {@code .mdo} REGISTERS the node being deleted - the file that
     * has to be rewritten for the deletion to be complete on disk.
     * <p>
     * Taken from the model, never derived from the caller's FQN string:
     * {@link MetadataNodeResolver.MetadataNode#owner} is the {@code Configuration} for a top object
     * and the owning {@code MdObject} for a member, and {@link #findTopContainer} climbs a member's
     * owner to the top object it is serialized into (a WebService operation parameter's owner is the
     * operation, whose file is the web service's). So a top-object delete names
     * {@code Configuration.mdo} and a member delete names the owning object's own {@code .mdo}.
     * <p>
     * Returns {@code null} when the container is not a BM object or its container chain has no top
     * (both mean "nothing here we can name"), and the caller then submits nothing rather than
     * guessing.
     *
     * Package-visible: which file a delete has to rewrite is the whole decision here, and it is not
     * observable from the tool's JSON result.
     *
     * @param owner the resolved node's container
     * @return the container's top-object FQN, or {@code null}
     */
    static String containerExportFqn(EObject owner)
    {
        if (!(owner instanceof IBmObject))
        {
            return null;
        }
        IBmObject top = findTopContainer((IBmObject)owner);
        return top == null ? null : top.bmGetFqn();
    }

    /**
     * Creates the EDT mdclass delete refactoring only after the shared BM resolver has verified the
     * target and dependent project models. Package-visible so the null-model refusal is covered
     * without requiring a live workbench.
     */
    String prepareMdClassDelete(IProject project, String normFqn, MdObject object,
        String containerFqn, boolean confirm, boolean force,
        IMdRefactoringService refactoringService, BmModelResolver.Resolution modelResolution)
    {
        return prepareMdClassDelete(project, normFqn, normFqn, object, containerFqn, confirm, force,
            refactoringService, modelResolution);
    }

    /**
     * As {@link #prepareMdClassDelete(IProject, String, MdObject, String, boolean, boolean,
     * IMdRefactoringService, BmModelResolver.Resolution)}, with the address the post-export registration
     * check compares; {@code normFqn} stays the address every response text names.
     */
    String prepareMdClassDelete(IProject project, String normFqn, String registrationFqn, MdObject object,
        String containerFqn, boolean confirm, boolean force,
        IMdRefactoringService refactoringService, BmModelResolver.Resolution modelResolution)
    {
        return prepareWrite(project, () -> planMdClassDelete(project, normFqn, registrationFqn,
            object, containerFqn, confirm, force, refactoringService, modelResolution));
    }

    private java.util.function.Supplier<String> planMdClassDelete(IProject project, String normFqn, String registrationFqn, MdObject object,
        String containerFqn, boolean confirm, boolean force,
        IMdRefactoringService refactoringService, BmModelResolver.Resolution modelResolution)
    {
        if (!modelResolution.isAvailable())
        {
            return () -> unavailableModelError(modelResolution, "Nothing was deleted."); //$NON-NLS-1$
        }

        List<String> descendants = object instanceof Subsystem
            ? com.ditrix.edt.mcp.server.HostKind.current() == com.ditrix.edt.mcp.server.HostKind.HEADLESS
                ? nestedSubsystems((Subsystem)object, normFqn)
                : BmTransactions.read(modelResolution.getModel(), "ReadSubsystemDeleteDescendants", //$NON-NLS-1$
                    (tx, pm) -> nestedSubsystems((Subsystem)object, normFqn))
            : Collections.emptyList();

        return () -> createMdClassDelete(project, normFqn, registrationFqn, object, containerFqn,
            confirm, force, refactoringService, descendants);
    }

    private String createMdClassDelete(IProject project, String normFqn, String registrationFqn,
        MdObject object, String containerFqn, boolean confirm, boolean force,
        IMdRefactoringService refactoringService, List<String> descendants)
    {
        // Native initialization builds the workspace, so it must run after the preparation read ends.
        IRefactoring refactoring;
        try
        {
            refactoring = refactoringService.createMdObjectDeleteRefactoring(Collections.singletonList(object));
        }
        catch (RuntimeException e)
        {
            Activator.logError("Could not prepare delete refactoring for " + normFqn, e); //$NON-NLS-1$
            return ToolResult.error("Could not prepare deletion of '" + normFqn + "' in project '" //$NON-NLS-1$ //$NON-NLS-2$
                + project.getName() + "'. Nothing was deleted. Use list_projects to check the project " //$NON-NLS-1$
                + "state and get_metadata_details to verify the target, then retry delete_metadata.") //$NON-NLS-1$
                .toJson();
        }
        if (refactoring == null)
        {
            return ToolResult.error("Failed to create delete refactoring for: " + normFqn
                + ". Nothing was deleted. Use get_metadata_details to verify the target, then retry.").toJson(); //$NON-NLS-1$
        }

        return AbstractMetadataWriteTool.<java.util.function.Supplier<String>>readPreparation(project, () -> {
            if (!confirm)
            {
                String preview = buildPreview(normFqn, refactoring, descendants);
                return () -> preview;
            }
            RefactoringProblems problems = collectRefactoringProblems(refactoring);
            return () -> performDelete(project, normFqn, registrationFqn, containerFqn, refactoring, force,
                descendants, problems);
        }).get();
    }

    private String buildPreview(String fqn, IRefactoring refactoring, List<String> descendants)
    {
        List<Map<String, Object>> allItems = new ArrayList<>();

        String title = refactoring.getTitle();

        Collection<IRefactoringItem> items = refactoring.getItems();
        if (items != null)
        {
            for (IRefactoringItem item : items)
            {
                Map<String, Object> itemMap = new java.util.LinkedHashMap<>();
                itemMap.put("name", item.getName()); //$NON-NLS-1$
                itemMap.put("optional", item.isOptional()); //$NON-NLS-1$
                itemMap.put("checked", item.isChecked()); //$NON-NLS-1$
                allItems.add(itemMap);
            }
        }

        RefactoringProblems problems = collectRefactoringProblems(refactoring);
        boolean hasBlocking = problems.blocksDelete();

        String message = previewMessage(problems);
        if (!descendants.isEmpty())
        {
            message += " Deleting this subsystem also removes its nested subsystems: " //$NON-NLS-1$
                + String.join(", ", descendants) + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }

        // The legacy reference fields retain their documented meaning: only CleanReferenceProblem
        // entries are references. Every other problem is exposed separately as a platform prohibition.
        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, VAL_PREVIEW)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(fqn)) //$NON-NLS-1$
            .put(KEY_REFACTORING_TITLE, title)
            .put(KEY_ITEMS, allItems)
            .put(KEY_BLOCKING, hasBlocking);
        return putRefactoringProblems(result, problems)
            .put(McpKeys.MESSAGE, message)
            .toJson();
    }

    private String performDelete(IProject project, String fqn, String registrationFqn, String containerFqn,
        IRefactoring refactoring, boolean force, List<String> descendants, RefactoringProblems problems)
    {
        // EDT's own problem check: genuine incoming references and platform prohibitions are both
        // blocking conditions, but they remain distinct in the response. 'confirm' is the preview
        // gate; 'force' overrides either block - except a vendor-support lock, which it never does.
        if (problems.blocksDelete() && (!force || problems.supportLocks > 0))
        {
            ToolResult blocked = ToolResult.error(blockedMessage(fqn, problems))
                .put(McpKeys.ACTION, "blocked") //$NON-NLS-1$
                .put("fqn", fqn) //$NON-NLS-1$
                .put(KEY_BLOCKING, true);
            return putRefactoringProblems(blocked, problems).toJson();
        }

        // Destructive-operation consent gate: the LAST check before the model mutation. Built from the
        // ref list the tool already computed; on ALLOW the behaviour is byte-identical, on REJECT the
        // caller returns an error and NOTHING is mutated. Headless / env-bypass / non-ASK never block.
        // Count the target and every nested subsystem EDT will remove. Incoming references left
        // dangling by force=true remain disclosed separately in the subtitle.
        String subtitle;
        if (problems.blocksDelete())
        {
            subtitle = forcedConsentSubtitle(fqn, problems);
            if (!descendants.isEmpty())
            {
                subtitle += " This also deletes its " + descendants.size() + " nested subsystem(s)."; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        else
        {
            subtitle = "This deletes '" + fqn + "'" //$NON-NLS-1$ //$NON-NLS-2$
                + (descendants.isEmpty() ? "" //$NON-NLS-1$
                    : " and its " + descendants.size() + " nested subsystem(s)") //$NON-NLS-1$ //$NON-NLS-2$
                + " and cascades reference cleanup (BSL, forms, metadata)."; //$NON-NLS-1$
        }
        List<String> deletionTargets = new ArrayList<>();
        deletionTargets.add(fqn);
        deletionTargets.addAll(descendants);
        ConsentPreview preview = new ConsentPreview(
            "Delete metadata node", //$NON-NLS-1$
            subtitle, 1 + descendants.size(), deletionTargets);
        return deleteWithConsent(preview,
            () -> performDeleteRefactoring(project, fqn, registrationFqn, containerFqn, refactoring, force,
                problems));
    }

    /**
     * Runs the delete refactoring and builds the result. Split out of {@link #performDelete} so the
     * WHOLE mutation is the callback {@link #deleteWithConsent} invokes: this branch used to consult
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
    private String performDeleteRefactoring(IProject project, String fqn, String registrationFqn,
        String containerFqn, IRefactoring refactoring, boolean force, RefactoringProblems problems)
    {
        String projectName = project.getName();
        try
        {
            // EDT's refactoring API does not expose rollback/partial-apply state if perform()
            // throws. Record that opacity before entering it; a normal return is upgraded to the
            // known write below, while a throw makes the base finalizer emit outcome-unknown.
            WriteScope.recordUndeterminable("delete refactoring may mutate before throwing", //$NON-NLS-1$
                Collections.singletonList(projectName));
            refactoring.perform();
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
            for (IProject participant : cascadeParticipants.of(project))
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
            String exportLag = submitContainerExport(project, containerFqn)
                ? "" //$NON-NLS-1$
                : " The .mdo export of " //$NON-NLS-1$
                    + (containerFqn == null || containerFqn.isEmpty()
                        ? "the object that registers it" : "'" + containerFqn + "'") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + " could not be queued by this call, so that file may still list the deleted " //$NON-NLS-1$
                    + "node; re-check it before relying on it."; //$NON-NLS-1$
            ToolResult result = ToolResult.success()
                .put(McpKeys.ACTION, VAL_EXECUTED)
                .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(fqn)) //$NON-NLS-1$
                .put("forced", force); //$NON-NLS-1$
            if (force || com.ditrix.edt.mcp.server.HostKind.current()
                == com.ditrix.edt.mcp.server.HostKind.HEADLESS)
            {
                String registeringFile = registeringFilePath(containerFqn);
                if (containerFqn != null && !containerFqn.isEmpty())
                {
                    // Carried through the base export wait, then removed on a verified happy path.
                    // A partial result retains both fields so it names the exact file and container.
                    result.put(KEY_REGISTERING_CONTAINER, containerFqn);
                    if (registeringFile != null)
                    {
                        result.put(KEY_REGISTERING_FILE, registeringFile);
                    }
                    if (registrationFqn != null && !registrationFqn.equals(fqn))
                    {
                        result.put(KEY_REGISTRATION_TARGET, registrationFqn);
                    }
                }
            }
            if (problems.blocksDelete())
            {
                putRefactoringProblems(result, problems)
                    .put(McpKeys.MESSAGE, forcedResultMessage(problems) + exportLag);
            }
            else
            {
                result.put(McpKeys.MESSAGE, "Delete refactoring completed successfully." + exportLag); //$NON-NLS-1$
            }
            return result.toJson();
        }
        catch (Exception e)
        {
            Activator.logError("Error performing delete refactoring", e); //$NON-NLS-1$
            return ToolResult.error("Delete failed for '" + fqn + "' in project '" + projectName //$NON-NLS-1$ //$NON-NLS-2$
                + "'. The final state is uncertain. Use get_metadata_details to check whether the " //$NON-NLS-1$
                + "node still exists before retrying delete_metadata.").toJson(); //$NON-NLS-1$
        }
    }

    /**
     * Queues the export of the container the delete just emptied - the SUBMIT half of "submit, then
     * wait".
     * <p>
     * The export barrier this tool inherits only WAITS. A wait is ordered with an export only when
     * the same call put that export in the queue: {@code create_metadata} and the four specialized
     * delete branches call {@code forceExportToDisk} and only then let the barrier run, so by the
     * time they answer, nothing of THEIRS is still queued. (Which is all a drained queue ever
     * proves - the platform logs a per-file write failure and completes the computation anyway, so
     * "drained" never means "the bytes are right".) This branch left the scheduling to EDT's
     * md-refactoring, and the barrier's probe of the export segment could therefore answer "quiet"
     * truthfully and uselessly - observed on run 31728870176: the object's own {@code .mdo} already
     * gone, {@code Configuration.mdo} not yet rewritten, and no barrier-failure marker in the log.
     * Submitting here restores the ordering by construction instead of by timing luck.
     * <p>
     * Two things it deliberately does NOT do, because the platform cannot be asked for them:
     * <ul>
     * <li>the deleted object's OWN {@code .mdo} (or its removal) is not resubmitted - EDT builds a
     * save task by looking the FQN up in the transaction, so an FQN that no longer resolves yields
     * no task at all. That file stays scheduled by the refactoring alone;</li>
     * <li>the cascade's other files - referring objects cleaned in this project, and any dependent
     * extension - are not submitted either. Naming them would mean re-exporting an unbounded set
     * inside one deadline, and a false REFUSAL on a healthy delete costs more than a miss. That
     * boundary is issue #408's, and the tool reporting what it actually wrote is the maintainer's
     * call, not something to be inferred here.
     * </ul>
     * A refusal or a {@link RuntimeException} never becomes a failed delete - the model change
     * already happened, and answering "delete failed" would be a worse lie than answering late. It
     * is REPORTED instead: the caller is told which file may lag, and the log carries the reason.
     * That is also why the submission is wrapped here rather than left to the caller's catch block:
     * an exception thrown on the way to queueing an export says nothing about whether the delete
     * succeeded. An {@link Error} is deliberately NOT caught and reaches the caller's handler - a
     * JVM-level failure is not a fact about this export.
     *
     * @param project the project owning the container
     * @param containerFqn the container's top-object FQN, or {@code null} when it could not be named
     * @return whether the platform accepted an export task for the container
     */
    private boolean submitContainerExport(IProject project, String containerFqn)
    {
        if (containerFqn == null || containerFqn.isEmpty())
        {
            Activator.logInfo("delete_metadata: the deleted node's container could not be named, so " //$NON-NLS-1$
                + "no .mdo export was queued for it; the export barrier can only report what the " //$NON-NLS-1$
                + "refactoring queued on its own"); //$NON-NLS-1$
            return false;
        }
        try
        {
            if (exportSubmitter.submit(project, containerFqn))
            {
                return true;
            }
            Activator.logInfo("delete_metadata: the platform accepted no .mdo export task for '" //$NON-NLS-1$
                + containerFqn + "' after the delete; the export barrier can only report what the " //$NON-NLS-1$
                + "refactoring queued on its own"); //$NON-NLS-1$
        }
        catch (RuntimeException e)
        {
            Activator.logError("delete_metadata: queueing the .mdo export of '" + containerFqn //$NON-NLS-1$
                + "' after the delete threw", e); //$NON-NLS-1$
        }
        return false;
    }

    /**
     * Verifies the forced delete's on-disk half only after the shared export barrier has run. A clean
     * result is returned byte-for-byte unchanged: the temporary registering-file fields are removed.
     * A stale or unreadable registration remains a successful executed MODEL change, but gains
     * {@code persisted=false} and retains the exact file/container so clients can treat it as partial.
     * A form-attribute delete's detached files are observed here instead ({@link #observeDetachedFiles}).
     */
    @Override
    protected String refreshAfterExportAwait(Map<String, String> params, String result,
        boolean drainEstablished)
    {
        if (params.containsKey(MetadataDeleteBatch.OPERATIONS))
        {
            JsonObject batch = JsonParser.parseString(result).getAsJsonObject();
            if (VAL_EXECUTED.equals(resultString(batch, McpKeys.ACTION)))
            {
                batch.addProperty("persistenceState", !batch.get("exportSubmitted").getAsBoolean()
                    ? "exportNotSubmitted" : drainEstablished
                        ? "exportDrainedBytesUnverified" : "exportUnobservable");
            }
            return GsonProvider.toJson(batch);
        }
        JsonObject object;
        try
        {
            object = JsonParser.parseString(result).getAsJsonObject();
        }
        catch (RuntimeException e)
        {
            Activator.logError("delete_metadata: could not read the forced-delete result for " //$NON-NLS-1$
                + "on-disk verification", e); //$NON-NLS-1$
            return result;
        }
        // Internal: always stripped here, so it never reaches the caller.
        JsonElement formCheck = object.remove(KEY_FORM_CHECK);
        JsonElement registrationTarget = object.remove(KEY_REGISTRATION_TARGET);
        if (VAL_EXECUTED.equals(resultString(object, McpKeys.ACTION))
            && observeDetachedFiles(JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME), object,
                formCheck != null && formCheck.isJsonObject() ? formCheck.getAsJsonObject() : null,
                drainEstablished))
        {
            return GsonProvider.toJson(object);
        }
        if (!VAL_EXECUTED.equals(resultString(object, McpKeys.ACTION))
            || (!object.has("forced") || !object.get("forced").getAsBoolean()) //$NON-NLS-1$ //$NON-NLS-2$
                && com.ditrix.edt.mcp.server.HostKind.current() != com.ditrix.edt.mcp.server.HostKind.HEADLESS
            || !object.has(KEY_REGISTERING_CONTAINER))
        {
            return registrationTarget == null ? result : GsonProvider.toJson(object);
        }

        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        if (!drainEstablished && com.ditrix.edt.mcp.server.HostKind.current()
            == com.ditrix.edt.mcp.server.HostKind.HEADLESS)
        {
            return WriteExportBarrier.notConfirmedAfterMutation(projectName, BuildUtils.DiskExportState.UNOBSERVABLE);
        }
        String targetFqn = registrationTarget != null && registrationTarget.isJsonPrimitive()
            ? registrationTarget.getAsString() : resultString(object, "fqn"); //$NON-NLS-1$
        String registeringFile = resultString(object, KEY_REGISTERING_FILE);
        String registeringContainer = resultString(object, KEY_REGISTERING_CONTAINER);
        RegistrationState state = registeringFile == null ? RegistrationState.UNVERIFIABLE
            : registrationVerifier.verify(projectName, registeringFile, registeringContainer, targetFqn);
        if (state != RegistrationState.ABSENT && com.ditrix.edt.mcp.server.HostKind.current()
            == com.ditrix.edt.mcp.server.HostKind.HEADLESS)
        {
            // A drained queue does not prove the root's bytes; retry its native export once, off SWT/BM.
            var context = com.ditrix.edt.mcp.server.utils.ProjectContext.of(projectName);
            if (registeringFile != null && context.exists() && submitContainerExport(context.project(), registeringContainer))
            {
                BuildUtils.DiskExportState retry = waitForRegistrationRetry(context.project());
                if (retry != BuildUtils.DiskExportState.DRAINED)
                {
                    return WriteExportBarrier.notConfirmedAfterMutation(projectName, retry);
                }
                state = registrationVerifier.verify(projectName, registeringFile, registeringContainer, targetFqn);
            }
            if (state != RegistrationState.ABSENT)
            {
                return ToolResult.errorAfterMutation("The node was deleted from the model, but '" + registeringFile
                    + "' still registers it or could not be read. Use resync_to_disk and inspect the file "
                    + "before retrying or committing.").put(KEY_REGISTERING_FILE, registeringFile)
                    .put(KEY_REGISTERING_CONTAINER, registeringContainer).toJson();
            }
        }
        if (state == RegistrationState.ABSENT)
        {
            if (com.ditrix.edt.mcp.server.HostKind.current() == com.ditrix.edt.mcp.server.HostKind.HEADLESS
                && "Configuration".equals(registeringContainer)) //$NON-NLS-1$
            {
                String directoryError = deletedDirectoryError(projectName, targetFqn);
                if (directoryError != null) return directoryError;
            }
            object.remove(KEY_REGISTERING_FILE);
            object.remove(KEY_REGISTERING_CONTAINER);
            return GsonProvider.toJson(object);
        }

        // The model change completed. Do not turn that fact into a failure; state only that its
        // registering file is not confirmed current.
        String subject = registeringContainer == null || registeringContainer.isEmpty()
            ? "the object that registers it" : "'" + registeringContainer + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String verificationLag;
        if (state == RegistrationState.PRESENT)
        {
            verificationLag = " The .mdo export of " + subject + " did not remove the deleted node from '" //$NON-NLS-1$ //$NON-NLS-2$
                + registeringFile + "', so that file still lists the deleted node; re-check it before " //$NON-NLS-1$
                + "relying on it."; //$NON-NLS-1$
        }
        else if (registeringFile != null)
        {
            verificationLag = " The .mdo export of " + subject + " could not be verified in '" //$NON-NLS-1$ //$NON-NLS-2$
                + registeringFile + "', so that file may still list the deleted node; re-check it " //$NON-NLS-1$
                + "before relying on it."; //$NON-NLS-1$
        }
        else
        {
            // submitContainerExport already emitted the established export-lag wording for this
            // unnameable file; persisted=false supplies the structured partial-result signal.
            verificationLag = ""; //$NON-NLS-1$
        }
        markNotPersisted(object, verificationLag);
        return GsonProvider.toJson(object);
    }

    protected BuildUtils.DiskExportState waitForRegistrationRetry(IProject project)
    {
        ToolWaitBudget.checkActive();
        return BuildUtils.waitForDiskExport(project, ToolWaitBudget.innerWaitMs(WriteExportBarrier.DEADLINE_MS));
    }

    /** Export completion includes cleanup, but a drained failed cleanup cannot prove removal. */
    private static String deletedDirectoryError(String projectName, String fqn)
    {
        if (fqn == null || fqn.split("\\.").length != 2) return null; //$NON-NLS-1$
        String featureName = MetadataTypeUtils.getConfigReferenceName(fqn.substring(0, fqn.indexOf('.')));
        EStructuralFeature feature = featureName == null ? null
            : MdClassPackage.Literals.CONFIGURATION.getEStructuralFeature(featureName);
        // Contained configuration entries have no directory; their removal is verified in Configuration.mdo.
        if (feature instanceof EReference && ((EReference)feature).isContainment()) return null;
        String file = registeringFilePath(MetadataTypeUtils.toCanonicalEnglishFqn(fqn));
        var context = com.ditrix.edt.mcp.server.utils.ProjectContext.of(projectName);
        var location = file != null && context.exists() ? context.project().getFile(file).getLocation() : null;
        if (location != null && java.nio.file.Files.notExists(location.toFile().toPath().getParent())) return null;
        return ToolResult.errorAfterMutation("The object was deleted from the model, but removal of its directory "
            + "for '" + fqn + "' was not verified after disk export and cleanup. Inspect the directory and "
            + "get_project_errors before retrying or committing.").toJson();
    }

    /** The success clause a confirmed form-member delete ends its first sentence with. */
    private static final String PERSISTED_CLAUSE = " and persisted to disk."; //$NON-NLS-1$

    /**
     * Marks a completed model change whose on-disk half is not confirmed: {@code persisted=false}, the
     * success clause withdrawn, and {@code lag} appended to the message.
     */
    private static void markNotPersisted(JsonObject object, String lag)
    {
        object.addProperty(KEY_PERSISTED, false);
        String message = resultString(object, McpKeys.MESSAGE);
        object.addProperty(McpKeys.MESSAGE, (message == null ? "" //$NON-NLS-1$
            : message.replace(PERSISTED_CLAUSE, " in the model; its export to disk is not confirmed.")) + lag); //$NON-NLS-1$
    }

    /** Resolves the registering container's project-relative {@code .mdo} path. */
    static String registeringFilePath(String containerFqn)
    {
        if ("Configuration".equals(containerFqn)) //$NON-NLS-1$
        {
            return "src/Configuration/Configuration.mdo"; //$NON-NLS-1$
        }
        String referencedPath = ReferencedTopObjects.mdoPath(containerFqn);
        return referencedPath != null ? referencedPath : MetadataPathResolver.resolveTopObjectMdoPath(containerFqn);
    }

    /** Reads and structurally checks one registering {@code .mdo}. */
    private static RegistrationState verifyRegistrationOnDisk(String projectName,
        String registeringFile, String registeringContainer, String targetFqn)
    {
        return RegistrationState.valueOf(MetadataRegistration.verify(projectName, registeringFile,
            registeringContainer, targetFqn).name());
    }

    /**
     * Observes, after the export barrier, each detached object's file a confirmed form-attribute delete
     * named: EDT's own save deletes it. Gone is {@link DetachedFileState#REMOVED}; still there or
     * unobservable makes the result partial ({@code persisted=false}). Nothing is deleted here.
     *
     * @return whether the result carried a detached object at all
     */
    private boolean observeDetachedFiles(String projectName, JsonObject result, JsonObject formCheck,
        boolean drainEstablished)
    {
        JsonElement items = result.get(KEY_ITEMS);
        boolean seen = false;
        boolean confirmed = true;
        StringBuilder notes = new StringBuilder();
        for (JsonElement element : items != null && items.isJsonArray() ? items.getAsJsonArray() : new JsonArray())
        {
            JsonObject item = element.isJsonObject() ? element.getAsJsonObject() : null;
            if (item == null || !item.has(KEY_DETACHED))
            {
                continue;
            }
            seen = true;
            String path = resultString(item, KEY_FILE);
            if (path == null)
            {
                // Unresolved before the delete: already UNVERIFIED and noted in the message.
                confirmed = false;
                continue;
            }
            Boolean present = fileOnDisk(projectName, path);
            DetachedFileState state = present == null ? DetachedFileState.UNVERIFIED
                : present ? DetachedFileState.STILL_PRESENT : DetachedFileState.REMOVED;
            item.addProperty(KEY_FILE_REMOVAL, state.name());
            notes.append(' ').append(detachedFileMessage(state, path, drainEstablished));
            // An absent file proves EDT deleted it, not that the form write finished too.
            confirmed &= state == DetachedFileState.REMOVED && drainEstablished;
        }
        if (!seen)
        {
            return false;
        }
        if (drainEstablished)
        {
            // EDT writes each form file and deletes the detached file as separate exports; a failed form
            // write drains too and would leave the old form naming a missing file.
            List<String> formFiles = new ArrayList<>();
            JsonElement listed = formCheck == null ? null : formCheck.get(FORM_CHECK_FILES);
            if (listed != null && listed.isJsonArray())
            {
                listed.getAsJsonArray().forEach(file -> formFiles.add(file.getAsString()));
            }
            if (formFiles.isEmpty())
            {
                confirmed = false;
                notes.append(" The form's Form.form could not be resolved, so it is not confirmed free of the " //$NON-NLS-1$
                    + "deleted attribute; re-check it before relying on it."); //$NON-NLS-1$
            }
            for (String formFile : formFiles)
            {
                if (formFile.isEmpty())
                {
                    confirmed = false;
                    notes.append(" The base form's Form.form could not be resolved, so it is not confirmed free " //$NON-NLS-1$
                        + "of the deleted attribute; re-check it before relying on it."); //$NON-NLS-1$
                    continue;
                }
                RegistrationState formState = formAttributeState(formBytes(projectName, formFile),
                    resultString(formCheck, FORM_CHECK_ATTRIBUTE), resultString(formCheck, FORM_CHECK_COLUMN),
                    resultString(formCheck, FORM_CHECK_TABLE_PATH));
                if (formState != RegistrationState.ABSENT)
                {
                    confirmed = false;
                    notes.append(" Form.form ").append(formFile).append(formState == RegistrationState.PRESENT //$NON-NLS-1$
                        ? " still declares the deleted attribute after EDT's export; EDT may have failed " //$NON-NLS-1$
                            + "to write it - check the EDT log and re-check before relying on it." //$NON-NLS-1$
                        : " could not be read after EDT's export, so it is not confirmed free of the " //$NON-NLS-1$
                            + "deleted attribute; re-check it before relying on it."); //$NON-NLS-1$
                }
            }
        }
        String message = resultString(result, McpKeys.MESSAGE);
        result.addProperty(McpKeys.MESSAGE, (message == null ? "" : message) + notes); //$NON-NLS-1$
        if (!confirmed)
        {
            markNotPersisted(result, ""); //$NON-NLS-1$
        }
        return true;
    }

    /** What the observation saw for one detached file, as one sentence. */
    private static String detachedFileMessage(DetachedFileState state, String path, boolean drainEstablished)
    {
        switch (state)
        {
        case REMOVED:
            return "Its file " + path + (drainEstablished ? " is not on disk after EDT's export." //$NON-NLS-1$
                : " is not on disk, but EDT's export was not observed to finish; re-check the form before relying on it."); //$NON-NLS-1$
        case STILL_PRESENT:
            return "Its file " + path + (drainEstablished //$NON-NLS-1$
                ? " is still on disk after EDT's export finished; remove it or re-check before relying on it." //$NON-NLS-1$
                : " is still on disk and EDT's export was not observed to finish; re-check it before relying on it."); //$NON-NLS-1$
        case UNVERIFIED:
        default:
            return "Its file " + path + " could not be checked on disk; re-check it before relying on it."; //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Whether a project-relative file exists on the file system - read directly, so no workspace rule
     * is waited for; {@code null} when it cannot be observed. Package-visible so a test serves its own.
     */
    Boolean fileOnDisk(String projectName, String path)
    {
        return com.ditrix.edt.mcp.server.utils.ProjectContext.fileOnDisk(projectName, path);
    }

    /**
     * A project-relative file's bytes read directly from the file system (no workspace rule), or
     * {@code null} when it cannot be read. Package-visible so a test serves its own.
     */
    byte[] formBytes(String projectName, String path)
    {
        if (projectName == null || path == null)
        {
            return null;
        }
        try
        {
            // Fully qualified: the inherited AbstractMetadataWriteTool.ProjectContext shadows the utils one.
            com.ditrix.edt.mcp.server.utils.ProjectContext context =
                com.ditrix.edt.mcp.server.utils.ProjectContext.of(projectName);
            IPath location = context.exists() ? context.project().getFile(new Path(path)).getLocation() : null;
            return location == null ? null : java.nio.file.Files.readAllBytes(location.toFile().toPath());
        }
        catch (java.io.IOException | RuntimeException e)
        {
            Activator.logError("delete_metadata: could not read '" + path + "' in '" + projectName + "'", e); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            return null;
        }
    }

    /** ABSENT when the Form.form bytes no longer declare the attribute (or column), PRESENT when they do. */
    static RegistrationState formAttributeState(byte[] form, String attribute, String column)
    {
        return formAttributeState(form, attribute, column, null);
    }

    static RegistrationState formAttributeState(byte[] form, String attribute, String column, String tablePath)
    {
        if (form == null || attribute == null)
        {
            return RegistrationState.UNVERIFIABLE;
        }
        try
        {
            Element root = SecureXml.documentBuilderFactory().newDocumentBuilder()
                .parse(new ByteArrayInputStream(form)).getDocumentElement();
            return declaresFormAttribute(root, attribute, column, tablePath) ? RegistrationState.PRESENT
                : RegistrationState.ABSENT;
        }
        catch (Exception e)
        {
            Activator.logError("delete_metadata: could not parse Form.form to confirm the attribute delete", e); //$NON-NLS-1$
            return RegistrationState.UNVERIFIABLE;
        }
    }

    /** Whether a Form.form root declares the attribute ({@code <attributes><name>}), or its column. */
    static boolean declaresFormAttribute(Element root, String attribute, String column)
    {
        return declaresFormAttribute(root, attribute, column, null);
    }

    static boolean declaresFormAttribute(Element root, String attribute, String column, String tablePath)
    {
        for (Element candidate : directChildren(root, "attributes")) //$NON-NLS-1$
        {
            if (!attribute.equalsIgnoreCase(directChildText(candidate, "name"))) //$NON-NLS-1$
            {
                continue;
            }
            if (column == null)
            {
                return true;
            }
            List<Element> containers = new ArrayList<>();
            if (tablePath == null)
            {
                containers.add(candidate);
            }
            else
            {
                for (Element entry : directChildren(candidate, "additionalColumns")) //$NON-NLS-1$
                {
                    for (Element path : directChildren(entry, "tablePath")) //$NON-NLS-1$
                    {
                        List<String> segments = new ArrayList<>();
                        for (Element segment : directChildren(path, "segments")) //$NON-NLS-1$
                        {
                            segments.add(segment.getTextContent().trim());
                        }
                        if (tablePath.equalsIgnoreCase(String.join(".", segments))) //$NON-NLS-1$
                        {
                            containers.add(entry);
                        }
                    }
                }
            }
            for (Element container : containers)
            {
                for (Element columnElement : directChildren(container, "columns")) //$NON-NLS-1$
                {
                    if (column.equalsIgnoreCase(directChildText(columnElement, "name"))) //$NON-NLS-1$
                    {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    static boolean containsRegistration(Element root, String container, String fqn)
    {
        return MetadataRegistration.containsRegistration(root, container, fqn);
    }

    private static String unavailableModelError(BmModelResolver.Resolution resolution,
        String stateStatement)
    {
        return ToolResult.error(resolution.actionableError(NAME, stateStatement)).toJson();
    }

    /**
     * Puts the blocking-reference list and count onto {@code result} — the SINGLE place every response
     * branch (preview / blocked / forced execute / form previews) emits them, so the legacy aliases
     * below can never drift from the canonical keys. Package-visible for tests.
     */
    static ToolResult putBlockingReferences(ToolResult result, List<Map<String, Object>> blocking)
    {
        return result
            .put("blockingReferences", blocking) //$NON-NLS-1$
            .put("blockingReferencesCount", blocking.size()) //$NON-NLS-1$
            // legacy aliases of blockingReferences*, kept for one release for wire compatibility (upstream review)
            .put("affectedReferences", blocking) //$NON-NLS-1$
            .put("affectedReferencesCount", blocking.size()); //$NON-NLS-1$
    }

    /** Emits the platform-prohibition side of the split. */
    private static ToolResult putPlatformProhibitions(ToolResult result,
        List<Map<String, Object>> prohibitions)
    {
        return result
            .put(KEY_PLATFORM_PROHIBITIONS, prohibitions)
            .put(KEY_PLATFORM_PROHIBITIONS_COUNT, prohibitions.size());
    }

    /** Emits both problem categories without changing the legacy reference aliases. */
    private static ToolResult putRefactoringProblems(ToolResult result, RefactoringProblems problems)
    {
        return putPlatformProhibitions(putBlockingReferences(result, problems.references),
            problems.prohibitions);
    }

    /** The two semantically different categories returned by EDT's refactoring status. */
    static final class RefactoringProblems
    {
        final List<Map<String, Object>> references = new ArrayList<>();
        final List<Map<String, Object>> prohibitions = new ArrayList<>();
        /** How many of {@link #prohibitions} are vendor-support locks, which force never overrides. */
        int supportLocks;

        boolean blocksDelete()
        {
            return !references.isEmpty() || !prohibitions.isEmpty();
        }
    }

    /** Prohibition key: set on an entry that is a vendor-support lock. */
    static final String KEY_SUPPORT_LOCK = "supportLock"; //$NON-NLS-1$

    /** The way out of a vendor-support lock, which force=true does not offer. */
    private static final String SUPPORT_LOCK_REMEDY = " Make the change in a configuration extension " //$NON-NLS-1$
        + "instead, or ask the user to allow changes to the locked objects in EDT's support settings " //$NON-NLS-1$
        + "(Configuration > Support > Support settings)."; //$NON-NLS-1$

    /**
     * Whether a refactoring problem is a vendor-support lock. EDT raises
     * {@link EditingForbiddenProblem} / {@link DeletionForbiddenProblem} from its editing-support
     * check, and once from a file-read failure; asking that check again about the problem's object
     * tells the two apart. Package-visible for tests.
     *
     * @param problem the refactoring problem
     * @return {@code true} for a support lock (including one the check cannot answer)
     */
    static boolean isSupportLock(IRefactoringProblem problem)
    {
        return VendorSupportGuard.isSupportLockProblem(problem);
    }

    /**
     * Splits the refactoring's blocking problems by the one verified semantic discriminator the EDT
     * API provides here: {@link CleanReferenceProblem} is a genuine incoming reference; every other
     * {@link IRefactoringProblem} is a platform prohibition, marked when it is a vendor-support lock
     * ({@link #isSupportLock}). Never throws on a single odd problem. Package-visible for tests.
     */
    static RefactoringProblems collectRefactoringProblems(IRefactoring refactoring)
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

    private static String previewMessage(RefactoringProblems problems)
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

    private static String blockedMessage(String fqn, RefactoringProblems problems)
    {
        if (problems.supportLocks > 0)
        {
            return "Cannot delete '" + fqn + "': EDT reports " + problems.supportLocks //$NON-NLS-1$ //$NON-NLS-2$
                + " vendor-support lock(s) on objects the delete would change (platformProhibitions " //$NON-NLS-1$
                + "entries with supportLock=true), and force=true does not override vendor support. " //$NON-NLS-1$
                + "Nothing was deleted." + SUPPORT_LOCK_REMEDY; //$NON-NLS-1$
        }
        if (problems.references.isEmpty())
        {
            return "Cannot delete '" + fqn + "': EDT reports " + problems.prohibitions.size() //$NON-NLS-1$ //$NON-NLS-2$
                + " platform prohibition(s). Resolve the platform restriction, or call again with " //$NON-NLS-1$
                + "force=true to delete anyway."; //$NON-NLS-1$
        }
        String message = "Cannot delete '" + fqn + "': it has " + problems.references.size() //$NON-NLS-1$ //$NON-NLS-2$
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

    private static String forcedConsentSubtitle(String fqn, RefactoringProblems problems)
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

    private static String forcedResultMessage(RefactoringProblems problems)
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
            Activator.logError("Error describing refactoring problem", e); //$NON-NLS-1$
        }
        return problemMap;
    }

    /**
     * Returns a human-readable FQN for a BM object. {@code bmGetFqn()} is only legal on top objects,
     * so for a nested object (e.g. a register dimension or a type item that holds the reference) we
     * climb to the owning top object and append the nested element's name when one is available.
     * Never throws.
     */
    private static String bmFqnSafe(IBmObject obj)
    {
        return BmObjectAddress.labelOrNull(obj);
    }

    // ==================== FORM members (cross-model hop) ====================

    /** The project's platform version, or {@code null} when it cannot be resolved. */
    private static Version platformVersionOf(ProjectContext ctx)
    {
        return com.ditrix.edt.mcp.server.utils.ProjectContext.platformVersion(ctx.project);
    }

    /** Preflights the supported batch and authorizes its single form write through the existing gate. */
    private String deleteFormBatch(Map<String, String> params)
    {
        MetadataDeleteBatch batch = MetadataDeleteBatch.parse(params);
        if (!batch.errors.isEmpty())
        {
            return batch.refusal();
        }
        try
        {
            String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
            ProjectContext ctx = resolveProjectAndScope(projectName, batch.operations.get(0).fqn);
            if (ctx.hasError())
            {
                return unchangedBatchError(ctx.error);
            }
            FormElementWriter.FormEditContext fctx = FormElementWriter.resolveForEdit(ctx.project,
                ctx.scope, batch.operations.get(0).ref.formPath,
                "Form not found. Use get_metadata_details to find the form before previewing operations.");
            Version version = platformVersionOf(ctx);
            List<Map<String, Object>> preview = FormElementWriter.readEditableForm(fctx, "DeleteFormBatchPreflight",
                (formModel, tx) -> formBatchPreflight(formModel, batch, version));
            if (!batch.errors.isEmpty())
            {
                return batch.refusal();
            }
            if (!JsonUtils.extractBooleanArgument(params, "confirm", false))
            {
                WriteScope.recordNothingQueued();
                return ToolResult.success().put(McpKeys.ACTION, VAL_PREVIEW).put("atomic", true)
                    .put(KEY_ITEMS, preview).put("applied", Collections.emptyList()).put("committed", false)
                    .put("rollbackPerformed", false).put("persistenceState", "unchanged")
                    .put(McpKeys.MESSAGE, "Preview only. Confirm the same operations to delete all targets in one "
                        + "model transaction. External references are not rewritten; re-check with get_metadata_details.")
                    .toJson();
            }
            ConsentPreview consent = new ConsentPreview("Delete form members",
                "Removes the listed members and their contained descendants from " + batch.operations.get(0).ref.formPath
                    + ". External references are not rewritten.", preview.stream().mapToInt(item ->
                        1 + ((List<?>)item.get("descendants")).size()).sum(),
                batch.operations.stream().map(op -> op.fqn).toList());
            String result = deleteWithConsent(consent, () -> performFormBatch(fctx, batch, version, preview));
            JsonObject outcome = JsonParser.parseString(result).getAsJsonObject();
            return ToolResult.isErrorPayload(result) && !outcome.has("applied")
                && !outcome.has("mutationOutcomeUnknown") && !outcome.has("mutationCommitted")
                    ? unchangedBatchError(result) : result;
        }
        catch (RuntimeException e)
        {
            String ready = FormValidationException.jsonOf(e);
            if (ready != null)
            {
                return unchangedBatchError(ready);
            }
            Activator.logError("Error preparing form delete batch", e);
            return unchangedBatchError(ToolResult.error("Cannot prepare operations: " + unwrapCauseMessage(e)
                + ". Inspect the form with get_metadata_details before retrying.").toJson());
        }
    }

    /** Resolves every target and its removal scope before any model mutation. */
    static List<Map<String, Object>> formBatchPreflight(EObject formModel, MetadataDeleteBatch batch, Version version)
    {
        List<Map<String, Object>> items = new ArrayList<>();
        List<EObject> targets = new ArrayList<>();
        for (MetadataDeleteBatch.Operation op : batch.operations)
        {
            boolean handler = FormElementWriter.isHandlerToken(op.ref.kindToken);
            EObject target = resolveFormTarget(formModel, op.ref, handler);
            targets.add(target);
            if (target == null)
            {
                batch.error(op.index, "invalidNow", JsonParser.parseString(formMemberNotFound(op.ref, handler,
                    formTargetAdvice(formModel, op.ref, handler, op.fqn, version)))
                    .getAsJsonObject().get("error").getAsString());
                continue;
            }
            if (target instanceof AbstractFormAttribute)
            {
                batch.error(op.index, "unsupportedBatch", "Target '" + op.fqn
                    + "' is an attribute/column. Use a separate delete_metadata call.");
                continue;
            }
            Map<String, Object> item = new java.util.LinkedHashMap<>();
            item.put("operationIndex", op.index);
            item.put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(op.fqn));
            item.put("name", op.ref.name);
            item.put("type", target.eClass().getName());
            List<Map<String, Object>> descendants = new ArrayList<>();
            boolean truncated = collectRemovedMembers(target, descendants);
            if (truncated)
            {
                batch.error(op.index, "unsupportedBatch", "Removal scope of '" + op.fqn
                    + "' exceeds the preview limit. Split this batch or delete the member separately.");
            }
            item.put("descendants", descendants);
            items.add(item);
        }
        for (int i = 0; i < targets.size(); i++)
        {
            for (int j = i + 1; j < targets.size(); j++)
            {
                EObject left = targets.get(i);
                EObject right = targets.get(j);
                if (left != null && right != null && (left == right
                    || EcoreUtil.isAncestor(left, right) || EcoreUtil.isAncestor(right, left)))
                {
                    batch.error(batch.operations.get(j).index, "dependsOnPriorOperation",
                        "Targets overlap with operation " + batch.operations.get(i).index
                            + ". Keep only the containing target (or remove the duplicate) and preview again.");
                }
            }
        }
        return items;
    }

    String performFormBatch(FormElementWriter.FormEditContext fctx, MetadataDeleteBatch batch, Version version,
        List<Map<String, Object>> authorized)
    {
        try
        {
            boolean exported = FormElementWriter.writeEditableForm(fctx, "DeleteFormBatch", (formModel, tx) -> {
                // Consent may have yielded to another editor. Recheck the whole scope before removing anything.
                List<Map<String, Object>> current = formBatchPreflight(formModel, batch, version);
                if (!batch.errors.isEmpty())
                {
                    throw new FormValidationException(batch.refusal());
                }
                if (!authorized.equals(current))
                {
                    throw new FormValidationException(unchangedBatchError(ToolResult.error(
                        "Form changed since consent. Preview the complete operations again before confirming.")
                        .put("reason", "batchScopeChanged").toJson()));
                }
                removeFormBatchTargets(formModel, batch);
            });
            return ToolResult.success().put(McpKeys.ACTION, VAL_EXECUTED).put("atomic", true)
                .put(KEY_ITEMS, authorized).put("applied", batch.indexes()).put("committed", true)
                .put("rollbackPerformed", false).put("exportSubmitted", exported)
                .put("persistenceState", "exportPending")
                .put("remainingState", "All listed targets and contained descendants removed. External references retained.")
                .put("safeRetry", "Do not repeat applied operations. Read back the form and check its markers and disk export.")
                .toJson();
        }
        catch (RuntimeException e)
        {
            String ready = FormValidationException.jsonOf(e);
            if (ready != null)
            {
                return ready;
            }
            // A commit/export failure outside the task body is opaque. Never infer rollback from it.
            Activator.logError("Error applying form delete batch", e);
            String error = WriteScope.markCurrentErrorAfterRecordedWrite(ToolResult.error(
                "Batch transaction/export failed: " + unwrapCauseMessage(e)
                    + ". Do not blindly repeat operations; inspect the form and disk first.")
                .put("possibleApplied", batch.indexes()).put("rollbackState", "unknown")
                .put("persistenceState", "unknown").put("reason", "batchOutcomeUnknown")
                .put("failedOperation", MetadataDeleteBatch.failedOperation(-1, null, "batchOutcomeUnknown",
                    unwrapCauseMessage(e)))
                .put("safeRetry", "Read back every target with get_metadata_details and inspect Form.form before retrying.")
                .toJson());
            JsonObject result = JsonParser.parseString(error).getAsJsonObject();
            if (result.has("mutationCommitted"))
            {
                result.addProperty("committed", true);
                result.addProperty("rollbackPerformed", false);
                result.addProperty("rollbackState", "notPerformed");
                result.add("applied", GsonProvider.get().toJsonTree(batch.indexes()));
                // The commit is recorded: the answer says so in its reason and text, not "outcome unknown".
                result.addProperty("reason", "failedAfterCommit");
                result.addProperty("error", "The batch committed to the model, then failed: " + unwrapCauseMessage(e)
                    + ". Do not repeat applied operations; read back the form and check its disk export.");
                result.addProperty("persistenceState", "unconfirmed");
                result.addProperty("remainingState",
                    "All listed targets and contained descendants removed in the model; disk export unconfirmed.");
                result.addProperty("safeRetry",
                    "Do not repeat applied operations. Read back the form and check its markers and disk export.");
                result.add("failedOperation", GsonProvider.get().toJsonTree(MetadataDeleteBatch.failedOperation(-1, null,
                    "failedAfterCommit", unwrapCauseMessage(e))));
                result.remove("possibleApplied");
            }
            return GsonProvider.toJson(result);
        }
    }

    /** Uses the same member writer as the single-item delete, inside the caller's one transaction. */
    static void removeFormBatchTargets(EObject formModel, MetadataDeleteBatch batch)
    {
        for (MetadataDeleteBatch.Operation op : batch.operations)
        {
            try
            {
                EObject target = resolveFormTarget(formModel, op.ref, FormElementWriter.isHandlerToken(op.ref.kindToken));
                FormElementWriter.removeFormMember(formModel, target);
            }
            catch (RuntimeException e)
            {
                throw new FormValidationException(ToolResult.error("Operation " + op.index + " ('" + op.fqn
                    + "') failed: " + unwrapCauseMessage(e) + ". The model transaction was rolled back; preview again.")
                    .put("reason", "batchOperationFailed").put("failedOperationIndex", op.index)
                    .put("failedOperation", MetadataDeleteBatch.failedOperation(op.index,
                        MetadataDeleteBatch.canonicalFqn(op.fqn), "batchOperationFailed", unwrapCauseMessage(e)))
                    .put("applied", Collections.emptyList()).put("committed", false).put("rollbackPerformed", true)
                    .put("persistenceState", "unchanged").put("remainingState", "Project unchanged by this batch.")
                    .put("safeRetry", "Correct the cause, preview the complete batch again, then confirm.").toJson());
            }
        }
    }

    static String unchangedBatchError(String error)
    {
        JsonObject result = JsonParser.parseString(error).getAsJsonObject();
        result.add("applied", new JsonArray());
        result.addProperty("committed", false);
        result.addProperty("rollbackPerformed", false);
        result.addProperty("persistenceState", "unchanged");
        result.addProperty("remainingState", "Project unchanged by this request.");
        result.addProperty("safeRetry", "Resolve the refusal, then preview the complete batch again.");
        // failedOperation and retry are added at the final answer boundary (finishAnswer), with the mutation
        // evidence the write base may still add to this answer.
        return GsonProvider.toJson(result);
    }

    private static String preserveBatchOutcome(Map<String, String> params, String result, String completed)
    {
        if (params.containsKey(MetadataDeleteBatch.OPERATIONS) && ToolResult.isErrorPayload(completed)
            && !ToolResult.isErrorPayload(result))
        {
            JsonObject error = JsonParser.parseString(completed).getAsJsonObject();
            JsonObject original = JsonParser.parseString(result).getAsJsonObject();
            for (String key : List.of("atomic", "applied", "committed", "rollbackPerformed", "items", "remainingState",
                "safeRetry", "exportSubmitted"))
            {
                if (original.has(key))
                {
                    error.add(key, original.get(key));
                }
            }
            error.addProperty("persistenceState", "unconfirmed");
            if (!error.has("failedOperation"))
            {
                String reason = error.has("reason") ? error.get("reason").getAsString() : "exportNotConfirmed";
                String message = error.has("error") ? error.get("error").getAsString() : "";
                error.add("failedOperation", GsonProvider.get().toJsonTree(
                    MetadataDeleteBatch.failedOperation(-1, null, reason, message)));
            }
            return GsonProvider.toJson(error);
        }
        return completed;
    }

    /** Deletes one form member; attributes/columns also use EDT's designer deletion service. */
    private String deleteFormMember(ProjectContext ctx, String normFqn,
        FormElementWriter.FormMemberRef ref, boolean confirm, String expectedHash)
    {
        final boolean handler = FormElementWriter.isHandlerToken(ref.kindToken);
        try
        {
            FormElementWriter.FormEditContext fctx = FormElementWriter.resolveForEdit(ctx.project,
                ctx.scope, ref.formPath,
                "Form not found for '" + normFqn + "'. Address a form member as " //$NON-NLS-1$ //$NON-NLS-2$
                    + "'Type.Object.Form.FormName.<Kind>.Name' or 'CommonForm.FormName.<Kind>.Name' " //$NON-NLS-1$
                    + "(Kind = Attribute / Command / Parameter / Field / Button / Group / " //$NON-NLS-1$
                    + "Decoration / Table / Column ('...Attribute.A.Column.Name' or " //$NON-NLS-1$
                    + "'...Attribute.A.Column.TabularSection.Name') / " //$NON-NLS-1$
                    + "Handler)."); //$NON-NLS-1$
            // The #343 advice may quote a corrected handler address, and whether the corrected
            // owner really carries that event is a question only the platform type can answer.
            final Version version = platformVersionOf(ctx);
            if (!confirm)
            {
                return buildFormDeletePreview(fctx, normFqn, ref, handler, version);
            }
            // Resolve and read the real preview BEFORE asking: a typo must answer "not found"
            // without ever raising a destructive dialog, and the prompt must list what will actually
            // be removed. The gate is the LAST check before the write, and runs outside any
            // transaction because it may block on a UI dialog (issue #331 / #295 review).
            FormDeletePreview data = readFormDeletePreview(fctx, ref, handler, normFqn, version);
            if (!data.found)
            {
                return formMemberNotFound(ref, handler, data.kindAdvice);
            }
            // Resolved BEFORE the gate: an unavailable platform service must refuse, not ask the user
            // to authorize a delete that cannot run.
            final FormAttributeDeleter attributeDeleter = attributeDeleterFor(data, normFqn);
            final List<String> authorizedScope = data.scope;
            return gateFormMemberDelete(normFqn, ref, handler, data, expectedHash,
                () -> performFormDelete(fctx, normFqn, ref, handler, version, attributeDeleter,
                    authorizedScope));
        }
        catch (Exception e)
        {
            String ready = FormValidationException.jsonOf(e);
            if (ready != null)
            {
                return ready;
            }
            Activator.logError("Error deleting form member", e); //$NON-NLS-1$
            return ToolResult.error("Failed to delete form member: " + unwrapCauseMessage(e)).toJson(); //$NON-NLS-1$
        }
    }

    /** Resolves the delete target: a handler (form/item container) or a member (attribute/command/item). */
    private static EObject resolveFormTarget(EObject formModel, FormElementWriter.FormMemberRef ref,
        boolean handler)
    {
        if (handler)
        {
            // The container is the form root, a form ITEM, or a form COMMAND (whose single Action
            // handler is its contained action - removing it clears the binding).
            EObject container = FormElementWriter.resolveHandlerContainer(formModel, ref);
            return container == null ? null : FormElementWriter.findFormHandler(container, ref.name);
        }
        return FormElementWriter.resolveFormMember(formModel, ref);
    }

    /**
     * The "not found" error for a form delete target. {@code advice} is the kind-mismatch tail computed
     * INSIDE the transaction (see {@link FormElementWriter#kindMismatchAdvice}): the resolution is
     * kind-aware (issue #343), so an address whose kind segment names another element's kind must say
     * which kind the same-named element really has instead of a bare "not found". Empty when there is
     * nothing to add, in which case the generic pointer is kept verbatim.
     */
    private static String formMemberNotFound(FormElementWriter.FormMemberRef ref, boolean handler,
        String advice)
    {
        if (handler)
        {
            // A non-empty advice here is only produced when the OWNER itself did not resolve (see
            // formTargetAdvice), so the miss is the owner's, not the handler's - saying "no event
            // handler" would blame the wrong thing about an element that does have one. The subject
            // follows the OWNER's token: a Command address misses a form COMMAND, not an item.
            if (!advice.isEmpty())
            {
                boolean commandOwner = FormElementWriter.kindForToken(ref.itemKindToken)
                    == FormElementWriter.Kind.COMMAND;
                return ToolResult.error((commandOwner ? "Form command not found: " //$NON-NLS-1$
                    : "Form item not found: ") + ref.itemName + " (kind '" //$NON-NLS-1$ //$NON-NLS-2$
                    + ref.itemKindToken + "') on " + ref.formPath + advice).toJson(); //$NON-NLS-1$
            }
            return ToolResult.error("No event handler for '" + ref.name + "' on " //$NON-NLS-1$ //$NON-NLS-2$
                + (ref.isItemLevel() ? ref.formPath + "." + ref.itemName : ref.formPath) //$NON-NLS-1$
                + ". Use get_metadata_details to list the handlers.").toJson(); //$NON-NLS-1$
        }
        return ToolResult.error("Form member not found: " + ref.name + " (kind '" + ref.kindToken //$NON-NLS-1$ //$NON-NLS-2$
            + "') on " + ref.formPath //$NON-NLS-1$
            + (advice.isEmpty() ? ". Use get_metadata_details to list the members." : advice)) //$NON-NLS-1$
            .toJson();
    }

    /**
     * The kind-mismatch advice for a delete target that did not resolve, computed on the tx-bound form
     * model: for an ITEM-LEVEL handler address the OWNER's kind segment is the one that can be wrong,
     * for a member address the leaf's. A FORM-LEVEL handler address ({@code ...Form.F.Handler.OnOpen})
     * carries no element kind segment at all - its leaf is an EVENT name - so it has no advice.
     *
     * <p>For a handler the advice is asked for ONLY when the owner itself did not resolve. Otherwise a
     * genuinely missing handler on a resolved owner would pick up advice about a same-named element of
     * another kind ({@code ...Command.Sync.Handler.Action} on an existing command {@code Sync} while a
     * BUTTON {@code Sync} also exists) and report an owner miss that did not happen.</p>
     */
    private static String formTargetAdvice(EObject formModel, FormElementWriter.FormMemberRef ref,
        boolean handler, String normFqn, Version version)
    {
        if (handler)
        {
            return FormElementWriter.resolveHandlerContainer(formModel, ref) != null
                ? "" //$NON-NLS-1$
                : FormElementWriter.handlerOwnerKindMismatchAdvice(formModel, ref, normFqn, version);
        }
        return FormElementWriter.kindMismatchAdvice(formModel, ref, normFqn);
    }

    /**
     * The FORM-MEMBER branch's authorization step: builds the prompt from what the preview actually
     * found and hands the branch's write to {@link #deleteWithConsent}. Package-private and taking the
     * write as a parameter so a unit test can drive THIS branch's prompt and refusal without an EDT
     * context; that the branch REACHES this step - and that no branch reaches a write without it - is
     * pinned separately by {@code DeleteMetadataConsentSinglePointRatchetTest} (issue #331).
     *
     * @param normFqn the normalized FQN being deleted
     * @param ref the parsed form-member ref
     * @param handler whether the FQN addresses an event handler
     * @param data what the read preview found
     * @param write this branch's mutation
     * @return the mutation's result, or the refusal error
     */
    String gateFormMemberDelete(String normFqn, FormElementWriter.FormMemberRef ref, boolean handler,
        FormDeletePreview data, String expectedHash, DeleteWrite write)
    {
        if (data.scope != null && expectedHash != null && !expectedHash.isBlank()
            && !ContentHash.matches(data.scopeSignature(normFqn), expectedHash))
        {
            return ToolResult.error("The form changed since the preview: expectedHash for '" + normFqn //$NON-NLS-1$
                + "' does not match its current deletion scope. Nothing was changed - run delete_metadata " //$NON-NLS-1$
                + "with confirm=false again, then pass its new contentHash as expectedHash with confirm=true.") //$NON-NLS-1$
                .toJson();
        }
        // The breakdown is DERIVED from what the walk actually found, not a fixed phrase naming the
        // kinds the walk used to follow: the prompt named "nested items, attribute columns" while an
        // event handler and a command's action went along unmentioned (issue #295 review).
        ConsentPreview preview = new ConsentPreview(
            handler ? "Delete form event handler" : "Delete form member", //$NON-NLS-1$ //$NON-NLS-2$
            (data.descendants.isEmpty()
                ? "Removes it from " + ref.formPath + '.' //$NON-NLS-1$
                : "Removes it and its " + data.descendants.size() //$NON-NLS-1$
                    + " contained member(s) (" + data.describeDescendants() + ")" //$NON-NLS-1$ //$NON-NLS-2$
                    + data.truncationNote() + " from " + ref.formPath + '.') //$NON-NLS-1$
                + data.boundItemsSentence(),
            1 + data.descendants.size() + data.removedAlongCount(), Collections.singletonList(normFqn));
        return deleteWithConsent(preview, write);
    }

    /**
     * The owned-FORM branch's authorization step, the twin of {@link #gateFormMemberDelete}: the
     * prompt is built from what the form's content ACTUALLY holds, read before this is called. A
     * constant "1" understated every form delete - the user authorized one element while the whole
     * {@code Form.form} (its items, attributes, columns and commands) went with it, which is exactly
     * what issue #331's acceptance criteria ask the prompt to say.
     *
     * @param normFqn the normalized form FQN being deleted
     * @param content what the form's content model holds
     * @param write this branch's mutation
     * @return the mutation's result, or the refusal error
     */
    String gateFormObjectDelete(String normFqn, FormContentSummary content, DeleteWrite write)
    {
        return deleteWithConsent(new ConsentPreview("Delete form", //$NON-NLS-1$
            "Removes the form and its content" //$NON-NLS-1$
                + (content.isEmpty() ? "" : " (" + content.describe() + ")") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + content.truncationNote()
                + " from the owner, clearing any default-form setting " //$NON-NLS-1$
                + "that pointed at it. Call confirm=false first to see the details.", //$NON-NLS-1$
            1 + content.total(), Collections.singletonList(normFqn)), write);
    }

    /**
     * Reads what the form's content model holds, inside a READ transaction, so the consent prompt can
     * name the real blast radius instead of a constant. Best-effort: a form whose editable content
     * cannot be read (no content model at all) answers an EMPTY summary, so the delete still proceeds
     * with a prompt that names the form alone - degrading the wording, never the operation.
     *
     * @param project the owning EDT project
     * @param mdForm the resolved MD form
     * @return what the content holds; empty when it could not be read
     */
    private static FormContentSummary readFormObjectContent(FormElementWriter.FormEditContext fctx)
    {
        // Resolving the BM services is NOT best-effort: when they are unavailable the delete cannot
        // happen either, so that is a DETERMINISTIC refusal and it must reach the caller before the
        // consent gate. Swallowing it here asked the user to authorize a delete that would then fail
        // below the authorization point with the very error the prompt had hidden (issue #295 review).
        try
        {
            return FormElementWriter.readEditableForm(fctx, "DeleteFormContentPreview", //$NON-NLS-1$
                (formModel, tx) -> summarizeFormContent(formModel));
        }
        catch (Exception e) // NOSONAR only the CONTENT read degrades - see above
        {
            // A form with no editable content model still deletes; only the prompt's wording degrades.
            Activator.logWarning("Could not read the form content for the delete prompt: " //$NON-NLS-1$
                + unwrapCauseMessage(e));
            return new FormContentSummary();
        }
    }

    /**
     * Test seam for {@link #summarizeFormContent}: the same summary feeds BOTH the consent prompt's
     * counts and the {@code confirm=false} preview's item list, so what it collects is asserted
     * directly.
     *
     * @param formModel the form content model
     * @return the summary
     */
    static FormContentSummary summarizeFormContentForTest(EObject formModel)
    {
        return summarizeFormContent(formModel);
    }

    /**
     * Everything a whole-form delete removes, read with {@link #collectRemovedMembers} - the SAME
     * containment walk the member delete uses, for the same reason: the radius of
     * {@code EcoreUtil.remove} is the containment closure, and any list of features to visit is a
     * list that will fall behind it.
     *
     * @param formModel the tx-bound form model
     * @return the summary
     */
    private static FormContentSummary summarizeFormContent(EObject formModel)
    {
        // THE SAME containment walk the member delete uses. Counting by feature name here - the items
        // tree, `attributes`, their `columns`, `formCommands` - understated a whole-form delete in
        // exactly the way it understated a member delete: EcoreUtil.remove also takes the named
        // non-FormItem containments (the form's own `handlers`, every element's `handlers`, a
        // command's `action`), and none of them was counted. Adding those three features would have
        // left the next one to be found the same way (issue #295 review).
        FormContentSummary summary = new FormContentSummary();
        summary.truncated = collectRemovedMembers(formModel, summary.elements);
        return summary;
    }

    /**
     * Reads what a form delete would remove, inside a READ transaction: the target's type and, for a
     * non-handler, every contained descendant (items subtree AND attribute columns). Shared by the
     * {@code confirm=false} preview and by the consent prompt, so the dialog lists exactly what the
     * preview promised - and so a typo answers "not found" without ever raising a destructive dialog
     * (issue #295 review).
     *
     * @param fctx the resolved form edit context
     * @param ref the parsed form-member ref
     * @param handler whether the FQN addresses an event handler
     * @return the preview data; {@code found} is false when the target does not exist
     */
    private FormDeletePreview readFormDeletePreview(FormElementWriter.FormEditContext fctx,
        FormElementWriter.FormMemberRef ref, boolean handler, String normFqn, Version version)
    {
        return FormElementWriter.readEditableForm(fctx, "DeleteFormMemberPreview", //$NON-NLS-1$
            (formModel, tx) ->
            {
                EObject target = resolveFormTarget(formModel, ref, handler);
                if (target == null)
                {
                    FormDeletePreview miss = new FormDeletePreview(); // found stays false
                    // The advice must be read HERE: the model is tx-bound and must not escape.
                    miss.kindAdvice = formTargetAdvice(formModel, ref, handler, normFqn, version);
                    return miss;
                }
                FormDeletePreview d = new FormDeletePreview();
                d.found = true;
                d.type = target.eClass().getName();
                if (!handler)
                {
                    d.truncated = collectRemovedMembers(target, d.descendants);
                }
                if (!handler && target instanceof AbstractFormAttribute)
                {
                    readAttributeDeletePreview(formModel, target, requireAttributeDeleter(normFqn), d);
                }
                return d;
            });
    }

    private String buildFormDeletePreview(FormElementWriter.FormEditContext fctx, String normFqn,
        FormElementWriter.FormMemberRef ref, boolean handler, Version version)
    {
        FormDeletePreview data = readFormDeletePreview(fctx, ref, handler, normFqn, version);
        return formDeletePreviewResult(normFqn, ref, handler, data);
    }

    static String formDeletePreviewResult(String normFqn, FormElementWriter.FormMemberRef ref,
        boolean handler, FormDeletePreview data)
    {
        if (!data.found)
        {
            return formMemberNotFound(ref, handler, data.kindAdvice);
        }

        List<Map<String, Object>> removed = new ArrayList<>();
        Map<String, Object> head = new java.util.LinkedHashMap<>();
        head.put("name", ref.name); //$NON-NLS-1$
        head.put("type", data.type); //$NON-NLS-1$
        removed.add(head);
        removed.addAll(data.descendants);
        removed.addAll(data.boundItems);
        removed.addAll(data.additionalColumns);
        removed.addAll(data.detachedObjects);

        String memberWord = handler ? KEY_HANDLER : KEY_MEMBER;
        String consequences = data.attribute
            ? data.boundItemsSentence() + data.mainAttributeNote(false)
                + " It is deleted through EDT's form-attribute service, as the form designer deletes it - " //$NON-NLS-1$
                + "the confirmed response lists what was actually removed. Call confirm=true with expectedHash " //$NON-NLS-1$
                + "set to this contentHash to apply only this scope." //$NON-NLS-1$
            : " Cross-references to it (a button's command) are NOT rewritten - " //$NON-NLS-1$
                + "re-check with get_metadata_details afterwards. Call confirm=true " //$NON-NLS-1$
                + "to apply."; //$NON-NLS-1$
        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, VAL_PREVIEW)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put(KEY_REFACTORING_TITLE, "Delete form " + memberWord + " " + ref.name) //$NON-NLS-1$ //$NON-NLS-2$
            .put(KEY_ITEMS, removed)
            .put(KEY_BLOCKING, false);
        if (data.scope != null)
        {
            result.put("contentHash", ContentHash.of(data.scopeSignature(normFqn))); //$NON-NLS-1$
        }
        return putBlockingReferences(result, Collections.emptyList())
            .put(McpKeys.MESSAGE, "Preview: deleting '" + ref.name + "' (" + data.type + ") from " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + MetadataTypeUtils.toCanonicalEnglishFqn(ref.formPath) + " would remove " //$NON-NLS-1$
                + (data.descendants.isEmpty()
                    ? "the " + memberWord + " itself." //$NON-NLS-1$ //$NON-NLS-2$
                    : "it and its " + data.descendants.size() + " contained member(s) (" //$NON-NLS-1$ //$NON-NLS-2$
                        + data.describeDescendants() + ")" + data.truncationNote() + ".") //$NON-NLS-1$ //$NON-NLS-2$
                + consequences)
            .toJson();
    }

    /**
     * Delete inside a WRITE transaction, then export. A form attribute or column goes through EDT's
     * form-attribute service ({@code attributeDeleter}), which also removes the items bound to it and
     * unbinds the ones whose path no longer resolves - the designer's delete; any other member is
     * removed directly, with the symmetric form-binding cleanup. {@code authorizedScope} is what the
     * consent covered ({@link FormDeletePreview#scope}); an attribute delete whose scope differs now
     * is refused before anything changes.
     */
    String performFormDelete(FormElementWriter.FormEditContext fctx, String normFqn,
        FormElementWriter.FormMemberRef ref, boolean handler, Version version,
        FormAttributeDeleter attributeDeleter, List<String> authorizedScope)
    {
        final String[] capturedType = new String[1];
        final AttributeDeleteOutcome[] outcome = new AttributeDeleteOutcome[1];
        // An attribute delete commits through the global editing context, as the designer's does, so
        // EDT's own save also deletes the file of an extInfo object it detaches.
        boolean persisted = FormElementWriter.writeEditableForm(fctx, "DeleteFormMember", //$NON-NLS-1$
            (formModel, tx) ->
            {
                EObject target = resolveFormTarget(formModel, ref, handler);
                if (target == null)
                {
                    // Thrown (not flagged): rolls the unchanged tx back and skips the export.
                    throw new FormValidationException(formMemberNotFound(ref, handler,
                        formTargetAdvice(formModel, ref, handler, normFqn, version)));
                }
                capturedType[0] = target.eClass().getName();
                if (!handler && target instanceof AbstractFormAttribute)
                {
                    // The deleter was resolved before the gate for an attribute PREVIEW; a target that
                    // only turned into an attribute since then is refused rather than half-handled.
                    if (attributeDeleter == null)
                    {
                        throw new FormValidationException(attributeServiceUnavailable(normFqn));
                    }
                    outcome[0] = deleteAttributeInTx(formModel, target, tx, attributeDeleter, normFqn,
                        authorizedScope);
                    return;
                }
                // Items are containments, so removing a Group/Table cascades its contained subtree.
                // The writer also prunes dynamic-list UseAlways paths no remaining item references.
                FormElementWriter.removeFormMember(formModel, target);
            }, attributeDeleter != null);

        return formDeleteResult(normFqn, ref, handler, capturedType[0], outcome[0], persisted);
    }

    /**
     * The confirmed form-member delete's response. A detached object's file carries no
     * {@code fileRemoval} yet: {@link #refreshAfterExportAwait} observes it after the export barrier.
     */
    static String formDeleteResult(String normFqn, FormElementWriter.FormMemberRef ref,
        boolean handler, String type, AttributeDeleteOutcome outcome, boolean persisted)
    {
        String head = "Deleted form " + (handler ? KEY_HANDLER : KEY_MEMBER) + " '" + ref.name //$NON-NLS-1$ //$NON-NLS-2$
            + "' (" + type + ") from " + MetadataTypeUtils.toCanonicalEnglishFqn(ref.formPath) //$NON-NLS-1$ //$NON-NLS-2$
            + (persisted ? PERSISTED_CLAUSE
                : " (in-memory only; on-disk write did not complete - re-check before relying on " //$NON-NLS-1$
                    + "it)."); //$NON-NLS-1$
        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, VAL_EXECUTED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)); //$NON-NLS-1$
        if (!persisted)
        {
            // The structured partial-result signal, not only the prose above.
            result.put(KEY_PERSISTED, false);
        }
        if (outcome != null)
        {
            outcome.recordDetachedFiles();
            List<Map<String, Object>> removed = new ArrayList<>();
            removed.add(formItem(ref.name, type));
            removed.addAll(outcome.entries());
            result.put(KEY_ITEMS, removed);
            head += outcome.describe();
            if (!outcome.detached.isEmpty())
            {
                result.put(KEY_FORM_CHECK, outcome.formCheck(ref));
            }
        }
        return result.put(McpKeys.MESSAGE, head).toJson();
    }

    // ==================== FORM attribute (EDT's designer delete) ====================

    /** How many removed members a form-attribute delete lists per kind; the counts are always exact. */
    static final int MAX_LISTED_BOUND_ITEMS = 50;

    /** How many members the "form changed since the preview" refusal names per direction. */
    private static final int MAX_NAMED_SCOPE_CHANGES = 10;

    /** Item key: the data path an item is (or was) bound to. */
    private static final String KEY_DATA_PATH = "dataPath"; //$NON-NLS-1$

    /** Item key: present and true on an item that stays but loses its data path. */
    private static final String KEY_UNBOUND = "unbound"; //$NON-NLS-1$

    /** Item key: present and true on a member removed only because a removed item contains it. */
    private static final String KEY_CONTAINED = "contained"; //$NON-NLS-1$

    /** Item key: the table path of the additional-column entry a removed column belonged to. */
    private static final String KEY_TABLE_PATH = "tablePath"; //$NON-NLS-1$

    /** Item key: present and true on a separate BM object detached with the attribute's extInfo. */
    private static final String KEY_DETACHED = "detached"; //$NON-NLS-1$

    /** Item key: the extInfo kind a detached object hung from. */
    private static final String KEY_EXT_INFO = "extInfo"; //$NON-NLS-1$

    /** Item key: the project-relative file a detached object was stored in. */
    private static final String KEY_FILE = "file"; //$NON-NLS-1$

    /** Item key: that file's state observed after the export - {@link DetachedFileState}. */
    private static final String KEY_FILE_REMOVAL = "fileRemoval"; //$NON-NLS-1$

    /** Internal result member: the Form.form and attribute (column) the hook re-reads; always stripped there. */
    private static final String KEY_FORM_CHECK = "formCheck"; //$NON-NLS-1$

    /**
     * Internal result member: the canonical address the forced-delete registration check compares when it
     * differs from the echoed {@code fqn}; always stripped in {@link #refreshAfterExportAwait}.
     */
    private static final String KEY_REGISTRATION_TARGET = "registrationTarget"; //$NON-NLS-1$
    private static final String FORM_CHECK_FILES = "files"; //$NON-NLS-1$
    private static final String FORM_CHECK_ATTRIBUTE = "attribute"; //$NON-NLS-1$
    private static final String FORM_CHECK_COLUMN = "column"; //$NON-NLS-1$
    private static final String FORM_CHECK_TABLE_PATH = "tablePath"; //$NON-NLS-1$

    /**
     * Internal result member: the project-relative resource folder of a deleted form, whose removal
     * {@link #awaitDiskExport} reports; always stripped there.
     */
    static final String KEY_FORM_FOLDER = "formFolderToRemove"; //$NON-NLS-1$

    /** Internal result member: that folder's {@link FolderRemoval}, absent when there was nothing to remove. */
    static final String KEY_FORM_FOLDER_REMOVAL = "formFolderRemoval"; //$NON-NLS-1$

    /** Preview item key: true when EDT's export of the confirmed delete removes the detached object's {@code file}. */
    private static final String KEY_DELETED_FROM_DISK = "deletedFromDisk"; //$NON-NLS-1$

    /** Item key: the kept field a dropped choice-parameter link belonged to. */
    private static final String KEY_FIELD = "field"; //$NON-NLS-1$

    /**
     * The deleter for an attribute target, resolved inside the preview read; refuses when EDT's
     * delete is unavailable - there is no own predictor or remover to fall back to. The refusal is
     * logged through {@link Refusals}: the reflection or injection failure behind it was already
     * logged at ERROR where {@code EdtServices} caught it.
     *
     * @param normFqn the normalized FQN being deleted
     * @return the deleter
     * @throws FormValidationException carrying the refusal when it is unavailable
     */
    FormAttributeDeleter requireAttributeDeleter(String normFqn)
    {
        FormAttributeDeleter deleter = formAttributeDeleters.get();
        if (deleter == null)
        {
            FormValidationException refusal = new FormValidationException(attributeServiceUnavailable(normFqn));
            Refusals.log("delete_metadata: EDT's form-attribute delete is unavailable", refusal); //$NON-NLS-1$
            throw refusal;
        }
        return deleter;
    }

    /**
     * The deleter for a confirmed attribute delete, resolved before the consent gate; {@code null}
     * for a member that is not an attribute (it never needs the service).
     *
     * @param data what the preview read found
     * @param normFqn the normalized FQN being deleted
     * @return the deleter, or {@code null} for a non-attribute member
     * @throws FormValidationException carrying the refusal when the platform service is unavailable
     */
    FormAttributeDeleter attributeDeleterFor(FormDeletePreview data, String normFqn)
    {
        if (!data.attribute)
        {
            return null;
        }
        return data.deleter != null ? data.deleter : requireAttributeDeleter(normFqn);
    }

    /** The refusal when EDT's form-attribute service cannot be reached. */
    static String attributeServiceUnavailable(String normFqn)
    {
        return ToolResult.error("Cannot delete form attribute '" + normFqn + "': EDT's form-attribute " //$NON-NLS-1$ //$NON-NLS-2$
            + "service (the designer's delete, which also removes the items bound to the attribute) " //$NON-NLS-1$
            + "is unavailable, so nothing was changed. Wait for the form bundle to start (get_server_status) " //$NON-NLS-1$
            + "and retry, or delete the attribute in the EDT form editor.").toJson(); //$NON-NLS-1$
    }

    /**
     * Fills the attribute half of a form-member preview from EDT's own prediction ({@code plan}): the
     * items its collector removes plus every named member inside them, the additional columns a
     * column's delete drops, and the extInfo object it detaches with the file the confirmed delete
     * removes - each list capped at
     * {@link #MAX_LISTED_BOUND_ITEMS}, the counts exact - and the {@link FormDeletePreview#scope} a
     * confirmed delete is checked against.
     *
     * @param formModel the tx-bound content form
     * @param attribute the attribute or column being deleted
     * @param deleter EDT's delete (or a test fake)
     * @param data receives the findings
     */
    static void readAttributeDeletePreview(EObject formModel, EObject attribute, FormAttributeDeleter deleter,
        FormDeletePreview data)
    {
        data.attribute = true;
        data.deleter = deleter;
        data.main = FormElementWriter.isMainAttribute(attribute);
        data.rootExtInfo = rootExtInfoKind(formModel);
        FormAttributeDeletion.Plan plan = deleter.plan(formModel, attribute);
        data.itemsKept = plan.itemsKept;
        data.unresolved = plan.unresolved;
        Set<EObject> roots = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        roots.addAll(plan.bound);
        for (EObject root : plan.bound)
        {
            if (hasAncestorIn(root, roots))
            {
                continue; // listed in the walk of the removed item that contains it
            }
            data.addRemoved(root, false);
            List<EObject> inside = new ArrayList<>();
            data.removalTruncated |= collectRemovedObjects(root, inside);
            for (EObject member : inside)
            {
                data.addRemoved(member, !roots.contains(member));
            }
        }
        for (EObject entry : plan.additionalColumns)
        {
            String tablePath = tablePathOf(entry);
            List<EObject> inside = new ArrayList<>();
            data.removalTruncated |= collectRemovedObjects(entry, inside);
            for (EObject column : inside)
            {
                data.addAdditionalColumn(column, tablePath);
            }
        }
        Map<FormAttributeDeletion.Detached, IFile> files = filesOf(plan, deleter);
        for (FormAttributeDeletion.Detached detached : plan.detached)
        {
            Map<String, Object> entry = detachedEntry(detached);
            IFile file = files.get(detached);
            if (file != null)
            {
                entry.put(KEY_FILE, fileLabelOf(file));
                entry.put(KEY_DELETED_FROM_DISK, Boolean.TRUE);
            }
            data.detachedObjects.add(entry);
        }
        // Which kept-field choice links EDT's cleaner drops hangs on its element-path resolution: disclosed, not predicted.
        for (EObject member : PersistedContents.descendants(formModel))
        {
            if (member instanceof FormChoiceParameterLink && !hasAncestorIn(member, roots))
            {
                data.keptChoiceLinks = true;
                break;
            }
        }
        data.scope = scopeOf(formModel, attribute, plan, files);
    }

    /** The file of each detached object, resolved once per transaction; {@code null} when unresolved. */
    private static Map<FormAttributeDeletion.Detached, IFile> filesOf(FormAttributeDeletion.Plan plan,
        FormAttributeDeleter deleter)
    {
        Map<FormAttributeDeletion.Detached, IFile> files = new java.util.IdentityHashMap<>();
        for (FormAttributeDeletion.Detached detached : plan.detached)
        {
            files.put(detached, deleter.fileOf(detached.object));
        }
        return files;
    }

    /**
     * The form files the delete writes: the content form's own and, for an adopted attribute, its base-form
     * copy - a separate top object EDT's delete also edits. Empty when the content form's is unresolved; a
     * {@code null} entry is a required base copy that did not resolve.
     */
    private static List<IFile> formFilesOf(EObject formModel, FormAttributeDeleter deleter, boolean adopted)
    {
        List<IFile> files = new ArrayList<>();
        IFile own = deleter.fileOf(formModel);
        if (own == null)
        {
            return files;
        }
        files.add(own);
        if (adopted)
        {
            Form baseForm = formModel instanceof Form ? ((Form)formModel).getBaseForm() : null;
            files.add(baseForm == null || baseForm.eIsProxy() ? null : deleter.fileOf(baseForm));
        }
        return files;
    }

    /** The project-relative path the preview, the scope and the removal report all name a file by. */
    private static String fileLabelOf(IFile file)
    {
        return file.getProjectRelativePath().toString();
    }

    /** A detached object's scope key: {@code "<file> id=<n>"}, either part alone, or {@code ""}. */
    private static String detachedKeyOf(EObject object, IFile file)
    {
        String id = object instanceof IBmObject && ((IBmObject)object).bmGetEngine() != null
            ? DETACHED_ID_PREFIX + ((IBmObject)object).bmGetId() : ""; //$NON-NLS-1$
        if (file == null)
        {
            return id;
        }
        return id.isEmpty() ? fileLabelOf(file) : fileLabelOf(file) + ' ' + id;
    }

    /** Marks the BM id part of a detached object's scope key. */
    private static final String DETACHED_ID_PREFIX = "id="; //$NON-NLS-1$

    /** Whether a proper ancestor of {@code object} is in {@code roots}. */
    private static boolean hasAncestorIn(EObject object, Set<EObject> roots)
    {
        for (EObject up = object.eContainer(); up != null; up = up.eContainer())
        {
            if (roots.contains(up))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Everything EDT's delete of {@code attribute} takes, as stable identities (containment path by
     * name, then EClass) that survive into another transaction: the attribute and its own members,
     * each removed item with its subtree, each dropped additional-column entry with its columns, and
     * each detached extInfo object keyed by its file (or BM id). The consent covers exactly this
     * multiset: one identity per object, so same-named siblings count separately.
     *
     * @param formModel the tx-bound content form
     * @param attribute the attribute or column being deleted
     * @param plan EDT's prediction for it
     * @param files the file of each detached object ({@link #filesOf})
     * @return the sorted identities
     * @throws FormValidationException when a walk hit its node bound - a cut scope authorizes nothing
     */
    static List<String> scopeOf(EObject formModel, EObject attribute, FormAttributeDeletion.Plan plan,
        Map<FormAttributeDeletion.Detached, IFile> files)
    {
        List<EObject> walked = new ArrayList<>();
        walked.add(attribute);
        boolean truncated = collectRemovedObjects(attribute, walked);
        for (EObject root : plan.bound)
        {
            walked.add(root);
            truncated |= collectRemovedObjects(root, walked);
        }
        for (EObject entry : plan.additionalColumns)
        {
            walked.add(entry);
            truncated |= collectRemovedObjects(entry, walked);
        }
        if (truncated)
        {
            throw new FormValidationException(ToolResult.error("Cannot delete this form attribute: its removal " //$NON-NLS-1$
                + "scope is larger than " + FormStructureReader.MAX_NODES + " members, so nothing was changed. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Delete its contents first, or delete it in the EDT form designer.").toJson()); //$NON-NLS-1$
        }
        // A bound item inside another bound item is walked twice; each object counts once.
        Set<EObject> members = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        List<String> scope = new ArrayList<>();
        for (EObject member : walked)
        {
            if (members.add(member))
            {
                scope.add(identityOf(formModel, member));
            }
        }
        String owner = identityOf(formModel, attribute);
        for (FormAttributeDeletion.Detached detached : plan.detached)
        {
            scope.add(owner + '/' + detached.extInfo + '.' + detached.feature + '['
                + detachedKeyOf(detached.object, files.get(detached)) + "]:" //$NON-NLS-1$
                + detached.object.eClass().getName());
        }
        if (plan.itemsKept)
        {
            scope.add("(bound items kept)"); //$NON-NLS-1$
        }
        Collections.sort(scope);
        return scope;
    }

    /**
     * {@code feature[name]/...:EClass} from the form down. An additional-column entry is keyed by its
     * table path (plus {@code #n} for the n-th repeat), any other unnamed list member by its index.
     */
    private static String identityOf(EObject formModel, EObject member)
    {
        Deque<String> segments = new ArrayDeque<>();
        for (EObject object = member; object != null && object != formModel; object = object.eContainer())
        {
            EStructuralFeature feature = object.eContainingFeature();
            String name = ownNameOf(object);
            String key = name != null ? name
                : object instanceof FormAttributeAdditionalColumns ? tablePathKeyOf(object)
                : feature != null && feature.isMany()
                    ? "#" + ((List<?>)object.eContainer().eGet(feature)).indexOf(object) : ""; //$NON-NLS-1$ //$NON-NLS-2$
            segments.push((feature == null ? "?" : feature.getName()) + '[' + key + ']'); //$NON-NLS-1$
        }
        return String.join("/", segments) + ':' + member.eClass().getName(); //$NON-NLS-1$
    }

    /** An additional-column entry's table path, with {@code #n} when n earlier siblings share it. */
    private static String tablePathKeyOf(EObject entry)
    {
        String path = tablePathOf(entry);
        int repeat = 0;
        for (Object sibling : (List<?>)entry.eContainer().eGet(entry.eContainingFeature()))
        {
            if (sibling == entry)
            {
                break;
            }
            if (sibling instanceof EObject && path.equals(tablePathOf((EObject)sibling)))
            {
                repeat++;
            }
        }
        return repeat == 0 ? path : path + '#' + repeat;
    }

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
        int id = key.lastIndexOf(' ' + DETACHED_ID_PREFIX);
        if (id > 0)
        {
            return key.substring(0, id); // the file, without the BM id
        }
        return key.isEmpty() || key.startsWith("#") || key.startsWith(DETACHED_ID_PREFIX) ? last.substring(0, open) : key; //$NON-NLS-1$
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

    /**
     * Runs EDT's attribute delete on the tx-bound model and OBSERVES what it did. First the plan is
     * recomputed here and compared with {@code authorizedScope} - a delete that would now take more
     * (or less) than the consent covered is refused before anything changes. Then every persisted
     * named member of the form (and every choice-parameter link) is snapshotted with its nearest
     * named container and its data path, and afterwards reported as removed ({@code contained} when
     * that container went too), unbound (kept, path cleared) or, for a link of a kept field, dropped
     * from it; each planned extInfo object is reported as detached or left attached. A
     * delete that left the attribute in place throws, rolling the transaction back.
     *
     * @param formModel the tx-bound content form
     * @param target the tx-bound attribute or column
     * @param tx the open write transaction
     * @param deleter the platform delete (or a test fake)
     * @param normFqn the FQN, for the refusals
     * @param authorizedScope what the consent covered ({@link FormDeletePreview#scope})
     * @return what was removed, unbound, dropped and detached
     */
    static AttributeDeleteOutcome deleteAttributeInTx(EObject formModel, EObject target, IBmTransaction tx,
        FormAttributeDeleter deleter, String normFqn, List<String> authorizedScope)
    {
        FormAttributeDeletion.Plan plan = deleter.plan(formModel, target);
        // The files are resolved before the check, so the one removed is the one the scope disclosed.
        Map<FormAttributeDeletion.Detached, IFile> files = filesOf(plan, deleter);
        List<String> scope = scopeOf(formModel, target, plan, files);
        if (!scope.equals(authorizedScope))
        {
            throw new FormValidationException(scopeChangedError(normFqn, authorizedScope, scope));
        }
        AttributeDeleteOutcome outcome = new AttributeDeleteOutcome();
        if (!plan.detached.isEmpty())
        {
            // Only an adopted attribute's delete also edits the base-form copy (the plan's itemsKept).
            outcome.formFiles.addAll(formFilesOf(formModel, deleter, plan.itemsKept));
        }
        outcome.main = FormElementWriter.isMainAttribute(target);
        outcome.rootExtInfo = rootExtInfoKind(formModel);
        collectRemovedMembers(target, outcome.columns);
        List<EObject> members = new ArrayList<>();
        Map<EObject, EObject> owners = new java.util.IdentityHashMap<>();
        Map<EObject, String> paths = new java.util.IdentityHashMap<>();
        Map<EObject, String> tablePaths = new java.util.IdentityHashMap<>();
        for (EObject member : PersistedContents.descendants(formModel))
        {
            boolean link = member instanceof FormChoiceParameterLink;
            if ((link || ownNameOf(member) != null) && member != target && !EcoreUtil.isAncestor(target, member))
            {
                members.add(member);
                // A link belongs to the field holding it, named or not.
                owners.put(member, link ? fieldOf(member) : namedOwnerOf(formModel, member));
                paths.put(member, link ? dottedOf(((FormChoiceParameterLink)member).getDatapath())
                    : FormAttributeDeletion.pathOf(member));
                if (member.eContainer() instanceof FormAttributeAdditionalColumns)
                {
                    tablePaths.put(member, tablePathOf(member.eContainer()));
                }
            }
        }

        deleter.delete(tx, target);

        if (EcoreUtil.isAncestor(formModel, target))
        {
            throw new FormValidationException(ToolResult.error("EDT's form-attribute delete left '" //$NON-NLS-1$
                + normFqn + "' in the form, so nothing was changed. Delete it in the EDT form editor " //$NON-NLS-1$
                + "and report the case.").toJson()); //$NON-NLS-1$
        }
        for (EObject member : members)
        {
            String path = paths.get(member);
            if (!EcoreUtil.isAncestor(formModel, member))
            {
                EObject owner = owners.get(member);
                boolean contained = owner != null && !EcoreUtil.isAncestor(formModel, owner);
                if (member instanceof FormChoiceParameterLink && owner != null && !contained)
                {
                    // EDT's cleaner dropped it from a field the delete kept.
                    Map<String, Object> entry = itemEntry(member, path, false, false);
                    if (ownNameOf(owner) != null)
                    {
                        entry.put(KEY_FIELD, ownNameOf(owner));
                    }
                    outcome.droppedLinks.add(entry);
                    continue;
                }
                Map<String, Object> entry = itemEntry(member, path, contained, false);
                if (tablePaths.containsKey(member))
                {
                    entry.put(KEY_TABLE_PATH, tablePaths.get(member));
                }
                outcome.removed.add(entry);
            }
            else if (!(member instanceof FormChoiceParameterLink) && !path.isEmpty()
                && FormAttributeDeletion.pathOf(member).isEmpty())
            {
                outcome.unbound.add(itemEntry(member, path, false, true));
            }
        }
        for (FormAttributeDeletion.Detached detached : plan.detached)
        {
            if (FormAttributeDeletion.isDetached(detached.object))
            {
                outcome.detached.add(detachedEntry(detached));
                outcome.detachedFiles.add(files.get(detached));
            }
            else
            {
                outcome.leftAttached.add(detachedEntry(detached));
            }
        }
        return outcome;
    }

    /** The nearest named container of {@code member} below the form root, or {@code null}. */
    private static EObject namedOwnerOf(EObject formModel, EObject member)
    {
        for (EObject up = member.eContainer(); up != null && up != formModel; up = up.eContainer())
        {
            if (ownNameOf(up) != null)
            {
                return up;
            }
        }
        return null;
    }

    /** The form field holding a choice-parameter link, or {@code null}. */
    private static EObject fieldOf(EObject link)
    {
        EObject up = link.eContainer();
        while (up != null && !(up instanceof FormField))
        {
            up = up.eContainer();
        }
        return up;
    }

    /** The dotted table path of an additional-column entry, or {@code ""}. */
    private static String tablePathOf(EObject entry)
    {
        return dottedOf(entry instanceof FormAttributeAdditionalColumns
            ? ((FormAttributeAdditionalColumns)entry).getTablePath() : null);
    }

    /** A data path's segments joined by dots, or {@code ""} for none. */
    private static String dottedOf(AbstractDataPath path)
    {
        return path == null ? "" : String.join(".", path.getSegments()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** One {name, type[, dataPath][, contained][, unbound]} entry for a form member. */
    private static Map<String, Object> itemEntry(EObject item, String dataPath, boolean contained,
        boolean unbound)
    {
        Map<String, Object> entry = formItem(ownNameOf(item), item.eClass().getName());
        if (dataPath != null && !dataPath.isEmpty())
        {
            entry.put(KEY_DATA_PATH, dataPath);
        }
        if (contained)
        {
            entry.put(KEY_CONTAINED, Boolean.TRUE);
        }
        if (unbound)
        {
            entry.put(KEY_UNBOUND, Boolean.TRUE);
        }
        return entry;
    }

    /** One {name: feature, type, extInfo, detached} entry for an extInfo object EDT detaches. */
    private static Map<String, Object> detachedEntry(FormAttributeDeletion.Detached detached)
    {
        Map<String, Object> entry = formItem(detached.feature, detached.object.eClass().getName());
        entry.put(KEY_EXT_INFO, detached.extInfo);
        entry.put(KEY_DETACHED, Boolean.TRUE);
        return entry;
    }

    /** " the attribute's DynamicListExtInfo.listSettings (DataCompositionSettings)" per entry, joined. */
    private static String detachedNamesOf(List<Map<String, Object>> entries)
    {
        List<String> names = new ArrayList<>();
        for (Map<String, Object> entry : entries)
        {
            names.add(entry.get(KEY_EXT_INFO) + "." + entry.get("name") + " (" + entry.get("type") + ")"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        }
        return String.join(", ", names); //$NON-NLS-1$
    }

    /** The EClass name of the form root's extInfo, or {@code null} when it has none. */
    private static String rootExtInfoKind(EObject formModel)
    {
        EStructuralFeature feature = formModel.eClass().getEStructuralFeature("extInfo"); //$NON-NLS-1$
        Object value = feature instanceof EReference && !feature.isMany() ? formModel.eGet(feature) : null;
        return value instanceof EObject ? ((EObject)value).eClass().getName() : null;
    }

    /** Splits removal entries into the directly removed ones and those only contained in them. */
    private static List<Map<String, Object>> entriesWhere(List<Map<String, Object>> entries, boolean contained)
    {
        List<Map<String, Object>> picked = new ArrayList<>();
        for (Map<String, Object> entry : entries)
        {
            if (Boolean.TRUE.equals(entry.get(KEY_CONTAINED)) == contained)
            {
                picked.add(entry);
            }
        }
        return picked;
    }

    /** What a confirmed form-attribute delete did, observed on the model (no tx-bound EObject). */
    static final class AttributeDeleteOutcome
    {
        boolean main;
        String rootExtInfo;
        final List<Map<String, Object>> columns = new ArrayList<>();
        final List<Map<String, Object>> removed = new ArrayList<>();
        final List<Map<String, Object>> unbound = new ArrayList<>();
        /** The choice-parameter links EDT's cleaner dropped from kept fields ({@code field} names each). */
        final List<Map<String, Object>> droppedLinks = new ArrayList<>();
        final List<Map<String, Object>> detached = new ArrayList<>();
        /** The file of each {@link #detached} object, read before the detach; {@code null} when unresolved. */
        final List<IFile> detachedFiles = new ArrayList<>();
        /** The form files the delete writes, resolved only when something is detached; empty when unresolved. */
        final List<IFile> formFiles = new ArrayList<>();

        /** What the hook re-reads: the form files and the deleted attribute (and column). */
        Map<String, Object> formCheck(FormElementWriter.FormMemberRef ref)
        {
            Map<String, Object> check = new java.util.LinkedHashMap<>();
            List<String> files = new ArrayList<>();
            formFiles.forEach(file -> files.add(file == null ? "" : fileLabelOf(file))); //$NON-NLS-1$
            check.put(FORM_CHECK_FILES, files);
            boolean column = ref.ownerAttributeName != null;
            check.put(FORM_CHECK_ATTRIBUTE, column ? ref.ownerAttributeName : ref.name);
            if (column)
            {
                check.put(FORM_CHECK_COLUMN, ref.name);
                if (ref.isAdditionalColumn())
                {
                    check.put(FORM_CHECK_TABLE_PATH, String.join(".", ref.additionalTablePath())); //$NON-NLS-1$
                }
            }
            return check;
        }
        final List<Map<String, Object>> leftAttached = new ArrayList<>();
        /** The message tail for the detached objects whose file could not be resolved. */
        private final StringBuilder fileNotes = new StringBuilder();

        /**
         * Names each detached object's {@code file} on its entry for the post-barrier observation; an
         * unresolved one is {@link DetachedFileState#UNVERIFIED} at once and noted in the message.
         */
        void recordDetachedFiles()
        {
            for (int i = 0; i < detached.size(); i++)
            {
                Map<String, Object> entry = detached.get(i);
                IFile file = detachedFiles.get(i);
                if (file == null)
                {
                    entry.put(KEY_FILE_REMOVAL, DetachedFileState.UNVERIFIED.name());
                    fileNotes.append(" The file of ").append(entry.get(KEY_EXT_INFO)).append('.') //$NON-NLS-1$
                        .append(entry.get("name")) //$NON-NLS-1$
                        .append(" could not be resolved, so its removal is not confirmed - check the form folder."); //$NON-NLS-1$
                    continue;
                }
                entry.put(KEY_FILE, fileLabelOf(file));
            }
        }

        /** The response's extra items: columns, the first removed / unbound members and dropped links, detached objects. */
        List<Map<String, Object>> entries()
        {
            List<Map<String, Object>> all = new ArrayList<>(columns);
            all.addAll(removed.subList(0, Math.min(removed.size(), MAX_LISTED_BOUND_ITEMS)));
            all.addAll(unbound.subList(0, Math.min(unbound.size(), MAX_LISTED_BOUND_ITEMS)));
            all.addAll(droppedLinks.subList(0, Math.min(droppedLinks.size(), MAX_LISTED_BOUND_ITEMS)));
            all.addAll(detached);
            return all;
        }

        /** The message tail: what went with the attribute, and the main-attribute note. */
        String describe()
        {
            List<Map<String, Object>> direct = entriesWhere(removed, false);
            List<Map<String, Object>> inside = entriesWhere(removed, true);
            StringBuilder sb = new StringBuilder(" Deleted through EDT's form-attribute service"); //$NON-NLS-1$
            if (!columns.isEmpty())
            {
                sb.append(", with ").append(columns.size()).append(" contained member(s)"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            sb.append(": ").append(direct.size()).append(" member(s) removed").append(namesOf(direct)); //$NON-NLS-1$ //$NON-NLS-2$
            if (!inside.isEmpty())
            {
                sb.append(" with the ").append(inside.size()).append(" member(s) inside them") //$NON-NLS-1$ //$NON-NLS-2$
                    .append(namesOf(inside));
            }
            if (!unbound.isEmpty())
            {
                sb.append(", ").append(unbound.size()) //$NON-NLS-1$
                    .append(" item(s) kept with their data path cleared").append(namesOf(unbound)); //$NON-NLS-1$
            }
            if (!droppedLinks.isEmpty())
            {
                sb.append(", ").append(droppedLinks.size()) //$NON-NLS-1$
                    .append(" choice-parameter link(s) dropped from kept fields").append(namesOf(droppedLinks)); //$NON-NLS-1$
            }
            if (!detached.isEmpty())
            {
                sb.append(", detached ").append(detachedNamesOf(detached)); //$NON-NLS-1$
            }
            sb.append('.');
            sb.append(fileNotes);
            if (!leftAttached.isEmpty())
            {
                sb.append(" EDT left ").append(detachedNamesOf(leftAttached)) //$NON-NLS-1$
                    .append(" in the model - re-check it with get_metadata_details."); //$NON-NLS-1$
            }
            sb.append(mainNote(main, rootExtInfo, true));
            return sb.toString();
        }
    }

    /** " (A, B, C)" for the first listed entries, "" when there are none. */
    private static String namesOf(List<Map<String, Object>> entries)
    {
        if (entries.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        List<String> names = new ArrayList<>();
        for (Map<String, Object> entry : entries.subList(0, Math.min(entries.size(), MAX_LISTED_BOUND_ITEMS)))
        {
            names.add(String.valueOf(entry.get("name"))); //$NON-NLS-1$
        }
        return " (" + String.join(", ", names) //$NON-NLS-1$ //$NON-NLS-2$
            + (entries.size() > MAX_LISTED_BOUND_ITEMS ? ", ..." : "") + ")"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * The note for deleting the form's MAIN attribute: the root extInfo and its handlers stay, as in
     * the designer, and validate_form_model reports the leftover.
     */
    private static String mainNote(boolean main, String rootExtInfo, boolean done)
    {
        if (!main)
        {
            return ""; //$NON-NLS-1$
        }
        String verb = done ? " was" : " is"; //$NON-NLS-1$ //$NON-NLS-2$
        return " It" + verb + " the form's MAIN attribute" //$NON-NLS-1$ //$NON-NLS-2$
            + (rootExtInfo == null ? "." //$NON-NLS-1$
                : "; the form root's " + rootExtInfo + " and the event handlers inside it are kept, as " //$NON-NLS-1$ //$NON-NLS-2$
                    + "the designer keeps them - validate_form_model reports it as '" //$NON-NLS-1$
                    + FormModelValidator.CODE_ORPHAN_FORM_EXT_INFO + "'."); //$NON-NLS-1$
    }

    // ==================== FORM object (owned BasicForm, symmetric with create) ====================

    /**
     * Deletes an OWNED form OBJECT addressed by a 4-part form FQN ({@code Type.Object.Form.FormName}) -
     * the symmetric counterpart of {@code create_metadata}'s {@link FormElementWriter#createForm}. An
     * owned form is not a top object (it lives on its owner's {@code forms} collection), so the
     * md-refactoring service cannot see it; it is removed directly by re-fetching the owner inside a
     * write transaction, detaching the content {@code Form} top object (the store created at attach), and
     * removing the {@code BasicForm} from the {@code forms} collection while clearing any default-form
     * reference the owner held to it (so no dangling {@code defaultObjectForm} / {@code defaultListForm}
     * ref is left behind). Two-phase like the rest of the tool: {@code confirm=false} previews (no
     * mutation), {@code confirm=true} removes it and force-exports the owner {@code .mdo}.
     */
    private String deleteFormObject(ProjectContext ctx, String normFqn,
        FormElementWriter.FormObjectRef ref, boolean confirm)
    {
        IProject project = ctx.project;

        // Reuse create_metadata's owner + owned-form resolution so create/delete address the SAME object. The
        // resolver expects the 'forms' shape: Type.Object.forms.FormName (FormElementWriter owns it).
        String formPath = ref.formPath();
        OwnedFormTarget target;
        try
        {
            target = readPreparation(project, () -> {
                MetadataScope current = preparationScope(ctx);
                MdObject mdForm = FormStructureReader.resolveMdForm(current, formPath);
                if (mdForm == null) return new OwnedFormTarget(null, null, null, null, null, null,
                    formObjectNotFoundError(current, ref));
                if (!(mdForm instanceof IBmObject)) return new OwnedFormTarget(null, null, null, null, null, null,
                    ToolResult.error("Form is not a BM object").toJson());
                EObject owner = mdForm.eContainer();
                // The .mdo that registers the form. Every form owner is a top object (an EDS DimensionTable
                // too: DT.mdo), so this is the DIRECT owner's FQN, and the folder cleanup's presence check
                // (formPresenceInModel -> getTopObjectByFqn) reads the direct owner's forms, not an ancestor's.
                String exportFqn = owner == null ? ref.ownerFqn() : FormElementWriter.exportFqnOf(owner);
                // A nested owner's folder is built from the model's own address, not the caller's spelling.
                String nestedOwner = ref.isNested() && owner instanceof MdObject
                    ? MetadataNodeResolver.addressOf((MdObject)owner) : null;
                return new OwnedFormTarget(FormElementWriter.editContextFor(project, mdForm),
                    mdForm.eClass().getName(), exportFqn, mdForm.getName(),
                    owner instanceof MdObject ? ((MdObject)owner).getName() : null, nestedOwner, null);
            });
        }
        catch (MetadataNodeResolver.AmbiguousAddressException e)
        {
            return ToolResult.error(e.getMessage()).toJson();
        }
        if (target.error != null) return target.error;

        if (!confirm)
        {
            // The SAME content read the consent prompt uses, so the two phases cannot disagree: the
            // prompt counted the content and told the caller to run confirm=false for the details,
            // while this branch still answered with the BasicForm alone (issue #295 review).
            FormContentSummary content = readFormObjectContent(target.context);
            List<Map<String, Object>> removed = new ArrayList<>();
            removed.add(formItem(ref.formName, target.kind));
            removed.addAll(content.elements);
            // blocking is hardcoded false: an owned form is removed by cascade (not through the
            // md-refactoring service), so unlike top-object previews NO incoming-reference scan
            // runs here — the message says so to keep the preview honest (deep scan is follow-up).
            ToolResult preview = ToolResult.success()
                .put(McpKeys.ACTION, VAL_PREVIEW)
                .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
                .put(KEY_REFACTORING_TITLE, "Delete form " + ref.formName) //$NON-NLS-1$
                .put(KEY_ITEMS, removed)
                .put(KEY_BLOCKING, false);
            return putBlockingReferences(preview, Collections.emptyList())
                .put(McpKeys.MESSAGE, "Preview: deleting form '" + ref.formName + "' from " + ref.ownerFqn() //$NON-NLS-1$ //$NON-NLS-2$
                    + " would remove the form and its content Form.form" //$NON-NLS-1$
                    + (content.isEmpty() ? "" : " (" + content.describe() + ", listed above)") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + content.truncationNote()
                    + ". Cross-references to it " //$NON-NLS-1$
                    + "(a default-form setting) are cleared on the owner. Note: incoming references " //$NON-NLS-1$
                    + "from OTHER top objects (e.g. BSL code opening this form by name) are NOT " //$NON-NLS-1$
                    + "checked for owned forms — verify with find_references if unsure. " //$NON-NLS-1$
                    + "Call confirm=true to apply.") //$NON-NLS-1$
                .toJson();
        }

        // The authorization point: the whole mutation below is the callback, so nothing this branch
        // writes can run without ALLOW - the guarantee is structural, not a matter of statement order
        // (issue #331 review). The form is resolved and its content is READ first, so the prompt names
        // what is really removed; this is the LAST check before the write, outside any transaction.
        return gateFormObjectDelete(normFqn, readFormObjectContent(target.context),
            () -> performFormObjectDelete(project, normFqn, ref, target));
    }


    /**
     * Applies the owned-form delete: the BM write transaction, the owner force-export and the physical
     * removal of the form's resource folder, ending in the success payload. Extracted so the WHOLE
     * mutation is the callback {@link #deleteWithConsent} invokes - previously the gate was consulted
     * with an empty callback and the real work sat below it, which left the "nothing is written
     * without ALLOW" guarantee true only by the order of statements (issue #331 review).
     *
     * <p>Call only after consent was granted.</p>
     *
     * @param project the owning EDT project
     * @param normFqn the normalized form FQN being deleted
     * @param ref the parsed form-object ref
     * @param mdForm the resolved MD form
     * @return the tool's JSON result
     */
    private record OwnedFormTarget(FormElementWriter.FormEditContext context, String kind,
        String ownerFqn, String formName, String ownerName, String nestedOwnerAddress, String error) { }

    private String performFormObjectDelete(IProject project, String normFqn,
        FormElementWriter.FormObjectRef ref, OwnedFormTarget target)
    {
        final String ownerFqn = target.ownerFqn;
        final String formNameOnDisk = target.formName == null || target.formName.isEmpty()
            ? ref.formName : target.formName;
        final String ownerNameOnDisk = target.ownerName == null || target.ownerName.isEmpty()
            ? ref.ownerName : target.ownerName;
        try
        {
            FormElementWriter.writeMdForm(target.context, "DeleteFormObject", //$NON-NLS-1$
                DeleteMetadataTool::removeFormObjectInTx);
        }
        catch (Exception e)
        {
            String ready = FormValidationException.jsonOf(e);
            if (ready != null)
            {
                return ready;
            }
            Activator.logError("Error deleting form object", e); //$NON-NLS-1$
            return ToolResult.error("Failed to delete form: " + unwrapCauseMessage(e)).toJson(); //$NON-NLS-1$
        }

        // The form is out of the model at this point; an owner FQN we could not name only costs
        // the submission, not the fact that this project was written in (#408).
        WriteScope.recordWrite(project);
        boolean persisted = ownerFqn != null && !ownerFqn.isEmpty()
            && BmTransactions.forceExportToDisk(project, ownerFqn);

        // The BM-model delete + owner force-export drop the <forms> entry from the owner .mdo, but the
        // form's own resource folder on disk (src/<TypeDir>/<Owner>/Forms/<FormName>/, holding Form.form
        // and any sub-files) is NOT touched by the export - it would survive as an orphan that still
        // resolves the form FQN ("no editable content model") and clutters a fresh checkout / XML import.
        // Remove it physically through the workspace API (best-effort: never fail the delete the model
        // already committed). Only this EXACT form folder is removed, never the parent Forms/ (siblings)
        // or the owner folder. The path is built from the RESOLVED names captured above.
        //
        // NOT on this thread (#763): this runs on the UI thread, inside the syncExec a job worker posted,
        // and the workbench lets such a runnable be granted the workspace lock on that worker's behalf and
        // run other threads' pending syncExecs while it waits. A workspace delete started here was caught
        // with another operation ending under it ("Illegal attempt to modify an immutable tree"
        // mid-DeleteVisitor). A workspace job does the delete instead, and awaitDiskExport reports it. The
        // job is scheduled HERE, not by awaitDiskExport, because a call that timed out never reaches it
        // while its UI work still commits the model delete - the folder must go either way.
        String folderRel = target.nestedOwnerAddress != null
            ? MetadataPathResolver.resolveFormFolderPath(target.nestedOwnerAddress + ".forms." + formNameOnDisk) //$NON-NLS-1$
            : formResourceFolderPathOrLog(ref.ownerType, ownerNameOnDisk, formNameOnDisk);
        FolderRemoval removal = folderRel == null ? null
            : formFolderCleanup.start(project, folderRel, ownerFqn, formNameOnDisk);

        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, VAL_EXECUTED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put(McpKeys.MESSAGE, "Deleted form '" + ref.formName + "' from " + ref.ownerFqn() //$NON-NLS-1$ //$NON-NLS-2$
                + (persisted ? " and persisted to disk." //$NON-NLS-1$
                    : " (in-memory only; on-disk write did not complete - re-check before relying on " //$NON-NLS-1$
                        + "it).") //$NON-NLS-1$
                + (folderRel == null ? folderCleanupMessage(ResourceCleanup.FAILED) : "")); //$NON-NLS-1$
        if (folderRel != null)
        {
            result.put(KEY_FORM_FOLDER, folderRel);
            if (removal != null)
            {
                result.put(KEY_FORM_FOLDER_REMOVAL, removal.toJson());
            }
        }
        return result.toJson();
    }

    /**
     * Builds the "form object not found" error for {@link #deleteFormObject}: distinguishes a missing
     * owner from a missing form (the form lookup failed) for a sharper message. Pure message selection,
     * no mutation.
     */
    private static String formObjectNotFoundError(MetadataScope scope, FormElementWriter.FormObjectRef ref)
    {
        // Distinguish a missing owner from a missing form for a sharper message.
        MdObject owner = ref.isNested()
            ? MetadataNodeResolver.resolveUniqueAddress(scope, ref.ownerFqn(), false)
            : scope.findObject(ref.ownerType, ref.ownerName);
        if (owner == null)
        {
            return ToolResult.error("Owner object not found: " + ref.ownerFqn() + ". " //$NON-NLS-1$ //$NON-NLS-2$
                + (ref.isNested()
                    ? "External data source members cannot be listed by get_metadata_objects; use " //$NON-NLS-1$
                        + "get_metadata_details on the data source to see its tables and cubes." //$NON-NLS-1$
                    : "Use get_metadata_objects to list available objects.") //$NON-NLS-1$
                + readPreparation(scope.project(), () -> scope.addressingHint(ref.ownerFqn()))).toJson();
        }
        return ToolResult.error("Form '" + ref.formName + "' not found on " + ref.ownerFqn() //$NON-NLS-1$ //$NON-NLS-2$
            + ". Use get_metadata_details to list the object's forms.").toJson(); //$NON-NLS-1$
    }

    /**
     * The {@code confirm=true} write-transaction body for {@link #deleteFormObject}: detaches the
     * content {@code Form} top object, clears any default-form reference the owner held to this form,
     * and removes the MD-form from the owner's {@code forms} containment list. Runs inside the BM write
     * transaction supplied by {@link FormElementWriter#writeMdForm}.
     */
    private static void removeFormObjectInTx(EObject txMdForm, IBmTransaction tx)
    {
        EObject owner = txMdForm.eContainer();
        // Detach the content Form top object (the BM store the attach created) before removing the
        // MD-form, so no store-less top object is left orphaned in the namespace.
        EObject content = FormElementWriter.getEditableForm(txMdForm);
        if (content instanceof IBmObject)
        {
            tx.detachTopObject((IBmObject)content);
        }
        // Clear any single-valued default-form reference on the owner that points at this form
        // (defaultObjectForm / defaultListForm / ...), so removing the form leaves no dangling ref.
        if (owner != null)
        {
            clearReferencesTo(owner, txMdForm);
        }
        // Remove the MD-form from the owner's 'forms' containment list.
        EcoreUtil.remove(txMdForm);
    }

    // ==================== PREDEFINED item (a plain EMF containment on the owner) ====================

    /**
     * Deletes a PREDEFINED item addressed by {@code Type.Owner.Predefined.ItemName}. Two-phase like
     * the rest of this tool: {@code confirm=false} previews (a FOLDER's preview reports how many
     * nested items the delete would cascade), {@code confirm=true} removes it from its ACTUAL
     * containing list and force-exports the OWNER's canonical FQN (the predefined content is a plain
     * EMF containment - there is no separate top object to detach, unlike an owned form).
     */
    private String deletePredefinedItem(ProjectContext ctx, String normFqn,
        PredefinedWriter.PredefinedRef ref, boolean confirm, boolean force)
    {
        String ownerTypeErr = PredefinedWriter.unsupportedOwnerTypeError(ref.ownerType);
        if (ownerTypeErr != null)
        {
            return ToolResult.error(ownerTypeErr).toJson();
        }

        PredefinedTarget target = readPreparation(ctx.project, () -> {
            var resolved = MetadataNodeResolver.resolveExistingWithYoFallback(preparationScope(ctx), ref.ownerFqn());
            if (resolved.node == null) return new PredefinedTarget(0, null,
                ToolResult.error("Owner object not found: " + ref.ownerFqn() + ". "
                    + "Use get_metadata_objects to list available objects."
                    + MetadataNodeResolver.yoNotFoundHint(ref.ownerFqn())).toJson());
            MdObject owner = resolved.node.object;
            if (!(owner instanceof IBmObject bm)) return new PredefinedTarget(0, null,
                ToolResult.error("Owner object is not a BM object").toJson());
            return new PredefinedTarget(bm.bmGetId(), PredefinedWriter.preview(owner, ref.itemName), null);
        });
        if (target.error != null) return target.error;
        PredefinedWriter.DeletePreview preview = target.preview;
        if (!preview.found)
        {
            return ToolResult.error("Predefined item not found: '" + ref.itemName + "' on " //$NON-NLS-1$ //$NON-NLS-2$
                + ref.ownerFqn() + ". Use get_metadata_details to list the owner's predefined items.") //$NON-NLS-1$
                .toJson();
        }

        // Incoming-reference check (issue #296 P1): a predefined item CAN be referenced elsewhere in
        // the model (e.g. a DynamicList filter, another object's default value referencing this
        // item), so deleting it unconditionally could silently leave a dangling reference. Mirrors
        // the generic-node delete path above (collectRefactoringProblems / force), reusing the SAME
        // back-reference mechanism find_references' MetadataReferenceService uses.
        //
        // FAIL-CLOSED (P1 fix): the scan can fail to run to completion (no BM model/manager, a missing
        // owner/item inside the transaction, or a per-item getBackReferences exception) - that is NOT
        // the same as "genuinely zero references" and must never be silently treated as safe. See
        // PredefinedRefScan#completed.
        PredefinedRefScan refScan = collectPredefinedItemBlockingReferences(ctx.project, target.ownerId, ref);

        if (!confirm)
        {
            return buildPredefinedItemDeletePreview(normFqn, ref, preview, refScan);
        }

        if (predefinedDeleteWouldBlock(refScan, force))
        {
            // Distinct message for the two block reasons: an UNVERIFIED scan vs. actual references.
            String reason = !refScan.completed
                ? "Could not verify incoming references to predefined item '" + ref.itemName + "' on " //$NON-NLS-1$ //$NON-NLS-2$
                    + ref.ownerFqn() + " (the project may still be building or the reference index is " //$NON-NLS-1$
                    + "unavailable). Retry when the project is ready, or pass force=true to delete " //$NON-NLS-1$
                    + "without the reference check." //$NON-NLS-1$
                : "Cannot delete predefined item '" + ref.itemName + "' on " + ref.ownerFqn() //$NON-NLS-1$ //$NON-NLS-2$
                    + ": it is still referenced by " + refScan.refs.size() + " place(s). Remove the " //$NON-NLS-1$ //$NON-NLS-2$
                    + "references first, or call again with force=true to delete anyway (those " //$NON-NLS-1$
                    + "references will be left dangling)."; //$NON-NLS-1$
            ToolResult blocked = ToolResult.error(reason)
                .put(McpKeys.ACTION, "blocked") //$NON-NLS-1$
                .put("fqn", normFqn) //$NON-NLS-1$
                .put(KEY_BLOCKING, true);
            return putBlockingReferences(blocked, refScan.refs).toJson();
        }

        // Destructive-operation consent gate, through the tool's single authorization point: the LAST
        // check before the mutation, mirroring every other branch. delete_metadata is a gated tool, and
        // a FOLDER delete cascades its whole content tree - so an interactive session that requires
        // confirmation must get the dialog here too. On ALLOW the behaviour is unchanged; headless /
        // env-bypass never block. Reached only when the reference check completed with nothing
        // blocking, OR force=true bypasses either an incomplete check or a non-empty blocking set.
        int cascadeTotal = 1 + preview.descendantCount;
        // Cascade wording follows the real containment-descendant count, not isFolder: a
        // ChartOfAccounts parent account (isFolder=false) still cascades its childItems, so the
        // subtitle must report the count. The "(a folder)" label stays gated on isFolder.
        StringBuilder consentSubtitle = new StringBuilder(preview.descendantCount > 0
            ? "This deletes predefined item '" + ref.itemName + "'" //$NON-NLS-1$ //$NON-NLS-2$
                + (preview.isFolder ? " (a folder)" : "") + " and its " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + preview.descendantCount + " nested item(s) from " + ref.ownerFqn() + "." //$NON-NLS-1$ //$NON-NLS-2$
            : "This deletes predefined item '" + ref.itemName + "' from " + ref.ownerFqn() + "."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        if (!refScan.completed)
        {
            consentSubtitle.append(' ').append("The incoming-reference check did not complete " //$NON-NLS-1$
                + "(force=true bypasses it); any references to this item are UNVERIFIED and may be " //$NON-NLS-1$
                + "left dangling."); //$NON-NLS-1$
        }
        else if (!refScan.refs.isEmpty())
        {
            consentSubtitle.append(' ').append(refScan.refs.size())
                .append(" incoming reference(s) will be left dangling."); //$NON-NLS-1$
        }
        ConsentPreview consentPreview = new ConsentPreview(
            "Delete predefined item", //$NON-NLS-1$
            consentSubtitle.toString(), cascadeTotal, Collections.singletonList(normFqn));
        return deleteWithConsent(consentPreview,
            () -> performPredefinedItemDelete(ctx.project, target.ownerId, normFqn, ref, refScan, force));
    }

    /**
     * Preview (no mutation): a {name, type} row for the item itself AND one per cascaded descendant
     * (a folder delete removes its whole content tree - the structured {@code items} must list
     * everything the confirm would remove, like the owned-form preview does), plus a message noting
     * a folder's cascade count AND (issue #296 P1) the incoming-reference count - or, when the scan
     * did NOT run to completion, that the check could not be completed (so a confirm=true may still
     * be blocked) - so a caller sees the block coming before ever calling confirm=true.
     */
    private String buildPredefinedItemDeletePreview(String normFqn, PredefinedWriter.PredefinedRef ref,
        PredefinedWriter.DeletePreview preview, PredefinedRefScan refScan)
    {
        Map<String, Object> head = new java.util.LinkedHashMap<>();
        head.put("name", ref.itemName); //$NON-NLS-1$
        head.put("type", preview.kind); //$NON-NLS-1$
        List<Map<String, Object>> items = new ArrayList<>();
        items.add(head);
        for (String[] descendant : preview.descendants)
        {
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("name", descendant[0]); //$NON-NLS-1$
            row.put("type", descendant[1]); //$NON-NLS-1$
            items.add(row);
        }

        // A cascade is driven by CONTAINMENT descendants, NOT by isFolder: a ChartOfAccounts parent
        // account is NOT a folder yet its childItems DO cascade (isFolder=false, descendantCount>0).
        // The "(a FOLDER)" label stays gated on isFolder so a non-folder cascading owner is not
        // mislabelled, but the cascade wording itself follows the real descendant count.
        boolean cascades = preview.descendantCount > 0;
        // A confirm=true delete WITHOUT force would block when the scan found references OR did not
        // complete - the SAME decision the confirm path makes - so the preview's blocking flag never
        // contradicts what a subsequent confirm actually does.
        boolean wouldBlock = predefinedDeleteWouldBlock(refScan, false);
        boolean hasBlocking = refScan.completed && !refScan.refs.isEmpty();
        StringBuilder message = new StringBuilder(cascades
            ? "Preview: deleting predefined item '" + ref.itemName + "'" //$NON-NLS-1$ //$NON-NLS-2$
                + (preview.isFolder ? " (a FOLDER)" : "") + " from " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + ref.ownerFqn() + " would remove it AND its " + preview.descendantCount //$NON-NLS-1$
                + " nested item(s)." //$NON-NLS-1$
            : "Preview: deleting predefined item '" + ref.itemName + "' from " + ref.ownerFqn() //$NON-NLS-1$ //$NON-NLS-2$
                + " would remove the item itself."); //$NON-NLS-1$
        if (!refScan.completed)
        {
            message.append(" The incoming-reference check could NOT be completed (the project may " //$NON-NLS-1$
                + "still be building or the reference index is unavailable): a confirm=true delete may " //$NON-NLS-1$
                + "be BLOCKED unless force=true is also passed."); //$NON-NLS-1$
        }
        else if (hasBlocking)
        {
            message.append(" It is referenced by ").append(refScan.refs.size()) //$NON-NLS-1$
                .append(" place(s) that cannot be auto-cleaned: a confirm=true delete will be BLOCKED " //$NON-NLS-1$
                    + "unless force=true is also passed (force leaves these references dangling)."); //$NON-NLS-1$
        }
        message.append(" Call confirm=true to apply."); //$NON-NLS-1$

        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, VAL_PREVIEW)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put(KEY_REFACTORING_TITLE, "Delete predefined item " + ref.itemName) //$NON-NLS-1$
            .put(KEY_ITEMS, items)
            .put(KEY_BLOCKING, wouldBlock);
        return putBlockingReferences(result, refScan.refs)
            .put(McpKeys.MESSAGE, message.toString())
            .toJson();
    }

    /**
     * Delete inside a WRITE transaction: re-fetch the owner, remove the item, export the owner FQN.
     * {@code refScan} / {@code force} are used only to compose the result message (the actual
     * block/force decision already ran in the caller before this is reached).
     */
    private record PredefinedTarget(long ownerId, PredefinedWriter.DeletePreview preview, String error) { }

    private String performPredefinedItemDelete(IProject project, long ownerBmId,
        String normFqn, PredefinedWriter.PredefinedRef ref, PredefinedRefScan refScan,
        boolean force)
    {
        BmModelResolver.Resolution modelResolution = BmModelResolver.resolve(project);
        if (!modelResolution.isAvailable())
        {
            return unavailableModelError(modelResolution, "Nothing was deleted."); //$NON-NLS-1$
        }
        IBmModel bmModel = modelResolution.getModel();

        final String itemName = ref.itemName;
        // Force-export must target the owner's CANONICAL FQN (its own bmGetFqn()), never the
        // caller's spelling; and the cascade count in the result message is re-taken INSIDE the
        // write transaction (the pre-confirm preview may be stale by the time confirm runs).
        final String[] canonicalOwnerFqnHolder = new String[1];
        final PredefinedWriter.DeletePreview[] txPreviewHolder = new PredefinedWriter.DeletePreview[1];

        try
        {
            BmTransactions.<Void>write(bmModel, "DeletePredefinedItem", (tx, pm) -> //$NON-NLS-1$
            {
                EObject txOwner = (EObject)tx.getObjectById(ownerBmId);
                if (txOwner == null)
                {
                    throw new RuntimeException("Owner object not found in transaction"); //$NON-NLS-1$
                }
                canonicalOwnerFqnHolder[0] = ((IBmObject)txOwner).bmGetFqn();
                txPreviewHolder[0] = PredefinedWriter.preview(txOwner, itemName);
                PredefinedWriter.WriteResult result = PredefinedWriter.delete(txOwner, itemName);
                if (result.isError())
                {
                    throw new IllegalStateException(result.error);
                }
                return null;
            });
        }
        catch (Exception e)
        {
            Activator.logError("Error deleting predefined item", e); //$NON-NLS-1$
            return ToolResult.error("Delete failed: " + unwrapCauseMessage(e)).toJson(); //$NON-NLS-1$
        }

        boolean persisted = BmTransactions.forceExportToDisk(project, canonicalOwnerFqnHolder[0]);
        PredefinedWriter.DeletePreview txPreview = txPreviewHolder[0];
        // Cascade is driven by the CONTAINMENT descendant count, not isFolder: a ChartOfAccounts
        // parent account (isFolder=false) still cascades its childItems, so the executed-result
        // message must report the nested count too (the "(with its N nested item(s))" clause below is
        // already folder-agnostic, so Catalog/CCT output stays byte-identical - their non-folders have
        // zero containment descendants).
        boolean cascaded = txPreview != null && txPreview.descendantCount > 0;

        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, VAL_EXECUTED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put("forced", force); //$NON-NLS-1$
        StringBuilder message =
            new StringBuilder("Deleted predefined item '" + itemName + "' from " + ref.ownerFqn()); //$NON-NLS-1$ //$NON-NLS-2$
        if (cascaded)
        {
            message.append(" (with its ").append(txPreview.descendantCount).append(" nested item(s))"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        message.append(persisted ? " and persisted to disk." //$NON-NLS-1$
            : " (in-memory only; on-disk write did not complete - re-check before relying on it)."); //$NON-NLS-1$
        if (!refScan.completed)
        {
            message.append(' ').append("The incoming-reference check did not complete before this " //$NON-NLS-1$
                + "delete; any references to this item are UNVERIFIED and may be left dangling."); //$NON-NLS-1$
            if (!refScan.refs.isEmpty())
            {
                putBlockingReferences(result, refScan.refs);
            }
        }
        else if (!refScan.refs.isEmpty())
        {
            message.append(' ').append(refScan.refs.size())
                .append(" incoming reference(s) were left dangling."); //$NON-NLS-1$
            putBlockingReferences(result, refScan.refs);
        }
        return result.put(McpKeys.MESSAGE, message.toString()).toJson();
    }

    /**
     * Result of the predefined-item incoming-reference scan: the collected blocking-reference rows,
     * and whether the scan RAN TO COMPLETION. {@code completed=false} (a partial/failed scan) is NOT
     * the same as "genuinely zero references" - it means the reference state is UNVERIFIED, which
     * fail-closes a non-forced delete (see {@link #predefinedDeleteWouldBlock}). Package-visible so the
     * pure block-decision it feeds is unit-testable.
     */
    static final class PredefinedRefScan
    {
        final List<Map<String, Object>> refs;
        final boolean completed;

        PredefinedRefScan(List<Map<String, Object>> refs, boolean completed)
        {
            this.refs = refs;
            this.completed = completed;
        }
    }

    /**
     * The SINGLE fail-closed decision for a predefined-item delete: whether a {@code confirm=true}
     * delete would be BLOCKED for this reference scan. A non-forced delete blocks when the scan did NOT
     * complete (the reference state is UNVERIFIED - safer to refuse than to delete blind) OR when it
     * completed and found at least one blocking reference. {@code force=true} bypasses both. Both the
     * confirm path and the preview's {@code blocking} flag route through this ONE method, so the
     * behaviour cannot drift between them and a regression that inverts it fails the unit test.
     * Package-visible for testing.
     *
     * @param scan the reference scan result
     * @param force the caller's {@code force} flag
     * @return {@code true} when a non-forced delete must be blocked
     */
    static boolean predefinedDeleteWouldBlock(PredefinedRefScan scan, boolean force)
    {
        if (force)
        {
            return false;
        }
        return !scan.completed || !scan.refs.isEmpty();
    }

    /**
     * Result-size hint passed to {@link MetadataReferenceService#collectReferencesForObjectStrict} for a
     * predefined item's incoming-reference scan - generous enough that a real config never truncates it
     * (the collector's own internal cap is {@code limit * 10} per category), matching find_references'
     * own default ({@code FindReferencesTool}'s {@code limit} parameter default).
     */
    private static final int PREDEFINED_REF_SCAN_LIMIT = 100;

    /**
     * Collects incoming references to the predefined item {@code ref.itemName} on {@code owner} AND -
     * when it has children (a FOLDER, or a ChartOfAccounts parent account) - every descendant it would
     * cascade (issue #296 P1), REUSING the exact same
     * reference-collection engine {@code find_references} uses ({@link
     * MetadataReferenceService#collectReferencesForObjectStrict}, issue #293) rather than a hand-rolled
     * subset of it. This closes two gaps the former hand-rolled scan had: (1) it now ALSO covers BSL
     * code references - the SEPARATE Xtext-indexed mechanism the shared service wires in as its 5th
     * collection step ({@code collectBslReferences}), which a plain {@code IBmEngine.getBackReferences}
     * scan can never see; and (2) it no longer false-positives on the item's OWN owner showing up as a
     * "reference" through the derived predefined-data-source linkage (the EXACT {@code "source"}
     * feature, narrowed - a same-owner reference through any OTHER feature is a real dependency and
     * still blocks) - see {@link #isOwnerSelfReference}. Runs inside its own READ transaction,
     * re-fetching the owner by BM id (like every other transaction in this tool: an EMF object resolved
     * OUTSIDE a transaction is not valid to query INSIDE a different one). De-duplicated by
     * (referencingObject, reference, line).
     * <p>
     * FAILS CLOSED: returns {@link PredefinedRefScan#completed}=false (never throws) when the BM model
     * manager / model is unavailable, the owner/item cannot be re-fetched inside the transaction, a
     * per-item scan throws, the transaction itself throws, OR the BSL code-reference step of the scan
     * for the item OR any descendant did not itself complete ({@link
     * MetadataReferenceService.ReferenceScanResult#complete}={@code false} - an unavailable/throwing
     * Xtext reference index) - the caller must then treat the reference state as UNVERIFIED, not as
     * "zero references" (never silently treated as safe).
     * <p>
     * <b>BSL coverage (confirmed live):</b> a predefined item is exposed to BSL as a member of its
     * owner's manager (e.g. {@code Catalogs.Products.SomeItem}). The Xtext scope provider resolves that
     * usage to the {@code PredefinedItem}'s OWN EMF URI, so {@link
     * MetadataReferenceService#collectReferencesForObjectStrict}'s BSL step (which matches on {@code
     * EcoreUtil.getURI(target)}) DOES find it - verified end-to-end on the 2026.1 stand (a common
     * module reading a predefined item blocks the item's non-forced delete). The e2e suite fails hard
     * if this ever stops holding (a BSL URI-resolution / indexing regression), so this path can be
     * relied on to catch a BSL incoming reference to a predefined item.
     *
     * @param project the owning workspace project
     * @param owner the (already resolved) predefined-item owner
     * @param ref the parsed predefined-item FQN
     * @return the scan outcome (never {@code null}); {@code refs} is the de-duplicated blocking-reference
     *     rows, the SAME shape {@link #describeProblem} builds for the generic-node delete path
     */
    private static PredefinedRefScan collectPredefinedItemBlockingReferences(IProject project,
        long ownerBmId, PredefinedWriter.PredefinedRef ref)
    {
        try
        {
            BmModelResolver.Resolution modelResolution = BmModelResolver.resolve(project);
            if (!modelResolution.isAvailable())
            {
                return new PredefinedRefScan(Collections.emptyList(), false);
            }
            final IBmModel bmModel = modelResolution.getModel();
            return BmTransactions.<PredefinedRefScan>read(bmModel, "PredefinedItemBackReferences", //$NON-NLS-1$
                (tx, pm) ->
                {
                    EObject txOwner = (EObject)tx.getObjectById(ownerBmId);
                    if (txOwner == null)
                    {
                        return new PredefinedRefScan(Collections.emptyList(), false);
                    }
                    PredefinedItem item = PredefinedWriter.findByName(txOwner, ref.itemName);
                    if (item == null)
                    {
                        return new PredefinedRefScan(Collections.emptyList(), false);
                    }
                    MetadataReferenceService referenceService = new MetadataReferenceService();
                    List<Map<String, Object>> refs = new ArrayList<>();
                    java.util.Set<String> seen = new java.util.HashSet<>();
                    boolean completed = collectOnePredefinedItemReferences(referenceService, project,
                        bmModel, item, ownerBmId, seen, refs);
                    for (PredefinedItem descendant : PredefinedWriter.descendants(item))
                    {
                        completed = collectOnePredefinedItemReferences(referenceService, project, bmModel,
                            descendant, ownerBmId, seen, refs) && completed;
                    }
                    return new PredefinedRefScan(refs, completed);
                });
        }
        catch (Exception e)
        {
            Activator.logError("Error collecting predefined item back references; the reference check " //$NON-NLS-1$
                + "could not be completed", e); //$NON-NLS-1$
            return new PredefinedRefScan(Collections.emptyList(), false);
        }
    }

    /**
     * Collects (into {@code out}, de-duplicated via {@code seen}) the non-owner-self references to a
     * single predefined item - reusing the SAME metadata+BSL reference-collection engine
     * find_references uses ({@link MetadataReferenceService#collectReferencesForObjectStrict}), which
     * already applies find_references' OWN technical-noise filter (a transient feature; a {@code
     * dbview} / {@code cmi}+{@code deriveddata} package reference - mirrors {@code
     * MetadataReferenceService.ReferenceCollector#isInternalReference}/{@code #isInternalPath}), and ALSO
     * reports whether its BSL code-reference step completed. This method adds ONE further exclusion on
     * top, specific to THIS delete safety check and NOT applied by the shared service (which
     * intentionally shows self-references in its own diagnostic view): a reference whose source object's
     * own top container IS the item's owner AND whose feature is the structural predefined-data-source
     * linkage is dropped - see {@link #isOwnerSelfReference}.
     *
     * @return {@code true} when the scan for THIS item completed without error AND its BSL
     *     code-reference step ({@link MetadataReferenceService.ReferenceScanResult#complete}) itself ran
     *     to completion (issue #293 P1 fix-round: an unavailable/throwing BSL index now fails the scan
     *     CLOSED instead of silently reading as "no BSL references"), {@code false} when either {@link
     *     MetadataReferenceService#collectReferencesForObjectStrict} threw or its BSL step did not
     *     complete (in which case {@code out} may still hold whatever rows a previous item in the
     *     caller's loop already gathered - the caller ANDs this flag across every item/descendant it
     *     scans, per {@link PredefinedRefScan#completed})
     */
    private static boolean collectOnePredefinedItemReferences(MetadataReferenceService referenceService,
        IProject project, IBmModel bmModel, PredefinedItem item, long ownerTopId, java.util.Set<String> seen,
        List<Map<String, Object>> out)
    {
        MetadataReferenceService.ReferenceScanResult scanResult;
        try
        {
            scanResult = referenceService.collectReferencesForObjectStrict(project, bmModel,
                (IBmObject)item, PREDEFINED_REF_SCAN_LIMIT);
        }
        catch (Exception e)
        {
            Activator.logError("Error collecting references for predefined item '" + item.getName() //$NON-NLS-1$
                + "'", e); //$NON-NLS-1$
            return false;
        }
        for (MetadataReferenceService.ReferenceInfo info : scanResult.refs)
        {
            if (isOwnerSelfReference(info, ownerTopId))
            {
                continue;
            }
            Map<String, Object> row = describePredefinedReferenceInfo(item, info);
            String key = row.get("referencingObject") + ":" + row.get("reference") + ":" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + row.get("line"); //$NON-NLS-1$
            if (seen.add(key))
            {
                out.add(row);
            }
        }
        return scanResult.complete;
    }

    /**
     * The structural feature name of the predefined-data-source linkage: a derived-model back-reference
     * to a pristine {@link PredefinedItem} through this EXACT feature always resolves to the item's own
     * owner Catalog/ChartOfCharacteristicTypes - {@link PredefinedItem} itself declares no such feature
     * in {@code MdClass.xcore} (only {@code id}/{@code name}/{@code description}/{@code extension}), so
     * this back-reference is produced by a derived model the platform maintains alongside the raw
     * containment, not by any real dependency. Confirmed live (issue #293 P1): a fresh predefined item
     * with zero real references still surfaces exactly one back-reference whose feature name is this
     * constant and whose resolved source renders as the owner itself.
     */
    private static final String PREDEFINED_DATA_SOURCE_FEATURE = "source"; //$NON-NLS-1$

    /**
     * Whether {@code info} is the STRUCTURAL predefined-data-source self-reference to exclude (issue
     * #293 P1, narrowed): {@code true} ONLY when BOTH (a) {@code info}'s SOURCE object (a metadata
     * reference only - a BSL reference never carries one, see {@link
     * MetadataReferenceService.ReferenceInfo#sourceObject}) belongs to the SAME owner top-object as the
     * predefined item being deleted (walks the source object's container chain up to its OWN top {@code
     * IBmObject} and compares {@code bmGetId()} against {@code ownerTopId}), AND (b) the reference's
     * structural feature is exactly {@link #PREDEFINED_DATA_SOURCE_FEATURE}.
     * <p>
     * The feature check matters: matching on same-owner ALONE was too broad and discarded a REAL
     * same-owner reference - e.g. a Catalog attribute's fill value / {@code ReferenceValue} pointing at
     * a predefined item of the SAME catalog (feature "value"), or a {@code
     * ChartOfCalculationTypesPredefinedItem}'s {@code base}/{@code displaced}/{@code leading} referring
     * to a SIBLING predefined item - both of which must still BLOCK a delete. Only a same-owner
     * reference through the derived predefined-data-source linkage is purely structural (it exists
     * merely because the item lives inside that owner) and never an external dependency.
     * <p>
     * Deliberately NOT applied inside {@code MetadataReferenceService} itself - find_references
     * intentionally shows self-references in its own diagnostic view; this exclusion is specific to the
     * delete safety check. Package-visible for tests.
     *
     * @param info the collected reference (its {@code sourceObject} may be {@code null})
     * @param ownerTopId the {@code bmGetId()} of the predefined item's owner (a top object)
     * @return {@code true} when this reference is the structural predefined-data-source self-reference
     */
    static boolean isOwnerSelfReference(MetadataReferenceService.ReferenceInfo info, long ownerTopId)
    {
        IBmObject source = info.sourceObject;
        if (source == null)
        {
            // A BSL reference (no live source object) - never an owner-self reference: a BSL module is
            // always a DIFFERENT top object from the predefined item's owner.
            return false;
        }
        if (!PREDEFINED_DATA_SOURCE_FEATURE.equals(info.feature))
        {
            // A REAL reference (value / fillValue / type / base / displaced / leading /
            // characteristicType / ...) must never be excluded, even from the same owner top-object.
            return false;
        }
        IBmObject top = findTopContainer(source);
        return top != null && top.bmGetId() == ownerTopId;
    }

    /**
     * Walks {@code object}'s container chain up to (and including) its own top {@link IBmObject} -
     * mirrors {@code MetadataReferenceService.ReferenceCollector#findTopContainer} (private to a
     * different package, so this is a small, deliberate duplicate: the owner-self exclusion belongs in
     * THIS delete path, not the shared find_references service - see {@link #isOwnerSelfReference}).
     * Guarded by an IDENTITY visited-set (not a depth cap): a genuine {@code eContainer()} CYCLE
     * terminates and returns {@code null}, while every finite chain reaches its real top. Returns
     * {@code null} on a top-less / cyclic chain - NOT the last reached non-top object:
     * {@link #isOwnerSelfReference} then treats it as "not owner-self" and KEEPS the reference (a
     * delete over-blocks rather than deleting a possibly referenced item - the fail-safe direction).
     * The ONLY non-null return is a real top object.
     */
    private static IBmObject findTopContainer(IBmObject object)
    {
        if (object == null)
        {
            return null;
        }
        if (object.bmIsTop())
        {
            return object;
        }
        java.util.Set<EObject> visited =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        EObject current = (EObject)object;
        while (current != null && visited.add(current))
        {
            if (current instanceof IBmObject && ((IBmObject)current).bmIsTop())
            {
                return (IBmObject)current;
            }
            current = current.eContainer();
        }
        return null;
    }

    /**
     * Converts one {@link MetadataReferenceService.ReferenceInfo} (from {@link
     * MetadataReferenceService#collectReferencesForObjectStrict}) into this tool's block-row map shape - the
     * SAME {@code problemType} / {@code referencingObject} / {@code reference} / {@code targetObject}
     * fields {@link #describeProblem} builds for the generic-node delete path - so the wire contract
     * ({@code blockingReferences}) is unchanged regardless of which collector produced the row.
     * {@code problemType} carries the reference's CATEGORY (e.g. "BSL modules", "Documents", "Common
     * modules") - more specific than the single "PredefinedItemReference" constant the former
     * hand-rolled collector used, since the shared service already classifies every reference it finds.
     * A BSL reference additionally carries its {@code line} number (a metadata reference has none - it
     * carries a {@code reference} feature name instead). Package-visible for tests.
     */
    static Map<String, Object> describePredefinedReferenceInfo(PredefinedItem item,
        MetadataReferenceService.ReferenceInfo info)
    {
        Map<String, Object> map = new java.util.LinkedHashMap<>();
        map.put("problemType", info.category != null ? info.category : "Reference"); //$NON-NLS-1$ //$NON-NLS-2$
        if (info.sourcePath != null && !info.sourcePath.isEmpty())
        {
            map.put("referencingObject", info.sourcePath); //$NON-NLS-1$
        }
        if (info.isBslReference)
        {
            map.put("reference", "BSL code"); //$NON-NLS-1$ //$NON-NLS-2$
            map.put("line", info.line); //$NON-NLS-1$
        }
        else if (info.feature != null && !info.feature.isEmpty())
        {
            map.put("reference", info.feature); //$NON-NLS-1$
        }
        map.put("targetObject", item.getName()); //$NON-NLS-1$
        return map;
    }

    /** Outcome of an orphan-resource cleanup - never conflate "not found" with "removed". */
    enum ResourceCleanup
    {
        /** The resource existed and was deleted. */
        REMOVED,
        /** No resource at the resolved path (nothing was removed). */
        NOT_FOUND,
        /** The path could not be resolved or the delete attempt failed. */
        FAILED,
        /** Still there because a form of that name was created again after the delete: it is that form's. */
        KEPT,
        /** The removal job had not finished when the call answered; it still runs in the background. */
        SCHEDULED
    }

    /** A detached extInfo object's file as observed after the export barrier; EDT's save deletes it. */
    enum DetachedFileState
    {
        /** Not on disk after the export. */
        REMOVED,
        /** Still on disk after the export: the result is partial. */
        STILL_PRESENT,
        /** The file could not be resolved or checked: the result is partial. */
        UNVERIFIED
    }

    /** The message fragment describing the form-folder cleanup outcome (leading space included). */
    private static String folderCleanupMessage(ResourceCleanup cleanup)
    {
        return ' ' + resourceCleanupMessage(cleanup, "The form resource folder"); //$NON-NLS-1$
    }

    /** "{@code subject} was removed from disk." and its NOT_FOUND / FAILED counterparts. */
    private static String resourceCleanupMessage(ResourceCleanup cleanup, String subject)
    {
        switch (cleanup)
        {
        case REMOVED:
            return subject + " was removed from disk."; //$NON-NLS-1$
        case NOT_FOUND:
            return subject + " was not found on disk (nothing was removed)."; //$NON-NLS-1$
        case KEPT:
            return subject + " was kept: a form of the same name was created again after the delete."; //$NON-NLS-1$
        case SCHEDULED:
            return subject + " is still being removed in the background - re-check it shortly."; //$NON-NLS-1$
        case FAILED:
        default:
            return subject + " could not be removed - check it manually."; //$NON-NLS-1$
        }
    }

    /**
     * Deletes one workspace resource through the workspace API, best effort: the model delete already
     * committed, so a failure is logged and reported, never thrown. A missing resource is
     * {@link ResourceCleanup#NOT_FOUND}, never claimed as removed.
     *
     * @param resource the file or folder to delete
     * @return the outcome
     */
    static ResourceCleanup removeResource(IResource resource)
    {
        try
        {
            if (!resource.exists())
            {
                return ResourceCleanup.NOT_FOUND;
            }
            // force: also when out of sync with disk; a folder goes with its contents.
            resource.delete(true, new NullProgressMonitor());
            return ResourceCleanup.REMOVED;
        }
        catch (Exception e)
        {
            Activator.logError("Failed to remove " + resource.getFullPath() //$NON-NLS-1$
                + " (the model delete already succeeded; remove it manually if it persists).", e); //$NON-NLS-1$
            return ResourceCleanup.FAILED;
        }
    }

    /**
     * The project-relative resource folder of a deleted owned form
     * ({@code src/<TypeDir>/<Owner>/Forms/<FormName>/}, containing {@code Form.form} and any sub-files),
     * built from the RESOLVED owner / form names (the names the model actually carries), NOT the
     * user-typed FQN segments: the model lookup is case-insensitive while the workspace path is
     * case-sensitive, so a case-variant FQN would otherwise miss the real folder and leave the orphan
     * behind. Only the EXACT {@code Forms/<FormName>} folder is ever targeted, never the parent
     * {@code Forms/} directory (which may hold sibling forms) or the owner folder. An unresolvable path
     * is logged, and the folder is then left in place.
     *
     * @param ownerType the owner metadata TYPE token (English or Russian, as supplied)
     * @param resolvedOwnerName the owner object Name AS RESOLVED on the model
     * @param resolvedFormName the form Name AS RESOLVED on the model
     * @return the folder path, or {@code null} when it cannot be resolved
     */
    private static String formResourceFolderPathOrLog(String ownerType, String resolvedOwnerName,
        String resolvedFormName)
    {
        String folderRel = formResourceFolderPath(ownerType, resolvedOwnerName, resolvedFormName);
        if (folderRel == null)
        {
            Activator.logError("Could not resolve the form resource folder for " + ownerType + "." //$NON-NLS-1$ //$NON-NLS-2$
                + resolvedOwnerName + ".Form." + resolvedFormName + "; leaving any on-disk Forms/" //$NON-NLS-1$ //$NON-NLS-2$
                + resolvedFormName + " folder in place.", null); //$NON-NLS-1$
        }
        return folderRel;
    }

    /**
     * A scheduled folder removal, as it travels from the UI thread to {@link #awaitDiskExport}: the
     * removal job's family, and what the folder's disk path names - its owner's FQN and the form name -
     * so that a form created again at that same path can be told from the deleted one's leftovers.
     */
    static final class FolderRemoval
    {
        private static final String KEY_FAMILY = "family"; //$NON-NLS-1$
        private static final String OWNER_FQN = "ownerFqn"; //$NON-NLS-1$
        private static final String FORM_NAME = "formName"; //$NON-NLS-1$

        final String family;
        /** The owner's top-object FQN, {@code null} when it could not be named. */
        final String ownerFqn;
        final String formName;

        FolderRemoval(String family, String ownerFqn, String formName)
        {
            this.family = family;
            this.ownerFqn = ownerFqn;
            this.formName = formName;
        }

        JsonObject toJson()
        {
            JsonObject json = new JsonObject();
            json.addProperty(KEY_FAMILY, family);
            json.addProperty(OWNER_FQN, ownerFqn);
            json.addProperty(FORM_NAME, formName);
            return json;
        }

        /** The removal a result member carries, or {@code null} when the member is absent or malformed. */
        static FolderRemoval fromJson(JsonElement element)
        {
            if (element == null || !element.isJsonObject())
            {
                return null;
            }
            JsonObject json = element.getAsJsonObject();
            JsonElement family = json.get(KEY_FAMILY);
            JsonElement owner = json.get(OWNER_FQN);
            JsonElement name = json.get(FORM_NAME);
            if (family == null || !family.isJsonPrimitive() || name == null || !name.isJsonPrimitive()
                || owner != null && !owner.isJsonNull() && !owner.isJsonPrimitive())
            {
                return null;
            }
            return new FolderRemoval(family.getAsString(),
                owner == null || owner.isJsonNull() ? null : owner.getAsString(), name.getAsString());
        }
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
    interface FormFolderCleanup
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

    /** Whether the model holds the form a deleted form's folder path names, as far as it can be read. */
    enum FormPresence
    {
        /**
         * A form of that name is under that owner again: the folder is that form's. A name that differs
         * only in case counts too, because on a case-insensitive file system both are the same directory.
         */
        PRESENT,
        /** The model was read and holds no such form: the folder is the deleted form's leftover. */
        ABSENT,
        /** The model could not be read: a transient state, asked again later, never a reason to delete. */
        UNKNOWN
    }

    /** Reads {@link FormPresence} for an owner FQN and a form name. */
    @FunctionalInterface
    interface FormPresenceReader
    {
        /**
         * @param project the owning project
         * @param ownerFqn the owner's top-object FQN, {@code null} when it could not be named
         * @param formName the form name, as the folder path spells it
         * @return what the model shows now
         */
        FormPresence read(IProject project, String ownerFqn, String formName);
    }

    /**
     * The model's answer, read in one read-only BM transaction that waits as long as the model is held; the
     * production reader is this one {@link #bounded}. The owner is looked up by
     * the FQN the folder path names, not by the deleted owner's BM id: an owner deleted and created again
     * under the same name writes its forms to the same path with a new id, and a renamed owner keeps its id
     * while its forms move to another path.
     *
     * @param project the owning project
     * @param ownerFqn the owner's top-object FQN
     * @param formName the form name, as the folder path spells it
     * @return what the model shows now
     */
    static FormPresence formPresenceInModel(IProject project, String ownerFqn, String formName)
    {
        if (ownerFqn == null || formName == null)
        {
            return FormPresence.UNKNOWN;
        }
        try
        {
            BmModelResolver.Resolution resolution = BmModelResolver.resolve(project);
            if (!resolution.isAvailable())
            {
                // EDT is re-registering the model: not having read it is no evidence that the form is gone.
                return FormPresence.UNKNOWN;
            }
            IBmModel bmModel = resolution.getModel();
            return BmTransactions.<FormPresence>read(bmModel, "DeletedFormPresence", //$NON-NLS-1$
                (tx, pm) -> presenceOf(tx.getTopObjectByFqn(ownerFqn), formName));
        }
        catch (RuntimeException e)
        {
            Activator.logError("delete_metadata: could not read whether form '" + formName //$NON-NLS-1$
                + "' was created again", e); //$NON-NLS-1$
            return FormPresence.UNKNOWN;
        }
    }

    /**
     * How long one read of the model may take before it counts as {@link FormPresence#UNKNOWN}. The removal
     * job reads it while holding the folder's delete rule, and the caller reads it on the MCP call's thread.
     */
    static final long PRESENCE_READ_MS = 10_000L;

    /**
     * A reader, bounded. A read-only BM transaction waits without a limit while another BM operation holds
     * the model, and both places that ask must not: the removal job would block every save, create and
     * delete of the folder for as long as it holds the rule, and the caller would hang a delete that
     * already succeeded. A read that does not answer in time, or fails, is {@link FormPresence#UNKNOWN}:
     * the job then lets the rule go and asks again later, and the caller reports what it can.
     * <p>
     * The read itself cannot be cancelled - it takes no monitor - so one that hangs keeps its job worker.
     * An ask while an earlier read is still out therefore first WAITS for that read instead of starting
     * another, so a retrying removal job and its caller never pile up workers however long the model stays
     * held. It does not take that read's answer, though: the read began before this ask, and a form created
     * in between would be missing from it - an ABSENT that old must not delete the folder of a new form. Once
     * the earlier read is back, this ask starts its own; if it is not back in time, the answer is UNKNOWN.
     *
     * @param reader the reader to bound
     * @param timeoutMs how long one ask may wait, all in all
     * @return the bounded reader
     */
    static FormPresenceReader bounded(FormPresenceReader reader, long timeoutMs)
    {
        return (project, ownerFqn, formName) ->
        {
            String key = project.getName() + '\n' + ownerFqn + '\n' + formName;
            long deadline = System.currentTimeMillis() + timeoutMs;
            CompletableFuture<FormPresence> earlier = READS_IN_FLIGHT.get(key);
            if (earlier != null && answerWithin(earlier, deadline) == null)
            {
                return FormPresence.UNKNOWN;
            }
            CompletableFuture<FormPresence> fresh = new CompletableFuture<>();
            CompletableFuture<FormPresence> read = READS_IN_FLIGHT.putIfAbsent(key, fresh);
            if (read == null)
            {
                read = fresh;
                Job job = new Job("delete_metadata: read the deleted form's owner") //$NON-NLS-1$
                {
                    @Override
                    protected IStatus run(IProgressMonitor monitor)
                    {
                        FormPresence answer;
                        try
                        {
                            answer = reader.read(project, ownerFqn, formName);
                        }
                        catch (RuntimeException e)
                        {
                            Activator.logError("delete_metadata: the read of form '" + formName //$NON-NLS-1$
                                + "' failed", e); //$NON-NLS-1$
                            answer = FormPresence.UNKNOWN;
                        }
                        // Out of the map BEFORE the answer is published, so no later ask can pick up a
                        // finished read as if it were still the one in flight.
                        READS_IN_FLIGHT.remove(key, fresh);
                        fresh.complete(answer);
                        return Status.OK_STATUS;
                    }
                };
                job.setSystem(true);
                McpJobs.schedule(job);
            }
            // A read another ask started after this one began is as fresh as this ask's own would be.
            FormPresence answer = answerWithin(read, deadline);
            return answer == null ? FormPresence.UNKNOWN : answer;
        };
    }

    /** The read's answer if it comes before {@code deadline}, otherwise {@code null}. */
    private static FormPresence answerWithin(CompletableFuture<FormPresence> read, long deadline)
    {
        try
        {
            return read.get(Math.max(0L, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
        }
        catch (TimeoutException | ExecutionException e)
        {
            return null;
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /** The model reads still out, one per project, owner and form name; see {@link #bounded}. */
    private static final Map<String, CompletableFuture<FormPresence>> READS_IN_FLIGHT = new ConcurrentHashMap<>();

    /**
     * What an owner read from the model says about a form name. The folder path is case-sensitive while
     * the model's names are not; a form whose name differs only in case still keeps the folder, because on
     * a case-insensitive file system both names are the same directory and removing it would strip that
     * form of its content.
     *
     * @param owner the owner as read, {@code null} when there is none under that FQN
     * @param formName the form name, as the folder path spells it
     * @return what the model shows
     */
    static FormPresence presenceOf(Object owner, String formName)
    {
        if (!(owner instanceof MdObject))
        {
            return FormPresence.ABSENT;
        }
        MdObject form = FormStructureReader.findOwnedForm((MdObject)owner, formName);
        if (form == null)
        {
            return FormPresence.ABSENT;
        }
        return FormPresence.PRESENT;
    }

    /** When the removal job reads a model it could not read again, or that it stops trying. */
    @FunctionalInterface
    interface RetryPolicy
    {
        /** The answer that ends the attempts: the folder is then kept, and the outcome says to check it. */
        long STOP = -1L;

        /**
         * @param attempt the number of the read that could not be done, from 1
         * @param elapsedMs how long ago the removal was scheduled
         * @return the pause before reading again in milliseconds, or {@link #STOP}
         */
        long nextDelay(int attempt, long elapsedMs);
    }

    /** The production {@link FormFolderCleanup}: a {@link WorkspaceJob} under the folder's delete rule. */
    static final class WorkspaceFormFolderCleanup implements FormFolderCleanup
    {
        /** How long the calling thread waits for the removal before reporting it as still running. */
        private static final long WAIT_MS = 30_000L;

        /** The production pause before reading the model again: doubling from 2 s, at most 1 min apart. */
        private static final long FIRST_RETRY_MS = 2_000L;
        private static final long MAX_RETRY_MS = 60_000L;

        /**
         * How long the job keeps reading a model it could not read. Not a bound on a transient state EDT
         * itself does not bound - the caller's wait is bounded separately - but on how long a closed or
         * removed project keeps a job alive.
         */
        private static final long GIVE_UP_AFTER_MS = 30L * 60_000L;

        private final FormPresenceReader presence;
        private final RetryPolicy retry;

        WorkspaceFormFolderCleanup()
        {
            this(bounded(DeleteMetadataTool::formPresenceInModel, PRESENCE_READ_MS),
                WorkspaceFormFolderCleanup::productionRetry);
        }

        WorkspaceFormFolderCleanup(FormPresenceReader presence, RetryPolicy retry)
        {
            this.presence = presence;
            this.retry = retry;
        }

        /** The production {@link RetryPolicy}: a doubling pause, and none at all after the give-up time. */
        static long productionRetry(int attempt, long elapsedMs)
        {
            if (elapsedMs >= GIVE_UP_AFTER_MS)
            {
                return RetryPolicy.STOP;
            }
            long pause = FIRST_RETRY_MS << Math.min(attempt - 1, 5);
            return Math.min(pause, MAX_RETRY_MS);
        }

        @Override
        public FolderRemoval start(IProject project, String folderRel, String ownerFqn, String formName)
        {
            IFolder folder = project.getFolder(new Path(folderRel));
            if (!folder.exists())
            {
                return null;
            }
            FolderRemoval removal = new FolderRemoval(
                "delete_metadata form folder " + UUID.randomUUID(), ownerFqn, formName); //$NON-NLS-1$
            AtomicInteger attempts = new AtomicInteger();
            long scheduledAt = System.currentTimeMillis();
            WorkspaceJob job = new WorkspaceJob("Remove " + folder.getFullPath()) //$NON-NLS-1$
            {
                @Override
                public IStatus runInWorkspace(IProgressMonitor monitor)
                {
                    // A queued create_metadata of a form at the same path can run between the delete and
                    // this job, and its export may already have written the folder again: it is then the
                    // new form's folder. The MODEL decides, not the folder's stamp (a save task of the
                    // deleted form that was already running rewrites the same file), and only a model
                    // that was actually read: not being able to tell is no licence to delete.
                    FormPresence now = presence.read(project, removal.ownerFqn, removal.formName);
                    if (now == FormPresence.ABSENT)
                    {
                        removeResource(folder);
                        return Status.OK_STATUS;
                    }
                    // An unreadable model is asked again for as long as EDT keeps it unreadable, not for a
                    // fixed number of tries: giving up while it was still re-registering would leave the
                    // folder for good. An owner that could not be named is not transient, so it is not.
                    long pause = now == FormPresence.UNKNOWN && removal.ownerFqn != null
                        ? retry.nextDelay(attempts.incrementAndGet(), System.currentTimeMillis() - scheduledAt)
                        : RetryPolicy.STOP;
                    if (pause != RetryPolicy.STOP)
                    {
                        schedule(pause);
                    }
                    else
                    {
                        Activator.logInfo("delete_metadata: kept " + folder.getFullPath() //$NON-NLS-1$
                            + (now == FormPresence.PRESENT
                                ? ": a form of that name was created again after the delete" //$NON-NLS-1$
                                : ": the model could not confirm that no form owns it")); //$NON-NLS-1$
                    }
                    return Status.OK_STATUS;
                }

                @Override
                public boolean belongsTo(Object candidate)
                {
                    return removal.family.equals(candidate);
                }
            };
            job.setRule(folder.getWorkspace().getRuleFactory().deleteRule(folder));
            job.setSystem(true);
            try
            {
                McpJobs.schedule(job);
            }
            catch (RuntimeException e)
            {
                Activator.logError("Failed to schedule the removal of " + folder.getFullPath() //$NON-NLS-1$
                    + " (the model delete already succeeded; remove it manually if it persists).", e); //$NON-NLS-1$
            }
            return removal;
        }

        @Override
        public ResourceCleanup await(String projectName, String folderRel, FolderRemoval removal, boolean mayJoin)
        {
            boolean running = awaitRemoval(removal, mayJoin);
            // Fully qualified: the inherited AbstractMetadataWriteTool.ProjectContext shadows the utils one.
            com.ditrix.edt.mcp.server.utils.ProjectContext context =
                com.ditrix.edt.mcp.server.utils.ProjectContext.of(projectName);
            if (!context.exists())
            {
                return ResourceCleanup.FAILED;
            }
            boolean folderExists = context.project().getFolder(new Path(folderRel)).exists();
            FormPresence now = folderExists && removal != null && !running
                ? presence.read(context.project(), removal.ownerFqn, removal.formName) : FormPresence.UNKNOWN;
            return outcome(removal, folderExists, running, now);
        }

        /** Joins only when neither the original caller nor this worker holds a scheduling rule. */
        static boolean awaitRemoval(FolderRemoval removal, boolean mayJoin)
        {
            boolean running = false;
            if (removal != null && Job.getJobManager().find(removal.family).length > 0)
            {
                // A caller that holds a scheduling rule of its own (an in-process caller running in a job)
                // would block the removal it joins until the wait ran out; it is told the removal is still
                // running instead, and the job finishes once that rule is released.
                if (mayJoin && Job.getJobManager().currentRule() == null)
                {
                    join(removal.family);
                }
                running = Job.getJobManager().find(removal.family).length > 0;
            }
            return running;
        }

        /**
         * What a removal came to, from what the disk and the model show once the wait is over.
         *
         * @param removal what was scheduled, or {@code null} when the folder was not there to remove
         * @param folderExists whether the folder is on disk now
         * @param running whether the removal job has still not finished
         * @param now what the model shows about the folder's form now
         * @return the cleanup outcome
         */
        static ResourceCleanup outcome(FolderRemoval removal, boolean folderExists, boolean running,
            FormPresence now)
        {
            if (!folderExists)
            {
                return removal == null ? ResourceCleanup.NOT_FOUND : ResourceCleanup.REMOVED;
            }
            if (removal == null)
            {
                return ResourceCleanup.FAILED;
            }
            if (running)
            {
                return ResourceCleanup.SCHEDULED;
            }
            return now == FormPresence.PRESENT ? ResourceCleanup.KEPT : ResourceCleanup.FAILED;
        }

        /** Waits until no job of {@code family} is left, retries included, or the wait runs out. */
        private static void join(String family)
        {
            long deadline = System.currentTimeMillis() + ToolWaitBudget.innerWaitMs(WAIT_MS);
            Job[] jobs;
            // A job that rescheduled itself to read the model again is SLEEPING between attempts, and a
            // join returns at the end of each attempt, so the family is asked again until it is empty.
            while ((jobs = Job.getJobManager().find(family)).length > 0)
            {
                for (Job job : jobs)
                {
                    long left = deadline - System.currentTimeMillis();
                    try
                    {
                        if (left <= 0 || !job.join(left, new NullProgressMonitor()))
                        {
                            return;
                        }
                    }
                    catch (InterruptedException e)
                    {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        }
    }

    /**
     * States the outcome of a form delete's folder removal (see {@link #performFormObjectDelete}) in the
     * result's message, and strips the internal members. Any other result - an error, another kind of
     * delete - is returned unchanged, byte for byte.
     *
     * @param projectName the project the delete ran in
     * @param result the tool's own result
     * @param cleanup waits for the removal and reports it
     * @return the result without the internal folder members, its message completed
     */
    static String reportFormFolderRemoval(String projectName, String result, FormFolderCleanup cleanup)
    {
        return reportFormFolderRemoval(projectName, result, cleanup, Job.getJobManager().currentRule() == null);
    }

    private static String reportFormFolderRemoval(String projectName, String result, FormFolderCleanup cleanup,
        boolean mayJoin)
    {
        if (result == null || !result.contains(KEY_FORM_FOLDER))
        {
            return result;
        }
        JsonObject object;
        try
        {
            object = JsonParser.parseString(result).getAsJsonObject();
        }
        catch (RuntimeException e)
        {
            Activator.logError("delete_metadata: could not read the form-delete result to report its " //$NON-NLS-1$
                + "resource folder", e); //$NON-NLS-1$
            return result;
        }
        JsonElement folder = object.remove(KEY_FORM_FOLDER);
        if (folder == null)
        {
            return result;
        }
        FolderRemoval removal = FolderRemoval.fromJson(object.remove(KEY_FORM_FOLDER_REMOVAL));
        ResourceCleanup outcome = folder.isJsonPrimitive()
            ? cleanup.await(projectName, folder.getAsString(), removal, mayJoin) : ResourceCleanup.FAILED;
        String message = resultString(object, McpKeys.MESSAGE);
        object.addProperty(McpKeys.MESSAGE, (message == null ? "" : message) + folderCleanupMessage(outcome)); //$NON-NLS-1$
        return GsonProvider.toJson(object);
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
        String completed = ToolWaitBudget.call(NAME + " post-delete", //$NON-NLS-1$
            MetadataCascadeBudget.deletePostMs(com.ditrix.edt.mcp.server.HostKind.current()),
            () -> completeDiskExport(params, result, scope, mayJoin), scope.hasRecordedWriteOrExport());
        return preserveBatchOutcome(params, result, scope.markErrorAfterRecordedWrite(completed));
    }

    private String completeDiskExport(Map<String, String> params, String result, WriteScope scope, boolean mayJoin)
    {
        String removal = reportFormFolderRemoval(JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME),
            result, formFolderCleanup, mayJoin);
        ToolWaitBudget.checkActive();
        return super.awaitDiskExport(params, removal, scope);
    }

    /**
     * The project-relative resource folder of an owned form
     * ({@code src/<TypeDir>/<Owner>/Forms/<FormName>}), built from the RESOLVED owner / form names via
     * the shared {@link MetadataPathResolver} mapping (same disk layout create_metadata writes), or
     * {@code null} when the type token is unknown. Pure; package-visible for tests.
     */
    static String formResourceFolderPath(String ownerType, String resolvedOwnerName,
        String resolvedFormName)
    {
        return MetadataPathResolver.resolveFormFolderPath(
            FormElementWriter.formPathOf(ownerType, resolvedOwnerName, resolvedFormName));
    }

    /** A {name, type} preview entry for the form object being removed. */
    private static Map<String, Object> formItem(String name, String type)
    {
        Map<String, Object> entry = new java.util.LinkedHashMap<>();
        entry.put("name", name); //$NON-NLS-1$
        entry.put("type", type); //$NON-NLS-1$
        return entry;
    }

    /**
     * Nulls out every single-valued (non-containment) reference on {@code holder} whose value is
     * {@code target}. For a form owner these are the {@code defaultObjectForm} / {@code defaultListForm}
     * / {@code defaultChoiceForm} / ... settings - all declared on the direct owner pointing at one of
     * its own {@code BasicForm}s - so checking the owner's own features is sufficient to avoid a dangling
     * reference once the form is removed. Containment / many-valued references (the {@code forms} list
     * itself) are left to {@link EcoreUtil#remove}.
     */
    private static void clearReferencesTo(EObject holder, EObject target)
    {
        for (EReference reference : holder.eClass().getEAllReferences())
        {
            if (reference.isContainment() || reference.isMany() || !reference.isChangeable())
            {
                continue;
            }
            if (holder.eGet(reference) == target)
            {
                holder.eUnset(reference);
            }
        }
    }

    // ==================== XDTO package members (cross-model hop, issue #183 stream 1) ====================

    /**
     * Deletes an XDTO PACKAGE MEMBER (an ObjectType or a Property, package-global or nested in an
     * ObjectType) addressed by {@code ref}. The md-refactoring service is mdclass-only, so the member is
     * removed directly (EMF list removal - {@code ObjectType.getProperties()} is containment, so
     * removing an ObjectType cascades its own properties). Two-phase like the rest of the tool:
     * {@code confirm=false} previews (a rolled-back read, since the package's content is a lazy
     * {@code @ExternalProperty}), {@code confirm=true} removes it (behind the SAME
     * {@link DestructiveConsentGate} the generic mdclass delete path uses) and force-exports the owning
     * package.
     */
    private String deleteXdtoMember(ProjectContext ctx, String normFqn, XdtoWriter.MemberRef ref,
        boolean confirm)
    {
        MetadataNodeResolver.ObjectIdentity pkg = readPreparation(ctx.project,
            () -> MetadataNodeResolver.resolveIdentity(preparationScope(ctx), ref.packageFqn));
        if (pkg == null || !"XDTOPackage".equals(pkg.kind())) //$NON-NLS-1$
        {
            return ToolResult.error("XDTOPackage not found: " + ref.packageFqn //$NON-NLS-1$
                + ". Use get_metadata_objects to find an FQN.").toJson(); //$NON-NLS-1$
        }
        // The generator is needed only on the confirm=true (write) path - to derive the content's own
        // export FQN from the OWNER (never via bmGetFqn() on the content itself; see
        // XdtoWriter.resolvePackageContent's javadoc for why that throws BmAssertionException even on
        // content that looks "attached").
        ITopObjectFqnGenerator fqnGenerator = Activator.getDefault().getTopObjectFqnGenerator();
        if (confirm && fqnGenerator == null)
        {
            return ToolResult.error("ITopObjectFqnGenerator not available").toJson(); //$NON-NLS-1$
        }
        BmModelResolver.Resolution modelResolution = BmModelResolver.resolve(ctx.project);
        if (!modelResolution.isAvailable())
        {
            return unavailableModelError(modelResolution, "Nothing was deleted."); //$NON-NLS-1$
        }
        IBmModel bmModel = modelResolution.getModel();
        final long pkgBmId = pkg.bmId();
        // The RESOLVED package's canonical FQN: with the yo fallback the caller-typed spelling may
        // differ from the stored name, and force-export must target the stored top object.
        final String pkgExportFqn = pkg.fqn();
        return confirm
            ? performXdtoMemberDelete(ctx, normFqn, ref, bmModel, pkgBmId, fqnGenerator, pkgExportFqn)
            : buildXdtoMemberDeletePreview(normFqn, ref, bmModel, pkgBmId);
    }

    /**
     * What a pre-write lookup of an XDTO member found. Two OUTCOMES, not one, because the two callers
     * owe the caller different errors: the confirm path must be able to report the package-level
     * failure with the SAME message the write transaction would have produced, instead of collapsing
     * it into "member not found" (issue #331 review).
     *
     * <p>Package-visible so a unit test can hand each of the three states to
     * {@link #gateXdtoMemberDelete} and check what the caller is told - and, above all, that the two
     * miss states are told it without a consent prompt ever being raised.</p>
     */
    static final class XdtoLookup
    {
        /** Whether the owning package resolved inside the transaction at all. */
        final boolean packageResolved;

        /** {eClassName} of the member, or {@code null} when it is not there. */
        final String[] member;

        XdtoLookup(boolean packageResolved, String[] member)
        {
            this.packageResolved = packageResolved;
            this.member = member;
        }
    }

    /**
     * Locates the target member inside a rolled-back (read-with-materialize) transaction - the
     * package's content is a lazy {@code @ExternalProperty}, so even a pure read has to materialize it.
     * Shared by the preview and the confirm path so both ask the model the same question, and so the
     * confirm path can answer "not found" BEFORE the consent gate (issue #331). It is a separate
     * transaction from the write, so it is a pre-check and not a guarantee: the write re-locates the
     * member and reports its own error if it went in between.
     *
     * @param bmModel the project's BM model
     * @param pkgBmId the owning XDTO package's BM id
     * @param ref the parsed member ref
     * @return what the lookup found; never {@code null}
     */
    private static XdtoLookup locateXdtoMemberInModel(IBmModel bmModel, long pkgBmId,
        XdtoWriter.MemberRef ref)
    {
        return BmTransactions.executeAndRollback(bmModel, "DeleteXdtoMemberLookup", (tx, pm) -> //$NON-NLS-1$
        {
            Object inTx = tx.getObjectById(pkgBmId);
            if (!(inTx instanceof XDTOPackage))
            {
                return new XdtoLookup(false, null);
            }
            return new XdtoLookup(true, locateXdtoMember(((XDTOPackage)inTx).getPackage(), ref));
        });
    }

    /** Preview inside a rolled-back (read-with-materialize) transaction: locates the target, no mutation. */
    private String buildXdtoMemberDeletePreview(String normFqn, XdtoWriter.MemberRef ref, IBmModel bmModel,
        long pkgBmId)
    {
        // The preview reports both misses as "not found" exactly as it did before the lookup gained a
        // second outcome: a preview cannot mutate, so the package-level distinction buys it nothing.
        String[] found = locateXdtoMemberInModel(bmModel, pkgBmId, ref).member;
        if (found == null)
        {
            return xdtoMemberNotFoundError(ref);
        }

        List<Map<String, Object>> items = new ArrayList<>();
        items.add(formItem(ref.memberName(), found[0]));

        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, VAL_PREVIEW)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put(KEY_REFACTORING_TITLE, "Delete XDTO member " + ref.memberName()) //$NON-NLS-1$
            .put(KEY_ITEMS, items)
            .put(KEY_BLOCKING, false);
        return putBlockingReferences(result, Collections.emptyList())
            .put(McpKeys.MESSAGE, "Preview: deleting '" + ref.memberName() + "' (" + found[0] + ") from " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + ref.packageFqn
                + (ref.kind == XdtoWriter.Kind.OBJECT_TYPE ? " would remove it and all its own properties." //$NON-NLS-1$
                    : ".") //$NON-NLS-1$
                + " Cross-references to it (a Property whose type/ref points at this ObjectType) are " //$NON-NLS-1$
                + "NOT rewritten - re-check with get_metadata_details afterwards. Call confirm=true to " //$NON-NLS-1$
                + "apply.") //$NON-NLS-1$
            .toJson();
    }

    /**
     * Resolves the target, then asks the gate, then writes: the ORDER is the fix, not an accident of
     * layout. This branch used to ask FIRST and look the member up only inside the write transaction,
     * so a typo in the member name raised a destructive prompt at a human and answered "not found"
     * only after it had been dealt with - the ordering defect the form branches had already fixed
     * (issue #331). The lookup is the SAME rolled-back read the preview runs.
     *
     * @param ctx the resolved project/configuration
     * @param normFqn the normalized FQN being deleted
     * @param ref the parsed XDTO member ref
     * @param bmModel the project's BM model
     * @param pkgBmId the owning package's BM id
     * @param fqnGenerator generator for the content's own export FQN
     * @param pkgExportFqn the resolved package's canonical export FQN
     * @return the tool's JSON result
     */
    private String performXdtoMemberDelete(ProjectContext ctx, String normFqn, XdtoWriter.MemberRef ref,
        IBmModel bmModel, long pkgBmId, ITopObjectFqnGenerator fqnGenerator,
        String pkgExportFqn)
    {
        XdtoLookup found;
        try
        {
            found = locateXdtoMemberInModel(bmModel, pkgBmId, ref);
        }
        catch (Exception e)
        {
            // The lookup materializes the package's lazy content, so it can fail exactly the way the
            // write can; mapping it through the SAME helper keeps the error contract identical to
            // the one this branch had when the lookup lived inside the write transaction.
            return xdtoDeleteFailure(normFqn, e);
        }
        return gateXdtoMemberDelete(normFqn, ref, found,
            () -> writeXdtoMemberDelete(ctx, normFqn, ref, bmModel, pkgBmId, fqnGenerator, pkgExportFqn));
    }

    /**
     * The XDTO branch's authorization step, the twin of {@link #gateFormMemberDelete}: turns what the
     * pre-write lookup found into either an error or a consent prompt, and hands the branch's write to
     * {@link #deleteWithConsent}.
     *
     * <p>Package-private and taking BOTH the lookup outcome and the write as parameters so a unit test
     * can drive all three states without an EDT context. That matters more here than anywhere else in
     * this tool: the ORDER (resolve, then ask) is what issue #331 asked for, and an order pinned only
     * by bytecode offsets would stay green if the lookup's RESULT stopped being used - the prompt would
     * come back for a target that is not there. The behavioural pin is
     * {@code DeleteMetadataToolTest#testXdtoBranch...}; the offsets are pinned separately by
     * {@code DeleteMetadataConsentSinglePointRatchetTest}.</p>
     *
     * @param normFqn the normalized FQN being deleted
     * @param ref the parsed XDTO member ref
     * @param found what the pre-write lookup found
     * @param write this branch's mutation
     * @return the mutation's result, the refusal error, or the miss the lookup found
     */
    String gateXdtoMemberDelete(String normFqn, XdtoWriter.MemberRef ref, XdtoLookup found, DeleteWrite write)
    {
        // Both misses answer with the error the WRITE transaction would have produced for them, so
        // moving the lookup in front of the gate changes when the caller is told, never what - and
        // neither of them reaches the gate, so a typo never raises a destructive prompt.
        if (!found.packageResolved)
        {
            return xdtoPackageUnresolvedError();
        }
        if (found.member == null)
        {
            return xdtoMemberNotFoundError(ref);
        }
        ConsentPreview preview = new ConsentPreview("Delete metadata node", //$NON-NLS-1$
            "This deletes '" + normFqn + "'" //$NON-NLS-1$ //$NON-NLS-2$
                + (ref.kind == XdtoWriter.Kind.OBJECT_TYPE ? " and all its own properties." : "."), //$NON-NLS-1$ //$NON-NLS-2$
            1, Collections.singletonList(normFqn));
        return deleteWithConsent(preview, write);
    }

    /**
     * The XDTO member delete itself: the write transaction and the dual force-export. Split out of
     * {@link #performXdtoMemberDelete} so the WHOLE mutation is the callback
     * {@link #deleteWithConsent} invokes. The member is re-located inside the transaction (it may have
     * gone while the prompt was open), so the pre-gate lookup above never becomes the only check.
     *
     * <p>Call only after consent was granted.</p>
     *
     * @param ctx the resolved project/configuration
     * @param normFqn the normalized FQN being deleted
     * @param ref the parsed XDTO member ref
     * @param bmModel the project's BM model
     * @param pkgBmId the owning package's BM id
     * @param fqnGenerator generator for the content's own export FQN
     * @param pkgExportFqn the resolved package's canonical export FQN
     * @return the tool's JSON result
     */
    private String writeXdtoMemberDelete(ProjectContext ctx, String normFqn, XdtoWriter.MemberRef ref,
        IBmModel bmModel, long pkgBmId, ITopObjectFqnGenerator fqnGenerator,
        String pkgExportFqn)
    {
        XdtoDeleteResult result;
        try
        {
            result = BmTransactions.<XdtoDeleteResult> write(bmModel, "DeleteXdtoMember", (tx, pm) -> //$NON-NLS-1$
                deleteXdtoMemberInTx(tx, pkgBmId, ref, fqnGenerator));
        }
        catch (Exception e)
        {
            return xdtoDeleteFailure(normFqn, e);
        }

        // DUAL force-export, mirroring create_metadata / modify_metadata exactly: the owning
        // XDTOPackage's FQN (drains the .mdo) AND the content's OWN resource FQN (drains the sibling
        // .xdto) - exporting the package FQN alone would leave the deleted member on disk (a
        // #239-class silent false "persisted").
        List<String> exportFqns = new ArrayList<>();
        exportFqns.add(pkgExportFqn);
        if (!result.contentFqn.equals(pkgExportFqn))
        {
            exportFqns.add(result.contentFqn);
        }
        boolean persisted = BmTransactions.forceExportToDisk(ctx.project, exportFqns);
        return ToolResult.success()
            .put(McpKeys.ACTION, VAL_EXECUTED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put("forced", false) //$NON-NLS-1$
            .put(McpKeys.MESSAGE, "Deleted XDTO member '" + ref.memberName() + "' (" + result.kind //$NON-NLS-1$ //$NON-NLS-2$
                + ") from " + ref.packageFqn //$NON-NLS-1$
                + (persisted ? " and persisted to disk." //$NON-NLS-1$
                    : " (in-memory only; on-disk write did not complete - re-check before relying on " //$NON-NLS-1$
                        + "it).")) //$NON-NLS-1$
            .toJson();
    }

    /**
     * The "package is not there" error of the XDTO delete, in ONE place: the pre-gate lookup and the
     * write transaction both hit this condition and must report it identically, so that moving the
     * lookup in front of the gate (issue #331) changed when the caller hears it, not what.
     *
     * @return the tool's JSON error
     */
    private static String xdtoPackageUnresolvedError()
    {
        return ToolResult.error("The XDTO package could not be resolved inside the transaction.").toJson(); //$NON-NLS-1$
    }

    /**
     * Maps an EXCEPTION from the XDTO member delete to the tool's JSON error: a ready one carried by an
     * {@link XdtoWriteException}, otherwise a logged generic. One helper for both the pre-gate lookup
     * and the write, so a failure that used to surface from inside the write transaction still reaches
     * the caller in the same shape now that the lookup runs before it (issue #331).
     *
     * <p>The generic branch names the TARGET and what to do next, because the platform message alone
     * ("Resource ... could not be loaded") does not tell the caller which delete it belongs to nor how
     * to proceed - CLAUDE.md rule #8. The message itself is kept: it is the only thing that
     * distinguishes a corrupt {@code .xdto} from a stale BM id, the same text the write path has always
     * returned, and the preview (no consent at all) reaches the identical failure - so withholding it
     * here would buy no confidentiality and cost the caller its only diagnosis. The stack trace goes to
     * the workspace error log only.</p>
     *
     * <p>Package-visible so a unit test can pin that shape.</p>
     *
     * @param fqn the normalized FQN the delete was addressed to
     * @param e the failure
     * @return the tool's JSON error
     */
    static String xdtoDeleteFailure(String fqn, Exception e)
    {
        String ready = XdtoWriteException.jsonOf(e);
        if (ready != null)
        {
            return ready;
        }
        Activator.logError("Error deleting XDTO member " + fqn, e); //$NON-NLS-1$
        return ToolResult.error("Delete failed for '" + fqn + "': " + unwrapCauseMessage(e) //$NON-NLS-1$ //$NON-NLS-2$
            + ". Nothing was deleted. Re-read the owning XDTO package with get_metadata_details and " //$NON-NLS-1$
            + "retry; if the package itself does not load, fix it on disk first.").toJson(); //$NON-NLS-1$
    }

    /** The write-transaction result for {@link #writeXdtoMemberDelete}: the removed kind + the content's own export FQN. */
    private static final class XdtoDeleteResult
    {
        final String kind;
        final String contentFqn;

        XdtoDeleteResult(String kind, String contentFqn)
        {
            this.kind = kind;
            this.contentFqn = contentFqn;
        }
    }

    /**
     * The write-transaction body for {@link #writeXdtoMemberDelete}: re-fetches the XDTOPackage,
     * reads its (possibly {@code null} / never-materialized) content directly - no ATTACH needed for a
     * delete of an EXISTING member, since a package that already has a member was necessarily
     * materialized + attached by an earlier create/modify - derives the content's OWN export FQN (for
     * the dual force-export) from the OWNER via the generator, locates the target and removes it.
     * Deriving the content FQN from the owner (never via {@code bmGetFqn()} on the content itself) is
     * REQUIRED, not a style choice: a live-stand regression proved {@code bmGetFqn()} throws
     * {@code BmAssertionException} on this package's content even when it looks fully attached
     * ({@code bmIsTop() == true}) - see {@link XdtoWriter#resolvePackageContent}'s javadoc for the full
     * trail. Throws {@link XdtoWriteException} (a ready JSON error) when the package or the target
     * member cannot be resolved, rolling the whole write back with no partial mutation.
     */
    private static XdtoDeleteResult deleteXdtoMemberInTx(IBmTransaction tx, long pkgBmId,
        XdtoWriter.MemberRef ref, ITopObjectFqnGenerator fqnGenerator)
    {
        Object inTx = tx.getObjectById(pkgBmId);
        if (!(inTx instanceof XDTOPackage))
        {
            throw new XdtoWriteException(xdtoPackageUnresolvedError());
        }
        XDTOPackage txPkg = (XDTOPackage)inTx;
        Package content = txPkg.getPackage();
        if (content == null)
        {
            throw new XdtoWriteException(xdtoMemberNotFoundError(ref));
        }
        // Derived from the OWNER, never from the content (see the method javadoc above) - the ONLY call
        // proven safe regardless of which transaction attached the content.
        String contentFqn =
            fqnGenerator.generateExternalPropertyFqn(txPkg, MdClassPackage.Literals.XDTO_PACKAGE__PACKAGE);
        if (contentFqn == null || contentFqn.isEmpty())
        {
            throw new XdtoWriteException(ToolResult.error("Cannot resolve the on-disk resource for the " //$NON-NLS-1$
                + "XDTO package content; report it with the package FQN '" + ref.packageFqn + "'.") //$NON-NLS-1$ //$NON-NLS-2$
                    .toJson());
        }

        if (ref.kind == XdtoWriter.Kind.OBJECT_TYPE)
        {
            ObjectType type = XdtoWriter.findObjectType(content, ref.objectTypeName);
            if (type == null)
            {
                throw new XdtoWriteException(xdtoMemberNotFoundError(ref));
            }
            String kind = type.eClass().getName();
            XdtoWriter.removeObjectType(content, type);
            return new XdtoDeleteResult(kind, contentFqn);
        }
        EList<Property> owner = content.getProperties();
        if (ref.kind == XdtoWriter.Kind.OBJECT_TYPE_PROPERTY)
        {
            ObjectType type = XdtoWriter.findObjectType(content, ref.objectTypeName);
            if (type == null)
            {
                throw new XdtoWriteException(xdtoMemberNotFoundError(ref));
            }
            owner = type.getProperties();
        }
        Property property = XdtoWriter.findProperty(owner, ref.propertyName);
        if (property == null)
        {
            throw new XdtoWriteException(xdtoMemberNotFoundError(ref));
        }
        String kind = property.eClass().getName();
        XdtoWriter.removeProperty(owner, property);
        return new XdtoDeleteResult(kind, contentFqn);
    }

    /**
     * Locates the target member (a pure read, used by the preview): {eClassName}, or {@code null}.
     * Package-visible for tests.
     */
    static String[] locateXdtoMember(Package content, XdtoWriter.MemberRef ref)
    {
        if (content == null)
        {
            return null;
        }
        if (ref.kind == XdtoWriter.Kind.OBJECT_TYPE)
        {
            ObjectType type = XdtoWriter.findObjectType(content, ref.objectTypeName);
            return type == null ? null : new String[] { type.eClass().getName() };
        }
        EList<Property> owner = content.getProperties();
        if (ref.kind == XdtoWriter.Kind.OBJECT_TYPE_PROPERTY)
        {
            ObjectType type = XdtoWriter.findObjectType(content, ref.objectTypeName);
            if (type == null)
            {
                return null;
            }
            owner = type.getProperties();
        }
        Property property = XdtoWriter.findProperty(owner, ref.propertyName);
        return property == null ? null : new String[] { property.eClass().getName() };
    }

    /**
     * The actionable "member not found" error, naming the ObjectType/Property and its owner.
     * Package-visible for tests.
     */
    static String xdtoMemberNotFoundError(XdtoWriter.MemberRef ref)
    {
        if (ref.kind == XdtoWriter.Kind.OBJECT_TYPE)
        {
            return ToolResult.error("ObjectType not found: '" + ref.objectTypeName + "' in package " //$NON-NLS-1$ //$NON-NLS-2$
                + ref.packageFqn + ". Use get_metadata_details on the package FQN to list its object " //$NON-NLS-1$
                + "types.").toJson(); //$NON-NLS-1$
        }
        String owner = ref.kind == XdtoWriter.Kind.OBJECT_TYPE_PROPERTY
            ? ref.packageFqn + ".ObjectType." + ref.objectTypeName //$NON-NLS-1$
            : ref.packageFqn;
        return ToolResult.error("Property not found: '" + ref.propertyName + "' on " + owner //$NON-NLS-1$ //$NON-NLS-2$
            + ". Use get_metadata_details on the package FQN to list its properties.").toJson(); //$NON-NLS-1$
    }

    /**
     * Test seam for {@link #collectRemovedMembers}: the walk decides what a destructive preview
     * promises, so it is verified directly instead of through a live form.
     *
     * @param item the element to descend from
     * @param out receives one {name, type} entry per contained descendant
     */
    static void collectDescendantsForTest(EObject item, List<Map<String, Object>> out)
    {
        collectRemovedMembers(item, out);
    }

    /**
     * Walks what a delete of {@code item} takes with it, appending each removed member as a
     * {name, type} map, so the preview and the consent prompt describe the real blast radius. The item
     * ITSELF is not added.
     *
     * <p>The radius is DERIVED, not listed: {@code EcoreUtil.remove} takes the whole containment
     * subtree, so every containment reference of the object's EClass is followed - many-valued and
     * single-valued alike. Naming the features to follow ({@code items}, {@code columns}, plus the
     * singular containments that hold a {@code FormItem}) left out the two containments that hold
     * something else: an element's {@code handlers} list and a command's {@code action}. Both go with
     * their owner, so deleting a field, a button or a command was authorized and previewed as "one
     * member" while it silently carried off the procedure binding (issue #295 review).</p>
     *
     * <p>What gets REPORTED is likewise a property, not a list: a contained object that carries its
     * own non-empty {@code name} is a member the caller can address and therefore loses (a nested
     * item, an attribute column, an event handler, a command's action handler); one that carries none
     * is a property holder of its owner (a data path, a title, an extInfo, a type description) and is
     * descended THROUGH, not listed - which is how a command's action, an unnamed container, still
     * yields the named {@code CommandHandler} inside it.</p>
     *
     * <p>Only the PERSISTED containments are followed - a derived / transient one is skipped, again
     * by asking EMF rather than by naming classes. It matters on the form ROOT: a content form also
     * contains its DERIVED data (the form-data structure of every attribute, the BSL context with its
     * types, properties, methods, parameters and events, the standard commands, the ChildItems
     * views). None of that is authored, none of it is written to {@code Form.form}, and it is
     * recomputed after any edit - counting it turned a 15-member form into a 450-entry prompt when
     * this walk first replaced the old one. What a delete really costs the caller is what was
     * persisted (found by the live probe of this round).</p>
     *
     * <p>The traversal is an explicit stack, not recursion: a {@code StackOverflowError} is an
     * {@link Error} that no {@code catch (Exception)} above would stop. The
     * {@link FormStructureReader#MAX_NODES} bound counts VISITS, not matches, so a subtree full of
     * unnamed property holders cannot walk unboundedly while this claims a cap.</p>
     *
     * @param root the element (or the form root) to descend from; it is NOT itself added
     * @param out receives one {name, type} entry per removed member, depth-first in metamodel order
     * @return {@code true} when the walk hit its bound and stopped, so {@code out} is a PREFIX
     */
    private static boolean collectRemovedMembers(EObject root, List<Map<String, Object>> out)
    {
        List<EObject> members = new ArrayList<>();
        boolean truncated = collectRemovedObjects(root, members);
        for (EObject member : members)
        {
            out.add(formItem(ownNameOf(member), member.eClass().getName()));
        }
        return truncated;
    }

    /**
     * {@link #collectRemovedMembers} answering the members themselves, for a caller that has to tell
     * them apart (the form-attribute delete dedupes the subtrees of the items it removes).
     *
     * @param root the element to descend from; it is NOT itself added
     * @param out receives every named persisted descendant, depth-first in metamodel order
     * @return {@code true} when the walk hit its bound and stopped
     */
    private static boolean collectRemovedObjects(EObject root, List<EObject> out)
    {
        int visits = FormStructureReader.MAX_NODES;
        Deque<EObject> pending = new ArrayDeque<>();
        pushPersistedChildren(root, pending);
        while (!pending.isEmpty() && visits > 0)
        {
            visits--;
            EObject child = pending.pop();
            if (ownNameOf(child) != null)
            {
                out.add(child);
            }
            pushPersistedChildren(child, pending);
        }
        // A cut walk is FLAGGED, not padded with a pseudo-element: adding a marker to the list would
        // make it disagree with the count that summarizes the very same entries.
        return !pending.isEmpty();
    }

    /**
     * Pushes {@code parent}'s PERSISTED contained objects so they pop in metamodel order (so the walk
     * above stays depth-first, left to right). Which children count as persisted - and why the
     * derived / transient question is asked before the value is read - is
     * {@link PersistedContents}.
     *
     * @param parent the object whose containments to follow
     * @param pending the traversal stack
     */
    private static void pushPersistedChildren(EObject parent, Deque<EObject> pending)
    {
        List<EObject> children = PersistedContents.of(parent);
        for (int i = children.size() - 1; i >= 0; i--)
        {
            pending.push(children.get(i));
        }
    }

    /**
     * The object's OWN name, asked of its EClass, or {@code null} when it carries none. Deliberately
     * NOT {@link FormStructureReader#nameOf}: that one answers {@code "(unnamed)"} so a renderer never
     * prints a blank cell, which here would turn every property holder into a reported member.
     *
     * @param object the contained object to inspect
     * @return its non-empty {@code name}, or {@code null}
     */
    private static String ownNameOf(EObject object)
    {
        EStructuralFeature feature = object.eClass().getEStructuralFeature("name"); //$NON-NLS-1$
        if (!(feature instanceof EAttribute))
        {
            return null;
        }
        Object value = object.eGet(feature);
        return (value instanceof String && !((String)value).isEmpty()) ? (String)value : null;
    }

    /** Mutable carrier for the form-delete preview read task so tx-bound EObjects never escape. */
    static final class FormDeletePreview
    {
        boolean found;
        String type;
        /** The kind-mismatch advice for a MISS, read inside the transaction (issue #343); never null. */
        String kindAdvice = ""; //$NON-NLS-1$
        final List<Map<String, Object>> descendants = new ArrayList<>();

        /**
         * Whether the walk hit its node bound: {@code descendants} is then a PREFIX of what the
         * delete removes, and the message says so rather than presenting a cut list as complete.
         */
        boolean truncated;

        /** Whether the target is a form attribute or column - deleted through EDT's service. */
        boolean attribute;

        /** EDT's delete, resolved in the preview read for an attribute; {@code null} otherwise. */
        FormAttributeDeleter deleter;

        /** Whether the target is the form's main attribute. */
        boolean main;

        /** The EClass name of the form root's extInfo, or {@code null} when it has none. */
        String rootExtInfo;

        /** Whether EDT's delete keeps the bound items (an attribute adopted by an extension form). */
        boolean itemsKept;

        /** Whether the attribute's data path does not resolve, so EDT's delete takes no item. */
        boolean unresolved;

        /**
         * What EDT's delete removes besides the attribute: the items its collector picks
         * ({name, type, dataPath}) and the named members inside them ({@code contained: true}), the
         * first {@link #MAX_LISTED_BOUND_ITEMS}.
         */
        final List<Map<String, Object>> boundItems = new ArrayList<>();

        /** How many items EDT's collector removes, listed or not. */
        int boundItemCount;

        /** How many named members go only because a removed item contains them, listed or not. */
        int containedCount;

        /** Whether a walk below a removed item hit its node bound. */
        boolean removalTruncated;

        /**
         * The named columns of the additional-column entries a column's delete drops
         * ({name, type, tablePath}), the first {@link #MAX_LISTED_BOUND_ITEMS}.
         */
        final List<Map<String, Object>> additionalColumns = new ArrayList<>();

        /** How many additional columns the delete drops, listed or not. */
        int additionalColumnCount;

        /** The separate BM objects detached with the attribute's extInfo ({@code detached: true}). */
        final List<Map<String, Object>> detachedObjects = new ArrayList<>();

        /** Whether a field the delete keeps has choice-parameter links EDT's cleaner may drop. */
        boolean keptChoiceLinks;

        /**
         * What the consent covers for an attribute delete, as {@link #scopeOf} identities;
         * {@code null} for any other member. The confirmed delete recomputes it and refuses a change.
         */
        List<String> scope;

        /** Serializes the full scope with the canonical address returned by the preview. */
        String scopeSignature(String normFqn)
        {
            return GsonProvider.toJson(List.of(MetadataTypeUtils.toCanonicalEnglishFqn(normFqn), scope));
        }

        /** Counts a removed member and lists it while the list has room. */
        void addRemoved(EObject member, boolean contained)
        {
            if (contained)
            {
                containedCount++;
            }
            else
            {
                boundItemCount++;
            }
            if (boundItems.size() < MAX_LISTED_BOUND_ITEMS)
            {
                boundItems.add(itemEntry(member, FormAttributeDeletion.pathOf(member), contained, false));
            }
        }

        /** Counts a dropped additional column and lists it while the list has room. */
        void addAdditionalColumn(EObject column, String tablePath)
        {
            additionalColumnCount++;
            if (additionalColumns.size() < MAX_LISTED_BOUND_ITEMS)
            {
                Map<String, Object> entry = itemEntry(column, null, false, false);
                entry.put(KEY_TABLE_PATH, tablePath);
                additionalColumns.add(entry);
            }
        }

        /** The sentences naming what the delete takes along, or {@code ""} for a non-attribute. */
        String boundItemsSentence()
        {
            if (!attribute)
            {
                return ""; //$NON-NLS-1$
            }
            StringBuilder sb = new StringBuilder();
            if (itemsKept)
            {
                sb.append(" The attribute is adopted from the base form: EDT's delete keeps the items " //$NON-NLS-1$
                    + "bound to it and also drops it from the form's base-form copy."); //$NON-NLS-1$
            }
            else if (unresolved)
            {
                sb.append(" EDT cannot resolve the attribute's data path, so its delete takes no form item " //$NON-NLS-1$
                    + "with it."); //$NON-NLS-1$
            }
            else if (boundItemCount == 0)
            {
                sb.append(" No form item is bound to it."); //$NON-NLS-1$
            }
            else
            {
                sb.append(" It also removes the ").append(boundItemCount).append(" item(s) bound to it") //$NON-NLS-1$ //$NON-NLS-2$
                    .append(namesOf(entriesWhere(boundItems, false)));
                if (containedCount > 0)
                {
                    sb.append(" and the ").append(containedCount).append(" member(s) inside them") //$NON-NLS-1$ //$NON-NLS-2$
                        .append(namesOf(entriesWhere(boundItems, true)));
                }
                if (boundItems.size() < boundItemCount + containedCount)
                {
                    sb.append(" - the first ").append(boundItems.size()).append(" listed"); //$NON-NLS-1$ //$NON-NLS-2$
                }
                sb.append('.');
            }
            if (additionalColumnCount > 0)
            {
                sb.append(" It also drops the ").append(additionalColumnCount) //$NON-NLS-1$
                    .append(" additional column(s) under its path").append(namesOf(additionalColumns)).append('.'); //$NON-NLS-1$
            }
            if (!detachedObjects.isEmpty())
            {
                sb.append(" It also detaches ").append(detachedNamesOf(detachedObjects)) //$NON-NLS-1$
                    .append(", stored as a separate object, with everything in it."); //$NON-NLS-1$
                for (Map<String, Object> entry : detachedObjects)
                {
                    sb.append(entry.containsKey(KEY_FILE)
                        ? " Its file " + entry.get(KEY_FILE) + " is deleted from disk by EDT's export." //$NON-NLS-1$ //$NON-NLS-2$
                        : " The file of " + entry.get(KEY_EXT_INFO) + "." + entry.get("name") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                            + " could not be resolved, so its removal cannot be confirmed - check the form folder afterwards."); //$NON-NLS-1$
                }
            }
            if (removalTruncated)
            {
                sb.append(" The walk below the removed members stopped").append(truncationNoteFor(true)).append('.'); //$NON-NLS-1$
            }
            if (!itemsKept && !unresolved)
            {
                sb.append(" EDT may also clear the data path of items whose path stops resolving") //$NON-NLS-1$
                    .append(keptChoiceLinks ? ", and drop the choice-parameter links of kept fields whose " //$NON-NLS-1$
                        + "path points into the attribute or stops resolving" : "") //$NON-NLS-1$
                    .append(" - the confirmed response lists them."); //$NON-NLS-1$
            }
            // The global editing context's commit saves another context that last modified the form.
            sb.append(ConsentPreview.globalContextEditorNotice("form")); //$NON-NLS-1$
            return sb.toString();
        }

        /** What the delete REMOVES besides the attribute and its own columns - the consent count. */
        int removedAlongCount()
        {
            return boundItemCount + containedCount + additionalColumnCount + detachedObjects.size();
        }

        /** The main-attribute note for the preview, or {@code ""}. */
        String mainAttributeNote(boolean done)
        {
            return mainNote(main, rootExtInfo, done);
        }

        /**
         * The descendants grouped by their model type, e.g. {@code "2 FormField, 1 EventHandler"} -
         * read off the entries the walk produced, so the prompt cannot name a category the walk does
         * not actually follow (issue #295 review).
         *
         * @return the breakdown, or {@code ""} when nothing is contained
         */
        String describeDescendants()
        {
            return describeByType(descendants);
        }

        /** The "and there is more" note for the message, or {@code ""} when the walk finished. */
        String truncationNote()
        {
            return truncationNoteFor(truncated);
        }
    }

    /**
     * Groups {@code entries} by their {@code type}, e.g. {@code "2 FormField, 1 EventHandler"}. ONE
     * renderer for both delete previews, so the member prompt and the whole-form prompt cannot start
     * describing the same walk differently.
     *
     * @param entries the {name, type} entries a removal walk produced
     * @return the breakdown in first-seen order, or {@code ""} when there are none
     */
    private static String describeByType(List<Map<String, Object>> entries)
    {
        Map<String, Integer> byType = new java.util.LinkedHashMap<>();
        for (Map<String, Object> entry : entries)
        {
            String type = String.valueOf(entry.get("type")); //$NON-NLS-1$
            byType.merge(type, Integer.valueOf(1), (a, b) -> Integer.valueOf(a.intValue() + 1));
        }
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : byType.entrySet())
        {
            parts.add(entry.getValue() + " " + entry.getKey()); //$NON-NLS-1$
        }
        return String.join(", ", parts); //$NON-NLS-1$
    }

    /** The shared "the walk was cut" note, so both previews word the same fact the same way. */
    private static String truncationNoteFor(boolean truncated)
    {
        return truncated
            ? " (first " + FormStructureReader.MAX_NODES + " nodes only - the form is larger)" //$NON-NLS-1$ //$NON-NLS-2$
            : ""; //$NON-NLS-1$
    }

    /**
     * What a form's content model holds, counted for the delete prompt so it cannot understate the
     * blast radius (issue #331). A plain counter carrier - no tx-bound EObject escapes the read.
     */
    static final class FormContentSummary
    {
        /**
         * Every named member the containment walk found under the form - the ONE source of both the
         * consent prompt's count and the {@code confirm=false} preview's list, so the dialog cannot
         * promise a number the preview does not itemize.
         *
         * <p>Deliberately no per-category counters any more: they were filled by walking a named list
         * of features ({@code items} / {@code attributes} / {@code columns} / {@code formCommands}),
         * which is exactly what left the form's own {@code handlers}, every element's
         * {@code handlers} and a command's {@code action} uncounted - all removed with the form
         * (issue #295 review). The breakdown is derived from the entries instead.</p>
         */
        final List<Map<String, Object>> elements = new ArrayList<>();

        /**
         * Whether the walk hit its node bound and stopped: the count and the list then describe a
         * PREFIX of what the delete removes, and both phases must say so rather than present a cut
         * list as complete.
         */
        boolean truncated;

        /** The "and there is more" note for the message, or {@code ""} when the walk finished. */
        String truncationNote()
        {
            return truncationNoteFor(truncated);
        }

        /** @return every member the content form carries */
        int total()
        {
            return elements.size();
        }

        /** @return whether the form's content holds nothing (or could not be read) */
        boolean isEmpty()
        {
            return elements.isEmpty();
        }

        /** @return the breakdown by model type, e.g. {@code "4 FormField, 2 FormAttribute"} */
        String describe()
        {
            return describeByType(elements);
        }
    }
}
