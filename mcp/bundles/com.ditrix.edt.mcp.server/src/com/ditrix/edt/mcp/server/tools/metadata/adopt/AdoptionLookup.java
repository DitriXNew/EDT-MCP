/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.adopt;

import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionSource.YO_FALLBACK;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.md.extension.adopt.IModelObjectAdopter;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

public final class AdoptionLookup
{
    private static final String PREPARE_METADATA_WRITE = "Prepare metadata write"; //$NON-NLS-1$

    private AdoptionLookup() { }

    public static boolean isAdoptedInModel(IBmModel model, IModelObjectAdopter adopter, EObject source,
        String sourceFqn, IExtensionProject target)
    {
        IProject base = HostKind.current() == HostKind.HEADLESS ? target.getParentProject() : null;
        return ReadToolExecution.readOnHost(base, PREPARE_METADATA_WRITE, () -> BmTransactions.read(model,
            "adopt_metadata_object: inspect adoption", (tx, monitor) -> adopter.isAdopted(sourceInRead(target.getParentProject(), sourceFqn, source), target))); //$NON-NLS-1$
    }

    /** Resolve presence in the target before looking for a base counterpart to adopt. */
    public static boolean picturePresent(IBmModel extensionModel, String fqn)
    {
        return extensionModel != null && BmTransactions.read(extensionModel,
            "adopt_metadata_object: check existing form picture", (tx, monitor) -> { //$NON-NLS-1$
                IBmObject root = tx.getTopObjectByFqn("Configuration"); //$NON-NLS-1$
                return root instanceof Configuration
                    && MetadataNodeResolver.resolveExisting((Configuration)root, fqn) != null;
            });
    }

    /**
     * The copy of {@code source} already adopted into {@code target}, as EDT's adopter finds it (the lookup its
     * {@code isAdopted} answers with), or {@code null} when it names none or the lookup fails.
     */
    public static EObject adoptedCopy(IModelObjectAdopter adopter, EObject source, String sourceFqn, IExtensionProject target)
    {
        try
        {
            return readAdoptionLookup(target, () -> {
                EObject copy = adopter.getAdopted(sourceInRead(target.getParentProject(), sourceFqn, source), target);
                if (copy == null || HostKind.current() != HostKind.HEADLESS) return copy;
                EObject proxy = EcoreUtil.create(copy.eClass());
                ((InternalEObject)proxy).eSetProxyURI(EcoreUtil.getURI(copy));
                return proxy;
            });
        }
        catch (RuntimeException e)
        {
            Log.info("adopt_metadata_object: could not find the adopted copy: " + e); //$NON-NLS-1$
            return null;
        }
    }

    public static EObject sourceForWrite(EObject original, MetadataScope scope, String fqn)
    {
        if (HostKind.current() != HostKind.HEADLESS)
        {
            return original;
        }
        return scope.project() == null ? MetadataNodeResolver.resolveAddress(scope, fqn, YO_FALLBACK)
            : sourceInRead(scope.project(), fqn, original);
    }

    public static EObject sourceInRead(IProject base, String fqn, EObject windowed)
    {
        if (HostKind.current() != HostKind.HEADLESS || base == null) return windowed;
        var context = com.ditrix.edt.mcp.server.utils.ProjectContext.of(base.getName()).resolveMetadataRootInTransaction();
        return context.ok() ? MetadataNodeResolver.resolveAddress(context.scope(), fqn, YO_FALLBACK) : null;
    }

    public static <T> T readAdoptionLookup(IExtensionProject target, java.util.function.Supplier<T> lookup)
    {
        IProject base = HostKind.current() == HostKind.HEADLESS ? target.getParentProject() : null;
        return ReadToolExecution.readOnHost(base, PREPARE_METADATA_WRITE, () -> ReadToolExecution.readOnHost(target.getProject(), PREPARE_METADATA_WRITE, lookup));
    }
}
