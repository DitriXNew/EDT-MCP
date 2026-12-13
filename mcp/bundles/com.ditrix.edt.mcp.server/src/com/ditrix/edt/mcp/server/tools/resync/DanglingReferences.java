/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.resync;

import com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;

import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.host.HostKind;

/** Coordinates permission checks, transaction outcomes and the follow-up configuration export. */
public final class DanglingReferences
{
    private DanglingReferences()
    {
    }

    /** The danglingWarning when vendor support kept the entries a cleanup was asked to remove. */
    static final String LOCKED_DANGLING_WARNING = "The dangling references were not removed: the " //$NON-NLS-1$
        + "configuration is under vendor support and its support rule does not allow changes (or that " //$NON-NLS-1$
        + "could not be checked). Nothing was changed in Configuration.mdo. Ask the user to allow changes " //$NON-NLS-1$
        + "in EDT's support settings (Configuration > Support > Support settings), then run resync_to_disk " //$NON-NLS-1$
        + "again with cleanDanglingReferences=true; this server does not change support settings."; //$NON-NLS-1$

    /**
     * Outcome of the dangling-reference scan/cleanup: how many dangling entries
     * were found, the per-entry detail of the ones removed, and an optional
     * best-effort warning when the BM task or Configuration re-export failed.
     */
    public static final class DanglingResult
    {
        /** Total dangling (unresolved-proxy) entries detected across all collections. */
        int found;
        /**
         * {@code true} when the detected entries were removed from the model AND the
         * BM write transaction committed. Set only by {@link #runRemovalWriteTask}
         * AFTER {@link BmTransactions#write} returned - never inside the task body,
         * where the commit has not happened yet.
         */
        boolean removedFromModel;
        /** Detail of each dangling entry: {@code field}, {@code lostFqn}, {@code position}. */
        final List<Map<String, Object>> details = new ArrayList<>();
        /** Non-{@code null} when detection/removal could not be performed cleanly. */
        String warning;

        /** Number of entries actually removed (0 in report-only mode). */
        int removedCount()
        {
            return removedFromModel ? found : 0;
        }
    }

    /**
     * Detects, and (when {@code remove} is {@code true}) removes, dangling /
     * orphaned references registered in the project's {@link Configuration}.
     * <p>
     * A dangling entry is an element of one of the Configuration's many-valued
     * {@link com._1c.g5.v8.dt.metadata.mdclass.MdObject} reference collections ({@code catalogs}, {@code subsystems},
     * {@code webServices}, {@code commonForms}, {@code commonAttributes},
     * {@code commandGroups}, {@code sessionParameters}, {@code businessProcesses},
     * &hellip;) that is an <b>unresolved EMF proxy</b>: the referenced object has no
     * {@code .mdo} and no BM body, so EDT reports it as a
     * {@code md-reference-intergrity} "lost reference" warning and
     * {@code update_database} / XML import fail.
     * <p>
     * <b>Detection.</b> Every collection is read without proxy resolution
     * ({@code eGet(ref, false)}), and each element is tested with the same check
     * the codebase already uses for BM references:
     * {@link org.eclipse.emf.ecore.InternalEObject#eIsProxy()} is {@code true}, and - for a BM proxy URI
     * - {@link com._1c.g5.v8.bm.core.BmUriUtil#extractTopObjectFqn(org.eclipse.emf.common.util.URI)} +
     * {@link com._1c.g5.v8.bm.core.IBmTransaction#getTopObjectByFqn(String)} returning {@code null}
     * confirm the target genuinely does not exist. Only the EClass reference
     * features whose type is a subtype of {@link com._1c.g5.v8.dt.metadata.mdclass.MdObject} are scanned, and a
     * non-proxy (resolvable) element is never touched, so a valid reference is
     * never removed.
     * <p>
     * <b>Removal.</b> When {@code remove} is {@code true} the proxy elements are
     * removed from their {@link org.eclipse.emf.common.util.EList}s inside the same BM write transaction; the
     * change is then flushed by re-exporting the {@code Configuration} top object
     * so {@code Configuration.mdo} no longer registers them. The removal is claimed
     * ({@code removedFromModel}) ONLY after the write task has returned, i.e. after
     * the transaction committed; a throwing task reports {@code danglingWarning}
     * and no removal. When {@code remove} is {@code false} the method only reports
     * what is dangling (no model change, no re-export). The operation is
     * idempotent: a clean Configuration yields {@code found == 0} and makes no
     * change. A removal into a configuration vendor support does not allow to change
     * only reports, in a read, with {@link #LOCKED_DANGLING_WARNING}.
     *
     * @param config the project configuration (a {@link IBmObject})
     * @param bmModel the project BM model
     * @param project the workspace project (for the Configuration re-export)
     * @param remove {@code true} to remove the dangling entries, {@code false} to
     *            only report them
     * @return the {@link DanglingResult} (never {@code null})
     */
    public static DanglingResult clean(Configuration config, IBmModel bmModel, IProject project, boolean remove,
        java.util.function.Function<java.util.function.Supplier<ConfigurationIdentity>, ConfigurationIdentity> read)
    {
        DanglingResult result = new DanglingResult();
        if (!(config instanceof IBmObject))
        {
            result.warning = "Configuration is not a BM object; dangling-reference scan skipped."; //$NON-NLS-1$
            return result;
        }
        ConfigurationIdentity identity = read.apply(() -> identityOf(config, project));
        final long configBmId = identity.id;

        // A configuration vendor support locks keeps its entries: scanned in a read, reported, never removed.
        if (remove && !configurationEditable(bmModel, configBmId))
        {
            scanReportOnly(result, bmModel, configBmId);
            if (result.found > 0 && result.warning == null)
            {
                result.warning = LOCKED_DANGLING_WARNING;
            }
            return result;
        }

        // Detection (and, when remove=true, mutation) run inside one BM write task so
        // the same transaction that observes the proxies also removes them atomically.
        // The task body only reports whether it removed anything IN the transaction;
        // the removedFromModel claim is made by runRemovalWriteTask AFTER
        // BmTransactions.write returned, i.e. only once the transaction actually
        // committed - a failed commit must not be reported as "Removed N".
        boolean committed = runRemovalWriteTask(result,
            () -> BmTransactions.<Boolean>write(bmModel, "CleanDanglingReferences", (tx, pm) -> //$NON-NLS-1$
            {
                Configuration cfg = (Configuration)tx.getObjectById(configBmId);
                if (cfg == null)
                {
                    result.warning = "Configuration not found in transaction; dangling-reference scan skipped."; //$NON-NLS-1$
                    return Boolean.FALSE;
                }
                return Boolean.valueOf(DanglingScan.scanAndRemove(cfg, tx, remove, result));
            }));
        if (!committed)
        {
            return result;
        }

        // Flush the cleaned Configuration to disk so Configuration.mdo no longer
        // registers the removed proxies. Only needed when something was removed.
        if (result.removedFromModel && result.found > 0)
        {
            flushRemoval(project, config, result, identity);
        }
        return result;
    }

    private static ConfigurationIdentity identityOf(Configuration config, IProject project)
    {
        Configuration current = HostKind.current()
            == HostKind.HEADLESS
            ? ProjectContext.of(project.getName())
                .resolveMetadataRootInTransaction().configuration() : config;
        return new ConfigurationIdentity(((IBmObject)current).bmGetId(),
            HostKind.current() == HostKind.HEADLESS
                ? ((IBmObject)current).bmGetFqn() : null);
    }

    private static void flushRemoval(IProject project, Configuration config, DanglingResult result,
        ConfigurationIdentity identity)
    {
        // The model changed here whatever happens next, and the re-export below is skipped when
        // the FQN cannot be named. Stated separately so a cleanup that could not name its file
        // is still a write in this project rather than the "queued nothing" reported above.
        WriteScope.recordWrite(project);
        String configFqn = HostKind.current()
            == HostKind.HEADLESS ? identity.fqn : ((IBmObject)config).bmGetFqn();
        if (configFqn != null && !configFqn.isEmpty())
        {
            boolean reExported = BmTransactions.forceExportToDisk(project, configFqn);
            if (!reExported)
            {
                result.warning = "Dangling entries removed in the model but Configuration.mdo " //$NON-NLS-1$
                    + "re-export failed; run resync_to_disk again or clean_project."; //$NON-NLS-1$
            }
        }
    }

    public record ConfigurationIdentity(long id, String fqn) { }

    /** Whether EDT allows editing the configuration; a check that throws counts as "no" (fail closed). */
    private static boolean configurationEditable(IBmModel bmModel, long configBmId)
    {
        try
        {
            return BmTransactions.read(bmModel, "DanglingVendorSupportCheck", //$NON-NLS-1$
                (tx, pm) -> Boolean.valueOf(VendorSupportGuard.allowsEdit(tx.getObjectById(configBmId))))
                .booleanValue();
        }
        catch (RuntimeException e)
        {
            Log.error("Vendor-support check for the dangling cleanup failed", e); //$NON-NLS-1$
            return false;
        }
    }

    /** Scans for dangling entries in a read transaction, changing nothing. */
    private static void scanReportOnly(DanglingResult result, IBmModel bmModel, long configBmId)
    {
        try
        {
            BmTransactions.read(bmModel, "FindDanglingReferences", (tx, pm) -> //$NON-NLS-1$
            {
                Configuration cfg = (Configuration)tx.getObjectById(configBmId);
                if (cfg == null)
                {
                    result.warning = "Configuration not found in transaction; dangling-reference scan skipped."; //$NON-NLS-1$
                    return Boolean.FALSE;
                }
                return Boolean.valueOf(DanglingScan.scanAndRemove(cfg, tx, false, result));
            });
        }
        catch (RuntimeException e)
        {
            Log.error("Error scanning dangling references in Configuration", e); //$NON-NLS-1$
            result.warning = AbstractMetadataWriteTool.unwrapCauseMessage(e);
        }
    }

    /**
     * Runs the dangling-removal BM write task and applies its outcome to
     * {@code result} with commit-honest reporting: {@code removedFromModel} is set
     * ONLY after the task has returned successfully - i.e. after
     * {@link BmTransactions#write} committed the transaction. Setting it inside the
     * task body would claim "Removed N" even when the commit subsequently fails and
     * the removal is rolled back.
     * <p>
     * When the task throws, no removal is claimed ({@code removedFromModel} stays
     * {@code false}, so {@link DanglingResult#removedCount()} is {@code 0} and
     * {@code danglingRemoved} stays empty); the failure is logged and surfaced as
     * {@code result.warning} instead - the existing warning plumbing.
     *
     * @param result the result the outcome is applied to
     * @param writeTask the BM write task; returns whether entries were removed
     *            inside the transaction
     * @return {@code true} when the task completed (the transaction committed),
     *         {@code false} when it threw
     */
    static boolean runRemovalWriteTask(DanglingResult result, Callable<Boolean> writeTask)
    {
        try
        {
            result.removedFromModel = Boolean.TRUE.equals(writeTask.call());
            return true;
        }
        catch (Exception e)
        {
            Log.error("Error cleaning dangling references in Configuration", e); //$NON-NLS-1$
            result.warning = AbstractMetadataWriteTool.unwrapCauseMessage(e);
            return false;
        }
    }
}
