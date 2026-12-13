/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.read;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.MergeRulesFormatException;

/** Compares file attributes and digests before a verified replacement. */
public final class MergeRulesFileIdentity
{
    private MergeRulesFileIdentity()
    {
    }

    /**
     * Whether the file described by {@code present} is the same file as the one described by
     * {@code taken}. See {@code releaseReservation} for what the answer can and cannot tell apart.
     * <p>
     * The shape is required of EVERY platform and the key only narrows it, because a key that
     * matches proves nothing on its own: a delete-then-create on the same path can be handed back
     * the very inode the reservation held, so the foreign file wears the reservation's key. Not
     * package-private by accident - a test feeds this pair of descriptions directly, which is the
     * only way to model that reuse on a platform whose filesystem will not perform it.
     *
     * @param taken the identity recorded at the claim, always an empty regular file
     * @param present the identity read now
     * @return whether they describe one file
     */
    static boolean isTheSameFile(BasicFileAttributes taken, BasicFileAttributes present)
    {
        // The size is the literal 0 and not taken.size(), because the reservation is an EMPTY file
        // by construction - identifyReservation refuses to record anything else as an identity.
        // This is the half that holds onto the case that costs something, whatever any key says: a
        // replacement carrying rules is not empty.
        return present.isRegularFile() && present.size() == 0 && sameStampsAndKey(taken, present);
    }

    /**
     * Whether the file described by {@code present} is the file that was READ - the same question
     * {@link #isTheSameFile} asks about a reservation, asked about a file of any size.
     * <p>
     * The two differ in one clause and share the rest: a reservation is known to be empty, so its
     * size is compared against zero, while a file that was read is compared against the size it
     * had when it was read. Everything the shared tail can and cannot tell apart is the same, and
     * {@code releaseReservation} states it: the key only NARROWS the shape, because a
     * delete-then-create can be handed back the very inode the first file held, and the residue
     * the check cannot see is a replacement wearing the same size and both the same instants -
     * which a POSIX store's inode reuse and NTFS file-system tunnelling both make reachable.
     * <p>
     * <b>The access time is deliberately not compared.</b> The caller that holds a description
     * taken before a prompt has ordinarily READ the file in between - that is what it holds the
     * description for - and a read updates the access time on the stores that keep one. Comparing
     * it would refuse every such caller, which is a false refusal rather than a strict one.
     *
     * @param read the description taken when the file was read
     * @param present the description read now
     * @return whether they describe one unchanged file
     */
    public static boolean isTheFileRead(BasicFileAttributes read, BasicFileAttributes present)
    {
        return present.isRegularFile() && present.size() == read.size()
            && sameStampsAndKey(read, present);
    }

    /**
     * The digest of the bytes a read consumed, recorded on the document by {@link MergeRulesCodec#read} and
     * re-taken by {@link #documentDigest} - the pair a caller compares to prove that the file it
     * is about to replace still holds what it parsed.
     *
     * @param content the bytes that were parsed
     * @return their hex SHA-256
     */
    static String digestOf(byte[] content)
    {
        MessageDigest digest;
        try
        {
            digest = MessageDigest.getInstance("SHA-256"); //$NON-NLS-1$
        }
        catch (NoSuchAlgorithmException impossible)
        {
            // Every conforming JRE ships SHA-256; there is no fallback that would be honest here.
            throw new IllegalStateException("SHA-256 is required to verify the target", impossible); //$NON-NLS-1$
        }
        return HexFormat.of().formatHex(digest.digest(content));
    }

    /**
     * The digest of the file as a whole, byte for byte.
     * <p>
     * For an ARCHIVE this is the honest snapshot: the write replaces the entire file, so the
     * entire file is what must not have changed under it - the entry content, its name, its
     * comment and extra field, the archive comment, the entries beside it and every structural
     * detail this code does not model. Comparing those one at a time meant a new gap for every
     * attribute nobody had listed yet.
     * </p>
     *
     * @param file the file to digest
     * @return the hex SHA-256 of its bytes
     * @throws IOException when it cannot be read - which a caller comparing digests must treat
     *             as changed
     */
    public static String fileDigest(Path file) throws IOException
    {
        return fileDigest(file, Long.MAX_VALUE);
    }

    /**
     * The same digest, refusing to read more than {@code limit} bytes.
     * <p>
     * The bound belongs to the READ, not to a {@code stat} in front of it: an archive replaced
     * between the two would be streamed whole no matter what the earlier size said. Stopping
     * the stream itself is what makes the work bounded by construction.
     * </p>
     *
     * @param file the file to digest
     * @param limit the largest number of bytes this read may consume
     * @return the hex SHA-256 of its bytes
     * @throws IOException when it cannot be read, or holds more than {@code limit} bytes
     */
    public static String fileDigest(Path file, long limit) throws IOException
    {
        MessageDigest digest;
        try
        {
            digest = MessageDigest.getInstance("SHA-256"); //$NON-NLS-1$
        }
        catch (NoSuchAlgorithmException impossible)
        {
            throw new IllegalStateException("SHA-256 is required to verify the target", impossible); //$NON-NLS-1$
        }
        byte[] buffer = new byte[8192];
        try (InputStream in = Files.newInputStream(file))
        {
            long consumed = 0;
            int read;
            while ((read = in.read(buffer)) > 0)
            {
                consumed += read;
                if (consumed > limit)
                {
                    throw new IOException("Nothing was written: " + file //$NON-NLS-1$
                        + " grew past the " + limit + " bytes it held when it was read, so it is " //$NON-NLS-1$ //$NON-NLS-2$
                        + "no longer the file this call verified and is not read any further."); //$NON-NLS-1$
                }
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }
    /**
     * Re-reads a file the way {@link MergeRulesCodec#read} would - the zip entry's bytes for an archive, the
     * bounded file otherwise - and returns their digest, WITHOUT keeping the parsed document.
     * <p>
     * The definition of "the bytes" is deliberately the parser's, not the filesystem's: it is
     * bounded by {@link MergeRulesCodec#MAX_DOCUMENT_BYTES} the same way, and for a large archive holding a small
     * settings entry it hashes the entry rather than the archive. That is what makes the answer
     * comparable with {@link MergeRulesDocument.Source#sourceDigest()}.
     * </p>
     *
     * @param file the file to digest
     * @return the digest of the bytes a read would parse
     * @throws IOException when the file cannot be read
     * @throws MergeRulesFormatException when it is not a readable merge-settings document - which
     *             a caller comparing digests must treat as changed
     */
    public static String documentDigest(Path file) throws IOException, MergeRulesFormatException
    {
        return read(file).source().sourceDigest();
    }

    /**
     * The half {@link #isTheSameFile} and {@link #isTheFileRead} share: both instants, and the key
     * where the store answers one.
     *
     * @param before the description taken earlier
     * @param present the description read now
     * @return whether the two instants match and the key does not contradict them
     */
    private static boolean sameStampsAndKey(BasicFileAttributes before, BasicFileAttributes present)
    {
        if (!before.creationTime().equals(present.creationTime())
            || !before.lastModifiedTime().equals(present.lastModifiedTime()))
        {
            return false;
        }
        Object claimedKey = before.fileKey();
        Object presentKey = present.fileKey();
        if (claimedKey == null && presentKey == null)
        {
            return true;
        }
        // A store that answers a key adds a discriminator the shape does not have, and a side
        // that answers none where the other did is a different file by that alone.
        return claimedKey != null && claimedKey.equals(presentKey);
    }
}
