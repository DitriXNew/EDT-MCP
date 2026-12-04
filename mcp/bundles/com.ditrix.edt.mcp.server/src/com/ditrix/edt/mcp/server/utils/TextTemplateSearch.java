/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.CoreException;

/** Per-invocation bounded disk reader for saved text templates, independent of BSL reads. */
public final class TextTemplateSearch
{
    public static final int MAX_FILE_BYTES = 256 * 1024;
    public static final int MAX_TOTAL_BYTES = 4 * 1024 * 1024;
    public static final int MAX_SNIPPET_CHARS = 300;

    private int bytesRead;
    private int oversizedFiles;
    private int budgetSkippedFiles;

    /** @return whether the src-relative path names a common or object text template */
    public static boolean isTemplate(String path)
    {
        String[] parts = path.split("/"); //$NON-NLS-1$
        int count = parts.length;
        return count >= 3 && "Template.txt".equals(parts[count - 1]) //$NON-NLS-1$
            && ((count == 3 && "CommonTemplates".equals(parts[0])) //$NON-NLS-1$
                || (count >= 5 && "Templates".equals(parts[count - 3]))); //$NON-NLS-1$
    }

    /**
     * Reads the complete file or returns null for a limit skip. Size checks avoid reading known
     * oversized files; the channel is also bounded if a file grows during the call. Actual bytes,
     * including bytes from a failed read, consume the shared budget. No unbounded reader fallback.
     *
     * @throws IOException when no local saved file exists or it cannot be read
     */
    public List<String> read(IFile file) throws IOException
    {
        if (file.getLocation() == null)
        {
            throw new IOException("Text template has no local saved path"); //$NON-NLS-1$
        }
        try (SeekableByteChannel channel = Files.newByteChannel(file.getLocation().toFile().toPath()))
        {
            if (channel.size() > MAX_FILE_BYTES)
            {
                oversizedFiles++;
                return null;
            }
            int remaining = MAX_TOTAL_BYTES - bytesRead;
            if (channel.size() > remaining)
            {
                budgetSkippedFiles++;
                return null;
            }
            ByteBuffer buffer = ByteBuffer.allocate(Math.min(MAX_FILE_BYTES, remaining));
            while (buffer.hasRemaining())
            {
                int count = channel.read(buffer);
                if (count < 0)
                {
                    break;
                }
                bytesRead += count;
            }
            // An EOF probe would itself exceed the byte budget at its exact boundary.
            if (channel.size() > buffer.position())
            {
                if (channel.size() > MAX_FILE_BYTES)
                {
                    oversizedFiles++;
                }
                else
                {
                    budgetSkippedFiles++;
                }
                return null;
            }
            buffer.flip();
            Charset charset = StandardCharsets.UTF_8;
            boolean bom = buffer.remaining() >= 3 && buffer.get(0) == (byte)0xef
                && buffer.get(1) == (byte)0xbb && buffer.get(2) == (byte)0xbf;
            if (bom)
            {
                buffer.position(3);
            }
            else
            {
                try
                {
                    charset = Charset.forName(file.getCharset());
                }
                catch (CoreException e)
                {
                    // EDT text exports are UTF-8 when no workspace charset is available.
                    charset = StandardCharsets.UTF_8;
                }
            }
            return charset.decode(buffer).toString().lines().toList();
        }
    }

    /** @return a bounded window around the first occurrence, with no added context lines */
    public static String snippet(String line, int matchStart)
    {
        int start = Math.max(0, matchStart - MAX_SNIPPET_CHARS / 2);
        int end = Math.min(line.length(), start + MAX_SNIPPET_CHARS);
        start = Math.max(0, end - MAX_SNIPPET_CHARS);
        if (start > 0 && Character.isLowSurrogate(line.charAt(start)))
        {
            start++;
        }
        if (end < line.length() && Character.isHighSurrogate(line.charAt(end - 1)))
        {
            end--;
        }
        return line.substring(start, end);
    }

    public int getBytesRead()
    {
        return bytesRead;
    }

    public int getOversizedFiles()
    {
        return oversizedFiles;
    }

    public int getBudgetSkippedFiles()
    {
        return budgetSkippedFiles;
    }

    public boolean isComplete()
    {
        return oversizedFiles == 0 && budgetSkippedFiles == 0;
    }
}
