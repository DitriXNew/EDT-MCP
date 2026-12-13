/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.resync;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupport;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupportProvider;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.wiring.ServiceAccess;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.FormMemberAddress;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTopObjects;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;

/** Validates every scoped re-save target before queueing any files. */
public final class ResaveTargets
{
    private ResaveTargets()
    {
    }

    /**
     * The address a requested re-save FQN resolves through: the type token normalized, and a
     * content-form FQN ({@code Catalog.X.Form.Y.Form}, {@code CommonForm.Y.Form}) reduced to its form.
     *
     * @param requested the FQN as the caller wrote it
     * @return the normalized address
     */
    public static String resaveAddress(String requested)
    {
        String normalized = MetadataTypeUtils.normalizeFqn(requested.trim());
        String[] parts = normalized.split("\\.", -1); //$NON-NLS-1$
        if ((parts.length == 3 || parts.length == 5) && FormMemberAddress.isFormToken(parts[parts.length - 1]))
        {
            String form = normalized.substring(0, normalized.lastIndexOf('.'));
            if (FormMemberAddress.parseFormPath(form) != null)
            {
                return form;
            }
        }
        return normalized;
    }

    /** One requested object resolved to the top object whose file a re-save rewrites. */
    private record ResaveTarget(String requested, String fqn, String file, EClass eClass)
    {
    }

    /**
     * The scoped re-save: resolves every requested FQN in one read, refuses the call when any of them
     * names no file-backed top object, then force-exports exactly the resolved ones. The model is not
     * changed; the export barrier waits for the files and {@link ResaveEvidence#settleResaved} reports them.
     */
    public static String resave(IProject project, IBmModel bmModel, List<String> objects, boolean revalidate,
        java.util.function.Function<IBmTransaction, MetadataScope> scopeInTransaction)
    {
        IProjectFileSystemSupportProvider provider = ServiceAccess.get(IProjectFileSystemSupportProvider.class);
        IProjectFileSystemSupport fs = provider == null ? null : provider.getProjectFileSystemSupport(project);
        List<String> refusals = new ArrayList<>();
        List<ResaveTarget> targets = BmTransactions.read(bmModel, "ResolveResaveTargets", (tx, pm) -> //$NON-NLS-1$
        {
            MetadataScope scope = scopeInTransaction.apply(tx);
            return resolveTargets(objects, refusals, fs, tx, scope);
        });
        // Checked outside the read: the first check creates EDT's exporters.
        for (ResaveTarget target : targets)
        {
            if (!MetadataTopObjects.hasExporter(target.eClass()))
            {
                refusals.add("'" + target.requested() + "' has no file of its own in EDT."); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        if (!refusals.isEmpty())
        {
            return ToolResult.error("Nothing was re-saved. " + String.join(" ", refusals) //$NON-NLS-1$ //$NON-NLS-2$
                + " Address a top object as 'Type.Name' and a form as 'Type.Object.Form.Name' or " //$NON-NLS-1$
                + "'CommonForm.Name'; get_metadata_objects lists what exists.").toJson(); //$NON-NLS-1$
        }

        return exportTargets(project, targets, revalidate);
    }

    private static String exportTargets(IProject project, List<ResaveTarget> targets, boolean revalidate)
    {
        File root = ResyncDisk.projectRootOf(project);
        LinkedHashSet<String> fqns = new LinkedHashSet<>();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ResaveTarget target : targets)
        {
            fqns.add(target.fqn());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("object", target.requested()); //$NON-NLS-1$
            row.put("fqn", target.fqn()); //$NON-NLS-1$
            if (target.file() != null)
            {
                row.put("file", target.file()); //$NON-NLS-1$
                File onDisk = root == null ? null : new File(root, target.file());
                boolean existed = onDisk != null && onDisk.isFile();
                row.put(ResyncFields.PREVIOUS_MODIFIED, Long.valueOf(existed ? onDisk.lastModified() : -1L));
                row.put(ResyncFields.PREVIOUS_SIZE, Long.valueOf(existed ? onDisk.length() : -1L));
            }
            rows.add(row);
        }
        // A re-save writes no model state, so a failed export must reach the caller as unknown.
        WriteScope.recordExportOnlyCall();
        boolean exported = BmTransactions.forceExportToDisk(project, new ArrayList<>(fqns));
        if (!exported)
        {
            // A list submission can throw after queueing part of it, so some files may be rewritten.
            return ToolResult.errorWithUnknownMutationOutcome("EDT did not complete the re-save of " + fqns //$NON-NLS-1$
                + " (services unavailable or the export threw part-way); some of these files may already " //$NON-NLS-1$
                + "have been rewritten from the model. Check them on disk (git status) and retry once the " //$NON-NLS-1$
                + "project reports ready.").toJson(); //$NON-NLS-1$
        }
        return ToolResult.success()
            .put(McpKeys.PROJECT_NAME, project.getName())
            .put("objectsExported", fqns.size()) //$NON-NLS-1$
            .put(ResyncFields.KEY_REVALIDATE, revalidate)
            .put(ResyncFields.KEY_RESAVED, rows)
            .put(McpKeys.MESSAGE, "Queued " + fqns.size() + " object(s) for re-save from the model.") //$NON-NLS-1$ //$NON-NLS-2$
            .toJson();
    }

    private static List<ResaveTarget> resolveTargets(List<String> objects, List<String> refusals,
        IProjectFileSystemSupport fs, IBmTransaction tx, MetadataScope scope)
    {
        List<ResaveTarget> resolved = new ArrayList<>();
        for (String requested : objects)
        {
            Object target = resolveResaveTarget(scope, tx::getTopObjectByFqn, requested);
            if (target instanceof IBmObject top)
            {
                IFile file = fs == null ? null : fs.getFile(top);
                resolved.add(new ResaveTarget(requested, top.bmGetFqn(),
                    file == null ? null : file.getProjectRelativePath().toPortableString(), top.eClass()));
            }
            else
            {
                refusals.add((String)target);
            }
        }
        return resolved;
    }

    /**
     * Resolves one requested FQN inside the caller's read: a form to its content form, a top object to
     * itself, and any other BM top object FQN verbatim (e.g. a content-form FQN in English).
     *
     * @param scope the project's resolution root
     * @param topByFqn the transaction's top-object lookup
     * @param requested the FQN as the caller wrote it
     * @return the {@link IBmObject} to export, or the refusal sentence naming the bad value
     */
    public static Object resolveResaveTarget(MetadataScope scope, java.util.function.Function<String, IBmObject> topByFqn,
        String requested)
    {
        if (requested == null || requested.isBlank())
        {
            return "An empty FQN was given."; //$NON-NLS-1$
        }
        String address = resaveAddress(requested);
        MdObject object = MetadataNodeResolver.resolveAddress(scope, address, true);
        EObject top = null;
        if (object != null && FormMemberAddress.parseFormPath(address) != null)
        {
            top = FormElementWriter.getEditableForm(object);
            if (top == null)
            {
                return "'" + requested + "' is a form with no managed content model to re-save."; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        else if (object instanceof IBmObject bm && !bm.bmIsTop())
        {
            return memberRefusal(requested, bm);
        }
        else if (object != null)
        {
            top = object;
        }
        else
        {
            top = topByFqn.apply(MetadataTypeUtils.toCanonicalEnglishFqn(requested.trim()));
        }
        return checkExportable(requested, top);
    }

    private static Object checkExportable(String requested, EObject top)
    {
        // A content form and a top-object lookup are top objects by construction.
        if (!(top instanceof IBmObject bmTop))
        {
            return "'" + requested + "' names no object in this project."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!MetadataTopObjects.isReexportableKind(bmTop.eClass()))
        {
            // A forced export of spreadsheet template content has written the file truncated.
            return "'" + requested + "' is content stored in a file of its own (" + bmTop.eClass().getName() //$NON-NLS-1$ //$NON-NLS-2$
                + "); re-saving content other than a form is not supported. Re-save the owning metadata " //$NON-NLS-1$
                + "object to rewrite its .mdo, and edit a template's content with template_content."; //$NON-NLS-1$
        }
        return bmTop;
    }

    /** The FQN of the top object holding {@code member}, or {@code null} when it cannot be named. */
    private static String ownerFqnOf(IBmObject member)
    {
        try
        {
            IBmObject owner = member.bmGetTopObject();
            return owner == null || owner == member ? null : owner.bmGetFqn();
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    private static String memberRefusal(String requested, IBmObject bm)
    {
        String ownerFqn = ownerFqnOf(bm);
        return "'" + requested + "' is stored inside its owner's file; re-save the owner" //$NON-NLS-1$ //$NON-NLS-2$
            + (ownerFqn == null ? "" : " '" + ownerFqn + "'") + " instead."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }
}
