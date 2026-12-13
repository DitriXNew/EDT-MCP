/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Collection;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;

import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.ExtensionWrite;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.SectionChangedException;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.StateStep;
import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyType;

/** Validates and switches the owner property state for adopted sections. */
final class CommandExtensionState
{
    private CommandExtensionState() { }

    /**
     * Why an adopted section cannot be written, or {@code null} when its owner's command interface is, or
     * can be put into, the state Extended. Read-only.
     *
     * @param owner the section's owner: the adopted subsystem or the extension's root
     * @param feature the owner's command-interface feature
     * @param ext the services, may be {@code null}
     * @param sectionFqn the section, named in the refusal
     * @return the refusal, or {@code null}
     */
    static String extensionStateRefusal(EObject owner, EReference feature, ExtensionWrite ext, String sectionFqn)
    {
        if (ext == null || ext.access == null)
        {
            return sectionFqn + ": EDT's adopted-property service is not available (the md.extension bundle " //$NON-NLS-1$
                + "may not be active)."; //$NON-NLS-1$
        }
        if (ext.types == null || ext.version == null)
        {
            return sectionFqn + ": EDT's property-type service or the extension's compatibility mode is not " //$NON-NLS-1$
                + "available, so it cannot be told whether the extension may change this command interface."; //$NON-NLS-1$
        }
        Collection<MdPropertyType> types;
        try
        {
            types = ext.types.getPropertyTypes(owner, feature, ext.version);
        }
        catch (RuntimeException e) // NOSONAR an unanswered question is refused, never guessed
        {
            Log.error("Error reading the extension property types of " + feature.getName(), e); //$NON-NLS-1$
            types = null;
        }
        if (types == null || !types.contains(MdPropertyType.EXTENSIBLE))
        {
            return sectionFqn + ": the extension's compatibility mode " + ext.version //$NON-NLS-1$
                + " does not let an extension change this command interface."; //$NON-NLS-1$
        }
        AdoptedModuleState.Verdict verdict = AdoptedModuleState.decide(owner, feature, ext.access);
        return verdictRefusal(verdict, owner, sectionFqn);
    }

    /** The refusal a state verdict calls for, or {@code null} for one that allows the write. */
    private static String verdictRefusal(AdoptedModuleState.Verdict verdict, EObject owner, String sectionFqn)
    {
        switch (verdict.kind)
        {
        case NO_EXTENSION_BLOCK:
            return sectionFqn + ": the adopted owner has no extension block in its .mdo, so the state of its " //$NON-NLS-1$
                + "command interface cannot be recorded. " //$NON-NLS-1$
                + (owner instanceof Configuration
                    ? "Recreate the extension with create_project (an extension root made by an earlier version " //$NON-NLS-1$
                        + "has no block) and add its objects again." //$NON-NLS-1$
                    : "EDT writes that block whenever it adopts an object, so the .mdo was changed outside " //$NON-NLS-1$
                        + "EDT: restore the block, for example from version control, and retry."); //$NON-NLS-1$
        case OTHER_STATE:
            return sectionFqn + ": the command interface of its owner is marked " + verdict.detail //$NON-NLS-1$
                + " in the extension, not Extended; change it to Extended in EDT (the section's properties in " //$NON-NLS-1$
                + "the extension) and retry."; //$NON-NLS-1$
        case FAILED:
            return sectionFqn + ": the state of its owner's command interface cannot be read: " //$NON-NLS-1$
                + (verdict.failure != null ? verdict.failure.getMessage() : verdict.detail) + "."; //$NON-NLS-1$
        default:
            return null;
        }
    }

    /**
     * Puts the owner's command interface into the state Extended inside the write, the way EDT's editor
     * does before its customization tasks: decided again here, because the state may have changed since
     * the plan was made. Nothing is written for a state that is already Extended.
     *
     * @param tx the write transaction
     * @param owner the section's owner
     * @param feature the owner's command-interface feature
     * @param ext the services, may be {@code null}
     * @param sectionFqn the section, named in a refusal
     * @return what was done
     * @throws SectionChangedException when the state no longer allows the write: the transaction rolls back
     */
    static StateStep ensureExtendedInTx(IBmTransaction tx, EObject owner, EReference feature, ExtensionWrite ext,
        String sectionFqn)
    {
        if (ext == null || ext.access == null)
        {
            throw new SectionChangedException(extensionStateRefusal(owner, feature, ext, sectionFqn));
        }
        EObject txOwner = tx.toTransactionObject(owner);
        if (txOwner == null)
        {
            throw new SectionChangedException(sectionFqn + ": its owner disappeared."); //$NON-NLS-1$
        }
        AdoptedModuleState.Verdict verdict = AdoptedModuleState.decide(txOwner, feature, ext.access);
        String refusal = verdictRefusal(verdict, txOwner, sectionFqn);
        if (refusal != null)
        {
            throw new SectionChangedException(refusal);
        }
        boolean switched = verdict.kind == AdoptedModuleState.Verdict.Kind.SWITCH;
        if (switched)
        {
            ext.access.setPropertyState(txOwner, feature, MdPropertyState.EXTENDED);
        }
        return new StateStep(switched, topFqnOf(txOwner));
    }

    /** The FQN of the top object an owner lives in ({@code Configuration} for the root), or {@code null}. */
    static String topFqnOf(EObject owner)
    {
        // A transient (detached) object has no top object, and BM asserts on asking it for one.
        if (owner instanceof IBmObject && !((IBmObject)owner).bmIsTransient())
        {
            IBmObject top = ((IBmObject)owner).bmGetTopObject();
            return top == null ? null : top.bmGetFqn();
        }
        return null;
    }
}
