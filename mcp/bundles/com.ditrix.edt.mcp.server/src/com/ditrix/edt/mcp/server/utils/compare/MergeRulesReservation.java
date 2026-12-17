/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesFileIdentity.isTheFileRead;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesFileIdentity.isTheSameFile;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesReplacement.cleanUp;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.function.BooleanSupplier;

/** Verifies the destination immediately before publication and releases only reservations still owned. */
final class MergeRulesReservation
{
    private static final String NOTHING_WAS_WRITTEN = "Nothing was written: "; //$NON-NLS-1$

    private MergeRulesReservation()
    {
    }

    /**
     * Refuses to install the document when the CALLER no longer recognises what is on the path.
     * <p>
     * The attribute check beside this one cannot see an in-place edit that kept the length and
     * restored the stamps; the caller's own comparison can, and this is where it is worth
     * asking - after the staging work rather than before it.
     * </p>
     *
     * @param resolved the target path
     * @param stillVerified the caller's re-check, or {@code null} when there is none
     * @throws IOException when the caller says the target is no longer the one it authorized
     */
    static void refuseUnlessTheCallerStillRecognisesTheTarget(Path resolved,
        BooleanSupplier stillVerified) throws IOException
    {
        if (stillVerified != null && !stillVerified.getAsBoolean())
        {
            throw new IOException(NOTHING_WAS_WRITTEN + resolved
                + " stopped being the file this write was authorized against while the " //$NON-NLS-1$
                + "replacement was being prepared, so installing it would discard whatever was " //$NON-NLS-1$
                + "saved to it since."); //$NON-NLS-1$
        }
    }

    /**
     * Refuses to install the document when the path no longer holds the file the CALLER
     * verified. Does nothing when the caller named no expectation.
     *
     * @param resolved the target path
     * @param expected the attributes the caller verified it by, or {@code null}
     * @throws IOException when the path now holds something else
     */
    static void refuseUnlessTheTargetIsStillTheFileVerified(Path resolved,
        BasicFileAttributes expected) throws IOException
    {
        if (expected == null)
        {
            return;
        }
        BasicFileAttributes present;
        try
        {
            present = Files.readAttributes(resolved, BasicFileAttributes.class);
        }
        catch (IOException gone)
        {
            throw new IOException(NOTHING_WAS_WRITTEN + resolved
                + " could no longer be read when the replacement was about to be installed, so " //$NON-NLS-1$
                + "this write cannot tell that it would replace the file it verified.", gone); //$NON-NLS-1$
        }
        if (!isTheFileRead(expected, present))
        {
            throw new IOException(NOTHING_WAS_WRITTEN + resolved
                + " changed between the last verification and the replacement - what is on that " //$NON-NLS-1$
                + "path now is not the file this write was authorized against, and replacing it " //$NON-NLS-1$
                + "would discard whatever was saved to it since."); //$NON-NLS-1$
        }
    }

    /**
     * Refuses to install the document when the path no longer holds the empty file this call
     * reserved.
     *
     * <h2>What was wrong with installing unconditionally</h2>
     * The final move carries {@code REPLACE_EXISTING} and has to: under
     * {@link com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.Target#MUST_NOT_EXIST} there IS a file on the path by then - the reservation. The
     * reasoning that made that safe ("the file the move replaces is this call's own reservation")
     * is true of the moment the reservation was taken and of no moment after it. Between the claim
     * and the installation the path is an ordinary name in a directory anybody may write to:
     * another process - another run of this very tool - can remove the empty reservation and put
     * its own rules file there. The move then DESTROYED that file and the write reported success,
     * which is the loss this {@code Target} exists to prevent, reached along the one path nobody
     * was watching: the recorded identity was consulted after an exception and never otherwise.
     *
     * <h2>The same judgement as the clean-up, not a second one</h2>
     * {@link MergeRulesFileIdentity#isTheSameFile} decides it, exactly as {@code releaseReservation} decides it: by
     * SHAPE first - an empty regular file created and last modified at the recorded instants -
     * with {@code fileKey()} allowed only to NARROW that answer, because a POSIX store hands a
     * freed inode straight back to the next create in the same directory and a matching key alone
     * therefore proves nothing. One question, one answer, in both directions.
     *
     * <h2>DECLARED LIMITATION: the window is narrowed, not closed</h2>
     * This reads the path and then renames onto it, and POSIX offers no "rename only if the target
     * is still this exact file": {@code rename(2)} replaces whatever the name resolves to at the
     * instant it runs, and neither {@code ATOMIC_MOVE} nor any other {@link java.nio.file.StandardCopyOption}
     * adds a precondition to it. A replacement landing between this read and the rename is
     * therefore still destroyed, silently, exactly as before. What the check removes is the WIDE
     * window - the bytes, the temporary, the permission inheritance, everything a write does
     * between the claim and the installation; what it leaves is the gap between two adjacent
     * syscalls. That is a difference of degree, and it is written down rather than implied,
     * because a caller reading "the move replaces only this call's own reservation" would be
     * reading a guarantee this filesystem cannot give. The store that answers
     * {@code AtomicMoveNotSupportedException} gets a second gap of the same width, which is why
     * the fallback move asks this question again instead of carrying the first answer over.
     * <p>
     * The widest of those gaps is the branch where the reservation was found GONE: nothing is on
     * the path, so the move goes ahead with {@code REPLACE_EXISTING} and a file created there in
     * the meantime is replaced. Narrowing that one means moving without
     * {@code REPLACE_EXISTING}, which on this JDK is a {@code stat} followed by the same
     * {@code rename} - a narrower window, not a closed one, on a branch that already requires
     * somebody to have removed this call's reservation. It is left as it is, and named here, rather
     * than closed by a construction that would still not be atomic.
     *
     * @param path the reserved path
     * @param taken the identity recorded when the reservation was claimed, or {@code null} when
     *     none could be
     * @throws IOException when the path holds something this call did not reserve, or when what it
     *     holds could not be read - in which case nothing may be installed over it either
     */
    static void refuseUnlessThePathStillHoldsTheReservation(Path path,
        BasicFileAttributes taken) throws IOException
    {
        if (taken == null)
        {
            throw new FileAlreadyExistsException(path.toString(), null,
                "the empty file this write claimed could not be identified when it was claimed, " //$NON-NLS-1$
                    + "so what is on that path now cannot be shown to be that reservation, and " //$NON-NLS-1$
                    + "installing over it could replace a file this call never wrote"); //$NON-NLS-1$
        }
        BasicFileAttributes present;
        try
        {
            present =
                Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        }
        catch (NoSuchFileException e) // NOSONAR an empty path holds nobody's decisions
        {
            // The reservation is gone - removed by whoever else was working on that path. There is
            // nothing on it to be destroyed and MUST_NOT_EXIST asked for a free path, so the move
            // goes ahead and creates the file. This is the branch the residual window above
            // applies to in full: a file created here between this read and the rename is
            // replaced.
            return;
        }
        catch (IOException | RuntimeException e)
        {
            throw new IOException("Cannot write merge rules to '" + path //$NON-NLS-1$
                + "': what is on that path could not be read (" + describeFailure(e) //$NON-NLS-1$
                + "), so it cannot be shown to be the empty reservation this write claimed and " //$NON-NLS-1$
                + "installing over it could replace a file this call never wrote.", e); //$NON-NLS-1$
        }
        if (!isTheSameFile(taken, present))
        {
            throw new FileAlreadyExistsException(path.toString(), null,
                "the file on it is NOT the empty reservation this write claimed - something " //$NON-NLS-1$
                    + "replaced it while this write was preparing its document, and installing " //$NON-NLS-1$
                    + "over it would discard whatever decisions that file holds"); //$NON-NLS-1$
        }
    }

    /**
     * Records enough of the empty file {@link com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.Target#MUST_NOT_EXIST} has just claimed to recognise
     * it again after a failure - and refuses to record anything else.
     * <p>
     * {@code Files.createFile} and this read are two syscalls, so the same window the identity
     * exists for is open between them. What that means here is that "the file on the path right
     * now" is not automatically this call's reservation: a replacement that got in first would be
     * recorded as the reservation and then, matching itself, be deleted by the clean-up - the very
     * loss the identity is against, moved one step earlier. So the shape is checked as well as
     * read: {@code createFile} makes an EMPTY REGULAR file, and anything that is not one is
     * refused as an identity, which leaves the clean-up unable to remove it.
     *
     * @param path the reserved path
     * @return the identity to compare against later, or {@code null} when none could be
     *     established - in which case nothing on that path may be removed
     */
    static BasicFileAttributes identifyReservation(Path path)
    {
        try
        {
            BasicFileAttributes taken =
                Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return taken.isRegularFile() && taken.size() == 0 ? taken : null;
        }
        catch (IOException | RuntimeException e) // NOSONAR no answer is a state, not a failure
        {
            // Nothing to compare against later. That is not an error to fail the write over - the
            // write has already failed - it only means the clean-up leaves the path alone.
            return null;
        }
    }

    /**
     * Removes the reservation this write took, and ONLY it.
     *
     * <h2>Why the identity is checked instead of the path</h2>
     * The clean-up used to delete the target path unconditionally, and the reasoning behind that
     * ("the path was free when the call started, so whatever is on it is this call's own litter")
     * is true of the moment the reservation was taken and of no moment after it. Between the claim
     * and the failure the path is an ordinary name in a directory anybody may write to: another
     * process - another instance of this very tool - can remove the empty reservation and put its
     * own rules file there. Deleting by path then deletes SOMEBODY ELSE'S FILE, and the caller is
     * told only that a write failed.
     *
     * <h2>What the identity can and cannot tell apart</h2>
     * The SHAPE carries the answer on every platform: the reservation is an EMPTY REGULAR file
     * created and last modified at the instants recorded, and whatever is not one of those is a
     * different file. {@code fileKey()} - the {@code (device, inode)} pair a POSIX store answers,
     * and {@code null} from this view on Windows - is an ADDITIONAL discriminator laid on top of
     * that shape, never a replacement for it.
     * <p>
     * <b>Why the key alone was wrong, named rather than implied: INODE REUSE.</b> The key names
     * the FILE rather than the path, which reads as proof that a replacement must differ - and
     * that reading is false for the one sequence a replacement actually performs, DELETE followed
     * by CREATE. A filesystem is free to hand the just-freed inode straight back to the next
     * create in the same directory, and Linux ordinarily does, so the foreign file written onto
     * this path is answered THE SAME KEY the reservation was. Taking the key for the whole answer
     * therefore recognised somebody else's rules as this call's own litter and deleted them -
     * precisely the loss the identity exists against, and reachable only on the platforms that
     * answer a key at all. That is why the key may only ever narrow the shape's answer.
     * <p>
     * <b>The limit that remains.</b> The check cannot tell the reservation from a replacement that
     * is ALSO an empty regular file carrying the same two timestamps, and neither family of stores
     * makes that merely theoretical: a POSIX store can hand back the inode, and NTFS has
     * file-system tunnelling, which restores the creation time of a file re-created under a name
     * deleted within the last few seconds. What the check does hold onto is the case that costs
     * something: a replacement with rules in it is not empty, and a file of a different size is
     * never taken for the reservation. So the loss it can still permit is an empty file, and the
     * loss it prevents is a file with decisions in it - on every platform, rather than on the one
     * that happens to answer no key.
     *
     * @param path the reserved path
     * @param taken the identity recorded when the reservation was claimed, or {@code null} when
     *     none could be
     * @param failure the failure being reported, which a removal failure is attached to
     * @return {@code null} when the path is free again - removed here or already gone - or the
     *     sentence that has to reach the caller when something was left on it
     */
    static String releaseReservation(Path path, BasicFileAttributes taken, Exception failure)
    {
        if (taken == null)
        {
            return leftInPlace(path, "the empty file it claimed could not be identified when it " //$NON-NLS-1$
                + "was claimed, so this call cannot tell it from a file somebody else put there"); //$NON-NLS-1$
        }
        BasicFileAttributes present;
        try
        {
            present =
                Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        }
        catch (NoSuchFileException e) // NOSONAR an empty path is the outcome this method wants
        {
            // Already gone, by this filesystem or by whoever else was working on that path. There
            // is nothing to remove and nothing to warn about.
            return null;
        }
        catch (IOException | RuntimeException e)
        {
            failure.addSuppressed(e instanceof IOException ? (IOException)e
                : new IOException("Could not read '" + path + '\'', e)); //$NON-NLS-1$
            return leftInPlace(path, "what is on it now could not be read (" //$NON-NLS-1$
                + describeFailure(e) + ')');
        }
        if (!isTheSameFile(taken, present))
        {
            return leftInPlace(path, "the file on it now is NOT the empty reservation this call " //$NON-NLS-1$
                + "made - something replaced it while this write was failing"); //$NON-NLS-1$
        }
        // Confirmed as this call's own litter: the path was free when the call started, nothing
        // was ever written onto it, and it is still the very file that was claimed. Leaving a
        // zero-byte file behind would make the next attempt refuse a path nobody is using.
        cleanUp(path, failure);
        return null;
    }

    /**
     * The sentence a caller gets when the clean-up refused to remove what it found on the target
     * path.
     *
     * @param path the reserved path
     * @param why what stopped the removal, as a clause
     * @return the message, ending in a full stop and a space
     */
    private static String leftInPlace(Path path, String why)
    {
        return "The merge-rules write failed, and the file on '" + path //$NON-NLS-1$
            + "' was LEFT THERE rather than removed, because " + why //$NON-NLS-1$
            + ". Removing it could delete a file this call never wrote. Check what that path " //$NON-NLS-1$
            + "actually holds before writing there again: if it carries decisions, keep it and " //$NON-NLS-1$
            + "aim this write somewhere else; if it is an empty leftover, delete it and re-send " //$NON-NLS-1$
            + "the write."; //$NON-NLS-1$
    }

    /**
     * @param failure the failure to describe
     * @return its message, or its type when it carries none
     */
    static String describeFailure(Exception failure)
    {
        return failure.getMessage() == null ? failure.getClass().getSimpleName()
            : failure.getMessage();
    }
}
