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
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.CoreException;

import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;

/** Per-invocation bounded disk reader for saved text templates, independent of BSL reads. */
public final class TextTemplateSearch
{
    public static final int MAX_FILE_BYTES = 256 * 1024;
    public static final int MAX_TOTAL_BYTES = 4 * 1024 * 1024;
    public static final int MAX_SNIPPET_CHARS = 300;

    private int bytesRead;
    private int oversizedFiles;
    private int budgetSkippedFiles;

    /** @return whether the src-relative path is a candidate; metadata must still be checked */
    public static boolean isTemplate(String path)
    {
        String[] parts = path.split("/", -1); //$NON-NLS-1$
        int count = parts.length;
        return (count == 3 || count == 5) && "Template.txt".equals(parts[count - 1]) //$NON-NLS-1$
            && ((count == 3 && "CommonTemplates".equals(parts[0])) //$NON-NLS-1$
                || (count == 5 && "Templates".equals(parts[2]) //$NON-NLS-1$
                    && MetadataTypeUtils.getTypeByDirectoryName(parts[0]) != null));
    }

    /** Checks metadata in the shared BM read boundary; no model object escapes and no readiness wait is added. */
    public static boolean isTextTemplate(ProjectContext context, String path)
    {
        return ReadToolExecution.readOnHost(context.project(), "Check text template metadata", () -> { //$NON-NLS-1$
            var root = context.resolveMetadataRootInTransaction();
            if (!root.ok())
            {
                throw new IllegalStateException(root.errorJson());
            }
            return isTextTemplate(root.scope(), path);
        });
    }

    /** Resolves only canonical saved paths, by programmatic Name, inside the caller's read boundary. */
    static boolean isTextTemplate(MetadataScope scope, String path)
    {
        if (!isTemplate(path))
        {
            return false;
        }
        if (scope == null || scope.externalRootUnavailable()
            || (!scope.isExternalObjects() && scope.configuration() == null))
        {
            throw new IllegalStateException("Template metadata root is unavailable"); //$NON-NLS-1$
        }
        String[] parts = path.split("/"); //$NON-NLS-1$
        String fqn = MetadataTypeUtils.getTypeByDirectoryName(parts[0]) + '.' + parts[1];
        if (parts.length == 5)
        {
            fqn += ".Template." + parts[3]; //$NON-NLS-1$
        }
        var node = MetadataNodeResolver.resolveExisting(scope, fqn);
        if (node == null || !(node.object instanceof BasicTemplate template))
        {
            return false;
        }
        if (template.eIsProxy() || template.getTemplateType() == null)
        {
            throw new IllegalStateException("Template metadata is not loaded: " + path); //$NON-NLS-1$
        }
        return template.getTemplateType() == TemplateType.TEXT_DOCUMENT
            && fqn.equals(MetadataNodeResolver.addressOf(template));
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
                return null; // NOSONAR null = skipped by a size limit, distinct from an empty file
            }
            int remaining = MAX_TOTAL_BYTES - bytesRead;
            if (channel.size() > remaining)
            {
                budgetSkippedFiles++;
                return null; // NOSONAR null = skipped by a size limit, distinct from an empty file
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
                return null; // NOSONAR null = skipped by a size limit, distinct from an empty file
            }
            buffer.flip();
            Charset charset = bomCharset(buffer);
            if (charset == null)
            {
                try
                {
                    charset = Charset.forName(file.getCharset());
                }
                catch (CoreException e)
                {
                    throw new IOException("Cannot determine text template charset", e); //$NON-NLS-1$
                }
            }
            return charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(buffer).toString().lines().toList();
        }
    }

    /** A Unicode BOM determines the encoding and is not part of the searchable text or its columns. */
    private static Charset bomCharset(ByteBuffer buffer)
    {
        int length = buffer.remaining();
        if (length >= 4 && (buffer.getInt(0) == 0x0000feff || buffer.getInt(0) == 0xfffe0000))
        {
            Charset charset = Charset.forName(buffer.getInt(0) == 0x0000feff
                ? "UTF-32BE" : "UTF-32LE"); //$NON-NLS-1$ //$NON-NLS-2$
            buffer.position(4);
            return charset;
        }
        if (length >= 3 && buffer.get(0) == (byte)0xef
            && buffer.get(1) == (byte)0xbb && buffer.get(2) == (byte)0xbf)
        {
            buffer.position(3);
            return StandardCharsets.UTF_8;
        }
        if (length >= 2 && (buffer.getShort(0) == (short)0xfeff || buffer.getShort(0) == (short)0xfffe))
        {
            Charset charset = buffer.getShort(0) == (short)0xfeff
                ? StandardCharsets.UTF_16BE : StandardCharsets.UTF_16LE;
            buffer.position(2);
            return charset;
        }
        return null;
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
