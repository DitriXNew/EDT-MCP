/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteProblems.putRefactoringProblems;
import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteRequest.unavailableModelError;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.md.refactoring.core.IMdRefactoringService;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com._1c.g5.v8.dt.refactoring.core.IRefactoringItem;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteProblems.RefactoringProblems;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteTarget.ChainTarget;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;

/** Prepares native refactoring outside the read transaction, then previews or requests consent. */
public final class MdClassDelete
{
    private final DeleteMetadataService service;
    private final BslDeleteReferences.Scanner bslReferences;

    /**
     * The node a delete removes: the address every response text names, the address the post-export
     * registration check compares, the object itself and the container to re-export.
     */
    public record DeleteNode(String normFqn, String registrationFqn, MdObject object, String containerFqn)
    {
    }

    /** The delete's two switches: {@code confirm} runs it instead of the preview, {@code force} overrides a block. */
    public record DeleteMode(boolean confirm, boolean force)
    {
    }

    public MdClassDelete(DeleteMetadataService service)
    {
        this(service, BslDeleteReferences::scan);
    }

    /** For tests: the incoming-BSL-reference scan is injected. */
    public MdClassDelete(DeleteMetadataService service, BslDeleteReferences.Scanner bslReferences)
    {
        this.service = service;
        this.bslReferences = bslReferences;
    }

    java.util.function.Supplier<String> planGenericDelete(DeleteProject ctx, String fqn,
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
            ChainTarget target = DeleteTarget.resolveNestedSubsystemTarget(ctx.scope, chainFqn);
            if (target.error != null)
            {
                return () -> ToolResult.error(target.error).toJson();
            }
            DeleteNode chainNode = new DeleteNode(target.fqn, target.fqn, target.object, target.containerFqn);
            return planMdClassDelete(ctx.project, chainNode, new DeleteMode(confirm, force), refactoringService,
                modelResolution);
        }

        // Exact-first resolve with the yo-addressing fallback: create_metadata normalizes
        // 'yo'->'ye' in names by default, so a caller re-typing the original yo spelling
        // would miss the stored name — the resolver retries the normalized FQN.
        final String requestedFqn = normFqn;
        MetadataNodeResolver.ResolvedNode resolved = MetadataNodeResolver.resolveExistingWithYoFallback(ctx.scope, requestedFqn);
        MetadataNodeResolver.MetadataNode node = resolved.node;
        if (node == null)
        {
            return () -> ToolResult.error(DeleteTarget.nodeNotFound(fqn)
                + MetadataNodeResolver.yoNotFoundHint(requestedFqn)
                + ctx.scope.addressingHint(requestedFqn)).toJson();
        }
        if (resolved.yoFallback)
        {
            Log.info("delete_metadata: '" + normFqn //$NON-NLS-1$
                + "' did not resolve exactly; proceeding with its yo-normalized form '" //$NON-NLS-1$
                + resolved.fqn + "'"); //$NON-NLS-1$
            normFqn = resolved.fqn;
        }

        BmModelResolver.Resolution modelResolution = BmModelResolver.resolveForRefactoring(ctx.project);
        // Read WHILE THE NODE IS STILL THERE: after the refactoring the node is detached, and the
        // container is what has to be re-exported (see performDeleteRefactoring).
        String containerFqn = DeleteTarget.containerExportFqn(node.owner);
        DeleteNode deleteNode = new DeleteNode(normFqn, DeleteTarget.deleteTargetFqn(node, normFqn), node.object,
            containerFqn);
        return planMdClassDelete(ctx.project, deleteNode, new DeleteMode(confirm, force), refactoringService,
            modelResolution);
    }

    /**
     * A resolved generic delete. The response, the preview and the error texts keep the caller's
     * normalized address; only the post-export registration check gets EDT's canonical address, because
     * the registering file spells it with English kind tokens even for a Russian request.
     * Package-visible for tests.
     */
    public String prepareResolvedDelete(IProject project, MetadataNodeResolver.MetadataNode node, String normFqn,
        String containerFqn, DeleteMode mode, IMdRefactoringService refactoringService,
        BmModelResolver.Resolution modelResolution)
    {
        String registrationFqn = DeleteProject.readPreparation(project, () -> DeleteTarget.deleteTargetFqn(node, normFqn));
        return prepareMdClassDelete(project, new DeleteNode(normFqn, registrationFqn, node.object, containerFqn), mode,
            refactoringService, modelResolution);
    }

    /**
     * Creates the EDT mdclass delete refactoring only after the shared BM resolver has verified the
     * target and dependent project models. Package-visible so the null-model refusal is covered
     * without requiring a live workbench.
     */
    public String prepareMdClassDelete(IProject project, String normFqn, MdObject object,
        String containerFqn, DeleteMode mode,
        IMdRefactoringService refactoringService, BmModelResolver.Resolution modelResolution)
    {
        return prepareMdClassDelete(project, new DeleteNode(normFqn, normFqn, object, containerFqn), mode,
            refactoringService, modelResolution);
    }

    /**
     * As {@link #prepareMdClassDelete(IProject, String, MdObject, String, DeleteMode,
     * IMdRefactoringService, BmModelResolver.Resolution)}, with the address the post-export registration
     * check compares ({@code target.registrationFqn()}); {@code target.normFqn()} stays the address every
     * response text names.
     */
    public String prepareMdClassDelete(IProject project, DeleteNode target, DeleteMode mode,
        IMdRefactoringService refactoringService, BmModelResolver.Resolution modelResolution)
    {
        return DeleteProject.prepareWrite(project, () -> planMdClassDelete(project, target, mode,
            refactoringService, modelResolution));
    }

    private java.util.function.Supplier<String> planMdClassDelete(IProject project, DeleteNode target, DeleteMode mode,
        IMdRefactoringService refactoringService, BmModelResolver.Resolution modelResolution)
    {
        String normFqn = target.normFqn();
        MdObject object = target.object();
        if (!modelResolution.isAvailable())
        {
            return () -> unavailableModelError(modelResolution, "Nothing was deleted."); //$NON-NLS-1$
        }

        List<String> descendants;
        if (object instanceof Subsystem)
        {
            descendants = com.ditrix.edt.mcp.server.host.HostKind.current() == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS
                ? DeleteTarget.nestedSubsystems((Subsystem)object, normFqn)
                : BmTransactions.read(modelResolution.getModel(), "ReadSubsystemDeleteDescendants", //$NON-NLS-1$
                    (tx, pm) -> DeleteTarget.nestedSubsystems((Subsystem)object, normFqn));
        }
        else
        {
            descendants = Collections.emptyList();
        }

        IBmModel model = modelResolution.getModel();
        return () -> createMdClassDelete(project, model, target, mode, refactoringService, descendants);
    }

    private String createMdClassDelete(IProject project, IBmModel model, DeleteNode target, DeleteMode mode,
        IMdRefactoringService refactoringService, List<String> descendants)
    {
        String normFqn = target.normFqn();
        MdObject object = target.object();
        // Native initialization builds the workspace, so it must run after the preparation read ends.
        IRefactoring refactoring;
        try
        {
            refactoring = refactoringService.createMdObjectDeleteRefactoring(Collections.singletonList(object));
        }
        catch (RuntimeException e)
        {
            Log.error("Could not prepare delete refactoring for " + normFqn, e); //$NON-NLS-1$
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

        return DeleteProject.<java.util.function.Supplier<String>>readPreparation(project, () -> {
            // EDT's refactoring neither rewrites nor reports a BSL caller, so it is added as a reference.
            RefactoringProblems problems = DeleteRefactoringReport.collect(refactoring);
            bslReferences.scan(project, model, object, normFqn).addTo(problems);
            if (!mode.confirm())
            {
                String preview = buildPreview(normFqn, refactoring, descendants, problems);
                return () -> preview;
            }
            return () -> performDelete(project, target, refactoring, mode.force(), descendants, problems);
        }).get();
    }

    private String buildPreview(String fqn, IRefactoring refactoring, List<String> descendants,
        RefactoringProblems problems)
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

        boolean hasBlocking = problems.blocksDelete();

        String message = DeleteRefactoringReport.previewMessage(problems)
            + DeleteRefactoringReport.bslScanNote(problems, false);
        if (!descendants.isEmpty())
        {
            message += " Deleting this subsystem also removes its nested subsystems: " //$NON-NLS-1$
                + String.join(", ", descendants) + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }

        // The legacy reference fields retain their documented meaning: only CleanReferenceProblem
        // entries are references. Every other problem is exposed separately as a platform prohibition.
        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, DeleteMetadataService.VAL_PREVIEW)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(fqn)) //$NON-NLS-1$
            .put(DeleteMetadataService.KEY_REFACTORING_TITLE, title)
            .put(DeleteMetadataService.KEY_ITEMS, allItems)
            .put(DeleteMetadataService.KEY_BLOCKING, hasBlocking);
        return putRefactoringProblems(result, problems)
            .put(McpKeys.MESSAGE, message)
            .toJson();
    }

    private String performDelete(IProject project, DeleteNode target, IRefactoring refactoring, boolean force,
        List<String> descendants, RefactoringProblems problems)
    {
        String fqn = target.normFqn();
        // EDT's own problem check: genuine incoming references and platform prohibitions are both
        // blocking conditions, but they remain distinct in the response. 'confirm' is the preview
        // gate; 'force' overrides either block - except a vendor-support lock, which it never does.
        if (problems.blocksDelete() && (!force || problems.supportLocks > 0))
        {
            ToolResult blocked = ToolResult.error(DeleteRefactoringReport.blockedMessage(fqn, problems))
                .put(McpKeys.ACTION, "blocked") //$NON-NLS-1$
                .put("fqn", fqn) //$NON-NLS-1$
                .put(DeleteMetadataService.KEY_BLOCKING, true);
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
            subtitle = DeleteRefactoringReport.forcedConsentSubtitle(fqn, problems);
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
                + " and cascades reference cleanup (forms, metadata; BSL code is not rewritten)."; //$NON-NLS-1$
        }
        if (problems.skippedChecks.any())
        {
            subtitle += ' ' + problems.skippedChecks.referencesNote();
        }
        List<String> deletionTargets = new ArrayList<>();
        deletionTargets.add(fqn);
        deletionTargets.addAll(descendants);
        ConsentPreview preview = new ConsentPreview(
            "Delete metadata node", //$NON-NLS-1$
            subtitle, 1 + descendants.size(), deletionTargets);
        return service.deleteWithConsent(preview,
            (DeleteMetadataService.DeleteWrite & DeleteMetadataService.AdmitsItself)
            () -> new DeleteRefactoring(service).performDeleteRefactoring(project, fqn, target.registrationFqn(),
                target.containerFqn(), refactoring, force, problems));
    }
}
