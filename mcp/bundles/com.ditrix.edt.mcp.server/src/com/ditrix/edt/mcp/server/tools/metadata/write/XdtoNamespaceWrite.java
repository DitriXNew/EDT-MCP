/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.XDTOPackage;
import com._1c.g5.v8.dt.xdto.model.Package;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.McoreValueListBuilder;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;
import com.ditrix.edt.mcp.server.utils.XdtoWriteException;
import com.ditrix.edt.mcp.server.utils.XdtoWriter;

/** Only namespace changes need the content generator and the owning configuration's BM id. */
record XdtoNamespaceWrite(ITopObjectFqnGenerator generator, long configBmId,
    java.util.function.Supplier<String> error)
{
    static XdtoNamespaceWrite prepare(Configuration config, List<String> applied)
    {
        // An XDTOPackage's target namespace lives in TWO synced places: the mdclass 'namespace' (this
        // .mdo edit) and the content Package's targetNamespace (the sibling .xdto). The generic path
        // exports only the .mdo, so when the namespace changes, re-sync the content (XdtoWriter treats
        // the owner as the single source of truth) and force-export the .xdto too - else members would be
        // authored under a stale namespace once the content is eagerly materialized at package-create (a
        // live-stand-caught drift).
        final boolean xdtoNamespaceChange =
            applied.contains(MdClassPackage.Literals.XDTO_PACKAGE__NAMESPACE.getName());
        final ITopObjectFqnGenerator fqnGenerator =
            xdtoNamespaceChange ? EdtAccess.projects().getTopObjectFqnGenerator() : null;
        if (xdtoNamespaceChange && fqnGenerator == null)
        {
            // Fail BEFORE mutating: without the generator we cannot keep the content .xdto
            // targetNamespace in sync, and committing only the .mdo would silently reintroduce the
            // namespace drift while reporting success. Nothing is written here.
            return new XdtoNamespaceWrite(null, -1L, () -> ToolResult.error("Cannot change the XDTO package namespace right now: the " //$NON-NLS-1$
                + "ITopObjectFqnGenerator service is unavailable, so the content resource (.xdto) " //$NON-NLS-1$
                + "target namespace cannot be kept in sync. Retry once EDT has finished " //$NON-NLS-1$
                + "initializing.").toJson()); //$NON-NLS-1$
        }
        // Needed only for the namespace CASCADE below (maintainer request: a namespace change on package
        // P must not leave OTHER packages that import P's OLD namespace, or reference one of P's types via
        // a QName carrying the OLD nsUri, dangling - renaming one package must not silently break a
        // DIFFERENT, unrelated package). A Configuration BM id, captured OUTSIDE the write tx and
        // re-fetched INSIDE it, mirrors CreateMetadataTool.createTopLevel's configBmId precedent.
        final long configBmId =
            xdtoNamespaceChange && config instanceof IBmObject ? ((IBmObject)config).bmGetId() : -1L;
        return new XdtoNamespaceWrite(fqnGenerator, configBmId, null);
    }

    String beforeChange(EObject target)
    {
        return generator != null && target instanceof XDTOPackage pkg ? pkg.getNamespace() : null;
    }

    void synchronize(IBmTransaction tx, EObject target, String oldNamespace, PropertyWriteOutcome outcome)
    {
        if (generator != null && target instanceof XDTOPackage changedPkg)
        {
            outcome.contentFqn = synchronizeNamespace(tx, configBmId, changedPkg, oldNamespace, generator, outcome);
        }
    }

    /** Keep the package's own content and its referrers consistent inside the same BM write. */
    private static String synchronizeNamespace(IBmTransaction tx, long configBmId, XDTOPackage changedPkg,
        String oldNamespace, ITopObjectFqnGenerator fqnGenerator, PropertyWriteOutcome outcome)
    {
        // resolvePackageContent corrects a stale target namespace. Capture it first so references
        // to this package's own types using the stale namespace can be repaired too.
        Package preContent = attachedContent(changedPkg);
        String preContentNs = preContent == null ? null : preContent.getNsUri();
        XdtoWriter.ContentResolution resolved = XdtoWriter.resolvePackageContent(changedPkg, tx, fqnGenerator);
        if (resolved.error != null)
        {
            throw new XdtoWriteException(resolved.error);
        }
        String newNamespace = changedPkg.getNamespace();
        if (oldNamespace != null && !oldNamespace.equals(newNamespace))
        {
            XdtoWriter.rewriteNamespaceReferences(resolved.content, oldNamespace, newNamespace);
            if (preContentNs != null && !preContentNs.equals(oldNamespace) && !preContentNs.equals(newNamespace))
            {
                XdtoWriter.rewriteStaleSelfReferences(resolved.content, preContentNs, newNamespace);
            }
            cascadeNamespaceChange(tx, configBmId, changedPkg, oldNamespace, newNamespace,
                fqnGenerator, outcome.cascadedPackageNames, outcome.cascadedExportFqns);
        }
        return resolved.contentFqn;
    }

    /**
     * Cascades an XDTOPackage namespace change to every OTHER XDTOPackage of the same configuration
     * (maintainer request: changing package P's namespace must not silently break a SIBLING package that
     * imports P's OLD namespace or references one of P's types via a QName carrying the OLD nsUri - the
     * maintainer's exact complaint was that renaming one package breaks a DIFFERENT, unrelated package,
     * not the one being renamed). Runs INSIDE the same write transaction that applied the target
     * package's own namespace change, so the whole modify commits or rolls back together. A sibling
     * package whose content cannot be resolved (e.g. it has no namespace of its own set yet - see
     * {@link XdtoWriter#resolvePackageContent}) is SKIPPED, not treated as a failure of this modify: a
     * sibling package's own unrelated problem is not this call's business. Appends the FQN of every
     * REWRITTEN package (its own top-object FQN and its content's own resource FQN) to
     * {@code exportFqnsOut}, and the package's Name to {@code cascadedNamesOut}, for the caller's
     * force-export list and confirmation message.
     *
     * @param configBmId the Configuration's BM id, captured OUTSIDE this tx (-1 when unavailable, in
     *            which case this is a no-op - the top-level guard above already required it whenever
     *            {@code xdtoNamespaceChange} is true, so -1 here would mean the Configuration was not a
     *            BM object at all)
     */
    private static void cascadeNamespaceChange(IBmTransaction tx, long configBmId, XDTOPackage changedPkg,
        String oldNamespace, String newNamespace, ITopObjectFqnGenerator fqnGenerator,
        List<String> cascadedNamesOut, List<String> exportFqnsOut)
    {
        if (configBmId < 0)
        {
            return;
        }
        Object cfgObj = tx.getObjectById(configBmId);
        if (!(cfgObj instanceof Configuration))
        {
            return;
        }
        Configuration cfg = (Configuration)cfgObj;
        long changedPkgBmId = ((IBmObject)changedPkg).bmGetId();
        List<XDTOPackage> siblings = new ArrayList<>();
        for (XDTOPackage other : cfg.getXDTOPackages())
        {
            if (other instanceof IBmObject && ((IBmObject)other).bmGetId() != changedPkgBmId)
            {
                siblings.add(other);
            }
        }
        // Vendor support (#642), before any sibling is touched: a locked sibling that references the
        // old namespace refuses the whole modify (the throw rolls back the target's own change too).
        List<String> locked = lockedReferrers(siblings, oldNamespace, XdtoNamespaceWrite::attachedContent,
            VendorSupportGuard::allowsEdit);
        if (!locked.isEmpty())
        {
            throw new XdtoWriteException(ToolResult.error(VendorSupportGuard.cascadeRefusal(
                McoreValueListBuilder.XDTO_PREFIX + changedPkg.getName(), "changed", //$NON-NLS-1$
                "its namespace change would rewrite the XDTO packages that reference '" + oldNamespace //$NON-NLS-1$
                    + "':", locked)).toJson()); //$NON-NLS-1$
        }
        for (XDTOPackage other : siblings)
        {
            rewriteSibling(tx, other, oldNamespace, newNamespace, fqnGenerator, cascadedNamesOut, exportFqnsOut);
        }
    }

    private static void rewriteSibling(IBmTransaction tx, XDTOPackage other, String oldNamespace,
        String newNamespace, ITopObjectFqnGenerator fqnGenerator, List<String> cascadedNamesOut,
        List<String> exportFqnsOut)
    {
        // Resolving a sibling without attached content would create a new, unexported resource.
        Package existingContent = attachedContent(other);
        if (existingContent == null || !VendorSupportGuard.allowsEdit(other))
        {
            return;
        }
        // resolvePackageContent may REPAIR this sibling as a side effect (ensureNamespace
        // re-syncs a stale content targetNamespace to its own owner) - capture the pre-state so
        // a repaired-but-not-rewritten sibling is still force-exported (an in-memory change that
        // never reaches disk would leave BM and Package.xdto inconsistent).
        String siblingPreNs = existingContent.getNsUri();
        XdtoWriter.ContentResolution resolved = XdtoWriter.resolvePackageContent(other, tx, fqnGenerator);
        if (resolved.error != null)
        {
            // Best-effort: a sibling package with no usable content of its own (e.g. no namespace set
            // yet) is skipped, not a failure of THIS modify.
            return;
        }
        boolean repaired = repairSiblingReferences(other, resolved.content, siblingPreNs);
        boolean rewritten = XdtoWriter.rewriteNamespaceReferences(resolved.content, oldNamespace, newNamespace);
        if (!rewritten && !repaired)
        {
            return;
        }
        exportFqnsOut.add(McoreValueListBuilder.XDTO_PREFIX + other.getName());
        if (resolved.contentFqn != null)
        {
            exportFqnsOut.add(resolved.contentFqn);
        }
        if (rewritten)
        {
            cascadedNamesOut.add(other.getName());
        }
    }

    private static boolean repairSiblingReferences(XDTOPackage other, Package content, String siblingPreNs)
    {
        boolean repaired = siblingPreNs == null || !siblingPreNs.equals(other.getNamespace());
        if (repaired && siblingPreNs != null)
        {
            // FIRST restore the repaired sibling's SELF-consistency - but ONLY for QNames whose
            // local name matches one of the sibling's OWN local types (the disambiguation): a
            // genuine reference into another package whose namespace equals the stale value
            // (e.g. the renamed package's old namespace) must stay for the cascade rewrite
            // below, and imports are never self-imports, so they are not touched here.
            XdtoWriter.rewriteStaleSelfReferences(content, siblingPreNs, other.getNamespace());
        }
        return repaired;
    }

    /**
     * The locked siblings a namespace cascade would rewrite: those whose content references
     * {@code oldNamespace} and that {@code editable} does not allow changing. Read-only.
     *
     * @param siblings the other XDTO packages of the configuration
     * @param oldNamespace the namespace being replaced
     * @param contentOf a sibling's attached content, or {@code null} when it has none
     * @param editable whether a package may be changed
     * @return the FQNs of the locked referrers, in configuration order
     */
    static List<String> lockedReferrers(List<XDTOPackage> siblings, String oldNamespace,
        Function<XDTOPackage, com._1c.g5.v8.dt.xdto.model.Package> contentOf,
        Predicate<XDTOPackage> editable)
    {
        List<String> locked = new ArrayList<>();
        for (XDTOPackage other : siblings)
        {
            com._1c.g5.v8.dt.xdto.model.Package content = contentOf.apply(other);
            if (content != null && XdtoWriter.referencesNamespace(content, oldNamespace) && !editable.test(other))
            {
                locked.add(McoreValueListBuilder.XDTO_PREFIX + other.getName());
            }
        }
        return locked;
    }

    /** A package's content when it is attached as a top object (what the cascade may rewrite). */
    private static com._1c.g5.v8.dt.xdto.model.Package attachedContent(XDTOPackage pkg)
    {
        com._1c.g5.v8.dt.xdto.model.Package content = pkg.getPackage();
        return content instanceof IBmObject && ((IBmObject)content).bmIsTop() ? content : null;
    }
}
