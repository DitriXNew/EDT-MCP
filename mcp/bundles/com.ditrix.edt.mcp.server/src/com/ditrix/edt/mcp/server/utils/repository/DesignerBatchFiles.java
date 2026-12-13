/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.repository;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.EnumSet;
import java.util.Set;

import com.ditrix.edt.mcp.server.host.PluginState;
import com.ditrix.edt.mcp.server.host.PluginContext;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.ipc.PrivatePaths;

/**
 * The private directory that holds the {@code /@} parameter file, the {@code -Objects} file and the {@code /Out} log of
 * each Designer launch: {@code <workspace>/.metadata/.plugins/com.ditrix.edt.mcp.server/repository-batch}.
 * <p>
 * The directory is owner-only ({@code rwx------} on POSIX; on Windows an explicit owner-only ACL that its files
 * inherit, through {@link PrivatePaths}). Each file is created new, {@code rw-------} on POSIX, and deleted right
 * after the process exits; {@link #cleanLeftovers(Path)} removes what a crash left behind, at plugin start.
 */
public final class DesignerBatchFiles
{
    /** The prefix of every file this class creates; cleanup touches nothing else. */
    static final String PREFIX = "edtmcp-designer-"; //$NON-NLS-1$

    /** The directory name under the plugin state location. */
    static final String DIRECTORY = "repository-batch"; //$NON-NLS-1$

    /** A log larger than this is read only up to it and reported as cut. */
    static final int MAX_LOG_BYTES = 4 * 1024 * 1024;

    private DesignerBatchFiles()
    {
    }

    /** The output log, as read. */
    record LogText(String text, boolean cut)
    {
    }

    /**
     * @return the default directory under the plugin state location
     * @throws IOException when the state location cannot be resolved
     */
    static Path defaultDirectory() throws IOException
    {
        PluginContext plugin = PluginState.current();
        if (plugin == null)
        {
            throw new IOException("The EDT MCP plugin is not active, so it has no state location."); //$NON-NLS-1$
        }
        // The real path: a workspace reached through a link must not fail the no-links check of PrivatePaths.
        return plugin.getStateLocation().toFile().toPath().toRealPath().resolve(DIRECTORY);
    }

    /**
     * Creates or verifies the owner-only directory.
     *
     * @param directory an absolute, normalized path
     * @return the directory
     * @throws IOException when it cannot be made private
     */
    static Path prepare(Path directory) throws IOException
    {
        return PrivatePaths.directory(directory);
    }

    /**
     * Creates a new owner-only file with the given content.
     *
     * @param directory the private directory from {@link #prepare(Path)}
     * @param name the file name, which starts with {@link #PREFIX}
     * @param content the bytes
     * @return the file
     * @throws IOException when it exists already or cannot be written
     */
    static Path create(Path directory, String name, byte[] content) throws IOException
    {
        Path file = directory.resolve(name);
        boolean posix = PrivatePaths.posix(directory);
        FileAttribute<?>[] attributes = posix
            ? new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))} //$NON-NLS-1$
            : new FileAttribute<?>[0];
        Set<StandardOpenOption> options = EnumSet.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        // CREATE_NEW: when the open fails (the name exists already, among others) the file is not ours to delete.
        SeekableByteChannel channel = Files.newByteChannel(file, options, attributes);
        try (channel)
        {
            ByteBuffer buffer = ByteBuffer.wrap(content);
            while (buffer.hasRemaining())
            {
                channel.write(buffer);
            }
        }
        catch (IOException | RuntimeException e)
        {
            // This call created the file: remove the part it wrote.
            delete(file);
            throw e;
        }
        return file;
    }

    /**
     * Reads the {@code /Out} log: UTF-8, BOM removed, at most {@link #MAX_LOG_BYTES}; when it was cut, the incomplete last line is dropped.
     *
     * @param log the log file
     * @return the text, or {@code null} when Designer left no log
     * @throws IOException when it exists but cannot be read
     */
    static LogText readLog(Path log) throws IOException
    {
        byte[] bytes;
        boolean cut;
        try (SeekableByteChannel channel = Files.newByteChannel(log, StandardOpenOption.READ,
            LinkOption.NOFOLLOW_LINKS))
        {
            long size = channel.size();
            cut = size > MAX_LOG_BYTES;
            ByteBuffer buffer = ByteBuffer.allocate((int)Math.min(size, MAX_LOG_BYTES));
            while (buffer.hasRemaining() && channel.read(buffer) > 0)
            {
                // fill the buffer
            }
            bytes = new byte[buffer.position()];
            System.arraycopy(buffer.array(), 0, bytes, 0, bytes.length);
        }
        catch (NoSuchFileException e)
        {
            return null;
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF')
        {
            text = text.substring(1);
        }
        if (cut)
        {
            // The byte cut can fall inside a line, even inside an echoed credential that no scrubber could match
            // in part: the incomplete last line is dropped.
            int end = Math.max(text.lastIndexOf('\n'), text.lastIndexOf('\r'));
            text = text.substring(0, end + 1);
        }
        return new LogText(text, cut);
    }

    /**
     * Deletes one file of ours; a failure is logged, never thrown, and the startup cleanup takes the file later.
     *
     * @param file the file, may be {@code null}
     * @return whether the file is gone
     */
    static boolean delete(Path file)
    {
        if (file == null)
        {
            return true;
        }
        try
        {
            Files.deleteIfExists(file);
            return true;
        }
        catch (IOException | RuntimeException e)
        {
            Log.warning("Could not delete the Designer batch file " + file.getFileName() //$NON-NLS-1$
                + "; it is removed at the next EDT start: " + e.getClass().getSimpleName()); //$NON-NLS-1$
            return false;
        }
    }

    /**
     * Deletes every file with {@link #PREFIX} in the directory: what a crash left behind. Other files are left alone.
     *
     * @param directory the directory, may be absent
     * @return how many files were deleted
     * @throws IOException when the directory cannot be listed
     */
    static int cleanLeftovers(Path directory) throws IOException
    {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))
        {
            return 0;
        }
        int deleted = 0;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory, PREFIX + "*")) //$NON-NLS-1$
        {
            for (Path file : files)
            {
                if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && delete(file))
                {
                    deleted++;
                }
            }
        }
        return deleted;
    }

    /**
     * Removes the leftovers of a crashed launch at plugin start, before any launch of this EDT. Never throws.
     */
    public static void cleanLeftoversOnStartup()
    {
        try
        {
            int deleted = cleanLeftovers(defaultDirectory());
            if (deleted > 0)
            {
                Log.info("Removed " + deleted + " Designer batch file(s) left by an earlier EDT session."); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        catch (IOException | RuntimeException e)
        {
            Log.warning("Could not clean the Designer batch directory: " + e); //$NON-NLS-1$
        }
    }
}
