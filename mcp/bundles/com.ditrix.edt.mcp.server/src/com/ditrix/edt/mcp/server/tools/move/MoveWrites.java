// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.move;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;

import com.ditrix.edt.mcp.server.utils.BoundedRule;
import com.ditrix.edt.mcp.server.utils.BslModuleText;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.ModuleRollback;
import com.ditrix.edt.mcp.server.utils.PublicationAdmission;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.SavedModuleSource;
import com.ditrix.edt.mcp.server.utils.WriteStartGate;

/**
 * A move holds one workspace rule from the final checks through readback and any compensation. Eclipse batches
 * change notifications but does not undo a failed workspace operation. Keep the exact originals until the last
 * verification, and undo only bytes this operation wrote. No editor, BM or disk export is mutated here.
 */
public final class MoveWrites
{
    private static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final String TOO_LARGE = "The module exceeds the 16 MiB limit for a move. Split the module first.";
    private static final String STALE = "The saved module changed. Refresh the project and preview again.";
    private static final String UNVERIFIED = "Cannot verify the module. Refresh the project and preview again.";
    private static final String FAILED = "failed";
    private static final String UNCHANGED = "unchanged";
    private static final String CHANGED = "changed";

    private MoveWrites()
    {
    }

    /** The text, edit offsets, revision and rollback bytes all come from one strict read. */
    public static final class Saved
    {
        private final IFile file;
        private final byte[] bytes;
        private final BslModuleText.OffsetText decoded;

        private Saved(IFile file, byte[] bytes) throws Exception
        {
            this.file = file;
            this.bytes = bytes;
            this.decoded = bytes == null ? new BslModuleText.OffsetText("", 0) : BslModuleText.decodeSnapshot(file, bytes);
        }

        public IFile file() { return file; }
        public boolean exists() { return bytes != null; }
        public int size() { return exists() ? bytes.length : 0; }
        public String text() { return decoded.text(); }
        public int skipped() { return decoded.skipped(); }
        public String hash() { return exists() ? ContentHash.of(text()) : null; }
        public String byteHash() { return exists() ? MetadataClonePlan.bytesHash(bytes) : "absent"; }

        private boolean same(Saved other)
        {
            return Arrays.equals(bytes, other.bytes) && text().equals(other.text());
        }
    }

    public record Change(Saved before, String after)
    {
        public boolean changed() { return !before.text().equals(after); }
    }

    public record Report(IFile file, String status, String contentHash, String detail) { }
    /** A verified edit left on disk takes precedence over any other file whose outcome was not verifiable. */
    public record Result(String error, boolean mutationCommitted, boolean mutationOutcomeUnknown, List<Report> modules)
    {
        public Result
        {
            modules = List.copyOf(modules);
        }

        public Result(String error, boolean mutationCommitted, List<Report> modules)
        {
            this(error, mutationCommitted, false, modules);
        }
    }

    public static Saved read(IFile file) throws Exception
    {
        return read(file, false);
    }

    /** A resolved, empty common module may legitimately have no BSL file yet. */
    public static Saved readTarget(IFile file) throws Exception
    {
        return read(file, true);
    }

    private static Saved read(IFile file, boolean allowAbsent) throws Exception
    {
        var path = MoveWriteAccess.location(file);
        if (allowAbsent && !file.exists())
        {
            return new Saved(file, null);
        }
        if (!file.exists() || !file.isSynchronized(IResource.DEPTH_ZERO))
        {
            throw Refusals.state(STALE);
        }
        if (Files.size(path) > MAX_BYTES)
        {
            throw Refusals.state(TOO_LARGE);
        }
        try (InputStream input = file.getContents(false))
        {
            byte[] raw = input.readNBytes(MAX_BYTES + 1);
            if (raw.length > MAX_BYTES)
            {
                throw Refusals.state(TOO_LARGE);
            }
            return new Saved(file, raw);
        }
    }

    /** A malformed or lossy round trip, even in one file, must stop the whole move before the first write. */
    private static byte[] encode(Change change) throws Exception
    {
        Saved before = change.before();
        byte[] output = BslModuleText.utf8Bytes(change.after(), !before.exists() || before.skipped() != 0);
        if (output.length > MAX_BYTES)
        {
            throw Refusals.state(TOO_LARGE);
        }
        if ((before.exists() && !Arrays.equals(before.bytes, BslModuleText.utf8Bytes(before.text(), before.skipped() != 0)))
            || !change.after().equals(BslModuleText.decodeSnapshot(before.file(), output).text()))
        {
            throw Refusals.state("Cannot preserve the module's encoding. Save it as UTF-8 in EDT and preview again.");
        }
        return output;
    }

    /** Preview uses the same checks as confirmation, including the owner's vendor support. */
    public static String refusal(Change change)
    {
        return check(change, MoveWriteAccess::refusal).report().detail();
    }

    private record Prepared(Change change, Report report, byte[] output)
    {
        @Override
        public boolean equals(Object other)
        {
            return other instanceof Prepared that && Objects.equals(change, that.change)
                && Objects.equals(report, that.report) && Arrays.equals(output, that.output);
        }

        @Override
        public int hashCode()
        {
            return 31 * Objects.hash(change, report) + Arrays.hashCode(output);
        }

        /** Names only the size: the output is a whole module's text. */
        @Override
        public String toString()
        {
            return "Prepared[report=" + report + ", output=" + (output == null ? 0 : output.length) + "]"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
    }

    private static Prepared check(Change change, Function<Change, String> access)
    {
        Saved before = change.before();
        IFile file = before.file();
        String hash = null;
        try
        {
            Saved current = readTarget(file);
            hash = current.hash();
            String issue = before.same(current) ? access.apply(change) : STALE;
            byte[] output = issue == null && change.changed() ? encode(change) : null;
            return new Prepared(change, new Report(file, issue == null ? UNCHANGED : FAILED, hash, issue), output);
        }
        catch (Exception | LinkageError failure)
        {
            String detail = Refusals.messageOf(failure);
            return new Prepared(change, new Report(file, FAILED, hash, detail == null ? UNVERIFIED : detail), null);
        }
    }

    /**
     * Pin the projects against an extension base change until the workspace has finished notifying listeners.
     * Admission never waits. A switch that finished before admission is detected by re-reading the scope under
     * the rule. Only snapshot reads, no settling, builds, UI calls or consent waits, are allowed in the callbacks.
     */
    public static Result apply(List<Change> changes, WriteStartGate gate, MoveScope expected,
        Supplier<MoveScope> resolve, Supplier<String> recheck)
    {
        for (Change change : changes)
        {
            if (!expected.projects().contains(change.before().file().getProject()))
            {
                return new Result("A module is outside the previewed projects. Preview again.", false, List.of());
            }
        }
        List<String> projects = expected.projects().stream().map(IProject::getName).toList();
        try (var held = PublicationAdmission.shared().admit(projects, "move_methods"))
        {
            if (!held.admitted())
            {
                return new Result(PublicationAdmission.refusal(held.reservedBy(), expected.source().getProject().getName()),
                    false, List.of());
            }
            return apply(changes, gate, () -> {
                String stale = recheck.get();
                if (stale != null)
                {
                    return stale;
                }
                return expected.equals(resolve.get()) ? null
                    : "The project scope or metadata changed. Nothing was written. Preview again.";
            }, MoveWriteAccess::refusal, MoveWrites::write);
        }
    }

    @FunctionalInterface
    interface Writer
    {
        void write(Saved before, byte[] output) throws CoreException;
    }

    static void write(Saved before, byte[] output) throws CoreException
    {
        var stream = new ByteArrayInputStream(output);
        if (before.exists())
        {
            before.file().setContents(stream, IResource.KEEP_HISTORY, new NullProgressMonitor());
        }
        else
        {
            before.file().create(stream, false, new NullProgressMonitor());
        }
    }

    static Result apply(List<Change> changes, WriteStartGate gate, Supplier<String> recheck,
        Function<Change, String> access, Writer writer)
    {
        if (changes.isEmpty())
        {
            return new Result(null, false, List.of());
        }
        var workspace = changes.get(0).before().file().getWorkspace();
        var rule = workspace.getRoot();
        Result[] answer = new Result[1];
        try
        {
            boolean ran = BoundedRule.run(workspace, rule, gate,
                monitor -> answer[0] = underRule(changes, gate, recheck, access, writer));
            if (!ran || answer[0] == null)
            {
                return new Result(gate.refusalMessage("move_methods", "the workspace", rule), false, List.of());
            }
            return answer[0];
        }
        catch (CoreException | RuntimeException | LinkageError failure)
        {
            // Notification of a finished operation may itself have failed. Never invite an unsafe replay.
            if (answer[0] != null && answer[0].error() != null)
            {
                return answer[0];
            }
            boolean committed = answer[0] != null && answer[0].mutationCommitted();
            boolean unknown = answer[0] == null && gate.entered();
            return new Result(committed || unknown ? "Workspace completion failed. Check the saved modules before retrying."
                : "Workspace operation failed. Refresh the project and preview again.", committed, unknown,
                answer[0] == null ? List.of() : answer[0].modules());
        }
    }

    private static Result underRule(List<Change> changes, WriteStartGate gate, Supplier<String> recheck,
        Function<Change, String> access, Writer writer)
    {
        List<Report> reports = new ArrayList<>();
        List<Prepared> plan = new ArrayList<>();
        Set<IFile> seen = new HashSet<>();
        List<String> refused = new ArrayList<>();
        var monitor = gate.monitor();
        for (Change change : changes)
        {
            if (monitor.isCanceled())
            {
                return cancelled(reports);
            }
            Prepared prepared = check(change, access);
            plan.add(prepared);
            Report report = prepared.report();
            if (!seen.add(report.file()))
            {
                report = new Report(report.file(), FAILED, report.contentHash(), "Duplicate module in the move.");
            }
            if (report.detail() != null)
            {
                // Every failed module has its own row. Do not duplicate long lists of names and vendor
                // diagnostics in the error summary if a project became locked after the preview.
                refused.add(MoveInventory.label(report.file()));
                if (report.detail().length() > 80 && refused.size() > 4)
                {
                    report = new Report(report.file(), FAILED, report.contentHash(),
                        "Could not verify edit rights or module state. Preview again for details.");
                }
            }
            reports.add(report);
        }
        if (!refused.isEmpty())
        {
            String names = refused.size() <= 4 ? String.join(", ", refused)
                : "the " + refused.size() + " failed modules in the report";
            return new Result("Nothing was written. Check " + names
                + " and preview again.", false, reports);
        }
        String stale;
        try
        {
            stale = recheck.get();
        }
        catch (RuntimeException failure)
        {
            String reason = Refusals.messageOf(failure);
            stale = reason == null ? "Cannot verify the project scope. Refresh and preview again." : reason;
        }
        if (stale != null)
        {
            return new Result(stale, false, reports);
        }
        if (changes.stream().noneMatch(Change::changed))
        {
            return new Result(null, false, reports);
        }
        if (!gate.enter())
        {
            return cancelled(reports);
        }
        return commit(plan, writer, reports);
    }

    private static Result cancelled(List<Report> reports)
    {
        return new Result("The move was cancelled or timed out before writing. Preview again.", false, reports);
    }

    private record Attempt(int index, Saved before, byte[] output)
    {
        @Override
        public boolean equals(Object other)
        {
            return other instanceof Attempt that && index == that.index
                && Objects.equals(before, that.before) && Arrays.equals(output, that.output);
        }

        @Override
        public int hashCode()
        {
            return 31 * Objects.hash(index, before) + Arrays.hashCode(output);
        }

        /** Names only the size: the output is a whole module's text. */
        @Override
        public String toString()
        {
            return "Attempt[index=" + index + ", output=" + (output == null ? 0 : output.length) + "]"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
    }

    private static Result commit(List<Prepared> plan, Writer writer, List<Report> reports)
    {
        List<Attempt> attempts = new ArrayList<>();
        int index = 0;
        try
        {
            for (; index < plan.size(); index++)
            {
                Prepared edit = plan.get(index);
                if (edit.change().changed())
                {
                    writeOne(index, edit, writer, attempts);
                }
            }
            // An external writer need not hold a workspace rule. Recheck even the earlier files at the end.
            for (index = 0; index < plan.size(); index++)
            {
                Prepared edit = plan.get(index);
                Change change = edit.change();
                Saved current = readTarget(change.before().file());
                if (change.changed())
                {
                    requireOutput(current, edit.output(), change.after());
                    reports.set(index, new Report(current.file(), CHANGED, current.hash(), null));
                }
                else if (!change.before().same(current))
                {
                    throw Refusals.state(STALE);
                }
            }
            return new Result(null, true, reports);
        }
        catch (Exception | LinkageError failure)
        {
            return compensate(plan.get(index).change().before(), index, attempts, reports);
        }
    }

    private static void writeOne(int index, Prepared edit, Writer writer, List<Attempt> attempts) throws Exception
    {
        Change change = edit.change();
        Saved before = change.before();
        IFile file = before.file();
        byte[] output = edit.output();
        if (!before.same(readTarget(file)) || SavedModuleSource.dirtyForWrite(file))
        {
            throw Refusals.state(STALE);
        }
        Attempt attempt = new Attempt(index, before, output);
        // An existing file may be saved before setContents throws. A failed create, conversely, may be the
        // platform refusing an identical file that somebody else created. Never claim it for deletion.
        if (before.exists())
        {
            attempts.add(attempt);
        }
        writer.write(before, output);
        if (!before.exists())
        {
            attempts.add(attempt);
        }
        requireOutput(read(file), output, change.after());
    }

    private static void requireOutput(Saved current, byte[] output, String text)
    {
        if (!Arrays.equals(current.bytes, output) || !current.text().equals(text))
        {
            throw Refusals.state(STALE);
        }
    }

    private static Result compensate(Saved failed, int index, List<Attempt> attempts, List<Report> reports)
    {
        boolean interrupted = Thread.interrupted();
        boolean remaining = false;
        try
        {
            boolean attempted = false;
            for (int i = attempts.size() - 1; i >= 0; i--)
            {
                Attempt attempt = attempts.get(i);
                attempted |= attempt.index() == index;
                Undo result = undo(attempt, attempt.index() == index);
                reports.set(attempt.index(), result.report());
                remaining |= !result.restored();
            }
            if (!attempted)
            {
                Saved current = inspect(failed.file());
                reports.set(index, new Report(failed.file(), FAILED, current == null ? null : current.hash(),
                    "The module changed or its write could not be verified."));
                remaining |= current == null || !failed.same(current);
            }
        }
        finally
        {
            if (interrupted)
            {
                Thread.currentThread().interrupt();
            }
        }
        String message = remaining ? " Some modules could not be restored. Check the module report before retrying."
            : " No edits remain. Preview again.";
        boolean committed = reports.stream().anyMatch(report -> CHANGED.equals(report.status()));
        return new Result("The move failed at " + MoveInventory.label(failed.file()) + "." + message, committed,
            remaining && !committed, reports);
    }

    private static Saved inspect(IFile file)
    {
        try
        {
            return readTarget(file);
        }
        catch (Exception | LinkageError e)
        {
            return null;
        }
    }

    private record Undo(Report report, boolean restored) { }

    private static Undo undo(Attempt attempt, boolean failedHere)
    {
        Saved before = attempt.before();
        IFile file = before.file();
        Saved current = inspect(file);
        if (current != null && Arrays.equals(current.bytes, attempt.output()))
        {
            ModuleRollback.Snapshot snapshot = before.exists()
                ? ModuleRollback.Snapshot.existing(before.bytes, before.hash(), attempt.output())
                : ModuleRollback.Snapshot.created(attempt.output());
            try
            {
                ModuleRollback.Outcome outcome = ModuleRollback.restoreUnderRootRule(snapshot, file, MAX_BYTES);
                current = inspect(file);
                if (outcome.kind() != ModuleRollback.Kind.DONE && current == null)
                {
                    return new Undo(new Report(file, FAILED, null, "Rollback could not be verified in EDT."), false);
                }
            }
            catch (RuntimeException | LinkageError failure)
            {
                // Continue compensating the other modules even if one of the platform calls failed.
                current = inspect(file);
            }
        }
        if (current != null && before.same(current))
        {
            return new Undo(new Report(file, failedHere ? FAILED : UNCHANGED, current.hash(), "Original state verified."), true);
        }
        boolean ourBytes = current != null && Arrays.equals(current.bytes, attempt.output());
        return new Undo(new Report(file, ourBytes ? CHANGED : FAILED, current == null ? null : current.hash(),
            ourBytes ? "Rollback failed. This edit remains."
                : "The module changed or could not be verified. Inspect it in EDT."), false);
    }
}
