/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.exportxml;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import java.util.function.Consumer;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.utils.BinaryToXmlConverter;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;

/** Atomically swaps the staged tree, preserving the previous output if rollback fails. */
final class ExportPublication
{
    private final ExportSupport support;

    ExportPublication(ExportSupport support)
    {
        this.support = support;
    }

    static BasicFileAttributes readDestination(Path outputPath) throws IOException
    {
        try
        {
            return Files.readAttributes(outputPath, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        }
        catch (NoSuchFileException absent)
        {
            return null;
        }
    }

    Path publish(Path staging, Path outputPath, BasicFileAttributes expected, boolean emptyOnly,
        Consumer<Path> published)
        throws IOException
    {
        BasicFileAttributes current = readDestination(outputPath);
        if (!sameDestination(expected, current))
        {
            throw new PublicationRefusedException("outputPath changed during export: " + outputPath //$NON-NLS-1$
                + ". Use a fresh outputPath.", null); //$NON-NLS-1$
        }
        if (current == null)
        {
            try
            {
                support.moveDirectory(staging, outputPath);
            }
            catch (IOException failure)
            {
                throw new PublicationRefusedException("Cannot atomically publish outputPath '" + outputPath //$NON-NLS-1$
                    + "'. Use a regular directory on the staging filesystem: " //$NON-NLS-1$
                    + PlatformFailures.describe(failure), failure);
            }
            published.accept(null);
            return null;
        }

        return replaceExisting(staging, outputPath, emptyOnly, published);
    }

    private Path replaceExisting(Path staging, Path outputPath, boolean emptyOnly, Consumer<Path> published)
        throws IOException
    {
        Set<String> staged = stagedNames(staging);
        new ExportDestination().requireReplaceable(outputPath, outputPath, staged, emptyOnly, ""); //$NON-NLS-1$
        try
        {
            new ExportPermissions(support).preserveDestinationAccess(outputPath, staging);
        }
        catch (IOException failure)
        {
            throw new PublicationRefusedException("Cannot copy the access settings of outputPath '" + outputPath //$NON-NLS-1$
                + "' to the staged export: " + PlatformFailures.describe(failure), failure); //$NON-NLS-1$
        }
        // A unique container gives the old directory an absent rename target on the same filesystem.
        Path retired;
        try
        {
            retired = Files.createTempDirectory(outputPath.getParent(), ".edtmcp-export-old-"); //$NON-NLS-1$
        }
        catch (IOException failure)
        {
            throw new PublicationRefusedException("Cannot create a retirement directory beside outputPath '" //$NON-NLS-1$
                + outputPath + "': " + PlatformFailures.describe(failure), failure); //$NON-NLS-1$
        }
        return swap(staging, outputPath, published, staged, retired, emptyOnly);
    }

    private Path swap(Path staging, Path outputPath, Consumer<Path> published, Set<String> staged, Path retired,
        boolean emptyOnly) throws IOException
    {
        Path previous = retired.resolve("previous"); //$NON-NLS-1$
        boolean oldRetained = false;
        try
        {
            retire(outputPath, previous);
            oldRetained = true;
            try
            {
                // Only this code knows the retired path, so this re-check cannot race an external writer.
                new ExportDestination().requireReplaceable(previous, outputPath, staged, emptyOnly,
                    McpConstants.EXPORT_DESTINATION_CHANGED_RESTORED);
                requireAbsent(outputPath);
                support.moveDirectory(staging, outputPath);
            }
            catch (IOException | RuntimeException failure)
            {
                try
                {
                    requireAbsent(outputPath);
                    support.moveDirectory(previous, outputPath);
                    oldRetained = false;
                }
                catch (IOException | RuntimeException rollbackFailure)
                {
                    IOException recovery = new IOException("Cannot publish outputPath '" + outputPath //$NON-NLS-1$
                        + "' or restore its previous directory. Previous output is retained at '" + previous //$NON-NLS-1$
                        + "'; inspect both paths and restore it manually before retrying: " //$NON-NLS-1$
                        + PlatformFailures.describe(failure) + "; rollback: " //$NON-NLS-1$
                        + PlatformFailures.describe(rollbackFailure));
                    recovery.addSuppressed(failure);
                    recovery.addSuppressed(rollbackFailure);
                    throw recovery;
                }
                if (failure instanceof PublicationRefusedException refused)
                {
                    throw refused;
                }
                throw new PublicationRefusedException("Cannot publish outputPath '" + outputPath //$NON-NLS-1$
                    + "'; previous output was restored. Check permissions and retry: " //$NON-NLS-1$
                    + PlatformFailures.describe(failure), failure);
            }
            // Publication is observed before any auxiliary cleanup, cancellation or deadline check.
            published.accept(retired);
        }
        finally
        {
            // Never delete the old data when rollback failed; the error names its recovery path.
            if (!oldRetained && !BinaryToXmlConverter.deleteQuietly(retired))
            {
                Log.warning("Cannot clean export retirement directory: " + retired); //$NON-NLS-1$
            }
        }
        return retired;
    }

    private static Set<String> stagedNames(Path staging) throws IOException
    {
        Set<String> staged = new LinkedHashSet<>();
        try (Stream<Path> entries = Files.list(staging))
        {
            entries.forEach(entry -> staged.add(entry.getFileName().toString()));
        }
        catch (IOException | UncheckedIOException failure)
        {
            throw new PublicationRefusedException("Cannot list the staged export '" + staging //$NON-NLS-1$
                + "': " + PlatformFailures.describe(failure), failure); //$NON-NLS-1$
        }
        return staged;
    }

    private static boolean sameDestination(BasicFileAttributes expected, BasicFileAttributes current)
    {
        if (expected == null || current == null)
        {
            return expected == current;
        }
        return current.isDirectory() && Objects.equals(expected.fileKey(), current.fileKey())
            && expected.creationTime().equals(current.creationTime())
            && expected.lastModifiedTime().equals(current.lastModifiedTime()) && expected.size() == current.size();
    }

    private void requireAbsent(Path outputPath) throws IOException
    {
        if (readDestination(outputPath) != null)
        {
            throw new IOException("outputPath was recreated during publication: " + outputPath //$NON-NLS-1$
                + ". Preserve that directory and inspect the previous export before retrying."); //$NON-NLS-1$
        }
    }

    /** A publication failure that left a fully known filesystem state: nothing moved, or the old output restored. */
    static final class PublicationRefusedException extends IOException
    {
        private static final long serialVersionUID = 1L;

        PublicationRefusedException(String message, Throwable cause)
        {
            super(message, cause);
        }
    }

    private void retire(Path outputPath, Path previous) throws IOException
    {
        try
        {
            support.moveDirectory(outputPath, previous);
        }
        catch (IOException failure)
        {
            throw new PublicationRefusedException("Cannot atomically rename existing outputPath '" + outputPath //$NON-NLS-1$
                + "' (it may be a mount point). Use a regular directory on the staging filesystem: " //$NON-NLS-1$
                + PlatformFailures.describe(failure), failure);
        }
    }
}
