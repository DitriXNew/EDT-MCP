/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesContainer.sidecarEntriesRefusal;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesFiles.describe;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.KEY_BASED_ON;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.MODE_READ;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.function.BooleanSupplier;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.MergeRulesFormatException;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesDocument;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesFileIdentity;

/** Checks the replacement target against its original identity and digests. */
final class MergeRulesVerification
{
    private MergeRulesVerification()
    {
    }

    /**
     * Refuses the rewrite when the target is no longer the file this call read.
     *
     * <h2>Why the target is looked at again at all</h2>
     * Everything the caller is shown and everything this call is about to write was derived from
     * ONE reading of the target, and the consent gate can hold that reading open for up to two
     * minutes - {@code ASK_ALWAYS} is the default level, so the prompt is the ordinary case rather
     * than an unusual one. The path mutex does not help here: it is a lock in this JVM, and the
     * writer this guards against is an EDT editor, a second workbench or a person with a text
     * editor. Writing regardless would replace a file nobody looked at with a document assembled
     * from a file that no longer exists, and report it as a success - the shape this tool refuses
     * everywhere else.
     * <p>
     * The neighbouring branch already works this way: {@code MergeRulesCodec} records the identity
     * of the empty file a {@code MUST_NOT_EXIST} write reserves and refuses at the move when the
     * path stops holding it. {@code MAY_BE_REPLACED} moves unconditionally, which is what makes
     * this the tool's question to ask.
     *
     * <h2>Attributes AND content, and a refusal rather than a second prompt</h2>
     * The first comparison is {@link MergeRulesFileIdentity#isTheFileRead} - the same identity the
     * reservation is recognised by - and it settles the ordinary writer outright: a save stamps
     * the file with the current instant, and the instant this call read it precedes the dialog by
     * seconds at least, so even a store with two-second timestamp granularity cannot hide it.
     * What it cannot see is named in its own note: a replacement of the same length that preserves
     * or restores both instants, which inode reuse, NTFS tunnelling and any timestamp-copying sync
     * tool make reachable. So when every attribute still matches, the content is compared too
     * ({@link MergeRulesCodec#contentDigest}) - one read of a file this call has already read,
     * which turns "a writer would have stamped the mtime" from an assumption into a check.
     * <p>
     * Re-prompting was the alternative and is worse: an honest second prompt means re-running the
     * pipeline from the read - the sidecar check, the duplicate paths, the comparison's snapshot,
     * the validation - and showing the operator a SECOND dialog with different numbers inside one
     * call, which against an active writer is a loop. A refusal is one round trip and it is the
     * shape this tool already uses for the mirror case, where a file appears on a path that was
     * free.
     *
     * <h2>Absent is not the same observation as changed</h2>
     * A target that is GONE is refused rather than created: the operator authorised replacing a
     * file, not creating one where somebody has just removed it. A target that is no longer a
     * regular file is named as that. A target that cannot be read at all is refused too -
     * unverifiable is treated as changed, which is the direction {@code isSameFile} and the
     * reservation's own clean-up already reason in.
     *
     * @param file the absolute, normalised target, as read before the gate
     * @param asRead the target's description taken before the document was read, never
     *            {@code null} for a rewrite
     * @param digestAsRead the target's content digest taken once the document was parsed; {@code null}
     *            when there was no existing target, or it is too large to be one
     * @return the refusal, or {@code null} when the target is still the file that was read
     */
    /**
     * The question the codec asks at the last instant before it replaces the file: is this still
     * the target this call verified?
     * <p>
     * It is {@code targetChangedRefusal} and nothing new - the same attributes, the same content
     * digest, the same archive digest - asked once more after the document has been serialized
     * and staged, which is work the caller's own check stands in front of.
     * </p>
     *
     * @param file the target
     * @param asRead its attributes when this call read it, or {@code null} when it did not exist
     * @param digestAsRead the content digest snapshotted for it
     * @param archiveDigestAsRead the whole-file digest snapshotted for an archive
     * @return the re-check, or {@code null} when there was no file to verify
     */
    static BooleanSupplier stillTheTargetThisCallVerified(Path file,
        BasicFileAttributes asRead, String digestAsRead, String archiveDigestAsRead)
    {
        return asRead == null ? null
            : () -> targetChangedRefusal(file, asRead, digestAsRead, archiveDigestAsRead) == null;
    }

    /**
     * Refuses when the target is no longer the size it was read at - checked before any
     * whole-file work, so a container substituted since then is rejected rather than streamed.
     *
     * @param file the target
     * @param asRead its attributes when this call read it
     * @return a refusal, or {@code null} when the size still matches
     */
    static String sizeChangedRefusal(Path file, BasicFileAttributes asRead)
    {
        try
        {
            BasicFileAttributes present = Files.readAttributes(file, BasicFileAttributes.class);
            return present.isRegularFile() && present.size() == asRead.size()
                ? null
                : targetMovedRefusal(file);
        }
        catch (IOException gone) // NOSONAR: unreadable means changed, the direction every clause here takes
        {
            return targetMovedRefusal(file);
        }
    }
    /**
     * Re-runs the BOUNDED checks against the file that was just hashed: it still holds nothing
     * but the merge-settings entry, and that entry is still the one this call parsed.
     * <p>
     * Cheap by construction - the same bounded read as the first parse, never the whole archive -
     * so the giant-neighbour container the refusal above rejects is still rejected before any
     * full-file work. What it buys is that the whole-file digest describes a snapshot whose
     * sidecar-freedom and content were verified, rather than one nobody looked at again.
     * </p>
     *
     * @param file the archive that was hashed
     * @param targetPolicy whether this write may replace that file
     * @param contentDigestAsRead the content digest snapshotted for it, or {@code null} when it
     *            could not be parsed at all - in which case there is nothing to contradict
     * @return a refusal, or {@code null} when the file is still the one that was hashed
     */
    static String archiveStillTheOneHashed(Path file, MergeRulesCodec.Target targetPolicy,
        String contentDigestAsRead, String entryAsRead, boolean entryMetadataAsRead)
    {
        MergeRulesDocument again;
        try
        {
            again = MergeRulesCodec.read(file);
        }
        catch (IOException | MergeRulesFormatException noLongerReadable) // NOSONAR: see below
        {
            // Unparseable NOW. That is a change only if it parsed a moment ago; a target that
            // never parsed was snapshotted with a null digest and is guarded by the attributes.
            return contentDigestAsRead == null ? null : targetMovedRefusal(file);
        }
        String sidecars = sidecarEntriesRefusal(file, targetPolicy, again);
        if (sidecars != null)
        {
            return sidecars;
        }
        // The ADDRESS as well as the bytes: an entry renamed to an equal-length name, with the
        // same expanded XML behind it, moves nothing this far except sourceEntry() - and the
        // preview and the in-memory document would still describe the old name while the write
        // put it back, silently undoing the rename.
        if (entryAsRead != null && !entryAsRead.equals(again.source().sourceEntry()))
        {
            return targetMovedRefusal(file);
        }
        // And the entry METADATA, for the same reason: the preview promises what a rewrite
        // destroys, and it promises it from the FIRST read. A comment or extra field that
        // appeared in the window would be lost without ever being named.
        if (entryMetadataAsRead != again.source().readEntryCarriedMetadata())
        {
            return targetMovedRefusal(file);
        }
        return contentDigestAsRead != null && !contentDigestAsRead.equals(again.source().sourceDigest())
            ? targetMovedRefusal(file)
            : null;
    }

    /**
     * The refusal for a target that changed between the parse and the fingerprint.
     *
     * @param file the target
     * @return the refusal JSON
     */
    private static String targetMovedRefusal(Path file)
    {
        return ToolResult.error("Nothing was written: " + file //$NON-NLS-1$
            + " changed while it was being read - what this call parsed is no longer what is on " //$NON-NLS-1$
            + "the path, so the preview would describe one file and the write would replace " //$NON-NLS-1$
            + "another. Read what is on the path now with mode '" + MODE_READ //$NON-NLS-1$
            + "' and re-send this write against it.").toJson(); //$NON-NLS-1$
    }
    /**
     * The whole file's digest, or {@code null} when it cannot be read - which the caller treats
     * as changed, the direction every clause here reasons in.
     *
     * @param file the target
     * @return the digest, or {@code null}
     */
    static String wholeFileDigest(Path file, long limit)
    {
        try
        {
            return MergeRulesFileIdentity.fileDigest(file, limit);
        }
        catch (IOException unreadable) // NOSONAR: unreadable means changed, see the javadoc
        {
            return null;
        }
    }
    /**
     * The target's content digest as it is NOW, defined the way the parser reads it so it is
     * comparable with the one taken before the prompt.
     *
     * @param file the target
     * @return the digest, or {@code null} when the file cannot be read or parsed - which the
     *         caller treats as changed, the direction the whole check reasons in
     */

    private static String currentDocumentDigest(Path file)
    {
        try
        {
            return MergeRulesCodec.read(file).source().sourceDigest();
        }
        catch (IOException | MergeRulesFormatException unverifiable) // NOSONAR: unverifiable is changed
        {
            return null;
        }
    }

    /**
     * Whether two paths name the SAME target. Compared by identity on the filesystem rather than
     * by spelling: a caller may pass the target as {@code basedOn} through a different but
     * equivalent path, and the digest taken from the parsed document is only reusable when the
     * two really are one file.
     * <p>
     * A {@code false} here is not a safe default at the call site, whatever it is for the
     * predicate: on an EXISTING target the replacement was authorized by this very relation, so
     * a {@code false} - a retargeted link, or an answer that could not be obtained - means the
     * authorization stopped holding, and the caller REFUSES rather than continuing another way.
     * A predicate whose failure mode reads like an ordinary answer cannot decide that on its
     * own, so it does not: it reports, and the consumer decides.
     * </p>
     *
     * @param base the basedOn path, or {@code null}
     * @param file the target
     * @return whether they are the same existing file
     */
    static boolean isSameTarget(Path base, Path file)
    {
        if (base == null)
        {
            return false;
        }
        if (base.equals(file))
        {
            return true;
        }
        try
        {
            return Files.isSameFile(base, file);
        }
        catch (IOException cannotTell) // NOSONAR: unverifiable is reported as "not the same"; see the javadoc
        {
            return false;
        }
    }

    static String targetChangedRefusal(Path file, BasicFileAttributes asRead,
        String digestAsRead, String archiveDigestAsRead)
    {
        String observed;
        try
        {
            observed = difference(file, asRead, digestAsRead, archiveDigestAsRead);
            if (observed == null)
            {
                return null;
            }
        }
        catch (NoSuchFileException e) // NOSONAR the absence is the observation
        {
            observed = "it is no longer there"; //$NON-NLS-1$
        }
        catch (IOException e)
        {
            observed = "what is on that path now could not be read (" + describe(e) + ')'; //$NON-NLS-1$
        }
        return ToolResult.error("Nothing was written: " + file //$NON-NLS-1$
            + " changed while consent was being asked - " + observed //$NON-NLS-1$
            + ". The preview the operator authorized, and the decisions this call was about to " //$NON-NLS-1$
            + "carry forward, describe the file as it was read BEFORE the prompt, so writing now " //$NON-NLS-1$
            + "would discard whatever was saved to it since. Read what is on the path now with " //$NON-NLS-1$
            + "mode '" + MODE_READ + "' and re-send this write against it: with " + KEY_BASED_ON //$NON-NLS-1$ //$NON-NLS-2$
            + "='" + file + "' to carry its current decisions in, or without " + KEY_BASED_ON //$NON-NLS-1$ //$NON-NLS-2$
            + " if it is gone and a fresh file is what you want. A fresh prompt then describes " //$NON-NLS-1$
            + "the file as it is now.").toJson(); //$NON-NLS-1$
    }

    private static String difference(Path file, BasicFileAttributes asRead, String digestAsRead,
        String archiveDigestAsRead) throws IOException
    {
        BasicFileAttributes present = Files.readAttributes(file, BasicFileAttributes.class);
        if (!present.isRegularFile())
        {
            return "what is on that path now is not a regular file"; //$NON-NLS-1$
        }
        else if (!MergeRulesFileIdentity.isTheFileRead(asRead, present))
        {
            return "its size or timestamps are not those of the file that was read"; //$NON-NLS-1$
        }
        else if (digestAsRead != null && !digestAsRead.equals(currentDocumentDigest(file)))
        {
            // The residue the attributes cannot see: same length, both instants preserved or
            // restored. Reached only when every attribute still matches, so it costs one read
            // of a file this call has already read - and it turns "a writer would have stamped
            // the mtime" from an assumption into something the code checked.
            return "its content is not the content that was read"; //$NON-NLS-1$
        }
        else if (archiveDigestAsRead != null
            && !archiveDigestAsRead.equals(wholeFileDigest(file, asRead.size())))
        {
            // Reached with the RULES unchanged: what moved is the archive around them - the
            // entry name or its metadata, the archive comment, an entry beside it. The write
            // replaces the whole file, so it would take that with it.
            return "the archive around it is not the archive that was read"; //$NON-NLS-1$
        }
        else if (!MergeRulesFileIdentity.isTheFileRead(asRead,
            Files.readAttributes(file, BasicFileAttributes.class)))
        {
            // Sampled AGAIN, after the digests were read. An open stream keeps reading the
            // inode it was given, so a replacement dropped onto the path while those reads
            // were in flight would hash the detached old file and agree with everything.
            // Re-reading the path afterwards catches that: the identity it names now is not
            // the one this call verified.
            return "it was replaced on that path while it was being verified"; //$NON-NLS-1$
        }
        else
        {
            return null;
        }
    }
}
