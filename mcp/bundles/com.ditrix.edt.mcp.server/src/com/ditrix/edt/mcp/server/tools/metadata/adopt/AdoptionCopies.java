/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.adopt;

import java.util.concurrent.atomic.AtomicReference;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.md.extension.adopt.IModelObjectAdopter;
import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.AdoptedFormAttachment;
import com.ditrix.edt.mcp.server.utils.AdoptedFormLookup;
import com.ditrix.edt.mcp.server.utils.BmObjectOwnership;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.InternalEObject;

final class AdoptionCopies
{
    private AdoptionCopies() { }

    static EObject resolve(IBmTransaction tx, IModelObjectAdopter adopter, IExtensionProject target,
        EObject source, EObject copy)
    {
        EObject inTx = copy instanceof IBmObject && ((IBmObject)copy).bmGetId() != IBmObject.BM_NULL_ID
            ? (EObject)tx.getObjectById(((IBmObject)copy).bmGetId()) : null;
        if (copy instanceof IBmObject && ((IBmObject)copy).bmGetId() == IBmObject.BM_NULL_ID
            && source instanceof MdObject)
        {
            inTx = locate(tx, adopter, target, source);
        }
        return inTx == null ? recover(tx, source, copy) : inTx;
    }

    private static EObject locate(IBmTransaction tx, IModelObjectAdopter adopter, IExtensionProject target,
        EObject source)
    {
        EObject inTx = null;
        // The stored owner's member is available before EDT's global lookup indexes it.
        EObject located = source instanceof BasicForm
            ? AdoptedFormLookup.find(tx, (BasicForm)source) : null;
        if (located == null)
        {
            located = adopter.getAdopted(source, target);
        }
        if (located != null && located.eIsProxy())
        {
            located = (EObject)tx.getObjectByUri(((InternalEObject)located).eProxyURI());
        }
        if (located instanceof IBmObject && ((IBmObject)located).bmGetId() != IBmObject.BM_NULL_ID)
        {
            inTx = tx.toTransactionObject(located);
            if (inTx != null && !BmObjectOwnership.isPrimary(tx, (IBmObject)inTx))
            {
                inTx = null;
            }
        }
        return inTx;
    }

    private static EObject recover(IBmTransaction tx, EObject source, EObject copy)
    {
        EObject inTx = null;
        String recoveryFailure = null;
        AtomicReference<String> declined = new AtomicReference<>("notApplicable"); //$NON-NLS-1$
        if (source instanceof BasicForm && copy instanceof IBmObject
            && ((IBmObject)copy).bmGetId() == IBmObject.BM_NULL_ID)
        {
            try
            {
                inTx = AdoptedFormAttachment.complete(tx, (BasicForm)source, copy,
                    EdtAccess.projects().getTopObjectFqnGenerator(), declined::set);
                if (inTx != null)
                {
                    Log.info("adopt_metadata_object: Completed native form attachment after a " //$NON-NLS-1$
                        + "cross-namespace containment collision: " + MetadataNodeResolver.addressOf((MdObject)inTx)); //$NON-NLS-1$
                }
            }
            catch (RuntimeException e)
            {
                recoveryFailure = e.getMessage();
                declined.set("exception(" + e.getClass().getSimpleName() + ")"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        if (inTx == null)
        {
            String message = "Adopted copy is unavailable (" //$NON-NLS-1$
                + AdoptedFormAttachment.describe(tx, source, copy)
                + ", declined=" + declined.get() //$NON-NLS-1$
                + (recoveryFailure == null ? "" : ", attachmentFailure=" + recoveryFailure) //$NON-NLS-1$ //$NON-NLS-2$
                + "); inspect the extension with get_metadata_objects before retrying adoption."; //$NON-NLS-1$
            Log.warning("adopt_metadata_object: " + message); //$NON-NLS-1$
            throw new IllegalStateException(message);
        }
        return inTx;
    }
}
