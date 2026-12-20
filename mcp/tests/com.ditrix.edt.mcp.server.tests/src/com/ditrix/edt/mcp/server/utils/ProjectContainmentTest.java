/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Module addresses stay inside the project: a module reached through an Eclipse linked folder or a directory
 * junction is refused, and the full-text walk skips such folders. Uses a real project, a real junction and a real
 * linked folder; nothing outside the project is read or created.
 */
public class ProjectContainmentTest
{
    private static final String OUTSIDE_TEXT = "OutsideOnlyMarker"; //$NON-NLS-1$

    private SearchFixtureProject fixture;
    private Path outside;
    private Path junction;

    @Before
    public void setUp() throws Exception
    {
        outside = Files.createTempDirectory("containment-outside").toRealPath(); //$NON-NLS-1$
        Files.writeString(outside.resolve("Module.bsl"), "// " + OUTSIDE_TEXT + "\n", StandardCharsets.UTF_8); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        fixture = SearchFixtureProject.create();
        fixture.file("src/CommonModules/Inside/Module.bsl", "// inside\n"); //$NON-NLS-1$ //$NON-NLS-2$
        IFolder linked = fixture.project().getFolder("src/CommonModules/Linked"); //$NON-NLS-1$
        linked.createLink(outside.toUri(), IResource.NONE, new NullProgressMonitor());
    }

    @After
    public void tearDown() throws Exception
    {
        // The junction goes first so that deleting the project cannot walk into the outside folder.
        Junctions.unlink(junction);
        if (fixture != null)
        {
            fixture.project().refreshLocal(IResource.DEPTH_INFINITE, new NullProgressMonitor());
            fixture.close();
        }
        if (outside != null)
        {
            try (Stream<Path> entries = Files.walk(outside))
            {
                entries.sorted((a, b) -> b.compareTo(a)).forEach(p -> p.toFile().delete());
            }
        }
    }

    private void makeJunction() throws Exception
    {
        makeJunction("src/CommonModules/Junction"); //$NON-NLS-1$
    }

    private void makeJunction(String projectRelative) throws Exception
    {
        IFolder folder = fixture.project().getFolder(projectRelative);
        Path parent = folder.getParent().getLocation().toFile().toPath();
        Files.createDirectories(parent);
        junction = parent.resolve(folder.getName());
        Junctions.link(junction, outside);
        fixture.project().refreshLocal(IResource.DEPTH_INFINITE, new NullProgressMonitor());
    }

    private void assertRefusedAsOutside(String modulePath)
    {
        try
        {
            BslModuleFiles.resolveModuleFile(fixture.project(), modulePath);
            fail("must be refused: " + modulePath); //$NON-NLS-1$
        }
        catch (IllegalArgumentException e)
        {
            assertTrue(e.getMessage(), e.getMessage().contains("resolves outside project")); //$NON-NLS-1$
            assertTrue(e.getMessage(), e.getMessage().contains(modulePath));
        }
    }

    @Test
    public void aModuleInsideTheProjectStillResolves()
    {
        IFile file = BslModuleFiles.resolveModuleFile(fixture.project(), "CommonModules/Inside/Module.bsl"); //$NON-NLS-1$
        assertNotNull(file);
        assertTrue(file.exists());
        assertTrue(WorkspacePaths.physicallyInside(fixture.project(), file));
        assertTrue(WorkspacePaths.physicallyInside(fixture.project(),
            fixture.project().getFile("src/CommonModules/NotYet/Module.bsl"))); //$NON-NLS-1$
    }

    @Test
    public void aModuleUnderALinkedFolderIsRefusedWhetherOrNotItExists()
    {
        assertRefusedAsOutside("CommonModules/Linked/Module.bsl"); //$NON-NLS-1$
        assertRefusedAsOutside("CommonModules/Linked/New/Module.bsl"); //$NON-NLS-1$
        IFolder linked = fixture.project().getFolder("src/CommonModules/Linked"); //$NON-NLS-1$
        assertFalse(WorkspacePaths.physicallyInside(fixture.project(), linked));
        assertTrue(WorkspacePaths.leavesProject(linked));
    }

    @Test
    public void aModuleUnderAJunctionIsRefusedWhetherOrNotItExists() throws Exception
    {
        makeJunction();
        assertRefusedAsOutside("CommonModules/Junction/Module.bsl"); //$NON-NLS-1$
        assertRefusedAsOutside("CommonModules/Junction/New/Module.bsl"); //$NON-NLS-1$
        IFolder folder = fixture.project().getFolder("src/CommonModules/Junction"); //$NON-NLS-1$
        assertFalse(WorkspacePaths.physicallyInside(fixture.project(), folder));
        assertTrue(WorkspacePaths.leavesProject(folder));
        assertFalse(WorkspacePaths.leavesProject(fixture.project().getFolder("src/CommonModules/Inside"))); //$NON-NLS-1$
    }

    @Test
    public void aReadableTemplateAddressUnderAJunctionIsRefused() throws Exception
    {
        Files.writeString(outside.resolve("Template.txt"), "x", StandardCharsets.UTF_8); //$NON-NLS-1$ //$NON-NLS-2$
        makeJunction("src/CommonTemplates/Notes"); //$NON-NLS-1$
        try
        {
            BslModuleFiles.resolveReadableFile(fixture.project(), "CommonTemplates/Notes/Template.txt"); //$NON-NLS-1$
            fail("must be refused"); //$NON-NLS-1$
        }
        catch (IllegalArgumentException e)
        {
            assertTrue(e.getMessage(), e.getMessage().contains("resolves outside project")); //$NON-NLS-1$
        }
    }

    /** The refusal comes before any write: a module path under a linked folder creates nothing outside. */
    @Test
    public void nothingIsCreatedOutsideThroughALinkedParent() throws Exception
    {
        List<Path> before = listOutside();
        assertRefusedAsOutside("CommonModules/Linked/Fresh/Module.bsl"); //$NON-NLS-1$
        assertEquals(before, listOutside());
        assertFalse(Files.exists(outside.resolve("Fresh"))); //$NON-NLS-1$
    }

    @Test
    public void theFullTextWalkSkipsLinkedFoldersAndJunctionsAndCountsTheSkip() throws Exception
    {
        makeJunction();
        ResourceTextSearch search = new ResourceTextSearch(Pattern.compile(Pattern.quote(OUTSIDE_TEXT)), ".bsl", //$NON-NLS-1$
            null, null, 100, 0, true);
        search.scan(fixture.project().findMember("src")); //$NON-NLS-1$
        search.finish();
        assertEquals(search.getMatchesByFile().toString(), 0, search.getTotalMatches());
        assertEquals("both folders are counted as outside the project", 2, search.getOutsideProjectEntries()); //$NON-NLS-1$
        assertEquals("no read failed", 0, search.getSkippedFiles()); //$NON-NLS-1$
        assertFalse(search.isComplete());
        for (String mode : new String[] { SearchResultFormatter.MODE_FULL, SearchResultFormatter.MODE_FILES,
            SearchResultFormatter.MODE_COUNT })
        {
            String text = SearchResultFormatter.forCode().format(mode, OUTSIDE_TEXT, search, 100, 0);
            assertTrue(text, text.contains("**Warning:** 2 folder(s) or file(s) were not searched and are not in " //$NON-NLS-1$
                + "the matching-line counts (`src/CommonModules/")); //$NON-NLS-1$
            // Both folders are named project-relative, in walk order; no location is printed.
            assertTrue(text, text.contains("`src/CommonModules/Junction`")); //$NON-NLS-1$
            assertTrue(text, text.contains("`src/CommonModules/Linked`")); //$NON-NLS-1$
            assertTrue(text, text.contains("`): they lead outside the project through a linked resource, a symbolic " //$NON-NLS-1$
                + "link or a junction.")); //$NON-NLS-1$
            assertFalse(text, text.contains(outside.toString())); //$NON-NLS-1$
            assertFalse(text, text.contains("could not be read")); //$NON-NLS-1$
        }
    }

    private List<Path> listOutside() throws IOException
    {
        try (Stream<Path> entries = Files.walk(outside))
        {
            return entries.sorted().toList();
        }
    }
}
