/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import static com.ditrix.edt.mcp.server.tools.git.BranchBindings.boundInfobases;
import static com.ditrix.edt.mcp.server.tools.git.BranchBindings.names;
import static com.ditrix.edt.mcp.server.tools.git.BranchBindings.referenceOf;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationContextProvider;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.utils.BranchContexts;
import com.ditrix.edt.mcp.server.utils.git.AssociationStoreFile;

/** Identifies dependent extensions whose branch files may also be removed. */
final class DependentBindings
{
    private DependentBindings()
    {
    }

    /**
     * The dependent extension projects' part of a detach: EDT deletes the same-named file of each one whose own
     * current context differs from {@code ctx}, whatever the project's own context. Records every dependent,
     * each empty file and each dependent spared because it reads {@code ctx} now, for the re-check
     * ({@link WholeFileCheck#recheckDependents}); stops at the first refusal.
     *
     * @param legacyKey whether {@code ctx} is a legacy short key, which is never anyone's current context
     */
    static void checkDependents(WholeFileCheck check, IInfobaseAssociationManager assocManager,
        IInfobaseAssociationContextProvider provider, Supplier<Collection<IProject>> dependents,
        InfobaseAssociationContext ctx, boolean legacyKey, String under) throws IOException
    {
        check.legacyKey = legacyKey;
        for (IProject dependent : dependents.get())
        {
            check.plannedDependents.add(dependent);
            checkDependent(check, assocManager, provider, dependent, ctx, legacyKey, under);
            if (check.refusal != null)
            {
                return;
            }
        }
    }

    /** One dependent extension project's part of {@link #checkDependents}. */
    private static void checkDependent(WholeFileCheck check, IInfobaseAssociationManager assocManager,
        IInfobaseAssociationContextProvider provider, IProject dependent, InfobaseAssociationContext ctx,
        boolean legacyKey, String under) throws IOException
    {
        List<InfobaseReference> inDependent = boundInfobases(assocManager, dependent, ctx);
        Set<UUID> known = knownBindings(inDependent);
        Path file = AssociationStoreFile.locate(dependent, ctx);
        List<String> hidden = file == null ? List.of() : AssociationStoreFile.entriesBesides(file, known);
        InfobaseAssociationContext reference = referenceOf(assocManager, dependent, ctx);
        if (inDependent.isEmpty() && hidden.isEmpty() && reference == null)
        {
            if (file != null)
            {
                check.emptyDependentFiles.put(file, dependent);
            }
            return;
        }
        if (!legacyKey && sparedOrRefused(check, provider, dependent, ctx))
        {
            return;
        }
        recordLoss(check, dependent, under, inDependent, hidden, reference);
    }

    private static Set<UUID> knownBindings(List<InfobaseReference> inDependent)
    {
        Set<UUID> known = new HashSet<>();
        for (InfobaseReference ib : inDependent)
        {
            if (ib.getUuid() != null)
            {
                known.add(ib.getUuid());
            }
        }
        return known;
    }

    private static boolean sparedOrRefused(WholeFileCheck check, IInfobaseAssociationContextProvider provider,
        IProject dependent, InfobaseAssociationContext ctx)
    {
        BranchContexts.Current dependentCurrent = BranchContexts.current(provider, dependent);
        if (!dependentCurrent.ok())
        {
            check.refusal = dependentCurrent.error();
            return true;
        }
        if (ctx.equals(dependentCurrent.context()))
        {
            // EDT keeps this file only while the extension still reads ctx: re-checked right before the write.
            check.currentDependents.add(dependent);
            return true;
        }
        return false;
    }

    private static void recordLoss(WholeFileCheck check, IProject dependent, String under,
        List<InfobaseReference> inDependent, List<String> hidden, InfobaseAssociationContext reference)
    {
        String extension = "extension project '" + dependent.getName() + "'"; //$NON-NLS-1$ //$NON-NLS-2$
        if (!inDependent.isEmpty())
        {
            check.lost.add("the binding of " + extension + " " + under + " (" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + String.join(", ", names(inDependent)) + ")"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (reference != null)
        {
            check.lost.add("the binding of " + extension + " " + under + ", which EDT keeps as a reference to " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "branch '" + BranchContexts.displayName(reference) + "' (EDT would delete that branch's binding " //$NON-NLS-1$ //$NON-NLS-2$
                + "file of the extension)"); //$NON-NLS-1$
        }
        for (String entry : hidden)
        {
            check.lost.add("an entry EDT does not show in the binding file of " + extension + " " + under + ": " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + entry);
            check.hiddenListed = true;
        }
        check.dependentLost = true;
    }
}
