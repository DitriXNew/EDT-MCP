/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.adopt;

import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionLookup.adoptedCopy;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionLookup.isAdoptedInModel;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionLookup.picturePresent;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionResults.KEY_EXTENSION_PROJECT;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionResults.KEY_PERSISTED;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionResults.adoptedPayload;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionResults.alreadyAdoptedPayload;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionResults.putCascade;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionResults.withPictures;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionTransaction.adoptUnderWorkspaceRule;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionMapping.MappingEvidence;
import com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionTransaction.AdoptionChanges;
import com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionTransaction.AdoptionWrite;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.WriteScope;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.emf.ecore.EObject;

/** Commits dependencies first and reports even partial progress after a failed adoption. */
final class FormAdoption
{
    private final FormPicturePlan plan;
    private Long adoptedId = null;
    private final Set<String> dirty = new LinkedHashSet<>();
    private final Set<String> cascaded = new LinkedHashSet<>();
    private final List<String> adoptedPictures = new ArrayList<>();
    private String warning = null;
    private boolean persisted = true;
    private boolean changed = false;

    FormAdoption(FormPicturePlan plan)
    {
        this.plan = plan;
    }

    String execute(IProject project, MetadataScope scope, MappingEvidence mapping)
    {
        try
        {
            write(project, scope);
            classifyPictures();
            if (plan.adopted == null && adoptedId == null)
            {
                plan.adopted = adoptedCopy(plan.adopter, plan.source.object, plan.source.fqn, plan.target);
            }
            if (!changed)
            {
                WriteScope.recordNothingQueued();
            }
            return result(mapping);
        }
        catch (Exception e)
        {
            return FormAdoptionFailure.failedFormAdoption(plan.source, plan.target, plan.adopter, plan.extensionModel, plan.alreadyAdopted,
                plan.found, plan.alreadyPresent, plan.missing, dirty, persisted, adoptedId != null, e);
        }
    }

    private void write(IProject project, MetadataScope scope) throws CoreException
    {
        // Commit each picture before the form's native copier resolves its dependencies.
        List<String> sources = new ArrayList<>(plan.missing.keySet());
        if (!plan.alreadyAdopted)
        {
            sources.add(plan.source.fqn);
        }
        for (String candidate : sources)
        {
            EObject original = candidate.equals(plan.source.fqn) ? plan.source.object : plan.missing.get(candidate);
            AdoptionWrite write = adoptUnderWorkspaceRule(project.getWorkspace(), plan.extensionModel,
                plan.adopter, original, scope, candidate, plan.target);
            if (write.copyId == null)
            {
                continue;
            }
            changed = true;
            if (candidate.equals(plan.source.fqn))
            {
                adoptedId = write.copyId;
            }
            dirty.addAll(write.changes.dirty);
            cascaded.addAll(write.changes.cascaded);
            if (write.changes.warning != null)
            {
                warning = write.changes.warning;
            }
            persisted = write.changes.persistToDisk(plan.target.getProject()) && persisted;
        }
    }

    private void classifyPictures()
    {
        for (Map.Entry<String, EObject> picture : plan.missing.entrySet())
        {
            if (dirty.contains(picture.getKey()))
            {
                adoptedPictures.add(picture.getKey());
            }
            else if (picturePresent(plan.extensionModel, picture.getKey())
                || isAdoptedInModel(plan.extensionModel, plan.adopter, picture.getValue(), picture.getKey(), plan.target))
            {
                plan.alreadyPresent.add(picture.getKey());
            }
            else
            {
                plan.unresolved.add(picture.getKey());
            }
        }
    }

    private String result(MappingEvidence mapping)
    {
        ToolResult result;
        if (!plan.unresolved.isEmpty() || !plan.alreadyAdopted && adoptedId == null && plan.adopted == null)
        {
            result = ToolResult.error("Adoption incomplete for '" + plan.source.fqn //$NON-NLS-1$
                + "'. Inspect the extension with get_metadata_details and fix unresolved references " //$NON-NLS-1$
                + "using list_common_pictures before retrying adopt_metadata_object."); //$NON-NLS-1$
            result.put("fqn", plan.source.fqn).put(KEY_EXTENSION_PROJECT, plan.extName).put(KEY_PERSISTED, persisted); //$NON-NLS-1$
        }
        else
        {
            result = plan.alreadyAdopted || !changed
                ? alreadyAdoptedPayload(plan.source, plan.extName, mapping.forEarlierCopy(plan.adopted))
                : adoptedPayload(plan.source, plan.extName, persisted, mapping.forNewCopy(adoptedId));
            result.put(KEY_PERSISTED, persisted);
        }
        List<String> cascadeFqns = cascaded.stream().sorted().collect(Collectors.toList());
        putCascade(result, new AdoptionChanges(new ArrayList<>(dirty), cascadeFqns, warning));
        return withPictures(result, plan.found, adoptedPictures, plan.alreadyPresent, plan.unresolved);
    }
}
