/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.adopt;

import static com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool.unwrapCauseMessage;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionLookup.adoptedCopy;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionLookup.isAdoptedInModel;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionResults.KEY_CASCADE_ATTRIBUTION;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionResults.KEY_EXTENSION_PROJECT;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionResults.KEY_PERSISTED;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionResults.withPictures;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionTransaction.dirtyFqns;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.md.extension.adopt.IModelObjectAdopter;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.ConfigurationRoot;
import com.ditrix.edt.mcp.server.utils.WriteScope;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.InternalEObject;

final class FormAdoptionFailure
{
    private FormAdoptionFailure() { }

    static String failedFormAdoption(AdoptionSource source, IExtensionProject target,
        IModelObjectAdopter adopter, IBmModel model, boolean wasAdopted, List<String> found,
        List<String> alreadyPresent, Map<String, EObject> missing, Set<String> completedDirty,
        boolean completedPersisted, boolean formCommitted, Exception failure)
    {
        List<String> adoptedPictures = new ArrayList<>();
        Set<String> unresolved = new LinkedHashSet<>();
        Set<String> dirty = new LinkedHashSet<>();
        Boolean formAdopted = wasAdopted || formCommitted ? Boolean.TRUE : null;
        if (formAdopted == null)
        {
            formAdopted = inspectForm(model, adopter, source, target, dirty);
        }
        inspectPictures(model, adopter, target, missing, alreadyPresent, completedDirty,
            adoptedPictures, dirty, unresolved);
        dirty.remove(ConfigurationRoot.FQN);
        boolean persisted = !completedDirty.isEmpty() && completedPersisted;
        if (!dirty.isEmpty())
        {
            dirty.add(ConfigurationRoot.FQN);
            WriteScope.recordWrite(target.getProject());
            persisted = BmTransactions.forceExportToDisk(target.getProject(), new ArrayList<>(dirty))
                && (completedDirty.isEmpty() || completedPersisted);
        }
        String detail = String.valueOf(unwrapCauseMessage(failure));
        ToolResult result = ToolResult.error("Adoption failed for '" + source.fqn + "': " //$NON-NLS-1$ //$NON-NLS-2$
            + detail + (detail.endsWith(".") ? " " : ". ") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "Inspect the extension with get_metadata_objects before retrying; " //$NON-NLS-1$
            + "completed dependencies are reported below and cascade attribution is unavailable.") //$NON-NLS-1$
            .put("fqn", source.fqn).put(KEY_EXTENSION_PROJECT, target.getProject().getName()) //$NON-NLS-1$
            .put(KEY_PERSISTED, persisted).put(KEY_CASCADE_ATTRIBUTION, "unavailable"); //$NON-NLS-1$
        if (formAdopted != null)
        {
            result.put("formAdopted", formAdopted); //$NON-NLS-1$
        }
        return withPictures(result, found, adoptedPictures, alreadyPresent, unresolved);
    }

    private static Boolean inspectForm(IBmModel model, IModelObjectAdopter adopter,
        AdoptionSource source, IExtensionProject target, Set<String> dirty)
    {
        Boolean formAdopted = null;
        try
        {
            formAdopted = isAdoptedInModel(model, adopter, source.object, source.fqn, target);
            if (formAdopted)
            {
                dirty.addAll(dirtyCopyFqns(model, adoptedCopy(adopter, source.object, source.fqn, target)));
            }
        }
        catch (RuntimeException e)
        {
            // Continue checking independent pictures when the form's top cannot be read.
        }
        return formAdopted;
    }

    private static void inspectPictures(IBmModel model, IModelObjectAdopter adopter, IExtensionProject target,
        Map<String, EObject> missing, List<String> alreadyPresent, Set<String> completedDirty,
        List<String> adoptedPictures, Set<String> dirty, Set<String> unresolved)
    {
        for (Map.Entry<String, EObject> picture : missing.entrySet())
        {
            if (alreadyPresent.contains(picture.getKey()))
            {
                continue;
            }
            if (completedDirty.contains(picture.getKey()))
            {
                adoptedPictures.add(picture.getKey());
            }
            else
            {
                try
                {
                    if (isAdoptedInModel(model, adopter, picture.getValue(), picture.getKey(), target))
                    {
                        adoptedPictures.add(picture.getKey());
                        dirty.add(picture.getKey());
                    }
                    else
                    {
                        unresolved.add(picture.getKey());
                    }
                }
                catch (RuntimeException e)
                {
                    unresolved.add(picture.getKey());
                }
            }
        }
    }

    private static List<String> dirtyCopyFqns(IBmModel model, EObject copy)
    {
        return BmTransactions.read(model, "adopt_metadata_object: inspect completed adoption", (tx, monitor) -> { //$NON-NLS-1$
            URI uri = copy != null && copy.eIsProxy() ? ((InternalEObject)copy).eProxyURI() : null;
            EObject inTx;
            if (uri != null)
            {
                inTx = (EObject)tx.getObjectByUri(uri);
            }
            else if (copy instanceof IBmObject)
            {
                inTx = (EObject)tx.getObjectById(((IBmObject)copy).bmGetId());
            }
            else
            {
                inTx = null;
            }
            IBmObject root = tx.getTopObjectByFqn(ConfigurationRoot.FQN);
            return dirtyFqns(inTx, root instanceof Configuration ? (Configuration)root : null);
        });
    }
}
