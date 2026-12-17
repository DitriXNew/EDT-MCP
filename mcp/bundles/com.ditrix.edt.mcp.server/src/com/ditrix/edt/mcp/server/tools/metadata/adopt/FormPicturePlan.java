/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.adopt;

import static com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool.unwrapCauseMessage;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionResults.alreadyAdoptedPayload;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionResults.withPictures;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.md.extension.adopt.IModelObjectAdopter;
import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionMapping.MappingEvidence;
import com.ditrix.edt.mcp.server.utils.AdoptedFormLookup;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.FormPictureDependencies;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.WriteScope;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

/** Per-call view of the persisted form, including every dependency to resolve before writing. */
final class FormPicturePlan
{
    final AdoptionSource source;
    final IExtensionProject target;
    final IModelObjectAdopter adopter;
    final IBmModel extensionModel;
    final String extName;
    private final IProject project;
    private final Supplier<MetadataScope> preparationScope;
    boolean alreadyAdopted;
    EObject adopted;
    List<String> found = List.of();
    final Set<String> unresolved = new LinkedHashSet<>();
    final List<String> alreadyPresent = new ArrayList<>();
    final Map<String, EObject> missing = new LinkedHashMap<>();
    private String refusal = null;

    FormPicturePlan(IProject project, Supplier<MetadataScope> preparationScope, AdoptionSource source,
        IExtensionProject target, IModelObjectAdopter adopter, IBmModel extensionModel)
    {
        this.project = project;
        this.preparationScope = preparationScope;
        this.source = source;
        this.target = target;
        this.adopter = adopter;
        this.extensionModel = extensionModel;
        extName = target.getProject().getName();
        alreadyAdopted = AdoptionLookup.readAdoptionLookup(target, () -> adopter.isAdopted(AdoptionLookup.sourceInRead(target.getParentProject(), source.fqn, source.object), target));
        adopted = alreadyAdopted ? AdoptionLookup.adoptedCopy(adopter, source.object, source.fqn, target) : null;
    }

    String preflight(MappingEvidence mapping)
    {
        IBmModel baseModel = discover();
        String baseModelError = null;
        if (baseModel == null && !found.isEmpty())
        {
            try
            {
                baseModel = requireBaseModel(project);
            }
            catch (RuntimeException e)
            {
                baseModelError = unwrapCauseMessage(e);
            }
        }
        for (String pictureFqn : found)
        {
            inspect(pictureFqn, baseModel, baseModelError);
        }
        return earlyResult(mapping);
    }

    private IBmModel discover()
    {
        IBmModel baseModel = null;
        try
        {
            if (!alreadyAdopted && extensionModel != null)
            {
                // Native name/scope lookup can miss an ID-mapped copy after an extension rename.
                alreadyAdopted = BmTransactions.read(extensionModel,
                    "adopt_metadata_object: locate adopted form", (tx, monitor) -> //$NON-NLS-1$
                        AdoptedFormLookup.find(tx, (BasicForm)source.object) != null);
            }
            if (!alreadyAdopted)
            {
                baseModel = requireBaseModel(project);
            }
            FormPictureDependencies.Result pictures = FormPictureDependencies.collectPersisted(
                alreadyAdopted ? extensionModel : baseModel, source.fqn, alreadyAdopted, (BasicForm)source.object);
            found = pictures.found;
            unresolved.addAll(pictures.unresolved);
        }
        catch (RuntimeException e)
        {
            unresolved.add("Form content: " + source.fqn + " (" + unwrapCauseMessage(e) + ")"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        return baseModel;
    }

    private void inspect(String pictureFqn, IBmModel baseModel, String baseModelError)
    {
        try
        {
            if (AdoptionLookup.picturePresent(extensionModel, pictureFqn))
            {
                alreadyPresent.add(pictureFqn);
                return;
            }
            // The base model was resolved once before the loop; use the shared picture resolver.
            if (baseModel == null)
            {
                throw new IllegalStateException(baseModelError);
            }
            MdObject picture = BmTransactions.read(baseModel,
                "adopt_metadata_object: resolve form picture", //$NON-NLS-1$
                (tx, monitor) -> {
                    var foundNode = MetadataNodeResolver.resolveExisting(preparationScope.get(), pictureFqn);
                    if (foundNode == null)
                    {
                        return null;
                    }
                    return HostKind.current() == HostKind.HEADLESS
                        ? MetadataNodeResolver.detachedIdentity(foundNode.object) : foundNode.object;
                });
            if (picture == null)
            {
                unresolved.add(pictureFqn);
                refusal = "Form picture '" + pictureFqn //$NON-NLS-1$
                    + "' was not found in the base configuration. Fix the reference using " //$NON-NLS-1$
                    + "list_common_pictures and modify_metadata, then retry. No objects were adopted."; //$NON-NLS-1$
            }
            else if (!BmTransactions.read(baseModel, "adopt_metadata_object: preflight picture", //$NON-NLS-1$
                (tx, monitor) -> adopter.isAdoptable(AdoptionLookup.sourceInRead(project, pictureFqn, picture))))
            {
                // EDT's isAdopted requires an adoptable source.
                unresolved.add(pictureFqn);
                refusal = "Form picture '" + pictureFqn //$NON-NLS-1$
                    + "' cannot be adopted into extension '" + extName //$NON-NLS-1$
                    + "'. Choose an adoptable picture using list_common_pictures and update the form " //$NON-NLS-1$
                    + "with modify_metadata, then retry. No objects were adopted."; //$NON-NLS-1$
            }
            else if (extensionModel != null && AdoptionLookup.isAdoptedInModel(extensionModel, adopter, picture, pictureFqn, target))
            {
                alreadyPresent.add(pictureFqn);
            }
            else
            {
                missing.put(pictureFqn, picture);
            }
        }
        catch (RuntimeException e)
        {
            unresolved.add(pictureFqn);
            refusal = "Cannot read form picture '" + pictureFqn //$NON-NLS-1$
                + "'. Inspect the reference with get_metadata_details or reload the project with " //$NON-NLS-1$
                + "clean_project, then retry adopt_metadata_object. No objects were adopted. Details: " //$NON-NLS-1$
                + unwrapCauseMessage(e);
        }
    }

    private String earlyResult(MappingEvidence mapping)
    {
        if (!unresolved.isEmpty())
        {
            WriteScope.recordNothingQueued();
            boolean unreadableContent = unresolved.stream().anyMatch(value -> value.startsWith("Form content:")); //$NON-NLS-1$
            String message;
            if (unreadableContent)
            {
                message = "Cannot read form content for '" + source.fqn + "': " + unresolved //$NON-NLS-1$ //$NON-NLS-2$
                    + ". Inspect the form with get_metadata_details or reload the project with clean_project, " //$NON-NLS-1$
                    + "then retry adopt_metadata_object. No objects were adopted."; //$NON-NLS-1$
            }
            else if (refusal != null)
            {
                message = refusal;
            }
            else
            {
                message = "Cannot adopt '" + source.fqn //$NON-NLS-1$
                    + "': unresolved form picture references " + unresolved //$NON-NLS-1$
                    + ". Fix the form references using list_common_pictures and modify_metadata, then retry. " //$NON-NLS-1$
                    + "No objects were adopted."; //$NON-NLS-1$
            }
            return withPictures(ToolResult.error(message), found, List.of(), alreadyPresent, unresolved);
        }

        if (alreadyAdopted && missing.isEmpty())
        {
            WriteScope.recordNothingQueued();
            return withPictures(alreadyAdoptedPayload(source, extName, mapping.forEarlierCopy(adopted)),
                found, List.of(), alreadyPresent, unresolved);
        }
        if (extensionModel == null)
        {
            WriteScope.recordNothingQueued();
            unresolved.addAll(missing.keySet());
            return withPictures(ToolResult.error("Cannot inspect extension '" + extName //$NON-NLS-1$
                + "'. Wait for the project to finish loading and retry adopt_metadata_object."), //$NON-NLS-1$
                found, List.of(), alreadyPresent, unresolved);
        }

        return null;
    }

    private static IBmModel requireBaseModel(IProject project)
    {
        BmModelResolver.Resolution model = BmModelResolver.resolve(project);
        if (!model.isAvailable())
        {
            throw new IllegalStateException(model.actionableError("adopt_metadata_object", "No objects were adopted.")); //$NON-NLS-1$
        }
        return model.getModel();
    }
}
