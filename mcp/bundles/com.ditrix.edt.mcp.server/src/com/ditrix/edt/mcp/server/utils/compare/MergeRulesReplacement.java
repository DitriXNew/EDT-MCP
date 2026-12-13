/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.MAX_DOCUMENT_BYTES;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.XML_EXTENSION;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.serialize;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.Target;

/** Prepares the replacement bytes and preserves filesystem permissions before publication. */
final class MergeRulesReplacement
{
    private MergeRulesReplacement()
    {
    }

    /**
     * The bytes that land on disk: the serialized document, or that document inside the single zip
     * entry a comparison restores from.
     * <p>
     * Assembled in memory rather than streamed into the temporary, and that is not laziness: the
     * serializer already builds the whole text as one {@code String}, so the archive costs one
     * more copy of a document this class bounds at {@link MergeRulesCodec#MAX_DOCUMENT_BYTES} on the way in -
     * against a partially written archive if the assembly threw half way through the file.
     *
     * <h2>The bound is enforced on the way OUT as well</h2>
     * {@link MergeRulesCodec#MAX_DOCUMENT_BYTES} used to be a rule about sources this codec accepts, and nothing
     * checked what it produced. A document that arrives just under the bound and grows - one more
     * decision, or simply the canonical printing expanding a compact source - serialises past it,
     * lands on disk, and is reported as written; the next {@link MergeRulesCodec#read(Path)} of that file, and
     * every same-path rewrite after it, then refuses this tool's OWN output as too large. So the
     * serialised bytes are measured here, against the same number and by the same count the
     * reader uses, and an oversized document is refused instead of written.
     * <p>
     * <b>For a zip it is the ENTRY that is measured, not the archive.</b> {@link MergeRulesArchive#readZip(Path)}
     * bounds what the entry EXPANDS to, so these very bytes are what the next read will count -
     * and a merge-settings document is repetitive enough to compress by orders of magnitude, so
     * measuring the archive would wave through exactly the files that cannot be read back.
     *
     * @param document the document to write
     * @param zipEntryId the zip entry's name without its extension, or {@code null} for bare xml
     * @param target what the caller has established about a file already on the path, so the
     *     refusal can say what became of it
     * @return the file's content
     * @throws IOException when the archive cannot be assembled, or when the document serialises
     *     past {@link MergeRulesCodec#MAX_DOCUMENT_BYTES} - in which case nothing has been written
     */
    static byte[] bodyOf(MergeRulesDocument document, String zipEntryId, Target target)
        throws IOException
    {
        byte[] xml = serialize(document).getBytes(StandardCharsets.UTF_8);
        if (xml.length > MAX_DOCUMENT_BYTES)
        {
            throw new IOException(tooLargeToWrite(xml.length, zipEntryId, target));
        }
        if (zipEntryId == null)
        {
            return xml;
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes))
        {
            // '<id>.xml', exactly as ComparisonManager.serializeMergeSettings names it. The reader
            // strips the extension before matching, so the extension itself is free - the STEM is
            // the address, and it is the caller's, not this method's.
            zip.putNextEntry(new ZipEntry(zipEntryId + XML_EXTENSION));
            zip.write(xml);
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    /**
     * Carries the POSIX mode of whatever is on {@code target} onto the {@code replacement} that
     * is about to take its place, and ATTEMPTS its owning group.
     * <p>
     * <b>Neither step is unconditional, so this method does not preserve "the target's
     * permissions".</b> The mode is applied only where the store accepts it - a
     * {@code setPosixFilePermissions} the filesystem answers as unsupported is skipped and the
     * temporary keeps its own mode - and every failure of the group step is swallowed. One
     * attribute is carried where it can be, the other is tried; nothing else about the file's
     * security is touched.
     * <p>
     * A move replaces an inode, so without this the replacement arrives wearing
     * {@code Files.createTempFile}'s own mode - owner-only - and the group of whoever ran the
     * write, and a merge-rules file a team shares becomes unreachable to everyone but that
     * account. Nothing about that is visible in the answer the caller gets: the write succeeds and
     * reports the rules as written.
     * <p>
     * <b>The group is ATTEMPTED for the same reason the mode is carried, and the attempt is
     * BEST-EFFORT.</b>
     * A file shared through a secondary group - {@code rw-rw-r--} owned by {@code developers} -
     * keeps its mode across the move and still stops being writable by the team, because the group
     * those {@code rw-} bits apply to is no longer the team's. Preserving the mode while dropping
     * the group preserves the half that does nothing on its own. It is still only ATTEMPTED, and
     * the guide says so rather than promising the group is kept: setting one needs the account to
     * belong to it, so where the filesystem says no the file lands with the group it was created
     * with.
     *
     * <h2>DECLARED LIMITATION: the user OWNER is not carried, and no write is refused over it</h2>
     * The file that ends up on the path is the temporary, so it belongs to whichever account the
     * temporary was created for; where that differs from the target's owner, the owner CHANGES -
     * silently, exactly the way the mode used to. Both ways of doing better were tried and are
     * worse:
     * <ul>
     * <li><b>Preserving it is not GUARANTEED by anything public.</b> {@code Files.getOwner} and
     * {@code Files.setOwner} are public and do exist, so what is missing is the guarantee rather
     * than the API. The replacing move goes through {@code MoveFileEx} on the platform this plugin
     * runs on, which brings the TEMPORARY's whole security descriptor onto the path; applying an
     * owner afterwards needs a privilege an ordinary account does not hold, and the ACL view cannot
     * represent a full descriptor. That same descriptor swap is why the target's ACL does not
     * survive either, even where the owner happens to match.</li>
     * <li><b>So "preserve it or refuse the write" is a refusal in ORDINARY cases</b> - a target
     * left owned by {@code BUILTIN\Administrators} by one elevated run, or by a colleague's
     * account on a share - which trades a quiet defect for a rules file that cannot be saved at
     * all. That is the more expensive of the two, so it was withdrawn.</li>
     * <li><b>Writing into the existing file instead of replacing it is worse again.</b> The right
     * to replace a file through its directory is not the right to open THAT file for writing, and
     * a failure after the truncate leaves a partial file on the path where a concurrent reader can
     * see it - which is precisely what the temporary-then-move exists to prevent.</li>
     * </ul>
     * The limitation is therefore declared - here, in {@code write}, and in the tool's guide - and
     * the advice that follows from it is the caller's to act on: do not aim a write at a file that
     * belongs to another account.
     * <p>
     * Three things are deliberately NOT done here.
     * <ul>
     * <li><b>Nothing is invented for a path that is empty.</b> A target that does not exist has no
     * mode or group to inherit, and Java cannot read the process umask, so guessing one would be
     * this method asserting a permission set nobody chose. Such a file keeps the temporary's own,
     * which is the restrictive direction. Note that a {@link Target#MUST_NOT_EXIST} write does NOT
     * reach this case: its reservation is already on the path, created with the process default,
     * and that is what gets carried.</li>
     * <li><b>A filesystem without POSIX permissions is not a failure.</b> Windows has no mode or
     * group to carry, and the view is simply absent there; treating that as an error would make
     * every write on Windows fail over a concept that does not exist on it. This method is then a
     * no-op from end to end, which is the limitation above stated in code.</li>
     * <li><b>A group that cannot be set is a SKIP, not a write failure.</b> Changing a group is
     * refused whenever the account does not belong to the target's group - a file left behind by a
     * colleague, a shared directory the writer is not a member of - and the filesystem may not
     * support the operation at all. Refusing the whole write over it would turn a rules file that
     * saves perfectly well today into one that cannot be saved, over a permission the caller never
     * asked this tool to manage; the mode is still carried, and the file still lands. That is why
     * the group is attempted AFTER the mode, and why the two swallow DIFFERENT amounts: the
     * group's failures are swallowed wholesale, while applying the mode swallows only the store's
     * {@code UnsupportedOperationException} - an {@link IOException} from applying it still fails
     * the write, before the move, with the target untouched.</li>
     * </ul>
     *
     * @param target the file about to be replaced
     * @param replacement the temporary that will replace it
     * @throws IOException when the mode was read and applying it failed with an I/O error - which
     *     happens before the move, so the target is still untouched and the caller's cleanup runs.
     *     A store that answers "no such concept" is NOT an I/O error and is skipped instead
     */
    static void inheritPermissions(Path target, Path replacement) throws IOException
    {
        PosixFileAttributeView view =
            Files.getFileAttributeView(target, PosixFileAttributeView.class);
        if (view == null)
        {
            return;
        }
        PosixFileAttributes attributes;
        try
        {
            attributes = view.readAttributes();
        }
        catch (NoSuchFileException e) // NOSONAR nothing on the path is a state, not a failure
        {
            // Read rather than probed with exists(): one syscall answers both questions, and a
            // check followed by a read can be overtaken between the two.
            return;
        }
        catch (UnsupportedOperationException e) // NOSONAR the filesystem answered "no such concept"
        {
            // The view existed but the store does not really keep POSIX attributes.
            return;
        }
        try
        {
            Files.setPosixFilePermissions(replacement, attributes.permissions());
        }
        catch (UnsupportedOperationException e) // NOSONAR as above, on the writing side
        {
            // Nothing to carry onto: the temporary's own mode stands.
        }
        inheritGroup(replacement, attributes.group());
    }

    /**
     * Carries one group onto the replacement, and gives up quietly when it cannot.
     * <p>
     * Every way this can fail is a fact about the account and the filesystem rather than about the
     * write: the process may not belong to that group, the store may not implement the operation,
     * a security policy may forbid it. None of them is a reason to refuse to save the caller's
     * rules, so none of them is allowed to escape - the file lands with its mode carried and its
     * group left as created, which is the state the whole write had before this existed. Carrying
     * the group is BEST-EFFORT, and the guide says so rather than promising it is kept.
     *
     * @param replacement the temporary that will replace the target
     * @param group the target's group, or {@code null} when the attributes carried none
     */
    private static void inheritGroup(Path replacement, GroupPrincipal group)
    {
        if (group == null)
        {
            return;
        }
        PosixFileAttributeView view =
            Files.getFileAttributeView(replacement, PosixFileAttributeView.class);
        if (view == null)
        {
            return;
        }
        try
        {
            view.setGroup(group);
        }
        catch (IOException | UnsupportedOperationException | SecurityException e) // NOSONAR see above
        {
            // Not this write's business to fail over. See the javadoc above for why each of these
            // is an ordinary state of a shared filesystem rather than an error.
        }
    }

    /**
     * Removes one file this write created, attaching a removal failure to the failure on its way
     * out rather than replacing it.
     *
     * @param file the file to remove
     * @param failure the failure being reported
     */
    static void cleanUp(Path file, Exception failure)
    {
        try
        {
            Files.deleteIfExists(file);
        }
        catch (IOException suppressed)
        {
            failure.addSuppressed(suppressed);
        }
    }

    /**
     * The refusal for a document whose OWN serialisation runs past {@link MergeRulesCodec#MAX_DOCUMENT_BYTES}.
     * <p>
     * Kept apart from {@link MergeRulesInput#tooLarge(String, String)} because the two say different things: that
     * one reports a source that was not read, this one reports a file that was not written - and
     * what the caller most needs to know here is that whatever was already on the path is still
     * there, untouched, which a reading refusal has no occasion to state.
     *
     * @param bytes what the document serialised to
     * @param zipEntryId the zip entry's name, or {@code null} when a bare xml file was being
     *     written - it decides only whether the entry/archive distinction is worth stating
     * @param target what the caller had established about the path, which is what decides whether
     *     there was a file to leave alone
     * @return the message
     */
    private static String tooLargeToWrite(int bytes, String zipEntryId, Target target)
    {
        return "the merge-settings document this call would write runs to " + bytes //$NON-NLS-1$
            + " bytes, past the " + (MAX_DOCUMENT_BYTES / (1024 * 1024)) //$NON-NLS-1$
            + " MB this codec reads back" //$NON-NLS-1$
            + (zipEntryId == null ? "" //$NON-NLS-1$
                : " - which is measured on the entry as it EXPANDS, these same bytes, and not on " //$NON-NLS-1$
                    + "the compressed archive") //$NON-NLS-1$
            + ", so the file would be one this tool could not read again and could not update in " //$NON-NLS-1$
            + "place. Nothing was written, and " //$NON-NLS-1$
            + (target == Target.MAY_BE_REPLACED
                ? "the file already on the path was left exactly as it was." //$NON-NLS-1$
                : "nothing was created on the path.") //$NON-NLS-1$
            + " A real merge-settings file records one line per decision somebody made, so check " //$NON-NLS-1$
            + "what the document this write started from actually holds."; //$NON-NLS-1$
    }
}
