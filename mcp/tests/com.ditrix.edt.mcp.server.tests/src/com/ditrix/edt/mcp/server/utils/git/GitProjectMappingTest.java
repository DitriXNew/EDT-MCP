/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.git;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.eclipse.core.resources.IProject;
import org.eclipse.egit.core.info.GitInfo;
import org.eclipse.jgit.lib.Repository;
import org.junit.Test;

public class GitProjectMappingTest
{
    @Test
    public void returnsTheBorrowedRepositoryWithoutClosingIt()
    {
        IProject project = mock(IProject.class);
        GitInfo info = mock(GitInfo.class);
        Repository repository = mock(Repository.class);
        when(project.getAdapter(GitInfo.class)).thenReturn(info);
        when(info.getRepository()).thenReturn(repository);

        assertSame(repository, GitRepositoryResolver.mappingRepository(project));
        verify(repository, never()).close();
    }

    @Test
    public void unmappedProjectCanUseDirectoryDiscovery()
    {
        IProject project = mock(IProject.class);
        when(project.getAdapter(GitInfo.class)).thenReturn(mock(GitInfo.class));
        assertNull(GitRepositoryResolver.mappingRepository(project));
    }
}
