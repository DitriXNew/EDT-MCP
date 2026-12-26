/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceRuleFactory;
import org.eclipse.core.resources.IResourceStatus;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ICoreRunnable;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.MultiRule;
import org.eclipse.swt.widgets.Display;

/**
 * Undoes ONE module write of {@code write_module_source} (issue #1067, {@code rejectOnNewMarkers}): the exact
 * inverse of that write, and only while the file still holds, byte for byte, what the write put there.
 * <p>
 * <b>Invariant.</b> The restored bytes are the raw bytes the file held right before the write (read under the same
 * modify rule, in the same operation), not text rebuilt from lines. Under the file's rule the rollback first
 * refreshes the file from the disk when it is out of sync (something saved or touched it outside the resource
 * API), then proves that the file exists, is in sync and holds exactly the bytes the write left. The identity of
 * "what the write left" is the digest of the written BYTES - not the text and not the modification stamp: a save
 * of the same text in other bytes (another line separator, a BOM added or dropped) is somebody else's save and
 * refuses the rollback like any other. It then writes without {@code FORCE} (the platform itself refuses an
 * out-of-sync file) and with {@code KEEP_HISTORY} (the rejected text stays in the local history), and reads the
 * bytes back. A new file is deleted the same way ({@link EmptyModuleRemoval#remove}: no {@code FORCE},
 * {@code KEEP_HISTORY}), then the folders this call created, bottom up, only when empty.
 * <p>
 * Whatever goes wrong with the attribution of markers can therefore cost at most the write's own bytes - never
 * anything somebody else saved. Waits only for the rule, bounded (#1352), and never runs on the SWT thread.
 */
public final class ModuleRollback
{
    /** Why a rollback was refused: nothing was touched. */
    public enum Reason
    {
        /** The module does not hold the bytes the write left: it was saved again, even if with the same text. */
        MODULE_CHANGED("moduleChanged"), //$NON-NLS-1$
        /** The file is out of sync with the disk and stays so after a refresh. */
        OUT_OF_SYNC("outOfSync"), //$NON-NLS-1$
        /** The file is gone. */
        MODULE_MISSING("moduleMissing"), //$NON-NLS-1$
        /** The workspace lock on the module was not free in time: the rollback was not attempted and never runs. */
        WORKSPACE_BUSY("workspaceBusy"), //$NON-NLS-1$
        /** The rollback was attempted and failed: the content is unknown. */
        FAILED("failed"); //$NON-NLS-1$

        private final String wire;

        Reason(String wire)
        {
            this.wire = wire;
        }

        /** @return the value published in {@code rollbackReason} */
        public String wire()
        {
            return wire;
        }
    }

    /** How a rollback ended. */
    public enum Kind
    {
        /** The module is back to its bytes before the write (a new file is gone), proven by reading it back. */
        DONE,
        /** Refused before anything was written: the module is as the write left it (or changed by someone else). */
        REFUSED,
        /** Attempted and failed: what the module holds is unknown. */
        FAILED
    }

    /** What {@link #restore} did. */
    public static final class Outcome
    {
        private final Kind kind;
        private final Reason reason;
        private final String detail;
        private final List<String> leftFolders;

        private Outcome(Kind kind, Reason reason, String detail, List<String> leftFolders)
        {
            this.kind = kind;
            this.reason = reason;
            this.detail = detail;
            this.leftFolders = leftFolders;
        }

        /** @return the outcome, for the callers and tests that need to script one */
        public static Outcome done(List<String> leftFolders)
        {
            return new Outcome(Kind.DONE, null, null, leftFolders);
        }

        /** @return the outcome, for the callers and tests that need to script one */
        public static Outcome refused(Reason reason)
        {
            return new Outcome(Kind.REFUSED, reason, null, Collections.<String> emptyList());
        }

        /**
         * The rollback never started: its rule was not free in time (#1352).
         *
         * @param detail who held the rule, for the answer
         * @return the outcome
         */
        public static Outcome busy(String detail)
        {
            return new Outcome(Kind.REFUSED, Reason.WORKSPACE_BUSY, detail, Collections.<String> emptyList());
        }

        /** @return the outcome, for the callers and tests that need to script one */
        public static Outcome failed(String detail)
        {
            return new Outcome(Kind.FAILED, Reason.FAILED, detail, Collections.<String> emptyList());
        }

        /** @return how it ended */
        public Kind kind()
        {
            return kind;
        }

        /** @return why it was refused, {@link Reason#FAILED} when it failed; {@code null} when done */
        public Reason reason()
        {
            return reason;
        }

        /** @return what went wrong when it failed, or why it never started; {@code null} otherwise */
        public String detail()
        {
            return detail;
        }

        /** @return the folders this call had created that could not be removed after a new file was deleted */
        public List<String> leftFolders()
        {
            return leftFolders;
        }
    }

    /**
     * What the write left behind: the facts the rollback is checked against.
     */
    public static final class Snapshot
    {
        private final byte[] beforeBytes;
        private final String beforeHash;
        /** The digest of the exact bytes the write handed to the workspace: what the file must still hold. */
        private final byte[] writtenDigest;
        private final boolean newFile;

        private Snapshot(byte[] beforeBytes, String beforeHash, byte[] writtenDigest, boolean newFile)
        {
            this.beforeBytes = beforeBytes;
            this.beforeHash = beforeHash;
            this.writtenDigest = writtenDigest;
            this.newFile = newFile;
        }

        /**
         * The write of an existing file.
         *
         * @param beforeBytes the raw bytes the write replaced
         * @param beforeHash the {@code contentHash} of those bytes decoded as {@code read_module_source} does
         * @param writtenBytes the exact bytes the write handed to the workspace; only their digest is kept
         * @return the snapshot
         */
        public static Snapshot existing(byte[] beforeBytes, String beforeHash, byte[] writtenBytes)
        {
            return new Snapshot(beforeBytes.clone(), beforeHash, digest(writtenBytes), false);
        }

        /**
         * The write that created the file.
         *
         * @param writtenBytes the exact bytes the write handed to the workspace; only their digest is kept
         * @return the snapshot
         */
        public static Snapshot created(byte[] writtenBytes)
        {
            return new Snapshot(null, null, digest(writtenBytes), true);
        }

        /** Whether these are, byte for byte, what the write left. */
        private boolean wrote(byte[] bytes)
        {
            return Arrays.equals(writtenDigest, digest(bytes));
        }

        /** @return whether the write created the file */
        public boolean isNewFile()
        {
            return newFile;
        }

        /** @return the {@code contentHash} of the text before the write; {@code null} for a new file */
        public String beforeHash()
        {
            return beforeHash;
        }

        /** The SHA-256 of the bytes: the identity of a file's exact content. */
        private static byte[] digest(byte[] bytes)
        {
            try
            {
                return MessageDigest.getInstance("SHA-256").digest(bytes); //$NON-NLS-1$
            }
            catch (NoSuchAlgorithmException e)
            {
                // SHA-256 is mandated on every conformant JRE, so this cannot happen.
                throw new IllegalStateException("SHA-256 algorithm not available", e); //$NON-NLS-1$
            }
        }
    }

    /** The rule wait gave up before the rollback started; it never runs later (#1352). */
    public static final class RuleBusy extends Exception
    {
        private static final long serialVersionUID = 1L;

        /** @param message who held the rule */
        public RuleBusy(String message)
        {
            super(message);
        }
    }

    /** A step that may fail. */
    @FunctionalInterface
    public interface Step
    {
        /** @throws Exception when the step fails */
        void run() throws Exception; // NOSONAR test seam over platform calls that throw unrelated checked exceptions
    }

    /** Decodes the raw bytes of the module the way {@code read_module_source} does. */
    @FunctionalInterface
    public interface Decoder
    {
        /**
         * @param raw the raw bytes
         * @return the text
         * @throws Exception when they cannot be decoded
         */
        String decode(byte[] raw) throws Exception; // NOSONAR test seam over platform calls that throw unrelated checked exceptions
    }

    /**
     * The platform calls of one rollback, behind a seam so the logic is tested without a workspace. An
     * implementation is made for one module file.
     */
    public interface Target
    {
        /** @return whether the call is on the SWT thread, where the rollback must not run */
        boolean onUiThread();

        /**
         * Runs the body inside ONE workspace operation holding the scheduling rule that covers the file (and, for a
         * new file, its created folders). Every check and every write of the rollback happens in it.
         *
         * @param body the body
         * @throws RuleBusy when the wait for the rule gave up: the body never runs
         * @throws Exception what the body or the operation threw
         */
        void runUnder(Step body) throws Exception; // NOSONAR test seam over platform calls that throw unrelated checked exceptions

        /** @return whether the file exists */
        boolean exists();

        /** @return whether the file is in sync with the disk */
        boolean isSynchronized();

        /**
         * Refreshes the file from the disk ({@code DEPTH_ZERO}). Called only inside {@link #runUnder}.
         *
         * @throws Exception when the refresh fails
         */
        void refresh() throws Exception; // NOSONAR test seam over platform calls that throw unrelated checked exceptions

        /**
         * The file's raw bytes as the workspace holds them, read without force: the platform refuses a file that
         * is out of sync, so a state the workspace has not seen is never vouched for.
         *
         * @return the bytes
         * @throws Exception when they cannot be read
         */
        byte[] readBytes() throws Exception; // NOSONAR test seam over platform calls that throw unrelated checked exceptions

        /**
         * Writes the bytes into the existing file without {@code FORCE}, keeping the local history.
         *
         * @param bytes the bytes
         * @throws Exception when the write fails
         */
        void writeBytes(byte[] bytes) throws Exception; // NOSONAR test seam over platform calls that throw unrelated checked exceptions

        /**
         * Deletes the file without {@code FORCE}, keeping the local history.
         *
         * @throws Exception when the deletion fails
         */
        void deleteFile() throws Exception; // NOSONAR test seam over platform calls that throw unrelated checked exceptions

        /**
         * @param failure what a read, a write or a deletion threw
         * @return whether the platform refused because the file is out of sync (it touched nothing)
         */
        boolean isOutOfSync(Exception failure);

        /** @return the folders the write created, deepest first (empty unless it created the file) */
        List<String> createdFolders();

        /**
         * Removes a created folder, only when it exists and has no members.
         *
         * @param folder one of {@link #createdFolders()}
         * @return whether the folder is gone (it was removed, or had been already)
         */
        boolean deleteFolderIfEmpty(String folder);
    }

    private ModuleRollback()
    {
        // Utility class
    }

    /**
     * The bytes to restore, verified against the text the write was planned from.
     *
     * @param raw the raw bytes read from the file right before the write, or {@code null} when they could not be
     *        read
     * @param planReadHash the {@code contentHash} of the text the write's plan was built from
     * @param decoder decodes bytes as {@code read_module_source} does
     * @return {@code raw} when it decodes to the planned text, else {@code null}: the file changed between the
     *         two reads (a write from outside Eclipse), so what the plan was built from is not what would be
     *         restored
     */
    public static byte[] verifiedBefore(byte[] raw, String planReadHash, Decoder decoder)
    {
        if (raw == null || planReadHash == null)
        {
            return null; // NOSONAR null = no rollback offered, distinct from an empty file
        }
        try
        {
            return planReadHash.equals(ContentHash.of(decoder.decode(raw))) ? raw : null;
        }
        catch (Exception e)
        {
            return null; // NOSONAR null = no rollback offered, distinct from an empty file
        }
    }

    /**
     * Undoes the write. Never throws.
     *
     * @param snapshot what the write left
     * @param target the platform calls for the file
     * @return how it ended
     */
    public static Outcome restore(Snapshot snapshot, Target target)
    {
        try
        {
            if (target.onUiThread())
            {
                return Outcome.failed("the rollback must not run on the UI thread; nothing was attempted"); //$NON-NLS-1$
            }
            Outcome[] result = new Outcome[1];
            target.runUnder(() -> result[0] = restoreLocked(snapshot, target));
            return result[0] == null ? Outcome.failed("the rollback did not run") : result[0]; //$NON-NLS-1$
        }
        catch (RuleBusy e)
        {
            return Outcome.busy(e.getMessage());
        }
        catch (Exception e)
        {
            return Outcome.failed(describe(e));
        }
    }

    /**
     * Compensation inside a batch that already holds the workspace root rule. Stay in that operation even if
     * the worker is interrupted, without another wait or cancellation gate between the write and its inverse.
     * The caller is responsible for checking the resource's physical location before calling this method.
     */
    public static Outcome restoreUnderRootRule(Snapshot snapshot, IFile file, int maximumBytes)
    {
        ISchedulingRule held = Job.getJobManager().currentRule();
        if (held == null || !held.contains(file.getWorkspace().getRoot())
            || !WorkspacePaths.physicallyInside(file.getProject(), file))
        {
            return Outcome.failed("The workspace rule or module location could not be verified.");
        }
        return restoreLocked(snapshot, new PlatformTarget(file, List.of(),
            WriteStartGate.within(BoundedRule.RULE_WAIT_MS), Math.addExact(maximumBytes, 1)));
    }

    private static Outcome restoreLocked(Snapshot snapshot, Target target)
    {
        try
        {
            // The file may be out of sync with the disk and still hold exactly what the write left (something
            // saved or touched it outside the resource API): take the disk state first, then decide by the bytes.
            if (!target.isSynchronized())
            {
                target.refresh();
            }
            if (!target.exists())
            {
                return Outcome.refused(Reason.MODULE_MISSING);
            }
            if (!target.isSynchronized())
            {
                return Outcome.refused(Reason.OUT_OF_SYNC);
            }
            // The exact bytes, not the text: the same text in other bytes is somebody else's save.
            if (!snapshot.wrote(target.readBytes()))
            {
                return Outcome.refused(Reason.MODULE_CHANGED);
            }
        }
        catch (Exception e)
        {
            if (target.isOutOfSync(e))
            {
                return Outcome.refused(Reason.OUT_OF_SYNC);
            }
            return Outcome.failed("the module could not be checked before the rollback: " + describe(e)); //$NON-NLS-1$
        }
        return snapshot.newFile ? removeCreated(snapshot, target) : restoreBytes(snapshot, target);
    }

    private static Outcome restoreBytes(Snapshot snapshot, Target target)
    {
        try
        {
            target.writeBytes(snapshot.beforeBytes);
        }
        catch (Exception e)
        {
            return target.isOutOfSync(e) ? Outcome.refused(Reason.OUT_OF_SYNC) : Outcome.failed(describe(e));
        }
        try
        {
            if (!target.exists() || !Arrays.equals(snapshot.beforeBytes, target.readBytes()))
            {
                return Outcome.failed("the module does not hold its previous content after the rollback"); //$NON-NLS-1$
            }
        }
        catch (Exception e)
        {
            return Outcome.failed("the module could not be read back after the rollback: " + describe(e)); //$NON-NLS-1$
        }
        return Outcome.done(Collections.<String> emptyList());
    }

    private static Outcome removeCreated(Snapshot snapshot, Target target)
    {
        try
        {
            target.deleteFile();
        }
        catch (Exception e)
        {
            // The platform answers a deletion it refused with a checked failure; when that left the file exactly as
            // the write did, nothing was touched. An unchecked failure is no answer of the platform (a scheduling
            // rule that does not cover the deletion, a broken contract): it is reported as it is, never as "out of
            // sync".
            if (target.isOutOfSync(e) || (!(e instanceof RuntimeException) && untouched(snapshot, target)))
            {
                return Outcome.refused(Reason.OUT_OF_SYNC);
            }
            return Outcome.failed(describe(e));
        }
        if (target.exists())
        {
            return Outcome.failed("the new module is still there after the rollback"); //$NON-NLS-1$
        }
        List<String> left = new ArrayList<>();
        for (String folder : target.createdFolders())
        {
            boolean gone;
            try
            {
                gone = target.deleteFolderIfEmpty(folder);
            }
            catch (RuntimeException e)
            {
                gone = false;
            }
            if (!gone)
            {
                left.add(folder);
            }
        }
        return Outcome.done(left);
    }

    /** Whether a failed deletion left the file exactly as the write did. */
    private static boolean untouched(Snapshot snapshot, Target target)
    {
        try
        {
            return target.exists() && snapshot.wrote(target.readBytes());
        }
        catch (Exception e)
        {
            return false;
        }
    }

    private static String describe(Throwable failure)
    {
        String message = failure.getMessage();
        return message == null || message.isBlank() ? failure.getClass().getSimpleName() : message;
    }

    /**
     * The platform target of one module file.
     *
     * @param file the module file
     * @param createdFolders the folders the write created for a new file, deepest first; empty otherwise
     * @return the target
     */
    public static Target platform(IFile file, List<IFolder> createdFolders)
    {
        return platform(file, createdFolders, WriteStartGate.within(BoundedRule.RULE_WAIT_MS));
    }

    /**
     * {@link #platform(IFile, List)} with the gate that bounds the wait for the rollback's rule (#1352).
     *
     * @param gate bounds the wait and admits the rollback once; given up first, it never runs
     * @return the target
     */
    public static Target platform(IFile file, List<IFolder> createdFolders, WriteStartGate gate)
    {
        return new PlatformTarget(file, createdFolders, gate, Integer.MAX_VALUE);
    }

    /**
     * The scheduling rules one rollback needs, to be combined: it may rewrite the file ({@code modifyRule}), delete
     * it ({@code deleteRule} - {@code IFile.delete} is not covered by the modify rule) or delete the folders the
     * write created, and refresh an out-of-sync file.
     *
     * @param rules the workspace's rule factory
     * @param file the module file
     * @param createdFolders the folders the write created, deepest first; empty when it created none
     * @return the rules: without created folders the modify and the delete rule of the file; with them the delete
     *         rule of the topmost created folder, which covers the file and every folder below it; and always the
     *         refresh rule of the file
     */
    static ISchedulingRule[] rollbackRules(IResourceRuleFactory rules, IFile file, List<IFolder> createdFolders)
    {
        if (createdFolders.isEmpty())
        {
            return new ISchedulingRule[] { rules.modifyRule(file), rules.deleteRule(file), rules.refreshRule(file) };
        }
        return new ISchedulingRule[] { rules.deleteRule(createdFolders.get(createdFolders.size() - 1)),
            rules.refreshRule(file) };
    }

    /** The workspace operation and the resource calls. */
    private static final class PlatformTarget implements Target
    {
        private final IFile file;
        private final List<IFolder> folders;
        private final WriteStartGate gate;
        private final int readLimit;

        PlatformTarget(IFile file, List<IFolder> folders, WriteStartGate gate, int readLimit)
        {
            this.file = file;
            this.folders = new ArrayList<>(folders);
            this.gate = gate;
            this.readLimit = readLimit;
        }

        @Override
        public boolean onUiThread()
        {
            return Display.getCurrent() != null;
        }

        @Override
        public void runUnder(Step body) throws Exception
        {
            IWorkspace workspace = file.getWorkspace();
            // The refresh of an out-of-sync file runs under the same rule.
            ISchedulingRule rule = MultiRule.combine(rollbackRules(workspace.getRuleFactory(), file, folders));
            Exception[] failure = new Exception[1];
            boolean[] ran = new boolean[1];
            ICoreRunnable operation = monitor -> {
                if (!gate.enter())
                {
                    return;
                }
                ran[0] = true;
                try
                {
                    body.run();
                }
                catch (Exception e)
                {
                    failure[0] = e;
                }
            };
            BoundedRule.run(workspace, rule, gate, operation);
            if (!ran[0])
            {
                throw new RuleBusy(gate.lockNotFree(String.valueOf(file.getFullPath()), rule));
            }
            if (failure[0] != null)
            {
                throw failure[0];
            }
        }

        @Override
        public boolean exists()
        {
            return file.exists();
        }

        @Override
        public boolean isSynchronized()
        {
            return file.isSynchronized(IResource.DEPTH_ZERO);
        }

        @Override
        public void refresh() throws Exception
        {
            file.refreshLocal(IResource.DEPTH_ZERO, new NullProgressMonitor());
        }

        @Override
        public byte[] readBytes() throws Exception
        {
            // Without force, and with no fallback to the path on disk: a file the workspace is out of sync with is
            // refused by the platform, never read past.
            try (InputStream in = file.getContents(false))
            {
                return readLimit == Integer.MAX_VALUE ? in.readAllBytes() : in.readNBytes(readLimit);
            }
        }

        @Override
        public void writeBytes(byte[] bytes) throws Exception
        {
            // No FORCE: the platform refuses a file that is out of sync. KEEP_HISTORY keeps the rejected text.
            file.setContents(new ByteArrayInputStream(bytes), IResource.KEEP_HISTORY, new NullProgressMonitor());
        }

        @Override
        public void deleteFile() throws Exception
        {
            // Like EmptyModuleRemoval: the workspace, not the path on disk; no FORCE; keep the local history.
            file.delete(IResource.KEEP_HISTORY, new NullProgressMonitor());
        }

        @Override
        public boolean isOutOfSync(Exception failure)
        {
            return failure instanceof CoreException && outOfSync(((CoreException) failure).getStatus());
        }

        private static boolean outOfSync(IStatus status)
        {
            if (status == null)
            {
                return false;
            }
            if (status.getCode() == IResourceStatus.OUT_OF_SYNC_LOCAL)
            {
                return true;
            }
            for (IStatus child : status.getChildren())
            {
                if (outOfSync(child))
                {
                    return true;
                }
            }
            return false;
        }

        @Override
        public List<String> createdFolders()
        {
            List<String> names = new ArrayList<>();
            for (IFolder folder : folders)
            {
                names.add(folder.getProjectRelativePath().toString());
            }
            return names;
        }

        @Override
        public boolean deleteFolderIfEmpty(String name)
        {
            for (IFolder folder : folders)
            {
                if (!folder.getProjectRelativePath().toString().equals(name))
                {
                    continue;
                }
                try
                {
                    if (!folder.exists())
                    {
                        return true;
                    }
                    if (folder.members().length != 0)
                    {
                        return false;
                    }
                    folder.delete(IResource.KEEP_HISTORY, new NullProgressMonitor());
                    return !folder.exists();
                }
                catch (CoreException e)
                {
                    return false;
                }
            }
            return true;
        }
    }
}
