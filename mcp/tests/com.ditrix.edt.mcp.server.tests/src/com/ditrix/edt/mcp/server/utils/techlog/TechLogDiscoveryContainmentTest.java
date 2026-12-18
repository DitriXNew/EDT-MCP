// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.utils.techlog;

import static org.junit.Assert.assertEquals;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.Junctions;

/** Tech log discovery stays inside the folder it was given: a junction or link to another folder is skipped. */
public class TechLogDiscoveryContainmentTest
{
    @Test
    public void discoverySkipsAFolderThatLeadsOutside() throws Exception
    {
        Path root = Files.createTempDirectory("techlog-root").toRealPath(); //$NON-NLS-1$
        Path outside = Files.createTempDirectory("techlog-outside").toRealPath(); //$NON-NLS-1$
        Path link = root.resolve("rphost_1"); //$NON-NLS-1$
        try
        {
            Files.createDirectories(root.resolve("rphost_2")); //$NON-NLS-1$
            Files.writeString(root.resolve("rphost_2/24010112.log"), "inside\n", StandardCharsets.UTF_8); //$NON-NLS-1$ //$NON-NLS-2$
            Files.writeString(outside.resolve("24010113.log"), "outside\n", StandardCharsets.UTF_8); //$NON-NLS-1$ //$NON-NLS-2$
            Junctions.link(link, outside);

            List<TechLogReader.Source> sources = TechLogSources.sources(root, root,
                System.nanoTime() + TimeUnit.SECONDS.toNanos(30));

            assertEquals(1, sources.size());
            assertEquals(root.resolve("rphost_2/24010112.log"), sources.get(0).file()); //$NON-NLS-1$
        }
        finally
        {
            Junctions.unlink(link);
            for (Path dir : new Path[] { root, outside })
            {
                try (Stream<Path> entries = Files.walk(dir))
                {
                    entries.sorted((a, b) -> b.compareTo(a)).forEach(p -> p.toFile().delete());
                }
            }
        }
    }
}
