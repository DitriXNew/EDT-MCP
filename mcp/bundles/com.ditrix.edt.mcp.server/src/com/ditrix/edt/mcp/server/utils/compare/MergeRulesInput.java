/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.MAX_DOCUMENT_BYTES;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/** Bounds plain and decompressed input before parsing the document. */
final class MergeRulesInput
{
    private MergeRulesInput()
    {
    }

    /** Working buffer size for the bounded read. */
    private static final int READ_CHUNK_BYTES = 64 * 1024;

    /**
     * The one refusal for a source that runs past {@link MergeRulesCodec#MAX_DOCUMENT_BYTES}, whichever source it
     * was.
     * <p>
     * One wording rather than one per container: the bound is the same number for the same reason,
     * and a caller who met it on a zip must not have to learn a second sentence to recognise it on
     * a file. Only the subject and the way out differ, because those really do.
     *
     * @param subject what ran past the bound, as a phrase ending in the verb, e.g.
     *            {@code "The file 'x' runs"}
     * @param advice what the caller can do about it
     * @return the message
     */
    static String tooLarge(String subject, String advice)
    {
        return subject + " past " + (MAX_DOCUMENT_BYTES / (1024 * 1024)) //$NON-NLS-1$
            + " MB and was not read. A merge-settings file records one line per decision somebody " //$NON-NLS-1$
            + "made, so a real one is orders of magnitude smaller; something this large is not " //$NON-NLS-1$
            + "one, and parsing it would spend the workbench's heap on it. " + advice; //$NON-NLS-1$
    }

    /**
     * Reads a stream fully, but refuses to grow past a bound.
     * <p>
     * The bound is measured on what is ACTUALLY READ and never on what the container claims: a zip
     * header carries an uncompressed size the archive itself supplies, so trusting it would let a
     * hostile archive declare any size it likes and still inflate without limit. Reading stops one
     * byte past the bound, so an oversized entry costs the bound and not the entry.
     *
     * @param in the stream, closed by the caller
     * @param limit the largest number of bytes that may be returned
     * @return the bytes, or {@code null} when the stream holds more than {@code limit}
     * @throws IOException when the stream cannot be read
     */
    static byte[] readAtMost(InputStream in, int limit) throws IOException
    {
        byte[] buffer = new byte[READ_CHUNK_BYTES];
        ByteArrayOutputStream collected = new ByteArrayOutputStream();
        int total = 0;
        int read;
        while ((read = in.read(buffer, 0, Math.min(buffer.length, limit + 1 - total))) > 0)
        {
            total += read;
            if (total > limit)
            {
                return null; // NOSONAR null = over the limit, distinct from an empty stream
            }
            collected.write(buffer, 0, read);
        }
        return collected.toByteArray();
    }
}
