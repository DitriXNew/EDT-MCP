package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionProjects;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com._1c.g5.v8.dt.core.platform.IExtensionProject;

/**
 * Choosing the extension {@code adopt_metadata_object} writes into: a stale record whose project is
 * gone or closed is skipped, never read and never chosen.
 */
public class AdoptMetadataObjectTargetChoiceTest
{
    private final IProject base = project("Base", true); //$NON-NLS-1$

    private static IProject project(String name, boolean open)
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(name);
        when(project.exists()).thenReturn(Boolean.TRUE);
        when(project.isOpen()).thenReturn(Boolean.valueOf(open));
        return project;
    }

    private IExtensionProject extension(IProject project)
    {
        IExtensionProject extension = mock(IExtensionProject.class);
        when(extension.getParentProject()).thenReturn(base);
        when(extension.getProject()).thenReturn(project);
        return extension;
    }

    @Test
    public void theNamedExtensionIsChosenBesideAStaleRecord()
    {
        IExtensionProject live = extension(project("Ext", true)); //$NON-NLS-1$
        var choice = AdoptionProjects.chooseTarget(List.of(extension(null), live), base, "Base", "Ext"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(choice.error());
        assertSame(live, choice.target());
    }

    @Test
    public void withoutANameTheOnlyOpenExtensionIsChosen()
    {
        IExtensionProject live = extension(project("Ext", true)); //$NON-NLS-1$
        var choice = AdoptionProjects.chooseTarget(
            List.of(extension(null), extension(project("Closed", false)), live), base, "Base", null); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(choice.error());
        assertSame(live, choice.target());
    }

    @Test
    public void anUnknownNameIsRefusedAndOnlyOpenExtensionsAreListed()
    {
        var choice = AdoptionProjects.chooseTarget(
            List.of(extension(null), extension(project("Ext", true))), base, "Base", "Nope"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertNull(choice.target());
        assertEquals("'Nope' is not an open configuration extension of 'Base'. Available extensions: Ext.", //$NON-NLS-1$
            choice.error());
    }

    @Test
    public void aClosedExtensionIsRefusedByName()
    {
        var choice = AdoptionProjects.chooseTarget(
            List.of(extension(project("Closed", false)), extension(project("Ext", true))), base, "Base", "Closed"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertNull(choice.target());
        assertTrue(choice.error(), choice.error().startsWith("'Closed' is not an open configuration extension of 'Base'.")); //$NON-NLS-1$
        assertTrue(choice.error(), choice.error().endsWith("Available extensions: Ext.")); //$NON-NLS-1$
    }
}
