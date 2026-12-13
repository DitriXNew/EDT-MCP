/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.prefs.InvalidPreferencesFormatException;

import com._1c.g5.v8.dt.compare.core.ComparisonProcessHandle;
import com._1c.g5.v8.dt.compare.settings.model.RestoredMergeSettings;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonEngine.Backend;

/** Checks and privately snapshots the addressed entry before EDT restores merge settings. */
public final class MergeRulesSnapshot
{
    private MergeRulesSnapshot()
    {
    }

    /**
     * What EDT writes in the ancestor's place when it names a comparison that has no ancestor.
     * <p>
     * The platform's own literal, not a stand-in of ours: {@code getComparisonSessionStringId}
     * formats {@code NONE} into the third slot for a two-way comparison, so an id built any other
     * way would not be the one a saved archive was named after.
     */
    private static final String TWO_WAY_ANCESTOR_ID = "NONE"; //$NON-NLS-1$

    static RestoredMergeSettings restoreMergeSettings(Backend backend, SnapshotIo snapshotIo,
        ComparisonProcessHandle handle, String fileName)
    {
        ZipSnapshot snapshot = snapshotOfZip(handle, fileName, snapshotIo);
        try
        {
            if (snapshot.refusal != null)
            {
                throw new IllegalStateException(snapshot.refusal);
            }
            return backend.restoreMergeSettings(handle,
                snapshot.file == null ? fileName : snapshot.file.toString());
        }
        catch (IOException | InvalidPreferencesFormatException e)
        {
            throw new IllegalStateException("Could not read the merge-rules file '" + fileName //$NON-NLS-1$
                + "': " //$NON-NLS-1$
                + aboutTheCallersFile(ComparisonFailures.describe(e), fileName, snapshot.file),
                e);
        }
        finally
        {
            discard(snapshot.file);
        }
    }

    /**
     * The private one-entry copy a launch reads from, or the reason there is none.
     *
     * <h2>Three states, and the third is why this is not a {@link Path}</h2>
     * <ul>
     *   <li>A {@link #file} - the entry this comparison restores from, alone in an archive of its
     *       own. The platform reads this and nothing else.</li>
     *   <li>Neither field - nothing was snapshotted and nothing is claimed: the caller's path is
     *       not a zip, or is a zip this process could not open or read WHEN IT FIRST TRIED. The
     *       caller's own path goes to the platform, exactly as it did before snapshots existed.
     *       "When it first tried" is the whole of it: this state belongs to a source that was
     *       never established, and stops being available the moment one was.</li>
     *   <li>A {@link #refusal} - the archive was read and the launch must not proceed: it holds no
     *       entry for this comparison, no private copy could be created for it, or the copy of
     *       its entry failed. All three are conclusions drawn from something that WAS read, which
     *       is what separates them from the state above.</li>
     * </ul>
     */
    private static final class ZipSnapshot
    {
        /** The private one-entry archive, or {@code null} when none was taken. */
        private final Path file;

        /** Why the launch must not proceed, or {@code null} when nothing was disproved. */
        private final String refusal;

        private ZipSnapshot(Path file, String refusal)
        {
            this.file = file;
            this.refusal = refusal;
        }

        /** @return the state that claims nothing: no copy, no refusal */
        static ZipSnapshot none()
        {
            return new ZipSnapshot(null, null);
        }

        /**
         * @param file the private one-entry archive
         * @return the state a launch reads from
         */
        static ZipSnapshot of(Path file)
        {
            return new ZipSnapshot(file, null);
        }

        /**
         * @param refusal what was refused and why
         * @return the state that stops the launch
         */
        static ZipSnapshot refused(String refusal)
        {
            return new ZipSnapshot(null, refusal);
        }
    }

    /**
     * Copies the ONE entry this comparison restores from into a private temporary, so that what is
     * CHECKED and what the platform RESTORES are one file rather than one path read twice.
     * <p>
     * The temporary keeps the {@code .zip} extension because the platform asserts on it, and
     * carries nothing else of the caller's path - see {@link #restoreMergeSettings} for the
     * measurement that says nothing else is read from it. It holds one entry under the source's own
     * name, which is what makes it the same archive as far as EDT's lookup is concerned and what
     * makes its size proportional to what is actually read.
     * <p>
     * <b>The three answers are not interchangeable.</b> Nothing to snapshot (not a zip) and nothing
     * READ (an archive that could not be opened) both answer {@link ZipSnapshot#none()}, which
     * claims nothing and leaves the caller's own path to the platform. An archive that WAS read and
     * either holds nothing for this comparison or holds an entry that could not be copied answers
     * {@link ZipSnapshot#refused}: the first is the silent no-op this check exists against, and the
     * second is this server unable to keep the promise the copy makes - and falling back there
     * would restore from an archive nothing checked.
     * <p>
     * <b>The rule the branches below follow, in one sentence: the PROBE is the line - until it has
     * accepted the archive an unreadable source has established nothing and is left to the
     * platform, and once it has, every failure to snapshot that archive refuses and names what
     * happened.</b> The line is the probe and not the temporary's creation, because what separates
     * the two answers is whether anything was READ, and the probe is the first statement that
     * reads.
     *
     * <h2>The SOURCE is read before the temporary is made, so the answer follows the evidence</h2>
     * The temporary used to be created first, and the copy - the first statement that touched
     * the source at all - ran after it. A temp area with no room therefore answered
     * {@link ZipSnapshot#refused} for an archive this process had never tried to open: when
     * that archive was itself missing or corrupt the honest answer was
     * {@link ZipSnapshot#none()}, and the caller got a refusal decided by which statement
     * happened to run first rather than by anything read. The distinction above is the whole
     * point of this method, so it is not left to statement order: the source is read FIRST,
     * and only an archive that opened and holds this comparison's entry ever causes a
     * temporary to exist.
     * <p>
     * That costs one extra open of the source on the way through. It is the cheap half of the
     * work - the walk reads the central directory {@code ZipFile} has already validated on
     * open and stops at the first match, while the entry itself is still inflated exactly
     * once, by the copy - and it buys an archive that holds nothing for this comparison a
     * refusal with no temporary created for it at all.
     * <p>
     * The probe does not decide the outcome, and deliberately so: what the archive holds is
     * read off the COPY, so a file replaced between the two opens is still caught by the check
     * below rather than by the probe's stale answer. The probe answers one question only -
     * whether the source could be read.
     *
     * @param handle the comparison, whose three project names name the entry
     * @param fileName the caller's path
     * @return the snapshot, the refusal, or neither
     */
    private static ZipSnapshot snapshotOfZip(ComparisonProcessHandle handle, String fileName,
        SnapshotIo snapshotIo)
    {
        if (handle == null || fileName == null)
        {
            return ZipSnapshot.none();
        }
        Path path;
        try
        {
            path = Paths.get(fileName);
        }
        catch (InvalidPathException e)
        {
            // A spelling that is not even a path was refused by the tool long before a handle
            // existed; nothing is claimed about one that somehow arrives here.
            return ZipSnapshot.none();
        }
        if (!MergeRulesPaths.isZip(path))
        {
            return ZipSnapshot.none();
        }
        // Read off the handle BEFORE anything is created. It reads three descriptors, so it can
        // throw on a handle whose descriptors are not what it claims, and nothing here or in the
        // read below is inside any cleanup - so a temporary created first would be left in the
        // temp area by an exception thrown from either.
        String entryId = mergeRulesEntryId(handle);
        try
        {
            // The FIRST statement that touches the source, and it runs before anything is
            // created. Reading is what tells the two refusable states apart from the state
            // that claims nothing, so nothing able to refuse happens before it.
            MergeRulesCodec.ZipEntryLookup probe = MergeRulesCodec.lookUpEntry(path, entryId);
            if (!probe.found())
            {
                // Read, and it holds nothing this comparison would restore from. Answered
                // here rather than after a copy because there is nothing to copy: no
                // temporary is created for an archive already known to be the wrong one.
                return ZipSnapshot.refused(zipHoldsNothingFor(fileName, entryId, probe));
            }
        }
        catch (IOException | RuntimeException e) // NOSONAR not read is a state, not a failure
        {
            // The SOURCE could not be opened or read - a missing file, a directory named
            // '.zip', a truncated archive. Nothing was learnt, so nothing is claimed: the
            // platform opens the same path with its own ZipFile and fails the launch naming
            // the caller's file.
            return ZipSnapshot.none();
        }
        return copySnapshot(path, fileName, entryId, snapshotIo);
    }

    private static ZipSnapshot copySnapshot(Path path, String fileName, String entryId, SnapshotIo snapshotIo)
    {
        Path copy;
        try
        {
            // Created here rather than inside the codec so that a temp area with no room is this
            // method's answer to give: it is a snapshot that could not be TAKEN, which refuses.
            // Reached only once the source has been read, so this refusal is never the answer
            // to an archive that could not be opened.
            copy = snapshotIo.createTemporary();
        }
        catch (IOException | RuntimeException e)
        {
            return ZipSnapshot.refused(couldNotSnapshot(fileName,
                "no private copy could be created (" //$NON-NLS-1$
                    + ComparisonFailures.describe(e) + ").")); //$NON-NLS-1$
        }
        // From here the temporary exists and only the returned snapshot may keep it. Removal
        // is a finally and not a call on each exit, because the exits are not all returns:
        // this method runs BEFORE the caller's own try/finally, so an Error - an
        // OutOfMemoryError while the entry is buffered is the realistic one - passed through
        // uncaught and left the temporary in the temp area. The Error still propagates; it is
        // the file that is not left.
        boolean taken = false;
        try
        {
            MergeRulesCodec.AddressedEntryCopy copied;
            try
            {
                copied = snapshotIo.copyInto(path, entryId, copy);
            }
            catch (IOException | RuntimeException e) // NOSONAR a read that failed is an answer
            {
                // REFUSED, and this used to fall back. The probe above has already accepted this
                // archive: it opened, and it holds the entry this comparison restores from. So a
                // read that fails HERE is not "nothing was established" - it says the source
                // changed underneath us between two opens, which is precisely the race the
                // private copy exists to remove. Handing the caller's own mutable path to the
                // platform at that point would launch from an archive nothing had looked at,
                // and would do it in the one case where there is positive evidence that looking
                // again gives a different answer.
                return ZipSnapshot.refused(couldNotSnapshot(fileName,
                    "the archive it had just been read from could not be read again (" //$NON-NLS-1$
                        + ComparisonFailures.describe(e) + ").")); //$NON-NLS-1$
            }
            if (!copied.lookup().found())
            {
                // What the archive holds is read off the COPY, not off the probe: a file
                // replaced between the two opens is caught here.
                return ZipSnapshot.refused(zipHoldsNothingFor(fileName, entryId, copied.lookup()));
            }
            if (copied.failure() != null)
            {
                return ZipSnapshot.refused(couldNotSnapshot(fileName, copied.failure()));
            }
            taken = true;
            return ZipSnapshot.of(copy);
        }
        finally
        {
            if (!taken)
            {
                discard(copy);
            }
        }
    }

    /**
     * The two file-system steps a snapshot is made of, behind one name.
     * <p>
     * {@link #REAL} is production and is exactly the two calls {@link #snapshotOfZip} used to
     * make inline. The seam exists because neither failure can be arranged from outside - see
     * {@link ComparisonEngine#ComparisonEngine(Backend, long, SnapshotIo)} - and both decide which of
     * the three answers a caller gets.
     */
    interface SnapshotIo
    {
        /** The two calls production makes. */
        SnapshotIo REAL = new SnapshotIo()
        {
            @Override
            public Path createTemporary() throws IOException
            {
                FileAttribute<?>[] attributes = FileSystems.getDefault().supportedFileAttributeViews()
                    .contains("posix") //$NON-NLS-1$
                        ? new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rw-------"))} //$NON-NLS-1$
                        : new FileAttribute<?>[0];
                return Files.createTempFile("edt-mcp-merge-rules", //$NON-NLS-1$
                    MergeRulesCodec.ZIP_EXTENSION, attributes);
            }

            @Override
            public MergeRulesCodec.AddressedEntryCopy copyInto(Path source, String entryId,
                Path target) throws IOException
            {
                return MergeRulesCodec.copyAddressedEntry(source, entryId, target);
            }
        };

        /**
         * @return a new empty private file, named so that {@link #discard} and the tests can
         *     find it
         * @throws IOException when the temp area cannot take one
         */
        Path createTemporary() throws IOException;

        /**
         * @param source the caller's archive
         * @param entryId the entry this comparison restores from
         * @param target the file {@link #createTemporary()} produced
         * @return what the archive holds, and whether the copy was produced
         * @throws IOException when the SOURCE cannot be opened or its entry cannot be read
         */
        MergeRulesCodec.AddressedEntryCopy copyInto(Path source, String entryId, Path target)
            throws IOException;
    }

    /**
     * The refusal for an archive whose entry this comparison would restore from could not be put
     * into a private copy.
     * <p>
     * It is a REFUSAL and not a quiet fallback, and the difference is the whole point: the copy is
     * what makes the archive that was checked the archive the platform reads, so a launch that
     * proceeded without it would restore from a file nothing here looked at - and the bound on the
     * copy would be avoidable by exceeding it. It names what could not be done and what to do, and
     * says plainly that no decision was applied, so a caller is never left wondering whether some
     * of them were.
     *
     * @param fileName the caller's path
     * @param why what could not be done, as a phrase
     * @return the message
     */
    private static String couldNotSnapshot(String fileName, String why)
    {
        return "The merge-rules file '" + fileName //$NON-NLS-1$
            + "' was NOT applied and the comparison was not started, because " + why //$NON-NLS-1$
            + " This server launches from a private copy of the one entry the platform reads, so " //$NON-NLS-1$
            + "that the archive it CHECKED is the archive the platform RESTORES from; starting " //$NON-NLS-1$
            + "from the caller's path instead would apply decisions out of a file nothing had " //$NON-NLS-1$
            + "looked at, which is the very thing that copy exists to prevent. No decision was " //$NON-NLS-1$
            + "applied - the launch never happened. Make room in the system temporary directory " //$NON-NLS-1$
            + "(or point 'java.io.tmpdir' somewhere with room), check the entry is a " //$NON-NLS-1$
            + "merge-settings document of a sane size, and start the comparison again."; //$NON-NLS-1$
    }

    /**
     * Puts the caller's own path back into a failure the platform reported about the snapshot.
     * <p>
     * The snapshot holds the caller's bytes, so a failure about it IS a failure about their file -
     * but only its name is one they can act on. Substituted rather than suppressed: the rest of
     * the platform's wording is the only account of what went wrong.
     *
     * @param described the failure as {@code ComparisonFailures} rendered it
     * @param fileName the caller's path
     * @param snapshot the private copy the platform was reading, or {@code null} when there was
     *     none and the platform was reading the caller's path already
     * @return the description with the temporary's name replaced by the caller's
     */
    private static String aboutTheCallersFile(String described, String fileName, Path snapshot)
    {
        if (described == null || snapshot == null)
        {
            return described;
        }
        return described.replace(snapshot.toString(), fileName);
    }

    /**
     * Removes a snapshot, and says nothing when it cannot.
     * <p>
     * The decisions are already restored by the time this runs, so a temporary that survives is
     * litter in the system temp area and not a fact about the caller's comparison. Failing the
     * launch over it - or reporting it - would put an unrelated environment problem in front of
     * work that succeeded.
     *
     * @param snapshot the copy to remove, or {@code null} when none was taken
     */
    private static void discard(Path snapshot)
    {
        if (snapshot == null)
        {
            return;
        }
        try
        {
            Files.deleteIfExists(snapshot);
        }
        catch (IOException | RuntimeException e) // NOSONAR litter in the temp area is not an answer
        {
            // Nothing to say and nobody to say it to.
        }
    }

    /**
     * The name EDT looks for inside a zipped merge-rules archive when it restores the rules of one
     * comparison.
     * <p>
     * Measured from {@code ComparisonManager.getComparisonSessionStringId} - byte for byte the
     * same method in {@code com._1c.g5.v8.dt.compare} 28.0.1 (EDT 2026.1.2) and 29.0.0 (EDT
     * 2026.2.0): {@code String.format("%s_%s_%s", main, other, ancestor)} over the three
     * descriptors' {@code getProjectName()}, with the literal {@code NONE} in the ancestor's place
     * when the comparison is not three-way. The same method names the entry the comparison editor
     * WRITES ({@code <id>.xml} inside the zip) and the entry a launch looks for, which is why a
     * launch restores exactly the settings saved under its own three names.
     *
     * <h2>The name is an ADDRESS, not an identity - the separator is not injective</h2>
     * {@code String.format("%s_%s_%s", ...)} concatenates over {@code _}, and {@code _} is a legal
     * character in an Eclipse project name, so different triples collide: {@code (A_B, C, D)} and
     * {@code (A, B_C, D)} both produce {@code A_B_C_D}. Nor is it a SET - the three names are
     * positional, so swapping main and other produces a different address. Callers may therefore
     * be told the direction that holds ("a comparison whose names spell a different string finds
     * nothing here") and must not be told the converse ("no other comparison can find this file"),
     * which this construction does not support. Widening it is not open to us: the name has to be
     * the one EDT computes, or the launch restores nothing at all.
     * <p>
     * Derived from the handle's own descriptors rather than from the tool's arguments: the project
     * names are what the platform put in the descriptors - a workspace project name on the main
     * side, a name read out of the {@code .project} file of a checked-out revision on the others -
     * and reconstructing them from a request would be guessing at the platform's answer.
     *
     * @param handle the comparison
     * @return the entry id, without an extension
     */
    public static String mergeRulesEntryId(ComparisonProcessHandle handle)
    {
        String ancestor = handle.isThreeWay()
            ? handle.getCommonAncestorDescriptor().getProjectName()
            : TWO_WAY_ANCESTOR_ID;
        return handle.getMainDescriptor().getProjectName() + "_" //$NON-NLS-1$
            + handle.getOtherDescriptor().getProjectName() + "_" + ancestor; //$NON-NLS-1$
    }

    /**
     * The refusal for a zipped merge-rules file that carries nothing this comparison would restore
     * from.
     * <p>
     * This is the silent no-op the whole check exists against: the platform would log a warning,
     * answer {@code null}, and start the comparison with no decisions at all while the caller, who
     * named a file, has every reason to believe theirs were applied.
     * <p>
     * The ARCHIVE is what was read and {@code fileName} is what is NAMED: the caller has a path
     * they can inspect and re-send, and it is the only half of this they can act on.
     *
     * @param fileName the caller's path, for the message
     * @param entryId the entry EDT would look for
     * @param lookup what the archive holds instead
     * @return the refusal
     */
    private static String zipHoldsNothingFor(String fileName, String entryId,
        MergeRulesCodec.ZipEntryLookup lookup)
    {
        return "The merge-rules file '" + fileName //$NON-NLS-1$
            + "' is a zip that holds nothing for THIS comparison, so starting with it would have " //$NON-NLS-1$
            + "applied none of its decisions and said nothing about it. A zip keeps one entry per " //$NON-NLS-1$
            + "PROJECT TRIPLE and EDT restores the one whose name, minus its extension, is '" //$NON-NLS-1$
            + entryId + "' - the main, other and ancestor project names of this comparison; " //$NON-NLS-1$
            + "this archive holds " + lookup.describeContents() //$NON-NLS-1$
            + ". Pass the zip that THIS comparison saved, or write the decisions with merge_rules " //$NON-NLS-1$
            + "(mode 'write' naming this comparison produces a zip whose entry is '" + entryId //$NON-NLS-1$
            + "', which is the name this launch looks for) and pass that file."; //$NON-NLS-1$
    }
}
