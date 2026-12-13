/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesPaths.followSymbolicLink;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesReplacement.bodyOf;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesReplacement.cleanUp;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesReplacement.inheritPermissions;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesReservation.describeFailure;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesReservation.identifyReservation;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesReservation.refuseUnlessTheCallerStillRecognisesTheTarget;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesReservation.refuseUnlessThePathStillHoldsTheReservation;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesReservation.refuseUnlessTheTargetIsStillTheFileVerified;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesReservation.releaseReservation;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.function.BooleanSupplier;

import com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.Target;

/** Publishes plain and zipped merge settings under the requested replacement policy. */
public final class MergeRulesWriter
{
    private MergeRulesWriter()
    {
    }

    /** What a production write meets in the window between the claim and the first byte: nothing. */
    private static final Runnable NOTHING_INTERFERES = () -> {
        // Production takes the reservation and goes straight on to the bytes.
    };

    /**
     * Writes a document as a bare UTF-8 xml file, creating the parent directories when needed.
     * <p>
     * <b>That container is read by EDT 2026.1 and refused by 2026.2</b>, which reads a zip alone;
     * {@link #writeZip} produces the one both read. Which to write is the caller's decision,
     * because only the caller knows whether the comparison the file is for can be named at all -
     * see this class's javadoc.
     * <p>
     * The bytes land in a sibling temporary file that is then moved over the target, so a
     * same-path rewrite (reading a file and writing it back) cannot leave a half-written file
     * where a complete one used to be.
     * <p>
     * That temporary is UNIQUE PER CALL, and the uniqueness is load-bearing rather than tidy. A
     * fixed {@code <target>.tmp} is shared by every write aimed at the same path, so two
     * concurrent {@code merge_rules} writes interleaved as write-write-move-move: the second
     * overwrote the first's bytes before either move ran, both moves succeeded, and BOTH calls
     * reported that the document they had just validated was the one on disk - while the file held
     * one set of rules and nobody could tell whose. A per-operation temporary makes the two writes
     * independent; the last move still wins, which is what "replace" means, but each call's move
     * now carries its OWN bytes.
     * <p>
     * <b>A symbolic link is FOLLOWED, never replaced.</b> A move replaces a directory ENTRY, not
     * the content of the file behind it, so moving over a link would delete the link, leave the
     * file it named untouched, and still report the rules as written - the write would land on a
     * brand-new file nobody asked for while the caller's real rules file kept its old content. The
     * target is therefore resolved first and the bytes land on the file the link names, which is
     * the same file identity the caller's own guard accepted.
     *
     * <p>
     * <b>The replacement carries the target's POSIX MODE where the store accepts it, and only
     * ATTEMPTS its group.</b> A move replaces the directory entry, so the file that ends up on the
     * path is the TEMPORARY's inode with the temporary's mode - and {@code Files.createTempFile}
     * creates one readable by its owner alone. Replacing a rules file a team shares would
     * therefore have narrowed it to whoever ran the write, silently, on every save. The mode of
     * whatever is on the path is read and applied to the temporary BEFORE the move, so where the
     * store accepts it the file lands wearing the target's mode instead of the temporary's; where
     * the store answers that it keeps no POSIX permissions, applying it is SKIPPED and the
     * temporary's own mode stands. The GROUP is a separate step whose every failure is swallowed -
     * see {@code inheritGroup} - so a file can land with its mode carried and its group not.
     * <b>There is no blanket promise here that the target's permissions survive</b>: one attribute
     * is carried where the store accepts it, the other is attempted, and what a file's permissions
     * are made of beyond those two - a Windows ACL, an access-control entry somebody set by hand -
     * is not carried at all.
     * <p>
     * A filesystem with no POSIX view - Windows - has no mode or group to carry and is left alone.
     * A path with nothing on it has no mode to inherit either, so such a file keeps the
     * temporary's own - which is the restrictive one, and the safe direction for a file this call
     * is creating. Under {@link Target#MUST_NOT_EXIST} there IS something on the path by then: the
     * reservation this method made with {@code Files.createFile}, so the finished file wears the
     * process default rather than the temporary's owner-only mode.
     * <p>
     * <b>DECLARED LIMITATION: the target's OWNER is NOT carried.</b> This method replaces the file
     * OBJECT, so what ends up on the path is the temporary, belonging to whichever account the
     * temporary was created for; where that differs from the account the target belonged to, the
     * owner CHANGES and nothing in the answer says so. Carrying it is not attempted and the write
     * is not refused over it either - see {@code inheritPermissions} for why both alternatives
     * were measured and rejected. Do not aim {@code filePath} at a file that belongs to another
     * account.
     * <p>
     * <b>The move itself always replaces</b>, and it has to: it moves the temporary onto the
     * target. What {@link Target#MUST_NOT_EXIST} adds is a RESERVATION taken before a single byte
     * is written - {@code Files.createFile}, the create-if-absent the filesystem performs as one
     * indivisible operation - and a check, taken as the last step before the move, that the path
     * still holds THAT file; a path holding anything else is refused rather than replaced. The
     * check NARROWS the window and does not close it - POSIX has no "rename only if the target is
     * still this file" - and {@code refuseUnlessThePathStillHoldsTheReservation} says exactly what
     * is left of it. A reservation that is not consumed is removed again - on
     * EVERY failure that can follow it, including the one that creates the scratch file - so a
     * failed write leaves the path as free as it found it. An empty file left there would be
     * worse than the failure it followed: the write reports an I/O error, and every later write
     * to that path then refuses it as occupied while it holds no rules at all.
     *
     * @param file the target file
     * @param document the document
     * @param target what the caller has established about a file already on the path
     * @throws FileAlreadyExistsException when {@code target} is {@link Target#MUST_NOT_EXIST} and
     *     something is already on the path
     * @throws IOException when the file cannot be written
     */
    public static void write(Path file, MergeRulesDocument document, Target target)
        throws IOException
    {
        write(file, document, target, (BasicFileAttributes)null);
    }

    /**
     * The same write, told what the caller verified the target to be.
     * <p>
     * The caller's own last look is taken before this method serializes the document, creates
     * a temporary, writes it and inherits permissions - all of which stand between that look
     * and the move that replaces the file. Handing the identity in lets the LAST step before
     * the move be the question, exactly as {@link Target#MUST_NOT_EXIST} already asks it of its
     * reservation. It does not make the replacement atomic; it removes the wide window in
     * front of it.
     * </p>
     *
     * @param file the target file
     * @param document the document
     * @param target what the caller has established about a file already on the path
     * @param expected the attributes the caller verified the target by, or {@code null} to
     *            replace whatever is on the path
     * @throws IOException when the file cannot be written, or no longer holds {@code expected}
     */
    public static void write(Path file, MergeRulesDocument document, Target target,
        BasicFileAttributes expected) throws IOException
    {
        write(file, document, target, null, NOTHING_INTERFERES, expected, null);
    }

    /**
     * The same write, with the caller's OWN verification re-asked immediately before the move.
     * <p>
     * The attribute identity this class can check is cheap and blind to an in-place edit that
     * kept the length and restored the stamps - which is exactly what the caller's content
     * digests are for. Rather than teach this class about them, the caller hands in the
     * question: {@code stillVerified} answers whether the target is still the one it authorized,
     * and it is asked at the last possible instant instead of before the staging work.
     * </p>
     *
     * @param file the target file
     * @param document the document
     * @param target what the caller has established about a file already on the path
     * @param expected the attributes the caller verified the target by, or {@code null}
     * @param stillVerified the caller's own re-check, or {@code null} for none
     * @throws IOException when the file cannot be written, or is no longer the verified one
     */
    public static void write(Path file, MergeRulesDocument document, Target target,
        BasicFileAttributes expected, BooleanSupplier stillVerified) throws IOException
    {
        write(file, document, target, null, NOTHING_INTERFERES, expected, stillVerified);
    }

    /**
     * Writes a document as the single-entry zip EDT restores ONE comparison's decisions from.
     * <p>
     * Everything about the write - the temporary, the reservation, the inherited permissions, the
     * atomic move - is {@link #write(Path, MergeRulesDocument, Target)}'s, and only the BYTES
     * differ. What is added is the ADDRESS: the entry is named {@code <entryId>.xml}, and EDT
     * restores from it only when {@code entryId} equals the launching comparison's own
     * {@code <mainProject>_<otherProject>_<ancestorProject>}. An entry named anything else is
     * skipped with a log warning and the launch proceeds with NO decisions, so this method exists
     * to be handed a measured id rather than to derive one - a wrong id produces a file that looks
     * written and does nothing.
     * <p>
     * The entry's EXTENSION is free ({@code removeExtension} strips it before the match) and is
     * {@code .xml} anyway, because that is what {@code ComparisonManager.serializeMergeSettings}
     * writes and there is no reason for this archive to look different from EDT's own.
     *
     * @param file the target file, normally named {@code .zip}
     * @param document the document
     * @param target what the caller has established about a file already on the path
     * @param entryId the comparison id the entry is named after, without an extension; never
     *     {@code null} or blank
     * @throws IllegalArgumentException when {@code entryId} is absent - a zip with a made-up entry
     *     name is the silent no-op this class exists to prevent, so it cannot be produced here
     * @throws FileAlreadyExistsException when {@code target} is {@link Target#MUST_NOT_EXIST} and
     *     something is already on the path
     * @throws IOException when the file cannot be written
     */
    public static void writeZip(Path file, MergeRulesDocument document, Target target, String entryId)
        throws IOException
    {
        writeZip(file, document, target, entryId, null, null);
    }

    /**
     * The zip write, told what the caller verified the target to be.
     *
     * @param file the target file, normally named {@code .zip}
     * @param document the document
     * @param target what the caller has established about a file already on the path
     * @param entryId the comparison id the entry is named after, without an extension
     * @param expected the attributes the caller verified the target by, or {@code null}
     * @throws IOException when the file cannot be written, or no longer holds {@code expected}
     */
    public static void writeZip(Path file, MergeRulesDocument document, Target target,
        String entryId, BasicFileAttributes expected) throws IOException
    {
        writeZip(file, document, target, entryId, expected, null);
    }

    /**
     * The zip write, with the caller's own verification re-asked immediately before the move.
     *
     * @param file the target file, normally named {@code .zip}
     * @param document the document
     * @param target what the caller has established about a file already on the path
     * @param entryId the comparison id the entry is named after, without an extension
     * @param expected the attributes the caller verified the target by, or {@code null}
     * @param stillVerified the caller's own re-check, or {@code null} for none
     * @throws IOException when the file cannot be written, or is no longer the verified one
     */
    public static void writeZip(Path file, MergeRulesDocument document, Target target,
        String entryId, BasicFileAttributes expected, BooleanSupplier stillVerified)
        throws IOException
    {
        if (entryId == null || entryId.isBlank())
        {
            throw new IllegalArgumentException(
                "A zipped merge-rules file is addressed by the entry name the comparison looks " //$NON-NLS-1$
                    + "for, and none was supplied. EDT ignores an archive whose entry is named " //$NON-NLS-1$
                    + "anything else, so no name can be invented here."); //$NON-NLS-1$
        }
        write(file, document, target, entryId, NOTHING_INTERFERES, expected, stillVerified);
    }

    /**
     * The shared write with the window between the claim and the first byte made OCCUPIABLE.
     * <p>
     * {@code afterReservation} is a test seam and nothing else: production passes
     * {@link #NOTHING_INTERFERES}. It exists because the defect this method's clean-up guards
     * against - another process replacing the reservation while this write is failing - lives in a
     * window that is microseconds wide and that nothing in here blocks in, so no test could stand
     * in it from the outside.
     *
     * @param file the target file
     * @param document the document
     * @param target what the caller has established about a file already on the path
     * @param zipEntryId the zip entry's name without its extension, or {@code null} for bare xml
     * @param afterReservation run once the reservation has been taken and its identity recorded,
     *     before anything is written; production does nothing here
     * @throws IOException when the file cannot be written
     */
    static void write(Path file, MergeRulesDocument document, Target target, String zipEntryId,
        Runnable afterReservation) throws IOException
    {
        write(file, document, target, zipEntryId, afterReservation, null, null);
    }

    /**
     * The shared write, with the caller's verified identity re-asked immediately before each
     * replacement move.
     *
     * @param file the target file
     * @param document the document
     * @param target what the caller has established about a file already on the path
     * @param zipEntryId the zip entry's name without its extension, or {@code null} for bare xml
     * @param afterReservation the test seam described above; production does nothing here
     * @param expected the attributes the caller verified the target by, or {@code null}
     * @throws IOException when the file cannot be written, or no longer holds {@code expected}
     */
    static void write(Path file, MergeRulesDocument document, Target target, String zipEntryId,
        Runnable afterReservation, BasicFileAttributes expected, BooleanSupplier stillVerified)
        throws IOException
    {
        // FIRST, and before a single filesystem step - not even the parent directories. This is
        // the one refusal that has to leave the path exactly as it found it, and a check made
        // after the reservation or after the temporary would already have created something to
        // clean up. Nothing below this line can be reached by a document this codec could not
        // read back.
        byte[] body = bodyOf(document, zipEntryId, target);
        Path resolved = followSymbolicLink(file.toAbsolutePath());
        Path parent = prepareParent(file, resolved);
        // Taken BEFORE the bytes are produced, so there is no window between "the path is free"
        // and "the path is mine". Files.createFile either claims the name or fails; it cannot
        // report a claim it did not make, which is the whole difference from an exists() check.
        // Its IDENTITY is recorded in the same breath, because the clean-up below removes what
        // this call created and must be able to tell that from what somebody else put there since.
        BasicFileAttributes reservation = null;
        if (target == Target.MUST_NOT_EXIST)
        {
            Files.createFile(resolved);
            reservation = identifyReservation(resolved);
        }
        // EVERY step that can fail after the reservation is inside this block, and that is the
        // point of the shape rather than a matter of taste: the reservation is an empty file on
        // the caller's path, so any exit that leaves it behind makes the NEXT write refuse a path
        // holding no rules. Creating the temporary is one of those steps - a filesystem out of
        // inodes, over quota, or a directory whose permissions changed between the two calls
        // fails it - so it is created here and not before.
        // The temporary lives in the CALLER's directory, so a failure that leaves it behind leaves
        // litter in a place the caller owns. Every failing exit removes it; the successful one does
        // not need to, because the move consumed it.
        Path temporary = null;
        try
        {
            afterReservation.run();
            // Created in the TARGET's directory, never in the system temp area: the move over the
            // target has to stay within one filesystem to be atomic. The name carries the target's
            // own name so a leftover is traceable to the write that left it.
            temporary = Files.createTempFile(parent, resolved.getFileName().toString() + '.',
                ".tmp"); //$NON-NLS-1$
            Files.write(temporary, body);
            // Before the move, never after: after it there is a window in which the file on the
            // caller's path is readable by its owner alone, and a reader that lost the race gets a
            // permission error on a file that is about to be perfectly readable.
            inheritPermissions(resolved, temporary);
            publish(temporary, resolved, target, reservation, expected, stillVerified);
        }
        catch (IOException | RuntimeException e)
        {
            if (temporary != null)
            {
                cleanUp(temporary, e);
            }
            if (target == Target.MUST_NOT_EXIST)
            {
                String left = releaseReservation(resolved, reservation, e);
                if (left != null)
                {
                    // The clean-up refused to remove what it found, so the answer says so. A
                    // caller told only "the write failed" would go on believing the path is in
                    // whatever state it was before - and the whole reason the file was left is
                    // that it may be somebody's rules.
                    throw new IOException(left + " The write itself failed with: " //$NON-NLS-1$
                        + describeFailure(e), e);
                }
            }
            throw e;
        }
    }

    private static Path prepareParent(Path file, Path resolved) throws IOException
    {
        Path parent = resolved.getParent();
        if (parent == null)
        {
            throw new IOException("Cannot write merge rules to '" + file //$NON-NLS-1$
                + "': it names a filesystem root, not a file."); //$NON-NLS-1$
        }
        Files.createDirectories(parent);
        return parent;
    }

    private static void publish(Path temporary, Path resolved, Target target, BasicFileAttributes reservation,
        BasicFileAttributes expected, BooleanSupplier stillVerified) throws IOException
    {
        if (target == Target.MUST_NOT_EXIST)
        {
            // The move below replaces whatever is on the path, so the LAST step before it is
            // the question the clean-up asks after a failure: is what is on the path still
            // this call's own reservation? Asked only on the failure path, as it used to be,
            // the successful write replaced a foreign file and reported the document as
            // written.
            refuseUnlessThePathStillHoldsTheReservation(resolved, reservation);
        }
        // The same question for a REPLACEMENT, and in the same place: everything between the
        // caller's own last look and here - serializing, creating the temporary, writing it,
        // inheriting permissions - is window, and this closes all of it but the step to the
        // move itself.
        refuseUnlessTheTargetIsStillTheFileVerified(resolved, expected);
        refuseUnlessTheCallerStillRecognisesTheTarget(resolved, stillVerified);
        try
        {
            Files.move(temporary, resolved, StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE);
        }
        catch (AtomicMoveNotSupportedException e)
        {
            if (target == Target.MUST_NOT_EXIST)
            {
                // Asked AGAIN, not carried over from before the attempt: the atomic move did
                // not happen, this one replaces just as widely, and the window between the two
                // is another one somebody can write into.
                refuseUnlessThePathStillHoldsTheReservation(resolved, reservation);
            }
            refuseUnlessTheTargetIsStillTheFileVerified(resolved, expected);
            refuseUnlessTheCallerStillRecognisesTheTarget(resolved, stillVerified);
            Files.move(temporary, resolved, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
