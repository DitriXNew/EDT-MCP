/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import static com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool.unwrapCauseMessage;
import static com.ditrix.edt.mcp.server.tools.impl.CloneMetadataSetTool.NAME;
import static com.ditrix.edt.mcp.server.tools.impl.CloneMetadataSetTool.TARGET_PROJECT_NAME;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IFile;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionTransaction;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Request;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Setup;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneTemplateSet.Captured;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneTemplateSet.Member;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.CloneCallEvidence;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.MetadataAutoSort;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.MetadataOrdering;
import com.ditrix.edt.mcp.server.utils.NativeMetadataClone;
import com.ditrix.edt.mcp.server.utils.WorkspaceModelWrite;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** The apply of {@link CloneTemplateSet}: one BM transaction on the destination, cleaned up if it rolls back. */
final class CloneTemplateWrite
{
    private final Setup s;
    private final String projectName;
    private final String targetName;
    private final Request request;
    private final CloneCallEvidence evidence;
    private final List<String> created = new ArrayList<>();
    private final AtomicReference<List<String>> dirty = new AtomicReference<>(List.of());
    private final AtomicBoolean started = new AtomicBoolean();
    private final CloneRollback rollback = new CloneRollback();
    /** The top FQNs the adoptions of this call changed, Configuration last. */
    private final List<String> adoption = new ArrayList<>();
    private final AtomicReference<Set<Long>> attached = new AtomicReference<>();
    private static final String CONFIGURATION = "Configuration";

    CloneTemplateWrite(Setup s, String projectName, String targetName, Request request, CloneCallEvidence evidence)
    {
        this.s = s;
        this.projectName = projectName;
        this.targetName = targetName;
        this.request = request;
        this.evidence = evidence;
    }

    String run(String warning)
    {
        AtomicReference<String> result = new AtomicReference<>();
        try
        {
            WorkspaceModelWrite.run(s.target().getWorkspace(), s.model(), NAME, () -> rollback.write(s.target(),
                () -> evidence.write(() -> BmTransactions.writeInGlobalContext(s.model(), NAME, (tx, progress) -> {
                    evidence.enterTransaction();
                    return rollback.body(() -> apply(tx, warning));
                }, event -> {
                    evidence.committed();
                    attached.set(AdoptionTransaction.associated(event.getAssociationEvent()));
                }))), result::set);
            WriteScope.recordWrite(s.target());
            addCascade();
            if (!BmTransactions.forceExportToDisk(s.target(), dirty.get()))
            {
                return CloneProblems.partialSet(created, "EDT did not accept all export requests", warning, true)
                    .toJson();
            }
            return result.get();
        }
        catch (Exception e)
        {
            if (!started.get())
            {
                return MetadataClonePlan.Refusal.in(e) != null
                    ? CloneSetProblems.previewError(new IllegalStateException(e))
                    : ToolResult.error(unwrapCauseMessage(e)).toJson();
            }
            CloneRollback.Outcome undone = rollback.outcome();
            if (undone == null)
            {
                return CloneProblems.partialSet(created, unwrapCauseMessage(e), warning, false).toJson();
            }
            if (undone.remaining().isEmpty())
            {
                WriteScope.recordUndone();
            }
            return CloneProblems.rolledBack(unwrapCauseMessage(e), warning, undone).toJson();
        }
    }

    /**
     * Adds the top objects EDT's adopter attached beyond the requested ones (the adopted owner's chain, pictures
     * and styles the content refers to) to the export, so the barrier covers them too.
     */
    private void addCascade()
    {
        Set<Long> ids = attached.get();
        if (adoption.isEmpty() || ids == null || ids.isEmpty())
        {
            return;
        }
        List<String> exports = new ArrayList<>(dirty.get());
        exports.remove(CONFIGURATION);
        try
        {
            exports.addAll(BmTransactions.read(s.model(), NAME + ": read committed adoptions",
                (tx, monitor) -> AdoptionTransaction.additions(tx, ids, new ArrayList<>(adoption)).dirty));
        }
        catch (RuntimeException e)
        {
            // EDT's commit schedules the cascade's export itself; only the barrier loses sight of it.
            Log.info(NAME + ": could not read the committed adoptions: " + e);
            return;
        }
        dirty.set(new ArrayList<>(new LinkedHashSet<>(exports)));
    }

    private String apply(IBmTransaction tx, String warning)
    {
        Captured current = CloneTemplateSet.capture(tx, s, projectName, targetName, request.fqns());
        if (!ContentHash.matches(current.fingerprint.toString(), request.expectedHash()))
        {
            throw new IllegalArgumentException("Preview scope changed. Run clone_metadata_set without confirm "
                + "again with the same arguments, then use its new contentHash.");
        }
        WriteScope.recordUndeterminable("native copy may write external files before failure", List.of(targetName));
        started.set(true);
        evidence.plan(current.members.stream().map(member -> member.fqn).toList());
        JsonArray resources = new JsonArray();
        JsonArray registrations = new JsonArray();
        Set<String> exports = new LinkedHashSet<>();
        Set<String> owners = new LinkedHashSet<>();
        adoption.clear(); // A deadlock retry executes the task again.
        created.clear();
        for (Member member : current.members)
        {
            if (member.adopted())
            {
                // EDT's adopter writes no file for a SpreadsheetDocument template, so a rollback leaves nothing.
                WriteScope.recordUndeterminable("model-object adopter may mutate before throwing", List.of(targetName));
                BasicTemplate adopted = CloneAdoptedTemplate.write(tx, s, member, adoption);
                created.add(member.fqn);
                owners.add(member.ownerFqn);
                exports.add(((IBmObject)adopted.getTemplate()).bmGetFqn());
                // The adopted owner's own model settles after the commit, so its hash is no check; the bytes and
                // the exported registrations are.
                resources.add(CloneAdoptedTemplate.resource(s, member, adopted.getTemplate()));
                addAdoptedRegistrations(registrations, adopted, member, current.destination);
                continue;
            }
            cloneNative(tx, member, current.destination, resources, owners, exports);
        }
        for (Member member : current.members)
        {
            if (!member.adopted())
            {
                CloneResources.addModelResource(resources, member.owner, s.targetFs());
            }
        }
        exports.addAll(adoption);
        if (exports.remove(CONFIGURATION))
        {
            exports.add(CONFIGURATION);
        }
        dirty.set(new ArrayList<>(exports));
        JsonArray objects = current.objects;
        ToolResult answer = ToolResult.success().put("action", "cloned").put(McpKeys.PROJECT_NAME, projectName)
            .put(TARGET_PROJECT_NAME, targetName).put("objects", objects).put("resources", resources)
            .put(CloneTemplateSet.TEMPLATE_OWNERS, new ArrayList<>(owners)).put("persisted", false)
            .put("warning", warning);
        if (!registrations.isEmpty())
        {
            answer.put(CloneVerification.REGISTRATIONS, registrations);
        }
        return answer.toJson();
    }

    /** Copies a non-adopted member with EDT's native copy and records its content, owner and exports. */
    private void cloneNative(IBmTransaction tx, Member member, Configuration destination, JsonArray resources,
        Set<String> owners, Set<String> exports)
    {
        NativeMetadataClone copier = NativeMetadataClone.create(tx, s.model(), destination,
            member.source, member.source.getName(), ignored -> { });
        rollback.copiers.add(copier);
        MdObject clone = (MdObject)copier.copy(member.source, member.owner, member.feature);
        if (!(clone instanceof IBmObject) || s.model().getEngine().getCurrentTransaction() != tx
            || clone.eContainer() != member.owner || !member.source.getName().equals(clone.getName()))
        {
            throw new IllegalStateException("EDT's native copy did not add " + member.fqn + " to its owner in "
                + "this transaction.");
        }
        created.add(member.fqn);
        NativeMetadataClone.restoreSynonyms(member.source, clone);
        MetadataOrdering.keepAutosorted(member.owner, member.feature, MetadataAutoSort.forAdditions(s.target()));
        addContent(resources, member, clone);
        owners.add(member.ownerFqn);
        exports.add(member.ownerFqn);
        exports.addAll(copier.attachedTopFqns());
        for (String attachedFqn : copier.attachedTopFqns())
        {
            CloneResources.addModelResource(resources, tx.getTopObjectByFqn(attachedFqn), s.targetFs());
        }
    }

    /** Registers an adopted template in its owner and, for an owner adopted with it, the owner in the configuration. */
    private void addAdoptedRegistrations(JsonArray registrations, BasicTemplate adopted, Member member,
        Configuration destination)
    {
        registrations.add(CloneVerification.registration(
            s.targetFs().getFile(adopted.eContainer()).getProjectRelativePath().toPortableString(),
            member.ownerFqn, member.fqn));
        if (member.owner == null)
        {
            registrations.add(CloneVerification.registration(s.targetFs().getFile(destination)
                .getProjectRelativePath().toPortableString(), CONFIGURATION, member.ownerFqn));
        }
    }

    /** Each planned content file must land at the same path under the destination owner, byte-verified later. */
    private void addContent(JsonArray resources, Member member, MdObject clone)
    {
        Map<String, IFile> written = MetadataClonePlan.destinationResources(MetadataClonePlan.graph(clone),
            s.targetFs());
        IFile ownerFile = s.targetFs().getFile(member.owner);
        for (Map.Entry<String, MetadataClonePlan.Resource> planned : member.files.entrySet())
        {
            IFile target = written.get(planned.getKey());
            IFile expected = ownerFile.getParent().getFile(
                new org.eclipse.core.runtime.Path(member.relative.get(planned.getKey())));
            if (target == null || !target.equals(expected))
            {
                throw new IllegalStateException("EDT's native copy placed the content of " + member.fqn
                    + " elsewhere than planned ('" + expected.getProjectRelativePath() + "').");
            }
            JsonObject resource = new JsonObject();
            resource.addProperty("file", target.getProjectRelativePath().toPortableString());
            resource.addProperty("sourceHash", planned.getValue().hash());
            planned.getValue().content().put(resource);
            resource.addProperty("copied", true);
            resource.addProperty("modeled", false);
            resources.add(resource);
        }
    }
}
