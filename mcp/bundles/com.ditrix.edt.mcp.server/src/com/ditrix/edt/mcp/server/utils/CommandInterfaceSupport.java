/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.CommandCommit.applyInTx;
import static com.ditrix.edt.mcp.server.utils.CommandPlanning.planInTx;
import static com.ditrix.edt.mcp.server.utils.CommandSnapshots.snapshotInTx;
import static com.ditrix.edt.mcp.server.utils.CommandStaleness.staleReason;
import static com.ditrix.edt.mcp.server.utils.CommandStorage.storedInTx;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com._1c.g5.v8.dt.md.extension.IMdAdoptedPropertyAccess;
import com._1c.g5.v8.dt.md.extension.IMdPropertyTypeProvider;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Plan;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.PlanResult;
import com.google.gson.JsonObject;

/**
 * Reads and edits a section's command interface through EDT's own model: the effective state comes
 * from the platform-computed command interface. Customization tasks and exported-model fragment
 * edits run inside one BM write transaction.
 */
public final class CommandInterfaceSupport
{
    /** Top-object FQN of EDT's computed command interface. */
    static final String ROOT_FQN = "command_interface_root"; //$NON-NLS-1$

    /** Derived-data segment that computes {@link #ROOT_FQN}. */
    static final String CMI_SEGMENT = "CMI"; //$NON-NLS-1$

    /** Read-back value for a command the section stores nothing for. */
    static final String DEFAULT = "default"; //$NON-NLS-1$

    static final String CONFIGURATION_FQN = "Configuration"; //$NON-NLS-1$

    private CommandInterfaceSupport()
    {
        // utility class
    }

    /** A section snapshot, or an actionable error; exactly one is non-null. */
    public static final class Snapshot
    {
        /** The section, or {@code null} on error. */
        public final CommandInterfaceSection section;
        /** The actionable error, or {@code null}. */
        public final String error;
        /** Who owns the section, or {@code null} on error. */
        public final SectionOwnership ownership;
        /** For an adopted section: the state of its owner's command interface ({@code Extended}, {@code None}, ...), or {@code null}. */
        public final String extensionState;

        Snapshot(CommandInterfaceSection section, String error)
        {
            this(section, error, null, null);
        }

        Snapshot(CommandInterfaceSection section, String error, SectionOwnership ownership, String extensionState)
        {
            this.section = section;
            this.error = error;
            this.ownership = ownership;
            this.extensionState = extensionState;
        }
    }

    /** The outcome of an edit. */
    public static final class EditResult
    {
        /** The actionable error, or {@code null} on success. */
        public String error;
        /** The validated plan (on success). */
        public Plan plan;
        /** The FQN of the command interface that was written, or {@code null} when nothing was. */
        public String writtenFqn;
        /** Read back after the write: every command an entry named, and the ordered groups. */
        public JsonObject stored;
        /** The top-object FQN of the owner whose command-interface state this write switched, or {@code null}. */
        public String ownerFqn;
        /**
         * {@code "Extended"} for an adopted section of an extension on every path that is not a refusal - the
         * write switched its owner's state, the write found it Extended, or there was nothing to write at all;
         * {@code null} for a section of the project's own. Set by {@link #record} or {@link #recordUnchanged},
         * one of which every such path goes through.
         */
        public String extensionState;
        /** Whether this call changed the owner's state to Extended; {@code false} when it already was. */
        public boolean stateSwitched;
        /**
         * Every top object the committed write changed - the section's command interface, the owner whose state
         * it switched - in the order its export was submitted, with whether EDT accepted the export.
         */
        public final Map<String, Boolean> exports = new LinkedHashMap<>();
        /** Whether the write changed something and EDT accepted the export of every top object it changed. */
        public boolean persisted;
        /**
         * Why the section could not be read back after the write committed, or {@code null}. The change stands
         * and its exports were submitted before the read was tried; {@link #stored} is {@code null}.
         */
        public String readBackError;

        /** Takes over what the write's transaction changed. */
        void record(Applied applied)
        {
            writtenFqn = applied.writtenFqn;
            if (applied.state != null)
            {
                extensionState = MdPropertyState.EXTENDED.getName();
                stateSwitched = applied.state.switched;
                ownerFqn = applied.state.switched ? applied.state.ownerTopFqn : null;
            }
        }

        /**
         * Takes over what a plan that needs no write says about the owner's state. Nothing is applied for
         * such a plan, so there is no {@link Applied} to take it from: a plan of an adopted section needs no
         * write only when its owner's command interface is Extended already
         * ({@link PlanResult#forAdoptedSection}), and this call did not switch it.
         *
         * @param planned the plan that needs no write
         */
        void recordUnchanged(PlanResult planned)
        {
            if (planned.adopted)
            {
                extensionState = MdPropertyState.EXTENDED.getName();
                stateSwitched = false;
                ownerFqn = null;
            }
        }
    }

    /**
     * Queues the export of one top object to disk once the write has committed; outside tests
     * {@code BmTransactions.forceExportToDisk}.
     */
    @FunctionalInterface
    public interface Exporter
    {
        /**
         * @param topObjectFqn the top object whose file to export
         * @return {@code true} when EDT accepted the export
         */
        boolean submit(String topObjectFqn);
    }

    /** Who owns a section, which decides what a batch may change in it. */
    public enum SectionOwnership
    {
        /** The project's own section: a configuration's, or an extension's own subsystem (also under an adopted parent). */
        OWN,
        /** A section adopted from the base configuration: stored as the extension's changes. */
        ADOPTED
    }

    /** What a write into an adopted section needs from EDT: the project's version and two services. */
    public static final class ExtensionWrite
    {
        final Version version;
        final IMdAdoptedPropertyAccess access;
        final IMdPropertyTypeProvider types;

        /**
         * @param version the extension's platform version
         * @param access EDT's adopted-property service, may be {@code null}
         * @param types EDT's property-type service, may be {@code null}
         */
        public ExtensionWrite(Version version, IMdAdoptedPropertyAccess access, IMdPropertyTypeProvider types)
        {
            this.version = version;
            this.access = access;
            this.types = types;
        }
    }

    /** What the state step did, for the response and the second export. */
    static final class StateStep
    {
        final boolean switched;
        final String ownerTopFqn;

        StateStep(boolean switched, String ownerTopFqn)
        {
            this.switched = switched;
            this.ownerTopFqn = ownerTopFqn;
        }
    }

    /**
     * What one write transaction changed, returned from the transaction itself, so a transaction the engine
     * runs again reports only its own, committed, attempt.
     */
    static final class Applied
    {
        /** The FQN of the section's command interface, or {@code null} when the section's own file was not touched. */
        final String writtenFqn;
        /** The state step of an adopted section, or {@code null} for a section of the project's own. */
        final StateStep state;

        Applied(String writtenFqn, StateStep state)
        {
            this.writtenFqn = writtenFqn;
            this.state = state;
        }
    }

    // ===== read =====================================================================================

    /**
     * Reads a section's command interface in one BM read transaction.
     *
     * @param model the project's BM model
     * @param address the parsed address
     * @return the snapshot or an actionable error
     */
    public static Snapshot read(IBmModel model, CommandInterfaceAddress address)
    {
        return BmTransactions.read(model, "Read command interface", //$NON-NLS-1$
            (tx, pm) -> snapshotInTx(tx, address));
    }

    /**
     * Whether EDT has finished computing the command interface.
     *
     * @param project the workspace project
     * @return the computed state, or {@code null} when it cannot be asked
     */
    public static Boolean isComputed(IProject project)
    {
        try
        {
            IDtProjectManager dtProjectManager = EdtAccess.projects().getDtProjectManager();
            IDerivedDataManagerProvider provider = EdtAccess.projects().getDerivedDataManagerProvider();
            IDtProject dtProject = dtProjectManager == null ? null : dtProjectManager.getDtProject(project);
            IDerivedDataManager ddManager = dtProject == null || provider == null ? null : provider.get(dtProject);
            if (ddManager == null)
            {
                return null; // NOSONAR tri-state: null means "cannot be asked"
            }
            return ddManager.isComputed(Collections.singletonList(CMI_SEGMENT));
        }
        catch (RuntimeException e)
        {
            // An EDT that does not register the segment asserts here: the state is unknown, not bad.
            Log.error("Cannot probe the command interface computation state", e); //$NON-NLS-1$
            return null; // NOSONAR tri-state: null means "cannot be asked"
        }
    }

    /**
     * Waits, bounded, until the command interface has been computed. Never call on the UI thread.
     *
     * @param project the workspace project
     * @param timeoutMs the bound
     * @return {@code false} only when the computation is known to be still running at the deadline
     */
    public static boolean awaitComputed(IProject project, long timeoutMs)
    {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (true)
        {
            Boolean computed = isComputed(project);
            if (computed == null || computed.booleanValue())
            {
                return true;
            }
            if (System.currentTimeMillis() >= deadline)
            {
                return false;
            }
            try
            {
                Thread.sleep(200L);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                return true;
            }
        }
    }

    /** @return the note a read carries while the computed view may lag the model */
    public static String staleNote()
    {
        return "EDT is still recomputing the command interface, so this view may not show the latest " //$NON-NLS-1$
            + "change yet - read it again in a few seconds."; //$NON-NLS-1$
    }

    /**
     * @param state the state of the owner's command interface ({@code Extended}, {@code None}, ...), or {@code null}
     * @return the note a read of an adopted section of an extension carries
     */
    public static String adoptedSectionNote(String state)
    {
        String note = "Adopted section of a configuration extension: only commands of objects in the " //$NON-NLS-1$
            + "extension are listed (the base configuration's own commands are not part of this project). " //$NON-NLS-1$
            + "What is shown is the extension's change set applied over the base section; its " //$NON-NLS-1$
            + "command-interface state is " + (state == null ? "unknown" : state) + ". Commands marked " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "'base' are read-only for modify_metadata here."; //$NON-NLS-1$
        if ("None".equals(state)) //$NON-NLS-1$
        {
            note += " The platform ignores these settings until the state is Extended; a modify_metadata " //$NON-NLS-1$
                + "'commands' write sets it."; //$NON-NLS-1$
        }
        return note;
    }

    /** @return the refusal for {@code Configuration.CommandInterface}, which holds sections, not commands */
    public static String sectionsPanelRefusal()
    {
        return "'Configuration.CommandInterface' is the sections panel (the order and visibility of " //$NON-NLS-1$
            + "top-level subsystems), which this tool does not read or edit. Command visibility, " //$NON-NLS-1$
            + "placement and order live in a section: 'Subsystem.<Name>.CommandInterface', or " //$NON-NLS-1$
            + "'Configuration.MainSectionCommandInterface' for the main (desktop) section."; //$NON-NLS-1$
    }

    // ===== edit =====================================================================================

    /**
     * Validates a {@code commands} payload against the section and, when it changes anything (or an adopted
     * owner still needs its state switched), re-plans and applies it in ONE BM write transaction through the
     * platform's customization tasks: in an extension project an adopted section is changed only through the
     * extension's own commands, and its owner's command-interface state is set to Extended in the same
     * transaction, so the platform takes the settings.
     * <p>
     * <b>After the commit the exports come first.</b> The write changes at most two top objects - the section's
     * command interface ({@link EditResult#writtenFqn}) and the owner whose state it switched
     * ({@link EditResult#ownerFqn}) - and the export of each is submitted through {@code exporter} as the first
     * thing after the transaction returns, each on its own, before the section is read back. Nothing that runs
     * later can keep a committed change from being submitted: a read-back that fails is reported in
     * {@link EditResult#readBackError}, never thrown, and a submission that throws counts as refused. The
     * transaction itself refuses a change whose top object it cannot name ({@link CommandCommit#exportFqn}), so there is
     * no committed change without an FQN to submit.
     * <p>
     * What this cannot close, by the platform's design:
     * <ul>
     * <li>A failure thrown out of {@code IBmModel.execute} is taken for a rollback, as everywhere in this
     * plugin ({@link BmTransactions#write} records a commit only once {@code execute} has returned). EDT rolls
     * back a task that throws and rethrows its failure; a failure of EDT's own commit step, which follows the
     * task, does not say whether the commit took place, so nothing is exported after it.</li>
     * <li>An accepted export is queued, not written ({@link BmTransactions#forceExportToDisk(IProject, String)}),
     * and the two files are separate save tasks with no order between them: the base tool waits for the queue
     * to drain, it cannot make the two land together.</li>
     * <li>A refused export is reported ({@link EditResult#persisted} is {@code false}), not retried; a later
     * call that finds the owner already Extended does not export it again.</li>
     * </ul>
     *
     * @param model the project's BM model
     * @param address the parsed address
     * @param entries the payload entries
     * @param ext the services an adopted section needs, or {@code null} outside an extension
     * @param exporter queues the export of one changed top object; never {@code null}
     * @return the outcome
     */
    public static EditResult edit(IBmModel model, CommandInterfaceAddress address, List<JsonObject> entries,
        ExtensionWrite ext, Exporter exporter)
    {
        return CommandEdits.edit(model, entries, (tx, e) -> planInTx(tx, address, e, ext),
            (tx, plan) -> staleReason(storedInTx(tx, address), plan),
            (tx, pm, plan) -> applyInTx(tx, pm, address, plan, ext), CommandReadBack::storedState, exporter,
            address.ownerFqn());
    }

    /** Validates and plans a batch against the section as one transaction sees it. */
    @FunctionalInterface
    interface Planner
    {
        PlanResult plan(IBmTransaction tx, List<JsonObject> entries);
    }

    /** Why the write's plan is built on a computed view that lags the stored section, or {@code null}. */
    @FunctionalInterface
    interface Verifier
    {
        String staleReason(IBmTransaction tx, Plan plan);
    }

    /** Applies a plan inside a write transaction and returns what it changed. */
    @FunctionalInterface
    interface Applier
    {
        Applied apply(IBmTransaction tx, IProgressMonitor pm, Plan plan);
    }

    /** Reads what a written command interface stores, in a read transaction after the write. */
    @FunctionalInterface
    interface ReadBack
    {
        JsonObject read(IBmTransaction tx, String writtenFqn, Plan plan);
    }

    /** Thrown inside the write to roll it back when the re-planned batch no longer validates. */
    static final class SectionChangedException
        extends RuntimeException
    {
        private static final long serialVersionUID = 1L;

        SectionChangedException(String message)
        {
            super(message);
        }
    }

    /** The outcome of {@link #ensureConfigurationCommandInterfaces}. */
    public static final class Ensured
    {
        /** Both command interfaces' FQNs - present before or attached now - for the caller to export. */
        public final List<String> fqns;
        /** Why nothing was ensured, or {@code null}. */
        public final String skipped;

        Ensured(List<String> fqns, String skipped)
        {
            this.fqns = Collections.unmodifiableList(fqns);
            this.skipped = skipped;
        }
    }

    /**
     * Ensures the configuration root of {@code tx}'s model has both command interfaces EDT's wizards create,
     * attaching each one that is not registered yet under the platform's external-property FQN - the same two
     * calls EDT's {@code CmiModelUtil} makes. Idempotent. Run it inside a WRITE transaction; the caller
     * force-exports {@link Ensured#fqns}.
     *
     * @param tx the write transaction
     * @return the outcome; skipped, never thrown, while the root is not in the model yet
     */
    public static Ensured ensureConfigurationCommandInterfaces(IBmTransaction tx)
    {
        return CommandInitialization.ensureConfigurationCommandInterfaces(tx, EdtAccess.projects().getTopObjectFqnGenerator());
    }
}
